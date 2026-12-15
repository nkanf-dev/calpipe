# calpipe

Calendar as a message queue. Tool calls over calendar events between an agent and a phone.

## Why

An agent that can read/write the phone's calendar already has a bidirectional text pipe to the phone: calendar sync is the transport, no tunnel, no public endpoint, no extra server. Tool calls are not latency-sensitive, so minute-level delivery is fine.

## Protocol sketch

- One calendar event = one message.
- Event title = tool name, e.g. `calpipe:pm.list`
- Event description = JSON arguments, plus a request id and a shared token for validation.
- A daemon on the phone watches the calendar, executes matching events, and writes the result back as a new event titled `calpipe:result:<id>` with the output in the description.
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
