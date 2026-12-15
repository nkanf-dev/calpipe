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

```sh
export CALPIPE_SECRET=...            # or ~/.calpipe/secret
python3 -m calpipe make-req pm.list --args '{"grep":"dm"}'
# -> {"title": "calpipe/1 req njjj3of5", "description": "{...signed...}", "id": "njjj3of5"}
# create a calendar event with that title+description, then poll and:
python3 -m calpipe collect njjj3of5 < res-events.json
# -> {"status": "ok", "body": "..."}   (exit 2 + missing list if chunks are absent)
python3 -m calpipe parse-event < event.json   # parse + verify MAC
```

Library use: `Client(secret)` tracks requests through
sent -> acked -> done/expired/lost, dedupes duplicate res chunks,
reports missing chunks, and lists calendar event ids to clean up.
Phone-side daemon is not implemented yet.

Tests: `python3 tests/test_calpipe.py`
