# filepipe (Rust)

Native Windows implementation of the filepipe transport (daemon + tray).
Protocol: [PROTOCOL.md](PROTOCOL.md).

Replaces the Python `filepipe/` package (ctypes tray + Python daemon).

## Build

    cargo build --release          # -> target\release\filepipe.exe

No runtime dependencies (MSVC CRT is static by default with Rust's msvc target).

## Run

    filepipe.exe daemon [--root DIR] [--secret-file FILE]
    filepipe.exe tray   [--root DIR] [--secret-file FILE]

Defaults: `--root %USERPROFILE%\filepipe`,
`--secret-file %USERPROFILE%\.filepipe\secret` (or env `FILEPIPE_SECRET`).

`tray` = daemon in a thread + notification-area icon (right-click: status,
Open log, Open folder, Restart daemon, Quit; double-click opens the log).
This is what the `filepipe-daemon` scheduled task runs at logon.

Both modes log to `<root>\state\daemon.log` (UTF-8).

## Test

    cargo test

`tests/e2e.rs` spawns the real binary against a temp root and checks the wire
protocol: canonical JSON/HMAC vectors taken from the old Python implementation,
round trip, batching, unknown tool, expiry, bad MAC, partial writes, dedupe and
timeouts.
