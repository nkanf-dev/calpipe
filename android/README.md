# calpipe daemon v1 (Android)

Foreground-service daemon: ContentObserver + adaptive-backoff poll scan (1s doubling to 16s cap) for
`calpipe/1 req` events across all calendars, HMAC-SHA256 verification
(canonical JSON identical to the Python agent package; cross-verified),
single tool `shell` via su (timeout default 30s, max 300s, output cap
256KB, process-tree kill on timeout), ack/res written back into the
req's calendar, hb/cap reserved slots in a dedicated local `calpipe`
calendar (created via sync-adapter insert, falls back to local calendar).

- versionCode 3, versionName 1.0-daemon, package dev.nkanf.calpipe
- Secret: generate in app (copied to clipboard) or paste; stored in
  app-private SharedPreferences. HMAC key is the secret string's UTF-8
  bytes, matching agent-side load_secret(). No secret => reqs ignored,
  cap/hb still written (unsigned).
- Kill switch in app; boot restart only if left enabled.
- Overlay retained for status/log.

Build: bash build-manual.sh (Gradle daemon unavailable in sandbox;
Gradle files kept for normal environments).
APK: app/build/outputs/apk/debug/app-debug.apk
Install: adb install -r, or copy to phone and open it.
