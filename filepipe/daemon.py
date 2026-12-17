"""filepipe daemon: watch in/, execute shell calls, write out/.

Zero dependencies, stdlib only. See PROTOCOL.md.
Run: python -m filepipe.daemon [--root ~/filepipe] [--secret-file ~/.filepipe/secret]
"""
from __future__ import annotations

import argparse
import json
import logging
import os
import signal
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from calpipe.envelope import BadMac, sign, verify  # noqa: E402

log = logging.getLogger("filepipe.daemon")

OUTPUT_CAP = 256 * 1024
POLL_SECONDS = 0.05
HB_SECONDS = 5
SWEEP_SECONDS = 3600
RETENTION_SECONDS = 7 * 24 * 3600


def load_secret(path: Path) -> bytes:
    env = os.environ.get("FILEPIPE_SECRET")
    if env:
        return env.encode()
    return path.read_text().strip().encode()


_SHELL = None


def _shell_argv(cmd: str) -> list:
    global _SHELL
    if os.name != "nt":
        return ["sh", "-c", cmd]
    if _SHELL is None:
        import shutil
        # pwsh 7 starts faster and speaks UTF-8; fall back to 5.1.
        _SHELL = shutil.which("pwsh") or "powershell"
    return [_SHELL, "-NoProfile", "-Command", cmd]


def run_shell(cmd: str, timeout: float) -> dict:
    argv = _shell_argv(cmd)
    try:
        proc = subprocess.Popen(
            argv, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            start_new_session=(os.name != "nt"),
            # No console window flash from the windowless tray daemon.
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except OSError as e:
        return {"status": "error", "error": f"exec_error:{e}"}
    try:
        out, err = proc.communicate(timeout=timeout)
    except subprocess.TimeoutExpired:
        _kill_tree(proc)
        out, err = proc.communicate()
        return {"status": "error", "error": "timeout",
                **_cap(out, err)}
    return {"status": "ok", "exit": proc.returncode, **_cap(out, err)}


def _kill_tree(proc: subprocess.Popen) -> None:
    if os.name == "nt":
        subprocess.run(["taskkill", "/T", "/F", "/PID", str(proc.pid)],
                       capture_output=True)
    else:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except (ProcessLookupError, PermissionError):
            proc.kill()


def _cap(out: bytes, err: bytes) -> dict:
    truncated = len(out) > OUTPUT_CAP or len(err) > OUTPUT_CAP
    return {
        "stdout": out[:OUTPUT_CAP].decode("utf-8", "replace"),
        "stderr": err[:OUTPUT_CAP].decode("utf-8", "replace"),
        "truncated": truncated,
    }


class Daemon:
    def __init__(self, root: Path, secret: bytes):
        self.root = root
        self.secret = secret
        self.in_dir = root / "in"
        self.out_dir = root / "out"
        self.state_dir = root / "state"
        for d in (self.in_dir, self.out_dir, self.state_dir):
            d.mkdir(parents=True, exist_ok=True)
        self.executed_path = self.state_dir / "executed.json"
        self.executed: dict = self._load_executed()
        self._seen: dict[str, tuple[int, float]] = {}

    def _load_executed(self) -> dict:
        try:
            return json.loads(self.executed_path.read_text())
        except (OSError, json.JSONDecodeError):
            return {}

    def _save_executed(self) -> None:
        tmp = self.executed_path.with_suffix(".tmp")
        tmp.write_text(json.dumps(self.executed))
        tmp.replace(self.executed_path)

    def _write_out(self, req_id: str, envelope: dict) -> None:
        body = json.dumps(sign(envelope, self.secret), ensure_ascii=False)
        tmp = self.out_dir / f".{req_id}.tmp"
        tmp.write_text(body, encoding="utf-8")
        tmp.replace(self.out_dir / f"{req_id}.json")

    def handle(self, path: Path) -> bool:
        """Try to process one request file. False = not ready yet."""
        req_id = path.stem
        try:
            env = json.loads(path.read_text(encoding="utf-8"))
            verify(env, self.secret)
        except (OSError, json.JSONDecodeError, BadMac):
            return False  # partial write or bad MAC: retry / ignore
        if env.get("v") != 1 or not isinstance(env.get("calls"), list):
            return True  # valid MAC but malformed: drop, no oracle beyond this
        if req_id in self.executed:
            self._write_out(req_id, self.executed[req_id])
            return True
        if time.time() > env.get("exp", 0):
            res = {"v": 1, "status": "error", "error": "expired", "results": []}
        else:
            # Persist intent before executing: if a call kills the daemon
            # (e.g. restarting its own service), the duplicate delivery
            # after restart must not re-execute. It gets unknown_state.
            self.executed[req_id] = {"v": 1, "status": "error",
                                     "error": "unknown_state", "results": []}
            self._save_executed()
            results = []
            for call in env["calls"]:
                if call.get("tool") != "shell":
                    results.append({"status": "error", "error": "unknown_tool"})
                    continue
                args = call.get("args") or {}
                results.append(run_shell(str(args.get("cmd", "")),
                                         float(args.get("timeout", 30))))
            res = {"v": 1, "status": "ok", "results": results}
        self.executed[req_id] = res
        self._save_executed()
        self._write_out(req_id, res)
        log.info("req %s: %d call(s), status=%s",
                 req_id, len(env["calls"]), res["status"])
        return True

    def sweep(self) -> None:
        cutoff = time.time() - RETENTION_SECONDS
        for d in (self.in_dir, self.out_dir):
            for p in d.glob("*.json"):
                try:
                    if p.stat().st_mtime < cutoff:
                        p.unlink()
                except OSError:
                    pass

    def run_forever(self) -> None:
        last_hb = last_sweep = 0.0
        last_dir_mtime = None
        while True:
            now = time.time()
            # Gate the directory scan on the directory's own mtime:
            # idle cost is one stat per poll, not a full glob+stat sweep.
            try:
                dir_mtime = self.in_dir.stat().st_mtime
            except OSError:
                dir_mtime = None
            if dir_mtime != last_dir_mtime:
                last_dir_mtime = dir_mtime
                for path in sorted(self.in_dir.glob("*.json")):
                    stamp = (path.stat().st_size, path.stat().st_mtime)
                    if self._seen.get(path.stem) == stamp:
                        continue
                    if self.handle(path):
                        self._seen[path.stem] = stamp
                    else:
                        last_dir_mtime = None  # partial write: rescan
            if now - last_hb >= HB_SECONDS:
                hb = {"v": 1, "ts": int(now), "pid": os.getpid(),
                      "executed": len(self.executed)}
                (self.state_dir / "hb.json").write_text(
                    json.dumps(sign(hb, self.secret)))
                last_hb = now
            if now - last_sweep >= SWEEP_SECONDS:
                self.sweep()
                last_sweep = now
            time.sleep(POLL_SECONDS)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=str(Path.home() / "filepipe"))
    ap.add_argument("--secret-file",
                    default=str(Path.home() / ".filepipe" / "secret"))
    args = ap.parse_args()
    secret = load_secret(Path(args.secret_file))
    print(f"filepipe daemon on {args.root}", flush=True)
    Daemon(Path(args.root), secret).run_forever()


if __name__ == "__main__":
    main()
