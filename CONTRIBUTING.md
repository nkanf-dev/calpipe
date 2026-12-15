# Contributing

calpipe is a small, measured project. A few ground rules:

- **Measure, don't guess.** Protocol and daemon changes should come with
  on-device numbers (latency, limits, behavior) or a clear statement of
  what was not verified.
- **One tool.** The shell tool is the whole surface by design. New
  capability should compose on top of it (see `docs/` for MCP/HTTP over
  calpipe) rather than adding daemon tools, unless there is a hard reason.
- **Security changes need the threat stated.** Who gains what, and what
  the HMAC gate does and does not cover. Never commit secrets, pairing
  material, or device identifiers.
- **Agent side stays zero-dependency** pure Python. Android stays pure
  Java with the manual build chain; vendored jars need a note on origin
  and license.
- Run the tests before pushing:
  `python3 tests/test_calpipe.py && python3 tests/test_call_mcp.py`
- APK filenames carry the version (`calpipe-2.3.apk`).

Issues and PRs welcome. Describe your device, Android version, backend
(root/Shizuku), and daemon version for bug reports.
