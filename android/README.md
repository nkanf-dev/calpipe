# calpipe demo app

Measurement demo, not the daemon. Each button measures one assumption
from ../PROTOCOL.md and ../DAEMON.md on the real device.

1. List calendars — every calendar account (id/name/account/type/visible/
   sync/access). Pick the probe target in the spinner.
2. Probe description sizes — writes 1K/4K/16K/64K/256K descriptions as
   all-day 2099-01-01 events, reads back, compares length + SHA-256.
3. Probe all-day fields — DTSTART/DTEND/ALL_DAY/timezone readback.
4. Toggle ContentObserver — logs onChange timestamps; create an event
   externally (agent via phone channel) to measure push latency.
5. su tests — `su -c id` and pm grep for carrier DM components.
6. Generate secret — 32 random bytes, base64, copied to clipboard.
7. Start overlay — draggable status window (recent log, uptime, last
   observer age); tap to expand/collapse, × to close. Needs
   SYSTEM_ALERT_WINDOW; button opens settings if missing.
8. Delete probe events — removes all calpipe-probe-* events.

Build (toolchain in ~/.local, see repo notes):
  JAVA_HOME=~/.local/lib/jdk-17* ANDROID_HOME=~/.local/lib/android-sdk \
  ~/.local/lib/gradle-8.7/bin/gradle assembleDebug
APK: app/build/outputs/apk/debug/app-debug.apk
Install: adb install -r app-debug.apk, or copy to phone and open it.
