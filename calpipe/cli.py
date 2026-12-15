"""CLI: make-req / parse-event / collect. JSON in, JSON out."""
from __future__ import annotations

import argparse
import json
import sys

from .chunking import Incomplete, reassemble
from .client import Client
from .envelope import CalpipeError, load_secret, parse_event


def main(argv=None) -> int:
    p = argparse.ArgumentParser(prog="calpipe")
    sub = p.add_subparsers(dest="cmd", required=True)

    mr = sub.add_parser("make-req", help="build a signed req event")
    mr.add_argument("tool")
    mr.add_argument("--args", default="{}", help="JSON object")
    mr.add_argument("--ttl", type=int, default=3600)
    mr.add_argument("--seq", type=int, default=1)

    sub.add_parser("parse-event", help="parse+verify one event JSON from stdin")

    co = sub.add_parser("collect", help="reassemble res events for an id from stdin JSON list")
    co.add_argument("req_id")

    a = p.parse_args(argv)
    secret = load_secret()
    try:
        if a.cmd == "make-req":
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
