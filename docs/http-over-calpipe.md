# HTTP over calpipe

Design only, 2026-12-16. No daemon-side implementation yet.

## Shape

One HTTP request = one calpipe req; one HTTP response = one calpipe res.
A new tool on the daemon, `http`, alongside `shell`. The agent side
exposes it as a function (and later an MCP tool / local proxy port).

```json
// req args
{"method": "GET", "url": "http://192.168.1.1/admin",
 "headers": {"Accept": "text/html"}, "body_b64": null, "timeout": 30}

// res body (JSON)
{"status": 200, "headers": {"Content-Type": "text/html"},
 "body_b64": "...", "truncated": false, "duration_ms": 812}
```

## Decisions

- **Body always base64 in both directions.** HTTP bodies are binary;
  guessing text encodings corrupts them. The res envelope already
  chooses utf8/b64/gzip+b64 for its own body, so a base64 payload
  inside JSON compresses poorly but correctly. Alternative: res body
  is raw response bytes and status/headers move into envelope fields.
  Cleaner and one less encoding layer, but breaks the "res body is
  the tool's JSON" convention shell established. Decide at
  implementation time; lean raw-body + envelope fields.
- **Chunking inherited.** Response bodies chunk at the res layer
  (32 KB budget on device, 256 KB description measured). A 1 MB
  response is ~4-32 events depending on budget. Request bodies are
  bounded by the req description budget; large uploads need req-side
  chunking, which the protocol does not have yet (req is one event).
  v1: request body cap ~200 KB, reject larger with bad_args.
- **Timeouts stack.** HTTP timeout (daemon-side, default 30 s) inside
  req expiry (agent-side). Redirects: follow up to 5 by default,
  report final URL; `follow_redirects: false` to inspect 3xx.
- **TLS**: daemon uses platform trust store. Self-signed LAN services
  need an explicit `insecure: true` arg; never default.
- **Headers**: pass through except hop-by-hop (Connection,
  Transfer-Encoding, Content-Length recomputed). Cookies are the
  caller's problem; no jar on the daemon (stateless tool).
- **Errors**: DNS/connect/TLS failures are `status: error` res with
  body `exec_error:http:<detail>`, distinct from an HTTP error status,
  which is a successful calpipe call with `status: 500` inside.

## What it is good for

Reaching things only the phone can reach: LAN devices, carrier/self-
service pages that bind to the SIM/network, apps' localhost servers.
Latency is seconds; it is a fetch tool, not a browsing proxy. A local
HTTP proxy port on the agent side is possible but every request pays
the round trip and page loads serialize badly; skip until a real use
case shows up.

## Open questions

- Raw-body vs JSON-body res (above).
- Streaming responses (SSE, chunked download): no partial res kind in
  the protocol; would need one. Out of scope v1.
- Request chunking for large uploads: symmetric to res chunking,
  title grammar already allows seq/total on any kind.
