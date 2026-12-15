import io
import json
import os
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent.parent))

# isolate state/queue before importing modules that read env at call time
_tmp = tempfile.mkdtemp()
os.environ["CALPIPE_STATE"] = str(Path(_tmp) / "state.json")
os.environ["CALPIPE_QUEUE"] = str(Path(_tmp) / "queue")

from calpipe.call import collect_search, load_state, req_json
from calpipe.chunking import make_res_events
from calpipe.envelope import make_event, parse_event
from calpipe.mcp_server import FileQueueTransport, McpServer, MockTransport

SECRET = b"test-secret"
NOW = 1_765_900_000


def _search_payload(req_event, ack=True, res_body=b'{"exit":0,"stdout":"hi\\n"}',
                    status="ok"):
    rid = req_event["id"]
    events = [{"title": req_event["title"], "event_id": "101",
               "notes": req_event["description"]},
              {"title": "unrelated", "event_id": "999", "notes": "x"}]
    if ack:
        ack_ev = make_event(f"calpipe/1 ack {rid}", {"v": 1, "seq": 1}, SECRET)
        events.append({"title": ack_ev["title"], "event_id": "102",
                       "notes": ack_ev["description"]})
    for i, r in enumerate(make_res_events(rid, res_body, SECRET, seq=2,
                                          status=status)):
        events.append({"title": r["title"], "event_id": str(103 + i),
                       "notes": r["description"]})
    return {"events": events}


def test_req_json_shape_and_state():
    out = req_json("shell", {"cmd": "echo hi", "timeout": 30}, SECRET, now=NOW)
    events = json.loads(out["events_json"])
    assert len(events) == 1
    ev = events[0]
    assert ev["title"] == f"calpipe/1 req {out['id']}"
    assert ev["all_day"] is True
    assert ev["start_time"].startswith("2099-01-01")
    msg = parse_event(ev, SECRET)  # signature valid, no hand-copying
    assert msg.envelope["args"]["cmd"] == "echo hi"
    state = load_state()
    rec = state["requests"][out["id"]]
    assert rec["tool"] == "shell" and rec["args_summary"] == "echo hi"
    assert rec["state"] == "sent"
    # seq monotonic across calls
    out2 = req_json("shell", {"cmd": "true"}, SECRET, now=NOW)
    seq1 = parse_event(ev, SECRET).envelope["seq"]
    seq2 = parse_event(json.loads(out2["events_json"])[0], SECRET).envelope["seq"]
    assert seq2 == seq1 + 1


def test_collect_search_done():
    req = req_json("shell", {"cmd": "echo hi"}, SECRET, now=NOW)
    ev = json.loads(req["events_json"])[0]
    ev["id"] = req["id"]
    out = collect_search(req["id"], _search_payload(ev), SECRET)
    assert out["state"] == "done" and out["acked"] is True
    assert out["result"] == {"exit": 0, "stdout": "hi\n"}
    assert out["cleanup_event_ids"] == ["101", "102", "103"]
    assert load_state()["requests"][req["id"]]["state"] == "done"


def test_collect_search_pending_and_error_and_bad_mac():
    req = req_json("shell", {"cmd": "x"}, SECRET, now=NOW)
    ev = json.loads(req["events_json"])[0]
    ev["id"] = req["id"]
    out = collect_search(req["id"], {"events": [
        {"title": ev["title"], "event_id": "101", "notes": ev["description"]}]},
        SECRET)
    assert out["state"] == "pending" and out["cleanup_event_ids"] == ["101"]
    # error res
    out = collect_search(req["id"],
                         _search_payload(ev, res_body=b"expired", status="error"),
                         SECRET)
    assert out["state"] == "error" and out["body"] == "expired"
    # tampered res is ignored, not acted on
    payload = _search_payload(ev)
    env = json.loads(payload["events"][-1]["notes"])
    env["body"] = "evil"
    payload["events"][-1]["notes"] = json.dumps(env)
    out = collect_search(req["id"], payload, SECRET)
    assert out["state"] == "pending"


def test_collect_search_chunked():
    req = req_json("shell", {"cmd": "big"}, SECRET, now=NOW)
    ev = json.loads(req["events_json"])[0]
    ev["id"] = req["id"]
    import base64
    blob = base64.b64encode(os.urandom(30000)).decode()  # incompressible
    body = json.dumps({"exit": 0, "stdout": blob}).encode()
    out = collect_search(req["id"], _search_payload(ev, res_body=body), SECRET)
    assert out["state"] == "done"
    assert out["result"]["stdout"] == blob
    assert len(out["cleanup_event_ids"]) > 3  # req + ack + many res chunks


def test_mcp_loopback():
    def handler(tool, args):
        assert tool == "shell"
        return json.dumps({"exit": 0, "stdout": f"ran: {args['cmd']}\n",
                           "stderr": "", "truncated": False,
                           "duration_ms": 5}).encode()

    server = McpServer(SECRET, MockTransport(SECRET, handler),
                       poll_interval=0.01)
    init = server.handle({"jsonrpc": "2.0", "id": 1, "method": "initialize",
                          "params": {}})
    assert init["result"]["serverInfo"]["name"] == "calpipe"
    assert server.handle({"jsonrpc": "2.0",
                          "method": "notifications/initialized"}) is None
    tools = server.handle({"jsonrpc": "2.0", "id": 2, "method": "tools/list"})
    assert [t["name"] for t in tools["result"]["tools"]] == ["shell"]
    call = server.handle({"jsonrpc": "2.0", "id": 3, "method": "tools/call",
                          "params": {"name": "shell",
                                     "arguments": {"cmd": "echo hi"}}})
    result = call["result"]
    assert result["isError"] is False
    assert json.loads(result["content"][0]["text"])["stdout"] == "ran: echo hi\n"
    assert result["_calpipe"]["cleanup_event_ids"]
    bad = server.handle({"jsonrpc": "2.0", "id": 4, "method": "tools/call",
                         "params": {"name": "nope", "arguments": {}}})
    assert bad["result"]["isError"] is True
    unknown = server.handle({"jsonrpc": "2.0", "id": 5, "method": "foo/bar"})
    assert unknown["error"]["code"] == -32601


def test_mcp_stdio_and_file_queue():
    transport = FileQueueTransport()
    server = McpServer(SECRET, transport, poll_interval=0.01,
                       call_timeout=0.2)
    # tools/call with nobody mule-ing the queue times out as isError,
    # and leaves the req in outbox for the agent
    call = server.handle({"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                          "params": {"name": "shell",
                                     "arguments": {"cmd": "echo hi"}}})
    assert call["result"]["isError"] is True
    outbox = list((transport.dir / "outbox").glob("*.json"))
    assert len(outbox) == 1
    events = json.loads(outbox[0].read_text())
    assert events[0]["title"].startswith("calpipe/1 req ")
    # stdio serve loop: initialize + tools/list, notification dropped
    stdin = io.StringIO(
        json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize"}) + "\n"
        + json.dumps({"jsonrpc": "2.0",
                      "method": "notifications/initialized"}) + "\n"
        + json.dumps({"jsonrpc": "2.0", "id": 2, "method": "tools/list"}) + "\n")
    stdout = io.StringIO()
    server.serve(stdin=stdin, stdout=stdout)
    lines = [json.loads(l) for l in stdout.getvalue().splitlines()]
    assert [l["id"] for l in lines] == [1, 2]


if __name__ == "__main__":
    for name, fn in sorted(globals().items()):
        if name.startswith("test_"):
            fn()
            print("ok", name)
