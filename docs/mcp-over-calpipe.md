# MCP over calpipe

Design + agent-side skeleton, 2026-12-16. Implementation:
`calpipe/mcp_server.py`. Daemon unchanged.

## Why it fits

MCP is JSON-RPC request/response tool calls. calpipe is request/response
tool calls over a calendar. The mapping is nearly 1:1, and the round
trip (~5 s measured, bottleneck is the agent-side calendar channel, not
the daemon) is acceptable for tool calls, which are not latency-sensitive.

## Mapping

| MCP | calpipe |
|---|---|
| `tools/list` | cap reserved slot (`calpipe/1 cap phone`): daemon declares tools, schemas, root flag. Server mirrors cap; v1 hardcodes the single `shell` tool cap declares. |
| `tools/call` | one req event; ack = received; res event(s) = result. Chunking, HMAC, expiry, dedupe all inherited from PROTOCOL.md. |
| tool result `content[].text` | res body decoded (shell returns JSON `{exit,stdout,stderr,truncated,duration_ms}` as text). |
| `isError` | res `status=error` (expired / unknown_tool / timeout / exec_error). |
| `initialize`, `ping` | answered locally by the server; no calendar round trip. |
| `notifications/*` | accepted and dropped. |
| sampling, roots, elicitation | not supported: they need server-initiated requests to the client mid-call; calpipe has no channel back into a running call, and the phone daemon cannot originate MCP requests. Declared absent in capabilities. |
| progress notifications | not supported in v1: a call is one req and one res; there is no partial-result message kind. Could map to chunked res arrival later. |
| resources / prompts | not exposed. Phone files could become resources via shell reads, but every read is a root shell call; explicit tool calls are the honest interface. |

## Transport abstraction

The MCP server is a normal stdio process, but the calendar channel is
only reachable through the agent's tools, not from a script. So the
server talks to a `Transport` interface:

- `submit(req_id, events_json)` — carry the req event to the calendar
- `poll(req_id)` — return the latest calendar.search payload, or None

Default `FileQueueTransport`: writes `~/.calpipe/queue/outbox/<id>.json`
(the exact events_json for calendar.events.create) and waits for the
agent to drop search output at `~/.calpipe/queue/inbox/<id>.json`.
The agent is the mule: create event, search, save output, then delete
the cleanup ids the server reports in `_calpipe.cleanup_event_ids`.

When a scriptable calendar API is available (e.g. a Google Calendar
account backing the calpipe calendar), implement the same two methods
against that API and the server becomes fully standalone: any MCP
client can then call the phone with no agent in the loop. That is the
point at which MCP-ification pays off; until then it is a standard
interface over a manual mule, useful for testing and for clients that
already speak MCP.

`MockTransport` (tests) simulates the daemon with the real
envelope/chunking code, so the loopback test exercises signing,
chunking, and collect-search parsing end to end.

## Call flow

1. Client sends `tools/call {name: shell, arguments: {cmd, timeout}}`.
2. Server builds a signed req via `calpipe.call.req_json` (state file
   records it), submits events_json to the transport.
3. Server polls; each payload goes through `collect_search`
   (MAC verify, chunk reassembly, body decode).
4. On done/error, returns MCP result with `_calpipe` metadata
   (req id + cleanup event ids). Timeout (default 120 s) returns
   isError; the req may still execute later — expiry in the envelope
   bounds that, and dedupe makes a retry with a new id safe.

## Security

Unchanged from calpipe: HMAC is the only gate, and the single tool is
root shell. An MCP client connected to this server has root on the
phone. Do not expose the server beyond the owner's own clients.
