//! filepipe — directory-as-pipe transport for the PC side.
//!
//! Usage:
//!   filepipe daemon [--root DIR] [--secret-file FILE]
//!   filepipe tray   [--root DIR] [--secret-file FILE]
//!   filepipe emit <kind> <text...>   signed event into root/events/
//!
//! Defaults: root = %USERPROFILE%\filepipe, secret = %USERPROFILE%\.filepipe\secret

#![windows_subsystem = "windows"]

mod crypto;
mod daemon;
mod tray;

use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};

use windows_sys::Win32::Foundation::SYSTEMTIME;
use windows_sys::Win32::System::SystemInformation::GetLocalTime;

static LOG_FILE: OnceLock<Mutex<fs::File>> = OnceLock::new();

fn ts_now() -> String {
    unsafe {
        let mut st: SYSTEMTIME = std::mem::zeroed();
        GetLocalTime(&mut st);
        format!(
            "{:04}-{:02}-{:02} {:02}:{:02}:{:02},{:03}",
            st.wYear, st.wMonth, st.wDay, st.wHour, st.wMinute, st.wSecond, st.wMilliseconds
        )
    }
}

pub fn log_line(module: &str, msg: &str) {
    if let Some(l) = LOG_FILE.get()
        && let Ok(mut f) = l.lock()
    {
        let _ = writeln!(f, "{} INFO {} {}", ts_now(), module, msg);
    }
}

fn home_dir() -> PathBuf {
    std::env::var_os("USERPROFILE")
        .or_else(|| std::env::var_os("HOME"))
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."))
}

fn load_secret(path: &Path) -> Vec<u8> {
    if let Ok(v) = std::env::var("FILEPIPE_SECRET")
        && !v.is_empty()
    {
        return v.into_bytes();
    }
    match fs::read_to_string(path) {
        Ok(text) => text.trim().as_bytes().to_vec(),
        Err(e) => {
            let _ = writeln!(std::io::stderr(), "filepipe: cannot read secret {}: {}", path.display(), e);
            std::process::exit(1);
        }
    }
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let mut sub: Option<String> = None;
    let mut root = home_dir().join("filepipe");
    let mut secret_file = home_dir().join(".filepipe").join("secret");

    let mut i = 0;
    while i < args.len() {
        let a = &args[i];
        match a.as_str() {
            "daemon" | "tray" | "emit" => sub = Some(a.clone()),
            "--root" => {
                i += 1;
                if i < args.len() {
                    root = PathBuf::from(&args[i]);
                }
            }
            "--secret-file" => {
                i += 1;
                if i < args.len() {
                    secret_file = PathBuf::from(&args[i]);
                }
            }
            s if s.starts_with("--root=") => root = PathBuf::from(&s[7..]),
            s if s.starts_with("--secret-file=") => secret_file = PathBuf::from(&s[14..]),
            _ => {}
        }
        i += 1;
    }

    let Some(sub) = sub else {
        let _ = writeln!(std::io::stderr(), "usage: filepipe <daemon|tray> [--root DIR] [--secret-file FILE]");
        std::process::exit(2);
    };

    let state = root.join("state");
    let _ = fs::create_dir_all(&state);
    if let Ok(f) = OpenOptions::new()
        .create(true)
        .append(true)
        .open(state.join("daemon.log"))
    {
        let _ = LOG_FILE.set(Mutex::new(f));
    }

    let secret = load_secret(&secret_file);

    match sub.as_str() {
        "emit" => {
            // PC-side producers drop a signed event file; the agent
            // polls events/ on its own schedule. There is no push:
            // the file is the notification, persistence is the point.
            let rest: Vec<&String> = args
                .iter()
                .skip_while(|a| a.as_str() != "emit")
                .skip(1)
                .collect();
            let kind = rest.first().map(|s| s.as_str()).unwrap_or("note");
            let text = rest
                .iter()
                .skip(1)
                .map(|s| s.as_str())
                .collect::<Vec<_>>()
                .join(" ");
            let dir = root.join("events");
            let _ = fs::create_dir_all(&dir);
            let ts = daemon::now_secs();
            let env = serde_json::json!({
                "v": 1, "kind": kind, "text": text, "ts": ts as i64,
            });
            let body = serde_json::to_string(&crypto::sign(env, &secret))
                .unwrap_or_default();
            let name = format!("{}-{}.json", ts as i64, std::process::id());
            match fs::write(dir.join(&name), body) {
                Ok(()) => {
                    let _ = writeln!(std::io::stdout(), "events/{}", name);
                }
                Err(e) => {
                    let _ = writeln!(std::io::stderr(), "emit failed: {}", e);
                    std::process::exit(1);
                }
            }
        }
        "daemon" => {
            let _ = writeln!(std::io::stdout(), "filepipe daemon on {}", root.display());
            let mut d = daemon::Daemon::new(&root, secret);
            d.run_forever();
        }
        "tray" => tray::run(root, secret),
        _ => unreachable!(),
    }
}
