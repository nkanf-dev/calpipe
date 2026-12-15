"""One-shot call flow for the agent side.

The agent's calendar access is a tool only the agent can invoke, so this
module does everything around it:

  req-json        -> events_json string ready for calendar.events.create
  collect-search  -> parse a calendar.search result, verify, reassemble,
                     decode, and list event ids to delete

State (seq counter + sent requests) persists in ~/.calpipe/state.json
(override with CALPIPE_STATE) so seq stays monotonic across invocations
and collect-search knows what was sent.
"""
from __future__ import annotations

import json
import os
import time
from pathlib import Path

from .chunking import Incomplete, reassemble
from .envelope import CalpipeError, make_req, parse_event

# Protocol events live all-day on 2099-01-01 (PROTOCOL.md section 9).
EVENT_START = "2099-01-01T00:00:00Z"
EVENT_END = "2099-01-02T00:00:00Z"
SEARCH_WINDOW = {"start_date": "2098-12-31T00:00:00Z",
                 "end_date": "2099-01-03T00:00:00Z"}


def state_path() -> Path:
    env = os.environ.get("CALPIPE_STATE")
    return Path(env) if env else Path.home() / ".calpipe" / "state.json"


def load_state() -> dict:
    path = state_path()
    if path.exists():
        try:
            return json.loads(path.read_text())
        except json.JSONDecodeError:
            pass
    return {"seq": 0, "requests": {}}


def save_state(state: dict) -> None:
    path = state_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(state, ensure_ascii=False, indent=1))
    tmp.replace(path)


def _args_summary(tool: str, args: dict) -> str:
    if tool == "shell" and "cmd" in args:
        return str(args["cmd"])[:120]
    return json.dumps(args, ensure_ascii=False)[:120]


def req_json(tool: str, args: dict, secret: bytes, *, ttl_seconds: int = 1800,
             now: int | None = None) -> dict:
    """Build a req and return {id, events_json, search_window}.

    events_json is the exact string calendar.events.create expects.
    The request is recorded in the state file.
    """
    now = int(time.time()) if now is None else now
    state = load_state()
    state["seq"] += 1
    event = make_req(tool, args, secret, seq=state["seq"],
                     ttl_seconds=ttl_seconds, now=now)
    state["requests"][event["id"]] = {
        "tool": tool,
        "args_summary": _args_summary(tool, args),
        "created_at": now,
        "exp": now + ttl_seconds,
        "state": "sent",
    }
    save_state(state)
    events = [{
        "title": event["title"],
        "start_time": EVENT_START,
        "end_time": EVENT_END,
        "all_day": True,
        "description": event["description"],
    }]
    return {"id": event["id"],
            "events_json": json.dumps(events, ensure_ascii=False),
            "search_window": SEARCH_WINDOW}


def _normalize(event: dict) -> dict:
    """calendar.search returns the description as `notes`."""
    ev = dict(event)
    if not ev.get("description") and ev.get("notes"):
        ev["description"] = ev["notes"]
    return ev


def collect_search(req_id: str, search_output, secret: bytes) -> dict:
    """Extract the result for req_id from a calendar.search payload.

    Accepts the raw search dict ({"events": [...]}) or a bare event list.
    Returns {id, state, status, body, result, cleanup_event_ids, ...}
    where state is done | error | incomplete | pending, body is the
    decoded text, and result is body parsed as JSON when it parses
    (the shell tool returns a JSON object). Cleanup ids cover the
    req/ack/res events found, ready for calendar.events.delete.
    """
    events = search_output.get("events", []) if isinstance(search_output, dict) \
        else search_output
    cleanup: list[str] = []
    res_msgs = []
    acked = False
    seen_req = False
    for raw in events:
        ev = _normalize(raw)
        title = (ev.get("title") or "").strip()
        if not title.startswith("calpipe/1 "):
            continue
        try:
            msg = parse_event(ev, secret)
        except CalpipeError:
            continue  # bad MAC / malformed: not ours, never act on it
        if msg.id != req_id:
            continue
        if msg.event_id:
            cleanup.append(str(msg.event_id))
        if msg.kind == "req":
            seen_req = True
        elif msg.kind == "ack":
            acked = True
        elif msg.kind == "res":
            key = (msg.chunk_seq, msg.envelope.get("body"))
            if not any((m.chunk_seq, m.envelope.get("body")) == key
                       for m in res_msgs):
                res_msgs.append(msg)

    out = {"id": req_id, "acked": acked, "seen_req": seen_req,
           "cleanup_event_ids": cleanup}
    if not res_msgs:
        out.update(state="pending", status=None, body=None, result=None)
        _record_state(req_id, "acked" if acked else "sent")
        return out
    try:
        body_bytes = reassemble(res_msgs)
    except Incomplete as e:
        out.update(state="incomplete", status=None, body=None, result=None,
                   missing=e.missing, total=e.total)
        return out
    status = res_msgs[0].envelope.get("status", "ok")
    body = body_bytes.decode(errors="replace")
    try:
        result = json.loads(body)
    except json.JSONDecodeError:
        result = None
    out.update(state="done" if status == "ok" else "error",
               status=status, body=body, result=result)
    _record_state(req_id, out["state"])
    return out


def _record_state(req_id: str, state_name: str) -> None:
    state = load_state()
    if req_id in state["requests"]:
        state["requests"][req_id]["state"] = state_name
        save_state(state)
