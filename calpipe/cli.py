"""CLI: req-json / collect-search (one-shot call flow), make-req /
parse-event / collect (low-level), mcp (stdio MCP server). JSON in/out."""
from __future__ import annotations

import argparse
import json
import sys

from .call import collect_search, req_json
from .chunking import Incomplete, reassemble
from .client import Client
from .envelope import CalpipeError, load_secret, parse_event


def main(argv=None) -> int:
    p = argparse.ArgumentParser(prog="calpipe")
    sub = p.add_subparsers(dest="cmd", required=True)

    rj = sub.add_parser("req-json",
                        help="build req, print events_json for calendar.events.create")
    rj.add_argument("tool")
    rj.add_argument("--args", default="{}", help="JSON object")
    rj.add_argument("--ttl", type=int, default=1800)

    cs = sub.add_parser("collect-search",
                        help="parse calendar.search JSON from stdin for a req id")
    cs.add_argument("req_id")

    mr = sub.add_parser("make-req", help="build a signed req event")
    mr.add_argument("tool")
    mr.add_argument("--args", default="{}", help="JSON object")
    mr.add_argument("--ttl", type=int, default=3600)
    mr.add_argument("--seq", type=int, default=1)

    sub.add_parser("parse-event", help="parse+verify one event JSON from stdin")

    co = sub.add_parser("collect", help="reassemble res events for an id from stdin JSON list")
    co.add_argument("req_id")

    sub.add_parser("mcp", help="run MCP server over calpipe (stdio, file-queue transport)")

    a = p.parse_args(argv)
    secret = load_secret()
    try:
        if a.cmd == "req-json":
            print(json.dumps(req_json(a.tool, json.loads(a.args), secret,
                                      ttl_seconds=a.ttl), ensure_ascii=False))
        elif a.cmd == "collect-search":
            out = collect_search(a.req_id, json.load(sys.stdin), secret)
            print(json.dumps(out, ensure_ascii=False))
            return 0 if out["state"] == "done" else 2
        elif a.cmd == "mcp":
            from .mcp_server import FileQueueTransport, McpServer
            McpServer(secret, FileQueueTransport()).serve()
        elif a.cmd == "make-req":
            client = Client(secret)
            client.seq = a.seq - 1
            print(json.dumps(client.make_req(a.tool, json.loads(a.args),
                                             ttl_seconds=a.ttl), ensure_ascii=False))
        elif a.cmd == "parse-event":
            msg = parse_event(json.load(sys.stdin), secret)
            print(json.dumps({"kind": msg.kind, "id": msg.id,
                              "chunk_seq": msg.chunk_seq,
                              "chunk_total": msg.chunk_total,
                              "envelope": msg.envelope}, ensure_ascii=False))
        elif a.cmd == "collect":
            msgs = []
            for event in json.load(sys.stdin):
                try:
                    m = parse_event(event, secret)
                except CalpipeError:
                    continue
                if m.kind == "res" and m.id == a.req_id:
                    msgs.append(m)
            try:
                body = reassemble(msgs)
            except Incomplete as e:
                print(json.dumps({"status": "incomplete", "missing": e.missing,
                                  "total": e.total}))
                return 2
            status = msgs[0].envelope.get("status", "ok") if msgs else "empty"
            print(json.dumps({"status": status,
                              "body": body.decode(errors="replace")},
                             ensure_ascii=False))
    except CalpipeError as e:
        print(json.dumps({"error": str(e)}), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
