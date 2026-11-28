"""Reference CRDT merge for Islet sync (see docs/SYNC-DRIVE.md "Join(a, b)"). Pure stdlib."""
import hashlib
import json

KINDS = ("notes", "tasks", "reminders", "days")
SCALARS = {"notes": ("title", "text", "pinned", "deleted"), "tasks": ("title", "done", "due", "deleted"),
           "reminders": ("title", "at", "done", "deleted"), "days": ("date", "text", "deleted")}
TEXT_FIELDS = {"notes": ("title", "text"), "days": ("text",)}
RESERVED = {"id", "created", "updated", "strokes", "erased", "_m"}
SUFFIX = " (conflict copy)"


def h(s):
    return hashlib.sha1((s or "").encode("utf-8")).hexdigest()[:16]


def _c(v):  # canonical JSON of any value (also the deterministic tie-breaker)
    return json.dumps(v, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def _meta(rec, f):  # legacy rule: no _m entry -> [updated, "", ""]
    m = rec.get("_m", {}).get(f)
    return list(m) if m else [rec.get("updated", 0), "", ""]


def _copy(kind, rid, field, loser_val, ts, dev, title, text):
    cid = "cc-" + hashlib.sha1(f"{kind}:{rid}:{field}:{h(loser_val)}".encode("utf-8")).hexdigest()[:24]
    return {"id": cid, "title": title, "text": text, "pinned": False, "strokes": [], "erased": [],
            "deleted": False, "created": ts, "updated": ts,
            "_m": {f: [ts, dev, ""] for f in ("title", "text", "pinned", "deleted")}}


def join_record(kind, a, b):
    out, m, copies = {}, {}, []
    fields = set(SCALARS[kind]) | set(a.get("_m", {})) | set(b.get("_m", {}))
    losers = {}
    for f in sorted(fields):
        ina, inb = f in a, f in b
        if not (ina or inb):
            continue
        ma, mb = (_meta(a, f) if ina else None), (_meta(b, f) if inb else None)
        if ina and inb:
            ka, kb = (ma[0], ma[1], _c(a[f])), (mb[0], mb[1], _c(b[f]))  # value is the final tie-break
            win, lose = (a, b) if ka >= kb else (b, a)
            losers[f] = (lose[f], _meta(lose, f))
        else:
            win = a if ina else b
        out[f], m[f] = win[f], _meta(win, f)
    # 2. text conflicts
    for f in TEXT_FIELDS.get(kind, ()):
        if f in losers:
            lv, lm = losers[f]
            if isinstance(lv, str) and lv and out[f] != lv and h(lv) != m[f][2]:
                rid = a.get("id") or b.get("id")
                if kind == "days":
                    t, x = "Day " + str(out.get("date", "")) + SUFFIX, lv
                elif f == "title":
                    t, x = lv + SUFFIX, out.get("text", "")
                else:
                    t, x = out.get("title", "") + SUFFIX, lv
                copies.append(_copy(kind, rid, f, lv, lm[0], lm[1], t, x))
    # 4. edit beats delete
    if out.get("deleted") is True:
        others = [(v[0], v[1]) for f, v in m.items() if f != "deleted"]
        if others and max(others)[0] > m["deleted"][0]:
            mx = max(others)
            out["deleted"], m["deleted"] = False, [mx[0], mx[1], ""]
    # 3. strokes / erased
    if any(k in r for r in (a, b) for k in ("strokes", "erased")):
        erased = sorted(set(a.get("erased", [])) | set(b.get("erased", [])))
        strokes = {}
        for s in a.get("strokes", []) + b.get("strokes", []):
            if s["id"] not in strokes or _c(s) > _c(strokes[s["id"]]):
                strokes[s["id"]] = s
        out["strokes"] = [strokes[i] for i in sorted(strokes) if i not in erased]
        out["erased"] = erased
    # 5. updated/created, unknown fields (winner by updated, then canonical value)
    out["id"] = a.get("id") or b.get("id")
    out["updated"] = max(a.get("updated", 0), b.get("updated", 0))
    cr = [r["created"] for r in (a, b) if "created" in r]
    if cr:
        out["created"] = min(cr)
    for f in (set(a) | set(b)) - RESERVED - set(fields):
        cands = [(r.get("updated", 0), _c(r[f]), r[f]) for r in (a, b) if f in r]
        out[f] = max(cands, key=lambda t: t[:2])[2]
    out["_m"] = m
    return out, copies


def join_state(a, b):
    norm = lambda k, r: join_record(k, r, r)[0]  # every output record is normalized (legacy _m materialized)
    res = {k: {r["id"]: norm(k, r) for r in a.get(k, [])} for k in KINDS}
    todo = [(k, norm(k, r)) for k in KINDS for r in b.get(k, [])]
    while todo:
        k, r = todo.pop(0)
        cur = res[k].get(r["id"])
        if cur is None:
            res[k][r["id"]] = r
            continue
        res[k][r["id"]], cps = join_record(k, cur, r)
        todo += [("notes", cp) for cp in cps]  # a copy that already exists is joined like any record
    return {k: [res[k][i] for i in sorted(res[k])] for k in KINDS}


def canon(state):
    s = {k: sorted(v, key=lambda r: r["id"]) if k in KINDS else v for k, v in state.items()}
    return _c(s)
