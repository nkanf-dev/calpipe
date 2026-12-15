# Phone daemon form

Deduction, 2026-12-15. Phone has root. Requirements: capability discovery,
reserved calendar slots.

## Options considered

1. Termux script polling the calendar.
   - Calendar access from Termux is indirect (no first-class calendar API;
     root sqlite read of the calendar provider db works but is brittle).
   - Termux gets killed by battery management; wake-lock + boot add-ons help
     but it stays a guest in someone else's process model.
   - Tool execution is easy (shell), GUI actions are not.

2. Native Android app (Kotlin), foreground service.
   - CalendarContract ContentObserver: push notification on event change,
     no polling. This removes the phone-side latency floor entirely;
     remaining latency is calendar sync + agent poll.
   - Boot receiver + foreground service = survives reboot and doze
     (with battery-optimization exemption).
   - Root via su for privileged tools; accessibility service optional
     later for GUI tools.
   - Capability discovery is natural: the app knows its tool registry.

Decision: native app. Root makes execution trivial; the hard parts are
lifecycle and calendar observation, and both are native-app strengths.

## Daemon structure

- `CalpipeService` foreground service, persistent notification (honest,
  visible; this daemon should not hide from its owner).
- ContentObserver on the calpipe calendar's events; on change, scan for
  `calpipe/1 req` titles not yet executed.
- Executor: allowlisted tool registry. Each tool: name, arg schema,
  timeout, root-or-not, idempotent-or-not. Tools are code, not config,
  in v1; a tool is added by shipping a new build.
- State store (Room or plain files): executed ids + result hash,
  shared secret in Keystore-backed storage, seq counter.
- Boot receiver restarts service; WorkManager periodic job as a
  safety net scan in case the observer missed something while dead.

## Reserved calendar slots

Fixed events in the calpipe calendar, created once, updated in place,
never deleted by cleanup:

- `calpipe/1 hb phone` — heartbeat: daemon version, battery, last
  executed id, observer alive timestamp. Updated every N minutes
  and after each execution.
- `calpipe/1 cap phone` — capability manifest: tool list with schemas,
  timeouts, root flags; daemon version; protocol version.
  Updated on startup and whenever the registry changes.
- `calpipe/1 cap agent` — reserved for the agent side to publish what
  it can receive (max chunk size, supported encodings). Symmetric
  discovery; v1 may leave it empty but the slot is reserved now so
  the namespace is stable.

Transient events (req/ack/res) are deleted after consumption.
Reserved slots are how discovery works without a handshake protocol:
read cap, know the tools; read hb, know the phone is alive.

## Capability discovery flow

1. Daemon starts -> writes/updates cap + hb.
2. Agent reads cap before first call and whenever hb version changes.
3. Agent calls only tools present in cap, args validated against schema
   on both sides (agent for early failure, phone because trust boundary).
4. Unknown tool -> res error unknown_tool, and cap is rewritten
   (self-healing if agent's view was stale).

## First tool (v1): root shell only

One tool: `shell`. Args: `cmd` (string), `timeout` (seconds, capped).
Runs via su, returns exit code + stdout + stderr (chunked as needed).
No mock tools, no tool zoo: everything else (pm, battery, files) is
just a shell command. Capability discovery still applies: cap declares
the shell tool, its schema, and the root flag.

Consequence, stated plainly: whoever holds the shared secret and can
write to the calendar has root on the phone. The HMAC is the only gate.
That is the owner's explicit design decision (2026-12-16); the kill
switch and visible foreground notification remain mandatory.

## Security notes

- HMAC on every envelope (see PROTOCOL.md); secret provisioned by
  copy-paste: the app generates a 32-byte secret, shows it once with a
  copy button, the user pastes it into the agent side's secret store
  (~/.calpipe/secret, chmod 600) through a secure entry form, not chat.
  Pairing is confirmed by a signed `shell` echo round-trip before the
  daemon accepts anything else. The secret never travels through the calendar.
- Foreground notification always visible; a kill switch in the app
  stops execution without uninstalling.
- The shell tool is flagged root=true in cap; there is exactly one
  privileged capability and it is total.

## v2.0: UI redesign + Shizuku backend (2026-12-16)

- UI: three pages (Status / Log / Settings) behind a bottom tab bar,
  clean cards, dark-mode aware, zero dependencies. Demo probes removed.
  Status shows daemon state dot, backend + uid, heartbeat age, battery,
  scan mode, last execution. Settings: backend segmented control,
  secret pairing, overlay toggle, battery exemption, permissions.
- Overlay: floating ball with status dot (green running / amber
  executing with breathing scale / grey stopped). Tap expands panel
  (status, backend, hb age, last exec, recent log, Open/Collapse/Close),
  drag snaps to nearest edge, long-press ball closes.
- Shell backends: `root` (persistent su, uid 0) and `shizuku`
  (Shizuku UserService process, uid 2000 via ADB-started Shizuku, or
  uid 0 if Shizuku was root-started). Selected in Settings, persisted,
  declared in cap (`backend`, `uid`, `root` = uid==0) and hb.
  Switching while daemon runs warms the new backend immediately.
- Shizuku integration: official API 13.1.5 (latest on Maven Central),
  api/aidl/shared/provider classes.jar vendored in android/libs (MIT)
  because the manual build chain has no dependency resolution; jars go
  on javac classpath and d8 input. ShizukuProvider declared in manifest
  by hand (authority dev.nkanf.calpipe.shizuku, API_V23 permission,
  V3_SUPPORT meta-data). Execution via UserService (Shizuku.newProcess
  is private/deprecated): ShizukuShellService is loaded by name by the
  Shizuku server, hand-written Binder transact (no AIDL step), reuses
  the persistent-shell engine with `sh` inside that process.
- Not yet verified on device: Shizuku bind/permission/exec round-trip
  (needs Shizuku app installed + started + granted), overlay ball
  gestures, dark mode rendering.
