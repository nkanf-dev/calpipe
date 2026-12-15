import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent.parent))

from calpipe import Client, Incomplete, make_res_events, parse_event, reassemble
from calpipe.envelope import BadMac, make_event

SECRET = b"test-secret"
NOW = 1_765_900_000


def test_req_roundtrip():
    c = Client(SECRET)
    ev = c.make_req("pm.list", {"grep": "dm"}, now=NOW)
    msg = parse_event(ev, SECRET)
    assert msg.kind == "req" and msg.id == ev["id"]
    assert msg.envelope["tool"] == "pm.list"
    assert msg.envelope["args"] == {"grep": "dm"}
    assert msg.envelope["exp"] == NOW + 3600


def test_mac_tamper_rejected():
    c = Client(SECRET)
    ev = c.make_req("pm.list", {}, now=NOW)
    env = json.loads(ev["description"])
    env["args"] = {"grep": "evil"}
    ev["description"] = json.dumps(env)
    try:
        parse_event(ev, SECRET)
        assert False, "tampered envelope accepted"
    except BadMac:
        pass
    # wrong secret also rejected; client ignores instead of raising
    assert c.ingest(ev) == "ignored"


def test_chunking_reassembly():
    body = ("hello calpipe " * 2000).encode()  # ~30KB, compressible
    events = make_res_events("abcd2345", body, SECRET, seq=1)
    msgs = [parse_event(e, SECRET) for e in events]
    assert reassemble(msgs) == body
    for e in events:
        assert len(e["description"].encode()) <= 4096


def test_chunking_incompressible_and_missing():
    import os
    body = os.urandom(20000)
    events = make_res_events("abcd2345", body, SECRET, seq=1)
    assert len(events) > 1
    msgs = [parse_event(e, SECRET) for e in events]
    assert reassemble(list(reversed(msgs))) == body  # reorder ok
    try:
        reassemble(msgs[:-1])
        assert False
    except Incomplete as e:
        assert e.missing == [len(events)]


def test_client_lifecycle_and_duplicate_res():
    c = Client(SECRET)
    ev = c.make_req("pm.list", {}, now=NOW)
    rid = ev["id"]
    ack = make_event(f"calpipe/1 ack {rid}", {"v": 1, "seq": 1}, SECRET)
    ack["event_id"] = "ack1"
    assert c.ingest(ack) == "acked"
    res = make_res_events(rid, b"com.miui.dmregservice", SECRET, seq=2)
    res[0]["event_id"] = "res1"
    assert c.ingest(res[0]) == "done"
    assert c.requests[rid].result == b"com.miui.dmregservice"
    assert c.ingest(res[0]) == "duplicate"
    c.note_req_event_id(rid, "req1")
    assert set(c.cleanup_event_ids(rid)) == {"req1", "ack1", "res1"}


def test_expiry():
    c = Client(SECRET)
    ev = c.make_req("pm.list", {}, ttl_seconds=60, now=NOW)
    assert c.tick(now=NOW + 61) == [ev["id"]]
    assert c.requests[ev["id"]].state == "expired"
    # phone-side expired res also lands as expired
    c2 = Client(SECRET)
    ev2 = c2.make_req("pm.list", {}, now=NOW)
    res = make_res_events(ev2["id"], b"expired", SECRET, seq=1, status="error")
    assert c2.ingest(res[0]) == "expired"


def test_ack_without_res_is_lost_not_retried():
    c = Client(SECRET)
    ev = c.make_req("shell", {}, ttl_seconds=60, now=NOW)
    ack = make_event(f"calpipe/1 ack {ev['id']}", {"v": 1, "seq": 1}, SECRET)
    c.ingest(ack)
    c.tick(now=NOW + 61)
    assert c.requests[ev["id"]].state == "lost"
    assert c.requests[ev["id"]].error == "ack_without_res"


if __name__ == "__main__":
    for name, fn in sorted(globals().items()):
        if name.startswith("test_"):
            fn()
            print("ok", name)
