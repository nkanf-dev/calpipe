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

## v2.1: Material Design 3 UI (2026-12-16)

- Decision: MD3 design tokens self-drawn (`Md3.java`), not the
  com.google.android.material library. The manual build chain
  (aapt2 link -> javac -> d8) has no dependency resolution; the
  material AAR drags appcompat/fragment/activity/coordinatorlayout/
  recyclerview/transition/lifecycle, each with resources needing
  aapt2 compile+merge and per-package R generation, and its
  components require AppCompatActivity + a Material3 theme. That is
  a build-system rewrite (and several MB) for a ~70KB app. The spec
  is implemented directly instead; zero new dependencies.
- Tokens: full MD3 color scheme roles (primary/secondary/tertiary/
  error + containers, surface + surfaceDim/Bright + the five
  surfaceContainer levels, onSurface/onSurfaceVariant, outline/
  outlineVariant, inverse*), baseline purple light+dark; dynamic
  color on API 31+ maps system_accent1/2/3 + system_neutral1/2
  tonal palettes onto roles by tone (AOSP mapping), baseline below
  31 or if the OEM palettes are missing. Typography scale
  (display/headline/title/body/label with size/line-height/weight/
  tracking), shape scale (4/8/12/16/28/full), state layers via
  ripple at 12% + pressed overlay colors, 4dp spacing grid,
  16dp page margins.
- Components: small top app bar (64dp, titleLarge), navigation bar
  (80dp, surfaceContainer, 64x32 secondaryContainer indicator pill,
  drawn 24dp icons, labelMedium), filled/tonal/outlined/text/error
  buttons (40dp, pill, labelLarge), filled + elevated cards
  (shape medium 12), segmented button (outlined container, check
  icon + secondaryContainer on selected), MD3 switch (52x32 track,
  16->24 thumb with check), outlined text field (shape extraSmall,
  primary focus stroke), list items with inset dividers, snackbar
  (inverseSurface, shape extraSmall, above nav bar).
- Overlay ball/panel use the same tokens: primaryContainer disc,
  onPrimaryContainer glyph, status dot primary (running) / tertiary
  (executing, breathing) / outline (stopped), panel
  surfaceContainerHigh shape extraLarge 28 with text buttons.
- Function unchanged: daemon logic, backend switching, secret,
  log, start/stop. Status dot colors are now scheme roles instead
  of fixed green/amber.
- Not yet verified on device: dynamic color actually applying on
  OEM skins (system palettes may be wallpaper-derived or OEM-tinted),
  light/dark rendering, switch/segmented/snackbar feel.

## v2.2 (2026-12-16): overlay, command log, i18n, guide, icon

- Overlay: translucent (ball disc 85% alpha, panel 88%), compact
  (44dp ball, 272dp panel, 14dp padding, 11sp body). Panel shows the
  3 most recent commands with input + first output line.
- Command log is structured (`LogBus.CmdEntry`): time, id, backend,
  cmd原文, exit, duration, stdout/stderr, truncated flag. Log page
  filters all / commands / system; command cards newest-first,
  output preview 6 lines / 600 chars, tap to expand full. Daemon
  records entries on exec completion and timeout. Log content is
  never translated.
- i18n: `Strings.java` zh/en table, follows system language,
  Settings override system/中文/English (recreates activity).
  All UI copy goes through the table.
- First-run guide: 5 steps (what / permissions / secret / backend /
  start), each action inline and skippable, completion persisted
  (`guide_done`), replayable from Settings. Calendar permission is
  no longer auto-requested before the guide.
- Icon: adaptive icon, vector foreground
  `res/drawable/ic_launcher_foreground.xml` — calendar page holding
  a terminal prompt, pipe elbow leaving lower-right, MD3 baseline
  purple on primaryContainer. Same geometry drawn in code
  (`Logo.java`) for overlay ball (replaces "cp"), guide, top bar.
  Manual build now runs `aapt2 compile` on res/ before link.
- Not yet verified on device: guide flow + permission intents from
  inside it, language switch recreate, overlay translucency
  readability over busy backgrounds, icon masking (circle/squircle)
  on the launcher, command-card expand with very long output.

## v2.3 (2026-12-16): frontend polish, motion, overlay refinement, Features page

- Bug fix (device screenshot): guide backend segmented button stretched
  to half the screen and squeezed the body text out. Cause: segment
  children asked for MATCH_PARENT height inside a wrap-content
  container; in the fixed-height guide column that resolved to the
  full available height. Segmented is now `Md3.SegmentedView`:
  height pinned at 40dp in onMeasure and LayoutParams, outlined
  full-shape container, secondaryContainer thumb slides to the
  selected segment, check on selection. Used for backend, language,
  and log filter. Guide column capped at 560dp centered, fixed
  vertical rhythm, only body text scrolls.
- Typography pinned: `Typeface.create("sans-serif", ...)` /
  `sans-serif-medium` / `monospace` everywhere via Md3 helpers;
  never Typeface.DEFAULT (OEM font themes remapped it to a
  serif-italic face on device).
- Copy: middle-dot separators removed globally (zero left in
  android sources). Labels use parentheses (`Root (uid 0)`),
  commas, colons, or line breaks.
- Motion (MD3 emphasized cubic-bezier(0.2,0,0,1), short 180ms,
  medium 300ms): page crossfade + directional slide, nav indicator
  pill slides between destinations, guide step slide by direction
  with dot pop, segmented thumb slide, card stagger on page show,
  button press scale dip + ripple state layer, snackbar slide,
  command-card expand layout transition, status dot breathing
  while executing, switch keeps its animation on the same easing.
- Overlay refinement: ball disc 92% alpha + hairline outline,
  panel 92% surfaceContainerHigh + outline stroke (contrast over
  light and dark backgrounds), header row with mark + state,
  sub line (backend, hb, last exec), structured recent-command
  blocks (meta / `$` input in onSurface / muted output, ellipsized,
  rebuilt only when the command set changes), expand/collapse
  scale+fade pivoting from the snapped edge, ball press dip,
  drag slop in dp, snap duration scales with distance, breathing
  pulses ball and dot, panel action buttons 36dp with press dip.
- Features page: fourth nav tab (Status / Features / Log /
  Settings). Data-driven card list for xxx-over-calpipe extensions
  (icon in tonal container, title, description, status chip
  available/experimental/planned, real entry action where one
  exists; no fake switches): Shell (available, base capability),
  MCP over calpipe (experimental, copy launch command), HTTP over
  calpipe (planned), file transfer (experimental), more extensions
  (planned). Adding an extension is one Feature entry. i18n zh/en.
- Not yet verified on device: guide step 4 layout after fix, font
  pinning against the OEM theme, motion feel, overlay contrast and
  drag feel, Features page rendering.
