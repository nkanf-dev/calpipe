"""MCP server over calpipe (see docs/mcp-over-calpipe.md).

stdio JSON-RPC 2.0, newline-delimited. tools/list exposes the phone's
shell tool (mirroring the cap reserved slot); tools/call turns into a
calpipe req/res round trip.

Transport is an interface because the agent's calendar channel is not
scriptable: something has to carry events between this process and the
calendar. The default FileQueueTransport writes req events to
~/.calpipe/queue/outbox/<id>.json and waits for the agent to drop the
calendar.search output at ~/.calpipe/queue/inbox/<id>.json. When a
scriptable calendar API exists, only the transport changes.
"""
from __future__ import annotations

import json
import os
import sys
import time
from pathlib import Path

from .call import collect_search, req_json
from .chunking import make_res_events
from .envelope import load_secret, parse_event

PROTOCOL_VERSION = "2024-11-05"

SHELL_TOOL = {
    "name": "shell",
    "description": "Run a root shell command on the phone via calpipe. "
                   "Returns JSON {exit, stdout, stderr, truncated, duration_ms}.",
    "inputSchema": {
        "type": "object",
        "properties": {
            "cmd": {"type": "string"},
            "timeout": {"type": "integer", "default": 30,
                        "description": "seconds, max 300"},
        },
        "required": ["cmd"],
    },
}


class Transport:
    """Carries req events to the calendar and search output back."""

    def submit(self, req_id: str, events_json: str) -> None:
        raise NotImplementedError

    def poll(self, req_id: str):
        """Return a calendar.search payload (dict/list) or None."""
        raise NotImplementedError


class FileQueueTransport(Transport):
    def __init__(self, queue_dir: Path | None = None):
        env = os.environ.get("CALPIPE_QUEUE")
        self.dir = queue_dir or (Path(env) if env
                                 else Path.home() / ".calpipe" / "queue")
        (self.dir / "outbox").mkdir(parents=True, exist_ok=True)
        (self.dir / "inbox").mkdir(parents=True, exist_ok=True)

    def submit(self, req_id: str, events_json: str) -> None:
        (self.dir / "outbox" / f"{req_id}.json").write_text(events_json)

    def poll(self, req_id: str):
        path = self.dir / "inbox" / f"{req_id}.json"
        if not path.exists():
            return None
        try:
            return json.loads(path.read_text())
        except json.JSONDecodeError:
            return None


class MockTransport(Transport):
    """Loopback for tests: handler(tool, args) -> body bytes.

    Simulates the daemon with the real envelope/chunking code, including
    ack + res events shaped like calendar.search output (notes field).
    """

    def __init__(self, secret: bytes, handler):
        self.secret = secret
        self.handler = handler
        self._inbox: dict[str, dict] = {}
        self._seq = 0

    def submit(self, req_id: str, events_json: str) -> None:
        event = json.loads(events_json)[0]
        msg = parse_event(event, self.secret)
        body = self.handler(msg.envelope["tool"], msg.envelope["args"])
        self._seq += 1
        ack = {"title": f"calpipe/1 ack {req_id}", "event_id": "9001",
               "notes": json.dumps({"v": 1, "seq": self._seq})}
        # ack must be signed to pass collect_search verification
        from .envelope import make_event
        ack_ev = make_event(f"calpipe/1 ack {req_id}",
                            {"v": 1, "seq": self._seq}, self.secret)
        ack["notes"] = ack_ev["description"]
        self._seq += 1
        res = make_res_events(req_id, body, self.secret, seq=self._seq)
        events = [{"title": event["title"], "event_id": "9000",
                   "notes": event["description"]}, ack]
        for i, r in enumerate(res):
            events.append({"title": r["title"], "event_id": str(9002 + i),
                           "notes": r["description"]})
        self._inbox[req_id] = {"events": events}

    def poll(self, req_id: str):
        return self._inbox.get(req_id)


class McpServer:
    def __init__(self, secret: bytes, transport: Transport, *,
                 poll_interval: float = 1.0, call_timeout: float = 120.0):
        self.secret = secret
        self.transport = transport
        self.poll_interval = poll_interval
        self.call_timeout = call_timeout

    # -- JSON-RPC dispatch -------------------------------------------------
    def handle(self, msg: dict) -> dict | None:
        method = msg.get("method", "")
        mid = msg.get("id")
        if method.startswith("notifications/"):
            return None
        try:
            if method == "initialize":
                result = {
                    "protocolVersion": PROTOCOL_VERSION,
                    "capabilities": {"tools": {}},
                    "serverInfo": {"name": "calpipe", "version": "1.3"},
                }
            elif method == "ping":
                result = {}
            elif method == "tools/list":
                result = {"tools": [SHELL_TOOL]}
            elif method == "tools/call":
                result = self._tools_call(msg.get("params") or {})
            else:
                return self._error(mid, -32601, f"method not found: {method}")
        except Exception as e:  # surface as JSON-RPC error, keep serving
            return self._error(mid, -32000, str(e))
        return {"jsonrpc": "2.0", "id": mid, "result": result}

    @staticmethod
    def _error(mid, code: int, message: str) -> dict:
        return {"jsonrpc": "2.0", "id": mid,
                "error": {"code": code, "message": message}}

    def _tools_call(self, params: dict) -> dict:
        name = params.get("name")
        args = params.get("arguments") or {}
        if name != "shell":
            return {"content": [{"type": "text",
                                 "text": f"unknown tool: {name}"}],
                    "isError": True}
        req = req_json("shell", args, self.secret)
        self.transport.submit(req["id"], req["events_json"])
        deadline = time.time() + self.call_timeout
        while True:
            payload = self.transport.poll(req["id"])
            if payload is not None:
                out = collect_search(req["id"], payload, self.secret)
                if out["state"] in ("done", "error"):
                    return {"content": [{"type": "text",
                                         "text": out["body"] or ""}],
                            "isError": out["state"] == "error",
                            "_calpipe": {"id": req["id"],
                                         "cleanup_event_ids":
                                             out["cleanup_event_ids"]}}
            if time.time() > deadline:
                return {"content": [{"type": "text",
                                     "text": f"calpipe timeout waiting res "
                                             f"for {req['id']}"}],
                        "isError": True}
            time.sleep(self.poll_interval)

    def serve(self, stdin=None, stdout=None) -> None:
        stdin = stdin or sys.stdin
        stdout = stdout or sys.stdout
        for line in stdin:
            line = line.strip()
            if not line:
                continue
            try:
                msg = json.loads(line)
            except json.JSONDecodeError:
                continue
            resp = self.handle(msg)
            if resp is not None:
                stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
                stdout.flush()


def main(argv=None) -> int:
    server = McpServer(load_secret(), FileQueueTransport())
    server.serve()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
