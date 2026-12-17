//! End-to-end tests: run the real `filepipe daemon` binary against a temp root
//! and talk to it over the file protocol (same checks as the old Python tests).

use std::fs;
use std::path::PathBuf;
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

static SEQ: AtomicU64 = AtomicU64::new(0);

use hmac::{Hmac, KeyInit, Mac};
use serde_json::{Value, json};
use sha2::Sha256;

const SECRET: &[u8] = b"test-secret";

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{:02x}", b)).collect()
}

fn sign(mut env: Value) -> Value {
    let canon = serde_json::to_vec(&env).unwrap();
    let mut mac = Hmac::<Sha256>::new_from_slice(SECRET).unwrap();
    mac.update(&canon);
    env.as_object_mut().unwrap().insert(
        "mac".into(),
        Value::String(hex(&mac.finalize().into_bytes())),
    );
    env
}

fn now_secs() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_secs_f64()
}

struct Rig {
    root: PathBuf,
    child: Child,
}

impl Drop for Rig {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
        let _ = fs::remove_dir_all(&self.root);
    }
}

impl Rig {
    fn start() -> Rig {
        let root = std::env::temp_dir().join(format!(
            "filepipe-e2e-{}-{}-{}",
            std::process::id(),
            now_secs() as u64,
            SEQ.fetch_add(1, Ordering::SeqCst)
        ));
        let _ = fs::remove_dir_all(&root);
        fs::create_dir_all(&root).unwrap();
        let secret_path = root.join("secret.txt");
        fs::write(&secret_path, String::from_utf8_lossy(SECRET).as_ref()).unwrap();
        let child = Command::new(env!("CARGO_BIN_EXE_filepipe"))
            .args(["daemon", "--root"])
            .arg(&root)
            .arg("--secret-file")
            .arg(&secret_path)
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .unwrap();
        let rig = Rig { root, child };
        rig.wait_hb(Duration::from_secs(10));
        rig
    }

    fn wait_hb(&self, t: Duration) -> Value {
        let deadline = Instant::now() + t;
        loop {
            if let Ok(text) = fs::read_to_string(self.root.join("state").join("hb.json"))
                && let Ok(hb) = serde_json::from_str::<Value>(&text)
            {
                return hb;
            }
            assert!(Instant::now() < deadline, "no heartbeat");
            std::thread::sleep(Duration::from_millis(20));
        }
    }

    fn put_raw(&self, id: &str, body: &str) {
        fs::write(self.root.join("in").join(format!("{}.json", id)), body).unwrap();
    }

    fn put(&self, id: &str, env: &Value) {
        self.put_raw(id, &serde_json::to_string(env).unwrap());
    }

    fn out(&self, id: &str, t: Duration) -> Option<Value> {
        let path = self.root.join("out").join(format!("{}.json", id));
        let deadline = Instant::now() + t;
        loop {
            if let Ok(text) = fs::read_to_string(&path)
                && let Ok(v) = serde_json::from_str::<Value>(&text)
            {
                return Some(v);
            }
            if Instant::now() >= deadline {
                return None;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
    }

    fn ask(&self, id: &str, calls: Value) -> Value {
        let env = sign(json!({"v": 1, "calls": calls, "exp": now_secs() as i64 + 600, "seq": 1}));
        self.put(id, &env);
        self.out(id, Duration::from_secs(20))
            .unwrap_or_else(|| panic!("no response for {}", id))
    }
}

#[test]
fn canonical_signing_matches_python_vectors() {
    // Vectors produced by calpipe.envelope.sign() (the Python implementation).
    let env = sign(
        json!({"v": 1, "calls": [{"tool": "shell", "args": {"cmd": "echo 中文 · test"}}], "exp": 1700000000, "seq": 1}),
    );
    assert_eq!(
        env["mac"],
        "9e36e097044f77d6083bbc34877fcfbf5469fc5a191849e8e66bde4216a616fd"
    );
    let hb = sign(json!({"v": 1, "ts": 1700000000, "pid": 1234, "executed": 7}));
    assert_eq!(
        hb["mac"],
        "321cb73f10e3e56126062d6b12161153f1fb4aa67ac154843e2ca537120e1a89"
    );
    assert_eq!(
        serde_json::to_string(&json!({"b": [1, 2], "a": "中"})).unwrap(),
        r#"{"a":"中","b":[1,2]}"#
    );
}

#[test]
fn heartbeat_roundtrip_and_semantics() {
    let rig = Rig::start();
    let hb = rig.wait_hb(Duration::from_secs(5));
    assert_eq!(hb["v"], 1);
    assert_eq!(hb["pid"], rig.child.id());
    // hb must verify with the canonical scheme
    let mut copy = hb.clone();
    let mac = copy["mac"].as_str().unwrap().to_string();
    copy.as_object_mut().unwrap().remove("mac");
    let mut m = Hmac::<Sha256>::new_from_slice(SECRET).unwrap();
    m.update(&serde_json::to_vec(&copy).unwrap());
    assert_eq!(mac, hex(&m.finalize().into_bytes()));

    // batch: two shell calls, stdin closed, UTF-8 out
    let res = rig.ask(
        "batch001",
        json!([
            {"tool": "shell", "args": {"cmd": "echo one"}},
            {"tool": "shell", "args": {"cmd": "[Console]::OutputEncoding=[Text.Encoding]::UTF8; echo '中文 · ok'"}}
        ]),
    );
    assert_eq!(res["status"], "ok");
    assert_eq!(res["results"][0]["status"], "ok");
    assert_eq!(res["results"][0]["exit"], 0);
    assert_eq!(res["results"][0]["stdout"].as_str().unwrap().trim(), "one");
    assert_eq!(
        res["results"][1]["stdout"].as_str().unwrap().trim(),
        "中文 · ok"
    );

    // unknown tool
    let res = rig.ask("unknow01", json!([{"tool": "nope", "args": {}}]));
    assert_eq!(res["status"], "ok");
    assert_eq!(res["results"][0]["error"], "unknown_tool");

    // expired: never executed
    let cnt = rig.root.join("cnt.txt");
    let env = sign(json!({
        "v": 1,
        "calls": [{"tool": "shell", "args": {"cmd": format!("Add-Content -Path '{}' -Value x", cnt.display())}}],
        "exp": now_secs() as i64 - 5,
        "seq": 1
    }));
    rig.put("expired1", &env);
    let res = rig
        .out("expired1", Duration::from_secs(10))
        .expect("expired reply");
    assert_eq!(res["status"], "error");
    assert_eq!(res["error"], "expired");
    assert!(!cnt.exists());

    // the executed map is persisted before running (kill-safety placeholder)
    let exec = fs::read_to_string(rig.root.join("state").join("executed.json")).unwrap();
    assert!(exec.contains("expired1"));
}

#[test]
fn bad_mac_is_ignored_and_partial_write_is_retried() {
    let rig = Rig::start();

    // wrong MAC: silently ignored, no out file, no oracle
    let mut env = sign(
        json!({"v": 1, "calls": [{"tool": "shell", "args": {"cmd": "echo hi"}}], "exp": now_secs() as i64 + 600, "seq": 1}),
    );
    env["mac"] = json!("00".repeat(32));
    rig.put("badmac01", &env);
    assert!(rig.out("badmac01", Duration::from_millis(500)).is_none());

    // partial write: only the first half lands, then the rest
    let env = sign(
        json!({"v": 1, "calls": [{"tool": "shell", "args": {"cmd": "echo split"}}], "exp": now_secs() as i64 + 600, "seq": 1}),
    );
    let text = serde_json::to_string(&env).unwrap();
    let (a, _) = text.split_at(text.len() / 2);
    rig.put_raw("split001", a);
    std::thread::sleep(Duration::from_millis(300));
    assert!(rig.out("split001", Duration::from_millis(100)).is_none());
    let path = rig.root.join("in").join("split001.json");
    fs::write(&path, text).unwrap();
    let res = rig
        .out("split001", Duration::from_secs(10))
        .expect("reply after complete write");
    assert_eq!(
        res["results"][0]["stdout"].as_str().unwrap().trim(),
        "split"
    );
}

#[test]
fn dedupe_and_timeout() {
    let rig = Rig::start();
    let cnt = rig.root.join("cnt.txt");
    let cmd = format!("Add-Content -Path '{}' -Value x", cnt.display());
    let res = rig.ask("dupe0001", json!([{"tool": "shell", "args": {"cmd": cmd}}]));
    assert_eq!(res["status"], "ok");
    assert_eq!(fs::read_to_string(&cnt).unwrap().matches('x').count(), 1);

    // same id again (even with a different body): stored response is replayed, no re-execution
    let out_path = rig.root.join("out").join("dupe0001.json");
    let first_reply = fs::read_to_string(&out_path).unwrap();
    let env = sign(
        json!({"v": 1, "calls": [{"tool": "shell", "args": {"cmd": "echo other"}}], "exp": now_secs() as i64 + 600, "seq": 2}),
    );
    rig.put("dupe0001", &env);
    std::thread::sleep(Duration::from_millis(400));
    assert_eq!(fs::read_to_string(&cnt).unwrap().matches('x').count(), 1);
    assert_eq!(fs::read_to_string(&out_path).unwrap(), first_reply);

    // timeout: per-call error, killed process tree, daemon still alive
    let t0 = Instant::now();
    let res = rig.ask(
        "timeout1",
        json!([{"tool": "shell", "args": {"cmd": "Start-Sleep -Seconds 30", "timeout": 1}}]),
    );
    assert!(t0.elapsed() < Duration::from_secs(15));
    assert_eq!(res["status"], "ok");
    assert_eq!(res["results"][0]["status"], "error");
    assert_eq!(res["results"][0]["error"], "timeout");

    // still serving after the timeout
    let res = rig.ask(
        "after001",
        json!([{"tool": "shell", "args": {"cmd": "echo alive"}}]),
    );
    assert_eq!(
        res["results"][0]["stdout"].as_str().unwrap().trim(),
        "alive"
    );
}
