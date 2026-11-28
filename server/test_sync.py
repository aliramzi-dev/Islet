"""Two simulated devices editing offline, then syncing. Run: python -m pytest -q test_sync.py"""
import os, tempfile, time
os.environ["ISLET_DB"] = os.path.join(tempfile.mkdtemp(), "t.db")
from fastapi.testclient import TestClient
import app as server

cl = TestClient(server.app)


class Device:
    def __init__(self, tok): self.h = {"Authorization": "Bearer " + tok}; self.since = 0; self.recs = {}

    def sync(self, *changes):
        r = cl.post("/v1/sync", headers=self.h, json={"since": self.since, "changes": list(changes)})
        assert r.status_code == 200, r.text
        j = r.json(); self.since = j["seq"]
        for c in j["changes"]:
            self.recs[(c["kind"], c["id"])] = (c["seq"], c["record"])
        return j

    def seq(self, kind, id): return self.recs[(kind, id)][0]
    def rec(self, kind, id): return self.recs[(kind, id)][1]


def ch(kind, rec, base, fields): return {"kind": kind, "id": rec["id"], "base_seq": base, "fields": fields, "record": rec}


def stroke(i): return {"id": i, "tool": "pen", "color": "#FFFFFF", "width": 3, "pts": [[0, 0, .5], [10, 10, .5]]}


def test_two_devices_offline_edits():
    a = cl.post("/v1/auth/register", json={"email": "T@x.io", "password": "secret123", "device_name": "PC"}).json()
    b = cl.post("/v1/auth/login", json={"email": "t@x.io", "password": "secret123", "device_name": "Tab"}).json()
    A, B = Device(a["token"]), Device(b["token"])
    note = {"id": "n1", "title": "Plan", "text": "v0", "strokes": [stroke("s1")], "erased": [], "updated": 1, "deleted": False}
    A.sync(ch("notes", note, 0, list(note)))
    B.sync()
    assert B.rec("notes", "n1")["text"] == "v0"
    base = B.seq("notes", "n1")

    # both offline
    na = dict(note, text="from PC", strokes=[stroke("s1"), stroke("s2")], updated=10)
    nb = dict(note, text="from Tab", strokes=[stroke("s3")], erased=["s1"], updated=20)
    A.sync(ch("notes", na, base, ["text", "strokes", "updated"]))
    B.sync(ch("notes", nb, base, ["text", "strokes", "erased", "updated"]))
    A.sync()

    for D in (A, B):
        n = D.rec("notes", "n1")
        assert n["text"] == "from Tab"                                   # newer wins in place
        assert sorted(s["id"] for s in n["strokes"]) == ["s2", "s3"]     # union minus erased
        copies = [r for (k, _), (_, r) in D.recs.items() if k == "notes" and "conflict copy" in (r.get("title") or "")]
        assert len(copies) == 1 and copies[0]["text"] == "from PC"       # loser preserved

    # different fields on the same task merge cleanly
    t = {"id": "t1", "title": "Buy milk", "done": False, "due": None, "updated": 1, "deleted": False}
    A.sync(ch("tasks", t, 0, list(t))); B.sync(); base = B.seq("tasks", "t1")
    A.sync(ch("tasks", dict(t, done=True, updated=5), base, ["done", "updated"]))
    B.sync(ch("tasks", dict(t, title="Buy oat milk", updated=6), base, ["title", "updated"]))
    assert B.rec("tasks", "t1")["done"] is True and B.rec("tasks", "t1")["title"] == "Buy oat milk"

    # edit beats delete
    A.sync(); base = A.seq("tasks", "t1")
    B.sync(ch("tasks", dict(B.rec("tasks", "t1"), title="Edited", updated=30), base, ["title", "updated"]))
    A.sync(ch("tasks", dict(A.rec("tasks", "t1"), deleted=True, updated=31), base, ["deleted", "updated"]))
    assert A.rec("tasks", "t1")["deleted"] is False and A.rec("tasks", "t1")["title"] == "Edited"

    # day text: both kept
    d = {"id": "d1", "date": "2026-11-14", "text": "", "strokes": [], "updated": 1, "deleted": False}
    A.sync(ch("days", d, 0, list(d))); B.sync(); base = B.seq("days", "d1")
    A.sync(ch("days", dict(d, text="gym", updated=2), base, ["text", "updated"]))
    B.sync(ch("days", dict(d, text="dentist", updated=3), base, ["text", "updated"]))
    txt = B.rec("days", "d1")["text"]
    assert "gym" in txt and "dentist" in txt

    # realtime wait returns at once when there is news
    t0 = time.time(); r = cl.get("/v1/wait", params={"since": 0}, headers=A.h)
    assert r.json()["seq"] > 0 and time.time() - t0 < 1

    # devices + revoke
    devs = cl.get("/v1/devices", headers=A.h).json()
    assert len(devs) == 2
    tab = [d for d in devs if d["name"] == "Tab"][0]["device_id"]
    assert cl.delete("/v1/devices/" + tab, headers=A.h).status_code == 200
    assert cl.post("/v1/sync", headers=B.h, json={"since": 0}).status_code == 401

    # export + account deletion
    assert len(cl.get("/v1/export", headers=A.h).json()["notes"]) == 2
    assert cl.request("DELETE", "/v1/account", headers=A.h, json={"password": "secret123"}).status_code == 200
    assert cl.post("/v1/sync", headers=A.h, json={"since": 0}).status_code == 401


def test_auth_errors():
    assert cl.post("/v1/auth/register", json={"email": "u@x.io", "password": "short"}).status_code == 422
    cl.post("/v1/auth/register", json={"email": "u@x.io", "password": "longenough"})
    assert cl.post("/v1/auth/register", json={"email": "U@x.io", "password": "longenough"}).status_code == 409
    assert cl.post("/v1/auth/login", json={"email": "u@x.io", "password": "wrongpass1"}).status_code == 401
    assert cl.post("/v1/sync", json={"since": 0}).status_code == 401
