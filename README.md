<p align="center">
  <img src="docs/assets/calpipe-icon.png" width="128" alt="calpipe icon">
  &nbsp;&nbsp;&nbsp;
  <img src="docs/assets/filepipe-icon.png" width="128" alt="filepipe icon">
</p>
<p align="center">
  <sub>calpipe (Android) &nbsp;&nbsp; filepipe (Windows)</sub>
</p>

<h1 align="center">musepipe</h1>

<p align="center">
  <b>Whatever channel you already have, as a message queue.</b><br>
  Tool calls between an agent and your devices, over transports that
  were never meant to be transports.
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue.svg" alt="License: MIT"></a>
  <a href="https://github.com/nkanf-dev/musepipe/releases"><img src="https://img.shields.io/github/v/release/nkanf-dev/musepipe" alt="Release"></a>
  <img src="https://img.shields.io/badge/calpipe-Android%20calendar-purple.svg" alt="calpipe: Android, calendar">
  <img src="https://img.shields.io/badge/filepipe-Windows%20directory-blue.svg" alt="filepipe: Windows, directory">
  <img src="https://img.shields.io/badge/protocol-HMAC--signed%20JSON-gray.svg" alt="Protocol: HMAC-signed JSON">
  <img src="https://img.shields.io/badge/tool-shell%20only-brightgreen.svg" alt="One tool: shell">
</p>

---

An agent that can read and write some channel on your device already
has a bidirectional text pipe to that device. musepipe turns such
channels into tool-calling pipes: the agent writes a signed request,
a daemon on the device executes it, the result comes back the same
way. No server, no tunnel, no public endpoint, no extra account.
Tool calls are not latency-sensitive, so seconds of delivery time
are fine.

There are two pipes, one per device class:

| | calpipe | filepipe |
|---|---|---|
| Device | Android phone | Windows PC |
| Transport | Calendar events; calendar sync is the wire | A directory the agent reads/writes through its paired-device file channel |
| Daemon | Android app (`android/`), root or Shizuku shell | Rust binary (`filepipe-rs/`), tray icon, scheduled-task autostart, elevated |
| Shell | Persistent root/Shizuku shell | Long-lived pwsh 7 sessions, keyed by session id |
| Latency | Daemon 86-319 ms, round trip ~5 s | Daemon ~42 ms for 20 warm calls, round trip seconds |
| Protocol | [PROTOCOL.md](PROTOCOL.md) | [filepipe-rs/PROTOCOL.md](filepipe-rs/PROTOCOL.md) |

> 中文简介：musepipe 把 agent 已经能读写的通道当消息队列。
> calpipe 用日历事件连安卓手机，filepipe 用一个目录连 Windows 电脑。
> agent 写一条带 HMAC 签名的请求，设备上的 daemon 执行 shell，
> 结果原路返回。不需要服务器、不需要隧道、不需要公网地址。

## Use case: Muse

musepipe was built for [Muse](https://muse.ai), Meta's personal
AI agent. Muse can read and write the calendar on a paired phone, and
read and write files on a paired PC, but it has no shell on either.
musepipe gives it one on both, with no server and no extra account.
It was designed, built and tested in conversation with Muse, then
open-sourced.

## Shared design

Both pipes carry the same envelope idea:

- **One message = one signed JSON envelope**: tool, args, expiry,
  sequence, HMAC-SHA256 over canonical JSON.
- **One tool: `shell`** (`cmd`, `timeout`). That is deliberate. One
  shell is the whole surface; everything else is composition.
- **Bad MAC: silently ignored.** No result, no oracle for injectors.
- **Expiry**: expired requests never execute.
- **Exactly-once execution**: executed ids and their results are
  persisted before/after running; a duplicate request rewrites the
  original result instead of re-running the command. A request that
  kills the daemon mid-execution comes back as `unknown_state`,
  never re-executed.
- **Output capped at 256 KB** with a `truncated` flag.
- **Heartbeat**: the daemon periodically writes a signed liveness
  record the agent can check before trusting the pipe.

## calpipe (Android)

The agent writes a calendar event titled `calpipe/1 req <id>` whose
description is the signed envelope. The phone daemon sees it
(ContentObserver / 2 s poll), verifies, executes in a persistent
root or Shizuku shell, and writes `ack` / `res` events back. Results
are chunked across events when large (utf8 / base64 / gzip+base64,
32 KB budget). Protocol events are all-day on 2099-01-01, free
availability, no reminders, in a dedicated calendar, so they stay
invisible in daily use. Capability discovery and heartbeat live in
two reserved slots (`cap phone`, `hb phone`) updated in place.

Latency, measured on real devices, same stages both sides:

| Stage | calpipe (Android 15, v2.3, root) | filepipe (Windows, Rust daemon, pwsh 7) |
|---|---|---|
| Detect request | 10-20 ms (observer scan) | 0-50 ms (mtime-gated poll) |
| Verify HMAC | 0-1 ms | under 1 ms |
| Execute simple command | 38-253 ms (persistent root shell) | under 1 ms warm session, ~230 ms cold pwsh start |
| Write result | 23-52 ms (ack + res events) | under 1 ms (one file) |
| **Daemon total** | **86-319 ms** | **42 ms for a batch of 20 warm calls, request file to result file** |
| **Full round trip incl. agent channel** | **~5 s** | **seconds: one file write plus one file read, each an agent tool call** |

Neither daemon is the bottleneck. calpipe waits on calendar sync,
filepipe waits on the agent-side file channel and its polling.
Batching is how both stay cheap: many calls, one round trip.

Install: download the APK from
[Releases](https://github.com/nkanf-dev/musepipe/releases). First
launch runs a short guide: calendar/notification permission, battery
exemption, pairing secret, backend choice, start. Requirements:
Android with calendar access, plus **root** or
[Shizuku](https://shizuku.rikka.app/).

Pairing: the app generates a shared secret; copy it to the agent
side (copy-paste, no QR codes). The secret never travels through
the calendar.

```sh
mkdir -p ~/.calpipe
printf '%s' '<paste secret>' > ~/.calpipe/secret
chmod 600 ~/.calpipe/secret
```

Agent side is pure Python, zero third-party dependencies:

```sh
python3 -m calpipe req-json shell --args '{"cmd":"echo hi","timeout":30}'
python3 -m calpipe collect-search <id> < search.json
```

Extensions: MCP over calpipe (experimental, `python3 -m calpipe
mcp`, [docs/mcp-over-calpipe.md](docs/mcp-over-calpipe.md)), HTTP
over calpipe (planned, [docs/http-over-calpipe.md](docs/http-over-calpipe.md)),
chunked file transfer (experimental).

Design deduction: [PROTOCOL.md](PROTOCOL.md).
Daemon notes: [DAEMON.md](DAEMON.md).

## filepipe (Windows)

The agent writes a signed request file into `~/filepipe/in/<id>.json`
through its paired-device file channel; the Rust daemon watching
that directory executes it and writes `~/filepipe/out/<id>.json`.
One request file can batch many shell calls, so a whole batch costs
one write and one read on the agent side. There is no chunking: the
file channel moves megabytes, calpipe's 4 KB problem does not exist
here.

- **Long-lived pwsh sessions, default on.** Calls run in a persistent
  pwsh 7 process keyed by `args.session` (default `"default"`):
  startup cost (~230 ms) is paid once, cwd and variables persist
  across calls. Different session ids are isolated processes.
  `args.session: false` gets a one-shot process. A timed-out or dead
  session is killed and respawned on next use; idle sessions are
  reaped after 30 minutes.
- **Tray daemon.** No console window, tray icon with status / open
  log / open folder / restart / quit, scheduled-task autostart at
  logon with highest privileges, crash auto-restart. Admin commands
  work without a UAC prompt per call.
- **Events.** PC-side producers drop signed event files into
  `events/` via `filepipe emit <kind> <text...>`. There is no push
  to the agent; it polls on its own schedule. The value is
  persistence: an event written while the agent is away is still
  there when it next looks.
- **Cheap when idle.** Directory-mtime-gated polling: ~6 MB private
  memory, zero idle CPU.

Protocol: [filepipe-rs/PROTOCOL.md](filepipe-rs/PROTOCOL.md).
Build: `cargo build --release` in `filepipe-rs/`; tests:
`cargo test`.

## Honest limits

- No streaming, no interactive terminal, no realtime media. Both
  pipes are request/response with second-level latency, set by the
  agent-side channel, not the daemons.
- Bodies are signed, not encrypted. Whoever can read the calendar
  or the directory can read the commands and results.
- Results pass through the agent's context when it operates the
  channel itself. Small files are fine; large files want an
  out-of-band channel.

## Security model

> **Warning: whoever holds the shared secret and can write to the
> channel effectively has a shell on the device** — root on the
> phone, elevated on the PC. The HMAC is the only gate. Treat the
> secret like a root password.

- Every envelope is HMAC-SHA256 signed over canonical JSON. Bad MAC:
  silently ignored, no result, no oracle.
- Requests carry an expiry; expired requests never execute.
- Executed ids are persisted for exactly-once semantics.
- The secret is generated on-device (calpipe) or paired by copy
  (filepipe). It is never written to the channel or this repo.

## Repository layout

```
calpipe/      agent-side Python package for the phone pipe
android/      calpipe phone daemon (pure Java, MD3 UI, root/Shizuku)
filepipe-rs/  filepipe PC daemon + tray (Rust, windows-sys)
docs/         extension designs (MCP, HTTP over calpipe)
tests/        agent-side tests
PROTOCOL.md   calpipe protocol design deduction
DAEMON.md     calpipe daemon implementation and version history
```

## Build and test

```sh
python3 tests/test_calpipe.py && python3 tests/test_call_mcp.py
cd filepipe-rs && cargo test
```

Android: manual toolchain chain (aapt2, javac, d8, zipalign,
apksigner), no Gradle dependency resolution; Shizuku API jars are
vendored in `android/libs/`. See [android/README.md](android/README.md).

## License

[MIT](LICENSE) © nkanf
