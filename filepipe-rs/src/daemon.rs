//! filepipe daemon: watch in/, execute shell calls, write out/.
//!
//! Behavior is a 1:1 port of the Python daemon (filepipe/daemon.py):
//! at-least-once delivery, exactly-once execution via state/executed.json,
//! HMAC-signed envelopes, 5 s heartbeat at state/hb.json, 7 day sweep.

use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::sync::mpsc;
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde_json::{Value, json};

use crate::crypto;
use crate::log_line;

pub const OUTPUT_CAP: usize = 256 * 1024;
const POLL: Duration = Duration::from_millis(50);
const HB_SECONDS: f64 = 5.0;
const SWEEP_SECONDS: f64 = 3600.0;
const RETENTION_SECONDS: f64 = 7.0 * 24.0 * 3600.0;
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

pub fn now_secs() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64())
        .unwrap_or(0.0)
}

pub type Executed = Arc<Mutex<BTreeMap<String, Value>>>;

pub struct Daemon {
    in_dir: PathBuf,
    out_dir: PathBuf,
    state_dir: PathBuf,
    secret: Vec<u8>,
    pub executed: Executed,
    seen: HashMap<String, (u64, Option<SystemTime>)>,
    sessions: HashMap<String, Session>,
}

/// A long-lived pwsh process. Calls naming the same session id share
/// cwd/variables; different ids are fully isolated processes. This is
/// the default execution mode: pwsh startup (~230 ms) is paid once.
struct Session {
    child: std::process::Child,
    stdin: std::process::ChildStdin,
    lines: mpsc::Receiver<String>,
    last_used: Instant,
    seq: u64,
}

const SESSION_IDLE_REAP: Duration = Duration::from_secs(30 * 60);

fn b64_encode(data: &[u8]) -> String {
    const T: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::new();
    for c in data.chunks(3) {
        let b = [c[0], *c.get(1).unwrap_or(&0), *c.get(2).unwrap_or(&0)];
        out.push(T[(b[0] >> 2) as usize] as char);
        out.push(T[(((b[0] & 3) << 4) | (b[1] >> 4)) as usize] as char);
        out.push(if c.len() > 1 {
            T[(((b[1] & 15) << 2) | (b[2] >> 6)) as usize] as char
        } else {
            '='
        });
        out.push(if c.len() > 2 {
            T[(b[2] & 63) as usize] as char
        } else {
            '='
        });
    }
    out
}

impl Session {
    fn spawn() -> std::io::Result<Session> {
        let mut child = Command::new(shell_program())
            .args(["-NoProfile", "-NoLogo", "-Command", "-"])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()?;
        let stdin = child.stdin.take().expect("stdin pipe");
        let stdout = child.stdout.take().expect("stdout pipe");
        let stderr = child.stderr.take().expect("stderr pipe");
        let (tx, rx) = mpsc::channel::<String>();
        // Merge stderr into the same line stream; ordering vs stdout is
        // best-effort, which matches a terminal closely enough.
        for pipe in [Box::new(stdout) as Box<dyn Read + Send>, Box::new(stderr)] {
            let tx = tx.clone();
            std::thread::spawn(move || {
                for line in BufReader::new(pipe).lines() {
                    match line {
                        Ok(l) => {
                            if tx.send(l).is_err() {
                                break;
                            }
                        }
                        Err(_) => break,
                    }
                }
            });
        }
        Ok(Session {
            child,
            stdin,
            lines: rx,
            last_used: Instant::now(),
            seq: 0,
        })
    }

    /// Run one command; Err(()) means the session is dead and must be
    /// dropped (timeout, EOF, write failure). Output is capped.
    fn run(&mut self, cmd: &str, timeout: f64) -> Result<Value, ()> {
        self.seq += 1;
        let marker = format!("__FP_DONE_{}_{}__", std::process::id(), self.seq);
        // Base64 the user script so quoting can never break the wrapper.
        let script = format!(
            "$global:LASTEXITCODE=0; try {{ Invoke-Expression ([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('{}'))) }} catch {{ Write-Output $_.Exception.Message; $global:LASTEXITCODE=1 }}; Write-Output \"{}:$LASTEXITCODE\"",
            b64_encode(cmd.as_bytes()),
            marker
        );
        writeln!(self.stdin, "{}", script).map_err(|_| ())?;
        self.stdin.flush().map_err(|_| ())?;
        let deadline = Instant::now() + Duration::from_secs_f64(timeout.max(0.1));
        let mut out = String::new();
        let mut truncated = false;
        loop {
            let remain = deadline.saturating_duration_since(Instant::now());
            if remain.is_zero() {
                return Err(());
            }
            match self.lines.recv_timeout(remain) {
                Ok(line) => {
                    if let Some(rest) = line.strip_prefix(&format!("{}:", marker)) {
                        self.last_used = Instant::now();
                        return Ok(json!({
                            "status": "ok",
                            "exit": rest.trim().parse::<i64>().unwrap_or(-1),
                            "stdout": out,
                            "stderr": "",
                            "truncated": truncated,
                        }));
                    }
                    if out.len() < OUTPUT_CAP {
                        out.push_str(&line);
                        out.push_str("\r\n");
                    } else {
                        truncated = true;
                    }
                }
                Err(_) => return Err(()),
            }
        }
    }

    fn kill(&mut self) {
        let _ = Command::new("taskkill")
            .args(["/T", "/F", "/PID", &self.child.id().to_string()])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .creation_flags(CREATE_NO_WINDOW)
            .status();
        let _ = self.child.wait();
    }
}

impl Daemon {
    pub fn new(root: &Path, secret: Vec<u8>) -> Daemon {
        let in_dir = root.join("in");
        let out_dir = root.join("out");
        let state_dir = root.join("state");
        for d in [&in_dir, &out_dir, &state_dir] {
            let _ = fs::create_dir_all(d);
        }
        let executed = load_executed(&state_dir);
        Daemon {
            in_dir,
            out_dir,
            state_dir,
            secret,
            executed: Arc::new(Mutex::new(executed)),
            seen: HashMap::new(),
            sessions: HashMap::new(),
        }
    }

    /// Default: long-lived session (args.session, default "default").
    /// args.session = false or null: one-shot process, old behavior.
    fn run_call(&mut self, args: &Value, cmd: &str, timeout: f64) -> Value {
        let session_id = match args.get("session") {
            Some(Value::String(s)) if !s.is_empty() => Some(s.clone()),
            Some(Value::Bool(false)) | Some(Value::Null) => None,
            _ => Some("default".to_string()),
        };
        let Some(id) = session_id else {
            return run_shell(cmd, timeout);
        };
        if !self.sessions.contains_key(&id) {
            match Session::spawn() {
                Ok(s) => {
                    self.sessions.insert(id.clone(), s);
                }
                Err(e) => {
                    return json!({"status": "error",
                                  "error": format!("exec_error:{}", e)});
                }
            }
        }
        let sess = self.sessions.get_mut(&id).unwrap();
        match sess.run(cmd, timeout) {
            Ok(v) => v,
            Err(()) => {
                // Dead or timed out: kill, drop, report. Next call on
                // this id spawns a fresh session.
                let mut sess = self.sessions.remove(&id).unwrap();
                sess.kill();
                json!({"status": "error", "error": "timeout_or_session_died",
                       "stdout": "", "stderr": "", "truncated": false})
            }
        }
    }

    fn reap_sessions(&mut self) {
        let dead: Vec<String> = self
            .sessions
            .iter()
            .filter(|(_, s)| s.last_used.elapsed() > SESSION_IDLE_REAP)
            .map(|(k, _)| k.clone())
            .collect();
        for id in dead {
            if let Some(mut s) = self.sessions.remove(&id) {
                s.kill();
            }
        }
    }

    fn save_executed(&self) {
        let map = self.executed.lock().unwrap();
        if let Ok(text) = serde_json::to_string(&*map) {
            drop(map);
            let path = self.state_dir.join("executed.json");
            let tmp = self.state_dir.join("executed.tmp");
            if fs::write(&tmp, text).is_ok() {
                let _ = fs::rename(&tmp, &path);
            }
        }
    }

    fn write_out(&self, req_id: &str, envelope: &Value) {
        let body = serde_json::to_string(&crypto::sign(envelope.clone(), &self.secret))
            .unwrap_or_default();
        let tmp = self.out_dir.join(format!(".{}.tmp", req_id));
        if fs::write(&tmp, body).is_ok() {
            let _ = fs::rename(&tmp, self.out_dir.join(format!("{}.json", req_id)));
        }
    }

    /// Try to process one request file. false = not ready yet (partial write
    /// or bad MAC): retried on the next poll.
    pub fn handle(&mut self, path: &Path) -> bool {
        let req_id = path
            .file_stem()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_default();
        let Ok(text) = fs::read_to_string(path) else {
            return false;
        };
        let Ok(env) = serde_json::from_str::<Value>(&text) else {
            return false;
        };
        if !crypto::verify(&env, &self.secret) {
            return false;
        }
        let v_ok = env.get("v").and_then(|v| v.as_i64()) == Some(1);
        let calls_ok = env.get("calls").map(|c| c.is_array()).unwrap_or(false);
        if !v_ok || !calls_ok {
            return true; // valid MAC but malformed: drop, no oracle beyond this
        }
        {
            let map = self.executed.lock().unwrap();
            if let Some(prev) = map.get(&req_id) {
                let prev = prev.clone();
                drop(map);
                self.write_out(&req_id, &prev);
                return true;
            }
        }
        let now = now_secs();
        let exp = env.get("exp").and_then(|v| v.as_f64()).unwrap_or(0.0);

        let res: Value = if now > exp {
            json!({"v": 1, "status": "error", "error": "expired", "results": []})
        } else {
            // Persist intent before executing: if a call kills the daemon
            // (e.g. restarting its own service), the duplicate delivery
            // after restart must not re-execute. It gets unknown_state.
            {
                let mut map = self.executed.lock().unwrap();
                map.insert(
                    req_id.clone(),
                    json!({"v": 1, "status": "error", "error": "unknown_state", "results": []}),
                );
            }
            self.save_executed();
            let calls = env
                .get("calls")
                .and_then(|c| c.as_array())
                .cloned()
                .unwrap_or_default();
            let mut results = Vec::new();
            for call in &calls {
                let tool = call.get("tool").and_then(|v| v.as_str()).unwrap_or("");
                if tool != "shell" {
                    results.push(json!({"status": "error", "error": "unknown_tool"}));
                    continue;
                }
                let args = call.get("args").cloned().unwrap_or_else(|| json!({}));
                let cmd = match args.get("cmd") {
                    Some(Value::String(s)) => s.clone(),
                    Some(v) => v.to_string(),
                    None => String::new(),
                };
                let timeout = args.get("timeout").and_then(|v| v.as_f64()).unwrap_or(30.0);
                results.push(self.run_call(&args, &cmd, timeout));
            }
            json!({"v": 1, "status": "ok", "results": results})
        };
        {
            let mut map = self.executed.lock().unwrap();
            map.insert(req_id.clone(), res.clone());
        }
        self.save_executed();
        self.write_out(&req_id, &res);
        log_line(
            "filepipe.daemon",
            &format!(
                "req {}: {} call(s), status={}",
                req_id,
                env.get("calls")
                    .and_then(|c| c.as_array())
                    .map(|c| c.len())
                    .unwrap_or(0),
                res.get("status").and_then(|s| s.as_str()).unwrap_or("?")
            ),
        );
        true
    }

    fn sweep(&self) {
        let cutoff = SystemTime::now()
            .checked_sub(Duration::from_secs(RETENTION_SECONDS as u64))
            .unwrap_or(SystemTime::UNIX_EPOCH);
        for dir in [&self.in_dir, &self.out_dir] {
            let Ok(rd) = fs::read_dir(dir) else { continue };
            for e in rd.flatten() {
                let path = e.path();
                if path.extension().map(|x| x == "json") != Some(true) {
                    continue;
                }
                if let Ok(md) = e.metadata()
                    && let Ok(t) = md.modified()
                    && t < cutoff
                {
                    let _ = fs::remove_file(&path);
                }
            }
        }
    }

    pub fn run_forever(&mut self) {
        let mut last_hb = 0.0f64;
        let mut last_sweep = 0.0f64;
        let mut last_dir_mtime: Option<SystemTime> = None;
        loop {
            let now = now_secs();
            // Gate the directory scan on the directory's own mtime:
            // idle cost is one stat per poll, not a full glob+stat sweep.
            let dir_mtime = fs::metadata(&self.in_dir).and_then(|m| m.modified()).ok();
            if dir_mtime != last_dir_mtime {
                last_dir_mtime = dir_mtime;
                let mut paths: Vec<PathBuf> = fs::read_dir(&self.in_dir)
                    .map(|rd| {
                        rd.flatten()
                            .map(|e| e.path())
                            .filter(|p| p.extension().map(|x| x == "json") == Some(true))
                            .collect()
                    })
                    .unwrap_or_default();
                paths.sort();
                for path in paths {
                    let md = fs::metadata(&path).ok();
                    let size = md.as_ref().map(|m| m.len()).unwrap_or(0);
                    let mtime = md.as_ref().and_then(|m| m.modified().ok());
                    let stem = path
                        .file_stem()
                        .map(|s| s.to_string_lossy().into_owned())
                        .unwrap_or_default();
                    if self.seen.get(&stem) == Some(&(size, mtime)) {
                        continue;
                    }
                    if self.handle(&path) {
                        self.seen.insert(stem, (size, mtime));
                    } else {
                        last_dir_mtime = None; // partial write: rescan
                    }
                }
            }
            if now - last_hb >= HB_SECONDS {
                let executed = self.executed.lock().unwrap().len();
                let hb = json!({
                    "v": 1,
                    "ts": now as i64,
                    "pid": std::process::id(),
                    "executed": executed,
                });
                let body =
                    serde_json::to_string(&crypto::sign(hb, &self.secret)).unwrap_or_default();
                let _ = fs::write(self.state_dir.join("hb.json"), body);
                last_hb = now;
            }
            if now - last_sweep >= SWEEP_SECONDS {
                self.sweep();
                self.reap_sessions();
                last_sweep = now;
            }
            std::thread::sleep(POLL);
        }
    }
}

fn load_executed(state_dir: &Path) -> BTreeMap<String, Value> {
    fs::read_to_string(state_dir.join("executed.json"))
        .ok()
        .and_then(|t| serde_json::from_str::<BTreeMap<String, Value>>(&t).ok())
        .unwrap_or_default()
}

fn shell_program() -> String {
    if let Ok(path) = std::env::var("PATH") {
        for d in path.split(';') {
            if !d.is_empty() && Path::new(d).join("pwsh.exe").is_file() {
                return "pwsh".to_string();
            }
        }
    }
    "powershell".to_string()
}

struct Capped {
    buf: Vec<u8>,
    truncated: bool,
}

fn read_capped<R: Read>(mut r: R) -> Capped {
    let mut buf = Vec::new();
    let mut extra = 0usize;
    let mut chunk = [0u8; 64 * 1024];
    loop {
        match r.read(&mut chunk) {
            Ok(0) => break,
            Ok(n) => {
                let room = OUTPUT_CAP.saturating_sub(buf.len());
                if room > 0 {
                    let take = room.min(n);
                    buf.extend_from_slice(&chunk[..take]);
                    extra += n - take;
                } else {
                    extra += n;
                }
            }
            Err(_) => break,
        }
    }
    Capped {
        buf,
        truncated: extra > 0,
    }
}

fn run_shell(cmd: &str, timeout: f64) -> Value {
    let prog = shell_program();
    let child = Command::new(&prog)
        .args(["-NoProfile", "-Command", cmd])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .creation_flags(CREATE_NO_WINDOW)
        .spawn();
    let mut child = match child {
        Ok(c) => c,
        Err(e) => return json!({"status": "error", "error": format!("exec_error:{}", e)}),
    };
    let stdout = child.stdout.take().expect("stdout pipe");
    let stderr = child.stderr.take().expect("stderr pipe");
    let tout = std::thread::spawn(move || read_capped(stdout));
    let terr = std::thread::spawn(move || read_capped(stderr));

    let start = Instant::now();
    let mut status = None;
    loop {
        match child.try_wait() {
            Ok(Some(st)) => {
                status = Some(st);
                break;
            }
            Ok(None) => {}
            Err(_) => break,
        }
        if start.elapsed().as_secs_f64() >= timeout {
            break;
        }
        std::thread::sleep(Duration::from_millis(10));
    }

    if status.is_none() {
        // timeout: kill the process tree (taskkill /T /F /PID)
        let _ = Command::new("taskkill")
            .args(["/T", "/F", "/PID", &child.id().to_string()])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status();
        let _ = child.wait();
        let out = tout.join().unwrap_or(Capped {
            buf: Vec::new(),
            truncated: false,
        });
        let err = terr.join().unwrap_or(Capped {
            buf: Vec::new(),
            truncated: false,
        });
        return json!({
            "status": "error",
            "error": "timeout",
            "stdout": String::from_utf8_lossy(&out.buf),
            "stderr": String::from_utf8_lossy(&err.buf),
            "truncated": out.truncated || err.truncated,
        });
    }
    let st = status.unwrap();
    let out = tout.join().unwrap_or(Capped {
        buf: Vec::new(),
        truncated: false,
    });
    let err = terr.join().unwrap_or(Capped {
        buf: Vec::new(),
        truncated: false,
    });
    json!({
        "status": "ok",
        "exit": st.code().unwrap_or(-1),
        "stdout": String::from_utf8_lossy(&out.buf),
        "stderr": String::from_utf8_lossy(&err.buf),
        "truncated": out.truncated || err.truncated,
    })
}
