import json
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from filepipe.client import LocalTransport, make_req, shell_call
from filepipe.daemon import Daemon

SECRET = b"test-secret"


def start_daemon(root: Path) -> Daemon:
    daemon = Daemon(root, SECRET)
    threading.Thread(target=daemon.run_forever, daemon=True).start()
    return daemon


def test_round_trip_and_batch(tmp_path):
    start_daemon(tmp_path)
    client = LocalTransport(tmp_path, SECRET)
    t0 = time.time()
    res = client.call([shell_call("echo one"), shell_call("echo two")])
    elapsed = time.time() - t0
    assert res["status"] == "ok"
    assert [r["stdout"].strip() for r in res["results"]] == ["one", "two"]
    assert elapsed < 5  # local loopback should be well under a second
    print(f"\nround trip: {elapsed * 1000:.0f} ms")


def test_bad_mac_ignored(tmp_path):
    daemon = Daemon(tmp_path, SECRET)
    rid, body = make_req([shell_call("echo hi")], b"wrong-secret", seq=1)
    path = tmp_path / "in" / f"{rid}.json"
    path.write_text(body)
    assert daemon.handle(path) is False
    assert not (tmp_path / "out" / f"{rid}.json").exists()


def test_partial_write_retried(tmp_path):
    daemon = Daemon(tmp_path, SECRET)
    rid, body = make_req([shell_call("echo hi")], SECRET, seq=1)
    path = tmp_path / "in" / f"{rid}.json"
    path.write_text(body[:20])  # truncated mid-write
    assert daemon.handle(path) is False
    path.write_text(body)
    assert daemon.handle(path) is True
    res = json.loads((tmp_path / "out" / f"{rid}.json").read_text())
    assert res["results"][0]["stdout"].strip() == "hi"


def test_dedupe_no_reexecute(tmp_path):
    daemon = Daemon(tmp_path, SECRET)
    counter = tmp_path / "count.txt"
    rid, body = make_req(
        [shell_call(f"echo x >> {counter}")], SECRET, seq=1)
    path = tmp_path / "in" / f"{rid}.json"
    path.write_text(body)
    assert daemon.handle(path) is True
    assert daemon.handle(path) is True  # duplicate delivery
    assert counter.read_text().count("x") == 1


def test_expired_not_executed(tmp_path):
    daemon = Daemon(tmp_path, SECRET)
    rid, body = make_req([shell_call("echo hi")], SECRET, seq=1,
                         ttl_seconds=-10)
    path = tmp_path / "in" / f"{rid}.json"
    path.write_text(body)
    assert daemon.handle(path) is True
    res = json.loads((tmp_path / "out" / f"{rid}.json").read_text())
    assert res["status"] == "error" and res["error"] == "expired"
