"""filepipe client frames.

The agent side normally reaches the PC directory through its paired-device
file channel, not the local filesystem, so this module only builds and
parses frames. LocalTransport exists for tests and same-machine use.
"""
from __future__ import annotations

import json
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from calpipe.envelope import new_id, sign, verify  # noqa: E402


def make_req(calls: list[dict], secret: bytes, *, seq: int,
             ttl_seconds: int = 3600, req_id: str | None = None) -> tuple[str, str]:
    """Return (req_id, file body) for in/<id>.json."""
    rid = req_id or new_id()
    env = {"v": 1, "calls": calls, "exp": int(time.time()) + ttl_seconds,
           "seq": seq}
    return rid, json.dumps(sign(env, secret), ensure_ascii=False)


def shell_call(cmd: str, timeout: float = 30) -> dict:
    return {"tool": "shell", "args": {"cmd": cmd, "timeout": timeout}}


def parse_res(body: str, secret: bytes) -> dict:
    env = json.loads(body)
    verify(env, secret)
    if env.get("v") != 1:
        raise ValueError(f"unsupported envelope version: {env.get('v')!r}")
    return env


class LocalTransport:
    """Same-machine transport: write in/, poll out/ with backoff."""

    def __init__(self, root: Path, secret: bytes):
        self.root = root
        self.secret = secret
        self.seq = 0

    def call(self, calls: list[dict], timeout: float = 60) -> dict:
        self.seq += 1
        rid, body = make_req(calls, self.secret, seq=self.seq)
        (self.root / "in").mkdir(parents=True, exist_ok=True)
        (self.root / "in" / f"{rid}.json").write_text(body, encoding="utf-8")
        out = self.root / "out" / f"{rid}.json"
        deadline = time.time() + timeout
        delay = 0.02
        while time.time() < deadline:
            if out.exists():
                res = parse_res(out.read_text(encoding="utf-8"), self.secret)
                out.unlink(missing_ok=True)
                (self.root / "in" / f"{rid}.json").unlink(missing_ok=True)
                return res
            time.sleep(delay)
            delay = min(delay * 1.5, 1.0)
        raise TimeoutError(f"no response for {rid} in {timeout}s")
