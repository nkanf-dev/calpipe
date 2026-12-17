<p align="center">
  <img src="docs/assets/icon.png" width="128" alt="calpipe icon">
</p>

<h1 align="center">musepipe</h1>

<p align="center">
  <b>Whatever channel you already have, as a message queue.</b><br>
  Tool calls between an agent and your devices: calpipe (Android, over
  calendar events) and filepipe (Windows, over a directory).
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue.svg" alt="License: MIT"></a>
  <a href="https://github.com/nkanf-dev/musepipe/releases"><img src="https://img.shields.io/github/v/release/nkanf-dev/calpipe" alt="Release"></a>
  <img src="https://img.shields.io/badge/platform-Android-green.svg" alt="Platform: Android">
  <img src="https://img.shields.io/badge/protocol-calpipe%2F1-purple.svg" alt="Protocol: calpipe/1">
  <img src="https://img.shields.io/badge/python-3.9%2B-yellow.svg" alt="Python 3.9+">
  <img src="https://img.shields.io/badge/dependencies-zero-brightgreen.svg" alt="Zero dependencies">
</p>

---

An agent that can read and write your phone's calendar already has a
bidirectional text pipe to the phone. Calendar sync is the transport:
no tunnel, no public endpoint, no server to run. Tool calls are not
latency-sensitive, so a few seconds of delivery time is fine.

calpipe turns that pipe into a tool-calling channel. The agent writes a
calendar event, a daemon on the phone executes it (root or Shizuku shell),
and the result comes back as another calendar event.

## The two pipes

| | calpipe | filepipe |
|---|---|---|
| Device | Android phone | Windows PC |
| Transport | Calendar events (sync is the wire) | A directory the agent can read/write through its paired-device file channel |
| Daemon | Android app, root/Shizuku shell | Rust binary (`filepipe-rs/`), tray icon, long-lived pwsh sessions |
| Latency | Seconds (calendar sync) | Agent polling bound; daemon side is milliseconds |
| Protocol | [PROTOCOL.md](PROTOCOL.md) | [filepipe-rs/PROTOCOL.md](filepipe-rs/PROTOCOL.md) |

Same envelope idea on both: HMAC-signed JSON, expiry, exactly-once
execution via persisted ids, bad MAC silently ignored. One tool:
`shell`. Everything else is composition.

filepipe specifics: shell calls run in long-lived pwsh sessions keyed
by `args.session` (default `"default"`, `false` for one-shot), so
startup cost is paid once and cwd/variables persist per session.
PC-side producers can drop signed events into `events/` with
`filepipe emit <kind> <text...>`; the agent polls them, there is no
push, persistence is the point.

> 中文简介：calpipe 把日历当消息队列。agent 往日历里写一条事件，
> 手机上的 daemon 读到后执行 shell 命令，再把结果写回成另一条事件。
> 不需要服务器、不需要隧道、不需要公网地址，日历同步本身就是传输层。
> 每条消息带 HMAC 签名，坏签名静默忽略。

## Use case: Muse

calpipe was built for [Muse](https://muse.ai), Meta's personal AI
agent. Muse can read and write the calendar on your paired phone, so
calpipe gives it a root or Shizuku shell on that phone with no server,
no tunnel and no extra account. It was designed, built and tested in
one night of conversation with Muse, then open-sourced.

Want Muse to set it up for you? Send your Muse this one line:

> Install calpipe from https://github.com/nkanf-dev/musepipe on my
> phone: download the daemon APK from the latest release, walk me
> through pairing the secret, then run `id` over calpipe to verify.

## How it works

```mermaid
sequenceDiagram
    participant A as Agent
    participant C as Calendar
    participant D as Phone daemon
    A->>C: create event "calpipe/1 req <id>" (signed JSON envelope)
    C-->>D: ContentObserver fires / 2 s poll
    D->>D: verify HMAC, check expiry, dedupe id
    D->>C: write "calpipe/1 ack <id>"
    D->>D: execute shell (root / Shizuku)
    D->>C: write "calpipe/1 res <id>" (chunked if large)
    A->>C: search, collect res, verify, reassemble
    A->>C: delete req / ack / res
```

- **One event = one message.** The title is the routing key:
  `calpipe/1 <kind> <id> [seq/total]`, kind is `req`, `res`, `ack`, `hb`, `cap`.
- **The description is a signed JSON envelope** (tool, args, status, body,
  encoding, expiry, sequence, HMAC-SHA256).
- **Protocol events are invisible in daily use**: all-day events on
  2099-01-01, availability free, no reminders, in a dedicated calendar.
- **Exactly-once execution**: the daemon persists executed ids and their
  results; a duplicate request rewrites the original result instead of
  re-running the command.
- **Large results are chunked** across events (utf8 / base64 / gzip+base64),
  output capped at 256 KB with a `truncated` flag.
- **Capability discovery and heartbeat** live in two reserved slots
  (`cap phone`, `hb phone`) updated in place: tools, backend, uid, battery,
  version, last executed id.

Full design deduction: [PROTOCOL.md](PROTOCOL.md).
Daemon implementation notes: [DAEMON.md](DAEMON.md).

## Measured on a real device

Android 15, daemon v2.3, root backend:

| Stage | Time |
|---|---|
| Observer scan | 10–20 ms |
| HMAC verify | 0–1 ms |
| Write ack | 12–37 ms |
| Execute (persistent root shell) | 38–253 ms |
| Write res | 23–52 ms |
| **Daemon total** | **86–319 ms** |
| **Full round trip incl. agent calendar channel** | **~5 s** |

The bottleneck is the agent-side calendar write/read path, not the daemon.
Calendar descriptions were measured lossless up to 256 KB locally;
result chunks use a 32 KB budget.

## Quick start

### 1. Install the daemon

Download the APK from [Releases](https://github.com/nkanf-dev/musepipe/releases)
and install it. First launch runs a short guide: calendar/notification
permission, battery exemption, pairing secret, backend choice, start.

Requirements: Android with calendar access, plus **root** or
[Shizuku](https://shizuku.rikka.app/) for the shell backend.

### 2. Pair

The app generates a 32-byte shared secret. Copy it to the agent side
(copy-paste pairing, no QR codes). The secret never travels through the
calendar.

```sh
mkdir -p ~/.calpipe
printf '%s' '<paste secret>' > ~/.calpipe/secret
chmod 600 ~/.calpipe/secret
```

### 3. Call from the agent

The agent-side package is pure Python, zero third-party dependencies.
It never hand-copies a signed envelope; it emits JSON the agent feeds
straight into its calendar tools.

```sh
# 1. build the request; events_json goes into calendar.events.create
python3 -m calpipe req-json shell --args '{"cmd":"echo hi","timeout":30}'
# -> {"id": "dvbghrau", "events_json": "[{...}]",
#     "search_window": {"start_date": "2098-12-31T00:00:00Z", ...}}

# 2. calendar.search with search_window, save the output, then collect
python3 -m calpipe collect-search dvbghrau < search.json
# -> {"id": "dvbghrau", "state": "done",
#     "result": {"exit": 0, "stdout": "hi\n", ...},
#     "cleanup_event_ids": ["101", "102", "103"]}

# 3. delete the cleanup ids. Exit code 2 means pending/incomplete.
```

The only tool is `shell` (`cmd`, `timeout` default 30 s, max 300 s).
That is deliberate: one root shell is the whole surface, everything else
is composition.

## Backends

| Backend | uid | Notes |
|---|---|---|
| Root | 0 | Persistent `su` shell, ~40 ms per simple command |
| Shizuku | 2000 (or 0 if Shizuku itself runs as root) | UserService via the official Shizuku API |

The active backend and uid are declared in the `cap` slot, so the agent
always knows what it is talking to. Switch in Settings; the daemon
warms up the new backend immediately.

## Extensions: xxx over calpipe

The phone app has a Features page for protocol extensions. Current state:

- **MCP over calpipe** (experimental): `python3 -m calpipe mcp` runs a
  stdio MCP server exposing the phone's `shell` tool. Design:
  [docs/mcp-over-calpipe.md](docs/mcp-over-calpipe.md)
- **HTTP over calpipe** (planned): request/response mapping, chunked
  bodies. Design: [docs/http-over-calpipe.md](docs/http-over-calpipe.md)
- **File transfer** (experimental): chunked, but note the honest limit
  below.

### Honest limits

- Results pass through the agent's context when the agent operates the
  calendar through a paired-device channel. Small files are fine; large
  files want an out-of-band channel or a scriptable calendar API
  transport (the transport layer is abstracted for exactly this).
- No streaming, no interactive terminal, no realtime media. This is a
  request/response pipe with second-level latency.
- Bodies are signed, not encrypted. The calendar provider can read them.

## Security model

> **Warning: whoever holds the shared secret and can write to the
> calendar effectively has a root shell on the phone.** The HMAC is the
> only gate. Treat the secret like a root password.

- Every envelope is HMAC-SHA256 signed over canonical JSON. Bad MAC:
  silently ignored, no result event, no oracle for injectors.
- Requests carry an expiry; expired requests never execute.
- Executed ids are persisted for exactly-once semantics.
- The daemon runs as a visible foreground service with a kill switch
  and an overlay status ball. Nothing hides.
- The secret is generated on-device and paired by copy-paste. It is
  never written to the calendar or this repo.

## Repository layout

```
calpipe/     agent-side Python package (envelope, chunking, client, CLI, MCP)
android/     phone daemon (pure Java, MD3 UI, overlay, root/Shizuku backends)
docs/        extension designs (MCP, HTTP over calpipe)
tests/       agent-side tests
PROTOCOL.md  protocol design deduction
DAEMON.md    daemon implementation and version history
```

## Build

Agent side: nothing to build. Tests:

```sh
python3 tests/test_calpipe.py && python3 tests/test_call_mcp.py
```

Android: the APK is built with a manual toolchain chain
(aapt2, javac, d8, zipalign, apksigner), no Gradle dependency resolution;
Shizuku API jars are vendored in `android/libs/`. See
[android/README.md](android/README.md) and `android/build-manual.sh`.
A `build.gradle` is kept in sync for IDE use.

## License

[MIT](LICENSE) © nkanf
