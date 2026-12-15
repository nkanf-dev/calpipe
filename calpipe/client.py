"""Agent-side client state machine (PROTOCOL.md section 2).

Pure logic: the caller creates calendar events from make_req() output and
feeds calendar events it read back into ingest(). No I/O here.
"""
from __future__ import annotations

import time
from dataclasses import dataclass, field

from .chunking import Incomplete, reassemble
from .envelope import BadEvent, BadMac, Message, make_req, parse_event


@dataclass
class Request:
    id: str
    tool: str
    exp: int
    state: str = "sent"  # sent -> acked -> done | expired | lost
    ack_event_id: str | None = None
    res_messages: list = field(default_factory=list)
    result: bytes | None = None
    error: str | None = None
    req_event_id: str | None = None

    @property
    def missing_chunks(self) -> list[int]:
        if not self.res_messages or self.res_messages[0].chunk_total is None:
            return []
        total = self.res_messages[0].chunk_total
        have = {m.chunk_seq for m in self.res_messages}
        return [i for i in range(1, total + 1) if i not in have]


class Client:
    def __init__(self, secret: bytes):
        self.secret = secret
        self.seq = 0
        self.requests: dict[str, Request] = {}
        self.ignored: list[str] = []  # reasons, for diagnostics

    def make_req(self, tool: str, args: dict, *, ttl_seconds: int = 3600,
                 now: int | None = None) -> dict:
        now = int(time.time()) if now is None else now
        self.seq += 1
        event = make_req(tool, args, self.secret, seq=self.seq,
                         ttl_seconds=ttl_seconds, now=now)
        self.requests[event["id"]] = Request(
            id=event["id"], tool=tool, exp=now + ttl_seconds)
        return event

    def note_req_event_id(self, req_id: str, event_id: str) -> None:
        self.requests[req_id].req_event_id = event_id

    def ingest(self, event: dict) -> str:
        """Feed one calendar event. Returns a transition label."""
        try:
            msg = parse_event(event, self.secret)
        except (BadMac, BadEvent) as e:
            self.ignored.append(str(e))
            return "ignored"
        if msg.kind in ("hb", "cap"):
            return msg.kind
        req = self.requests.get(msg.id)
        if req is None:
            self.ignored.append(f"unknown id {msg.id}")
            return "ignored"
        if req.state in ("done", "expired", "lost"):
            return "duplicate"
        if msg.kind == "ack":
            req.ack_event_id = msg.event_id
            if req.state == "sent":
                req.state = "acked"
            return "acked"
        if msg.kind == "res":
            # dedupe identical chunks (at-least-once delivery)
            key = (msg.chunk_seq, msg.envelope.get("body"))
            if any((m.chunk_seq, m.envelope.get("body")) == key
                   for m in req.res_messages):
                return "duplicate"
            req.res_messages.append(msg)
            try:
                body = reassemble(req.res_messages)
            except Incomplete:
                return "partial"
            status = req.res_messages[0].envelope.get("status", "ok")
            if status == "ok":
                req.result = body
                req.state = "done"
                return "done"
            req.error = body.decode(errors="replace")
            req.state = "expired" if req.error == "expired" else "lost"
            return req.state
        return "ignored"

    def tick(self, now: int | None = None) -> list[str]:
        """Advance time-based transitions. Returns ids that changed state."""
        now = int(time.time()) if now is None else now
        changed = []
        for req in self.requests.values():
            if req.state in ("sent", "acked") and now > req.exp:
                # acked but no res past expiry: unknown state, do not retry
                # blindly (PROTOCOL.md section 5). Mark lost, surface it.
                req.state = "expired" if req.state == "sent" else "lost"
                req.error = req.error or ("expired" if req.state == "expired"
                                          else "ack_without_res")
                changed.append(req.id)
        return changed

    def cleanup_event_ids(self, req_id: str) -> list[str]:
        """Calendar event ids the agent should delete for a finished request."""
        req = self.requests[req_id]
        ids = [req.req_event_id, req.ack_event_id]
        ids += [m.event_id for m in req.res_messages]
        return [i for i in ids if i]
