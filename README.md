# calpipe

Calendar as a message queue. Tool calls over calendar events between an agent and a phone.

## Why

An agent that can read/write the phone's calendar already has a bidirectional text pipe to the phone: calendar sync is the transport, no tunnel, no public endpoint, no extra server. Tool calls are not latency-sensitive, so minute-level delivery is fine.

## Protocol sketch

- One calendar event = one message.
- Event title = tool name, e.g. `calpipe/1 req <id>` (tool name in envelope)
- Event description = JSON arguments, plus a request id and a shared token for validation.
- A daemon on the phone watches the calendar, executes matching events, and writes the result back as a new event titled `calpipe/1 res <id>` with the output in the description.
- The agent polls for result events by id.
- Executed request events are deleted or marked done (idempotency: never execute the same id twice).
- Large outputs are chunked across multiple result events with sequence numbers in the title.

## Open questions

- Polling interval on both sides (latency floor).
- Description length limits per calendar provider; chunk size.
- Token validation: anyone who can write to the calendar can invoke tools.
- Phone-side daemon: Termux script vs. a small Android app with calendar + accessibility access.
- Cleanup policy for stale request/result events.

## Status

Design stage. 2026-12-15.

## Agent-side usage

PROTOCOL.md is the authoritative protocol; the sketch above predates it.
The `calpipe/` package is the agent-side wrapper: pure logic, zero
third-party dependencies. The agent creates calendar events from its output
and feeds calendar events it read back in. Secret comes from
`CALPIPE_SECRET` or `~/.calpipe/secret`, never from the repo.

One-shot call flow (the agent only moves JSON between this CLI and its
calendar tools; never hand-copy a signed envelope):

```sh
# 1. build the req; events_json goes straight into calendar.events.create
python3 -m calpipe req-json shell --args '{"cmd":"echo hi","timeout":30}'
# -> {"id": "dvbghrau", "events_json": "[{...}]",
#     "search_window": {"start_date": "2098-12-31T00:00:00Z", ...}}
# 2. calendar.search with search_window, save output, then:
python3 -m calpipe collect-search dvbghrau < search.json
# -> {"id": "dvbghrau", "state": "done", "result": {"exit": 0, ...},
#     "cleanup_event_ids": ["101", "102", "103"]}
# 3. calendar.events.delete the cleanup ids. Exit 2 = pending/incomplete.
```

Sent requests and the seq counter persist in `~/.calpipe/state.json`
(override `CALPIPE_STATE`).

MCP over calpipe: `python3 -m calpipe mcp` runs a stdio MCP server
exposing the phone's `shell` tool; transport is a file queue at
`~/.calpipe/queue` (outbox = events_json for the agent to create,
inbox = search output the agent drops back). Design and rationale:
[docs/mcp-over-calpipe.md](docs/mcp-over-calpipe.md). HTTP over calpipe
design: [docs/http-over-calpipe.md](docs/http-over-calpipe.md).

Low-level commands remain: `make-req`, `parse-event`, `collect`.
Library use: `Client(secret)` tracks requests through
sent -> acked -> done/expired/lost, dedupes duplicate res chunks,
reports missing chunks, and lists calendar event ids to clean up.
Phone daemon v1.3 runs on device (root shell, observer + 2 s poll).

Tests: `python3 tests/test_calpipe.py && python3 tests/test_call_mcp.py`
