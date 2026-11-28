"""Islet sync server v1 — see docs/SYNC.md for the protocol.
Run: python app.py [--host 0.0.0.0] [--port 8787]   (DB path: env ISLET_DB; production: behind Caddy/HTTPS)."""
import argparse, asyncio, hashlib, hmac, json, os, secrets, sqlite3, threading, time, uuid
from fastapi import Depends, FastAPI, Header, HTTPException
from pydantic import BaseModel, Field

KINDS = ("notes", "tasks", "reminders", "days")
TEXT_COPY = {"notes": ("title", "text")}       # concurrent edit -> conflict copy note
TEXT_APPEND = {"days": ("text",)}              # concurrent edit -> append loser below a marker
CONTENT = {"title", "text", "strokes", "erased", "due", "at", "done", "pinned", "date"}
MAX_RECORD = 10 * 1024 * 1024

DB_PATH = os.environ.get("ISLET_DB", os.path.join(os.path.dirname(os.path.abspath(__file__)), "islet.db"))
app = FastAPI(title="Islet sync", version="1")
_seq_cache: dict = {}            # user_id -> latest seq (drives /v1/wait without DB polling)
_login_fail: dict = {}           # email -> [timestamps]
_lock = threading.Lock()


def db():
    c = sqlite3.connect(DB_PATH, timeout=30, isolation_level=None)
    c.row_factory = sqlite3.Row
    c.execute("PRAGMA foreign_keys=ON"); c.execute("PRAGMA journal_mode=WAL")
    return c


def init_db():
    c = db()
    c.executescript("""
    CREATE TABLE IF NOT EXISTS users(id INTEGER PRIMARY KEY, email TEXT UNIQUE NOT NULL, pw TEXT NOT NULL,
        seq INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL);
    CREATE TABLE IF NOT EXISTS devices(id TEXT PRIMARY KEY, user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        name TEXT NOT NULL, token_hash TEXT UNIQUE NOT NULL, created INTEGER NOT NULL, last_seen INTEGER NOT NULL);
    CREATE TABLE IF NOT EXISTS records(user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        kind TEXT NOT NULL CHECK(kind IN ('notes','tasks','reminders','days')), id TEXT NOT NULL,
        seq INTEGER NOT NULL, data TEXT NOT NULL, fseq TEXT NOT NULL, PRIMARY KEY(user_id, kind, id));
    CREATE INDEX IF NOT EXISTS records_seq ON records(user_id, seq);
    CREATE INDEX IF NOT EXISTS devices_user ON devices(user_id);
    """)
    c.close()


# ---------------------------------------------------------------- merge (pure, tested in test_sync.py)
def merge(kind, cur, fseq, base_seq, fields, inc):
    """Return (merged_record, touched_fields, extra_new_records). cur is None for a new record."""
    inc = {k: v for k, v in inc.items() if not k.startswith("_")}
    if cur is None:
        return inc, set(inc.keys()), []
    out, touched, extra = dict(cur), set(), []
    concurrent = {f for f, s in fseq.items() if s > base_seq}
    newer = (inc.get("updated") or 0) >= (cur.get("updated") or 0)
    erased = set(cur.get("erased") or []) | set(inc.get("erased") or [])
    for f in fields:
        if f.startswith("_") or f == "id" or f not in inc:
            continue
        if f == "strokes":
            if f in concurrent:
                by_id = {s.get("id"): s for s in (cur.get("strokes") or [])}
                for s in inc.get("strokes") or []:
                    by_id.setdefault(s.get("id"), s)
                out["strokes"] = list(by_id.values())
            else:
                out["strokes"] = inc["strokes"]
        elif f == "erased":
            out["erased"] = sorted(erased)
        elif f not in concurrent:
            if f == "deleted" and inc[f] and concurrent & CONTENT:
                continue                                   # an edit beats a delete
            out[f] = inc[f]
        elif inc[f] == cur.get(f):
            continue
        elif f in TEXT_COPY.get(kind, ()):                 # same text field edited on both sides
            win, lose = (inc, cur) if newer else (cur, inc)
            out[f] = win[f]
            if not extra:
                copy = {k: v for k, v in lose.items() if not k.startswith("_")}
                copy.update(id=str(uuid.uuid4()), title=(lose.get("title") or "Untitled") + " (conflict copy)",
                            deleted=False, created=int(time.time() * 1000))
                extra.append(copy)
        elif f in TEXT_APPEND.get(kind, ()):
            win, lose = (inc, cur) if newer else (cur, inc)
            out[f] = (win.get(f) or "") + "\n\n— conflict copy —\n" + (lose.get(f) or "")
        elif f == "deleted":
            out[f] = bool(inc[f] and cur.get(f))           # only both-deleted stays deleted
        elif newer:
            out[f] = inc[f]
        else:
            continue
        touched.add(f)
    if erased and out.get("strokes"):
        out["strokes"] = [s for s in out["strokes"] if s.get("id") not in erased]
    if erased:
        out["erased"] = sorted(erased)
    out["updated"] = max(cur.get("updated") or 0, inc.get("updated") or 0)
    return out, touched, extra


# ---------------------------------------------------------------- auth
def _hash_pw(pw):
    salt = os.urandom(16)
    return "scrypt$%s$%s" % (salt.hex(), hashlib.scrypt(pw.encode(), salt=salt, n=2**14, r=8, p=1).hex())


def _check_pw(pw, stored):
    _, salt, h = stored.split("$")
    got = hashlib.scrypt(pw.encode(), salt=bytes.fromhex(salt), n=2**14, r=8, p=1).hex()
    return hmac.compare_digest(got, h)


def _tok_hash(t): return hashlib.sha256(t.encode()).hexdigest()


def current(authorization: str = Header(default="")):
    if not authorization.startswith("Bearer "):
        raise HTTPException(401, "missing token")
    c = db()
    try:
        row = c.execute("SELECT id, user_id FROM devices WHERE token_hash=?", (_tok_hash(authorization[7:]),)).fetchone()
        if not row:
            raise HTTPException(401, "invalid token")
        c.execute("UPDATE devices SET last_seen=? WHERE id=?", (int(time.time() * 1000), row["id"]))
        return {"user_id": row["user_id"], "device_id": row["id"]}
    finally:
        c.close()


class AuthIn(BaseModel):
    email: str = Field(min_length=3, max_length=254)
    password: str = Field(min_length=8, max_length=256)
    device_name: str = Field(default="Device", max_length=80)


def _new_device(c, user_id, name):
    tok, did, now = secrets.token_urlsafe(32), str(uuid.uuid4()), int(time.time() * 1000)
    c.execute("INSERT INTO devices VALUES(?,?,?,?,?,?)", (did, user_id, name, _tok_hash(tok), now, now))
    return {"token": tok, "device_id": did}


@app.post("/v1/auth/register")
def register(a: AuthIn):
    email = a.email.strip().lower()
    if "@" not in email:
        raise HTTPException(422, "invalid email")
    c = db()
    try:
        uid = c.execute("INSERT INTO users(email,pw,created) VALUES(?,?,?)",
                        (email, _hash_pw(a.password), int(time.time() * 1000))).lastrowid
        return _new_device(c, uid, a.device_name)
    except sqlite3.IntegrityError:
        raise HTTPException(409, "email already registered")
    finally:
        c.close()


@app.post("/v1/auth/login")
def login(a: AuthIn):
    email, now = a.email.strip().lower(), time.time()
    with _lock:
        fails = [t for t in _login_fail.get(email, []) if now - t < 600]
        _login_fail[email] = fails
    if len(fails) >= 10:
        raise HTTPException(429, "too many attempts, try again later")
    c = db()
    try:
        u = c.execute("SELECT id, pw FROM users WHERE email=?", (email,)).fetchone()
        if not u or not _check_pw(a.password, u["pw"]):
            with _lock:
                _login_fail.setdefault(email, []).append(now)
            raise HTTPException(401, "wrong email or password")
        return _new_device(c, u["id"], a.device_name)
    finally:
        c.close()


# ---------------------------------------------------------------- sync
class ChangeIn(BaseModel):
    kind: str
    id: str = Field(min_length=1, max_length=64)
    base_seq: int = 0
    fields: list = []
    record: dict


class SyncIn(BaseModel):
    since: int = 0
    changes: list[ChangeIn] = []


PAGE = 2000


@app.post("/v1/sync")
def sync(body: SyncIn, me=Depends(current)):
    uid = me["user_id"]
    c = db()
    try:
        c.execute("BEGIN IMMEDIATE")
        try:
            seq = c.execute("SELECT seq FROM users WHERE id=?", (uid,)).fetchone()["seq"]
            for ch in body.changes:
                if ch.kind not in KINDS:
                    raise HTTPException(422, "bad kind")
                if len(json.dumps(ch.record)) > MAX_RECORD:
                    raise HTTPException(413, "record too large")
                ch.record["id"] = ch.id
                row = c.execute("SELECT data, fseq FROM records WHERE user_id=? AND kind=? AND id=?",
                                (uid, ch.kind, ch.id)).fetchone()
                cur, fseq = (json.loads(row["data"]), json.loads(row["fseq"])) if row else (None, {})
                merged, touched, extra = merge(ch.kind, cur, fseq, ch.base_seq, ch.fields or list(ch.record), ch.record)
                if row and not touched:
                    continue
                seq += 1
                for f in touched:
                    fseq[f] = seq
                c.execute("INSERT OR REPLACE INTO records VALUES(?,?,?,?,?,?)",
                          (uid, ch.kind, ch.id, seq, json.dumps(merged, ensure_ascii=False), json.dumps(fseq)))
                for e in extra:
                    seq += 1
                    c.execute("INSERT INTO records VALUES(?,?,?,?,?,?)", (uid, ch.kind, e["id"], seq,
                              json.dumps(e, ensure_ascii=False), json.dumps({k: seq for k in e})))
            c.execute("UPDATE users SET seq=? WHERE id=?", (seq, uid))
            c.execute("COMMIT")
        except BaseException:
            c.execute("ROLLBACK")
            raise
        _seq_cache[uid] = seq
        rows = c.execute("SELECT kind, id, seq, data FROM records WHERE user_id=? AND seq>? ORDER BY seq LIMIT ?",
                         (uid, body.since, PAGE)).fetchall()
    finally:
        c.close()
    more = len(rows) == PAGE
    return {"seq": rows[-1]["seq"] if more else seq, "more": more,
            "changes": [{"kind": r["kind"], "id": r["id"], "seq": r["seq"], "record": json.loads(r["data"])} for r in rows]}


@app.get("/v1/wait")
async def wait(since: int = 0, me=Depends(current)):
    uid = me["user_id"]
    if uid not in _seq_cache:
        c = db()
        _seq_cache[uid] = c.execute("SELECT seq FROM users WHERE id=?", (uid,)).fetchone()["seq"]
        c.close()
    for _ in range(50):     # ponytail: 0.5 s in-memory poll, single process only; use pub/sub if it ever runs multi-worker
        if _seq_cache.get(uid, 0) > since:
            break
        await asyncio.sleep(0.5)
    return {"seq": _seq_cache.get(uid, 0)}


# ---------------------------------------------------------------- devices / export / account
@app.get("/v1/devices")
def devices(me=Depends(current)):
    c = db()
    rows = c.execute("SELECT id, name, last_seen FROM devices WHERE user_id=? ORDER BY last_seen DESC",
                     (me["user_id"],)).fetchall()
    c.close()
    return [{"device_id": r["id"], "name": r["name"], "last_seen": r["last_seen"],
             "current": r["id"] == me["device_id"]} for r in rows]


@app.delete("/v1/devices/{device_id}")
def revoke(device_id: str, me=Depends(current)):
    c = db()
    n = c.execute("DELETE FROM devices WHERE id=? AND user_id=?", (device_id, me["user_id"])).rowcount
    c.close()
    if not n:
        raise HTTPException(404, "no such device")
    return {"ok": True}


@app.get("/v1/export")
def export(me=Depends(current)):
    c = db()
    rows = c.execute("SELECT kind, data FROM records WHERE user_id=?", (me["user_id"],)).fetchall()
    c.close()
    out = {k: [] for k in KINDS}
    for r in rows:
        out[r["kind"]].append(json.loads(r["data"]))
    return out


class DeleteIn(BaseModel):
    password: str


@app.delete("/v1/account")
def delete_account(body: DeleteIn, me=Depends(current)):
    c = db()
    try:
        u = c.execute("SELECT pw FROM users WHERE id=?", (me["user_id"],)).fetchone()
        if not _check_pw(body.password, u["pw"]):
            raise HTTPException(401, "wrong password")
        c.execute("DELETE FROM users WHERE id=?", (me["user_id"],))
    finally:
        c.close()
    _seq_cache.pop(me["user_id"], None)
    return {"ok": True}


@app.get("/health")
def health():
    return {"ok": True}


init_db()

if __name__ == "__main__":
    import uvicorn
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8787)
    a = ap.parse_args()
    uvicorn.run(app, host=a.host, port=a.port)
