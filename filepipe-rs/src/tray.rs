//! filepipe tray app (Windows): daemon in a thread, no console window.
//!
//! Native Win32 (Shell_NotifyIconW + CreatePopupMenu/TrackPopupMenu via
//! windows-sys). Same behaviour as the Python tray it replaces.

use std::path::PathBuf;
use std::sync::OnceLock;
use std::sync::atomic::{AtomicIsize, Ordering};
use std::time::Instant;

use windows_sys::Win32::Foundation::{HWND, LPARAM, LRESULT, POINT, WPARAM};
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::Shell::{
    NIF_ICON, NIF_MESSAGE, NIF_TIP, NIM_ADD, NIM_DELETE, NOTIFYICONDATAW, Shell_NotifyIconW,
    ShellExecuteW,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{
    AppendMenuW, CreatePopupMenu, CreateWindowExW, DefWindowProcW, DestroyMenu, DispatchMessageW,
    GetCursorPos, GetMessageW, IDI_APPLICATION, IMAGE_ICON, LR_DEFAULTSIZE, LR_LOADFROMFILE,
    LoadIconW, LoadImageW, MF_GRAYED, MF_SEPARATOR, MF_STRING, MSG, PostQuitMessage,
    RegisterClassW, SW_SHOWNORMAL, SetForegroundWindow, TPM_RETURNCMD, TrackPopupMenu,
    TranslateMessage, WM_DESTROY, WM_LBUTTONDBLCLK, WM_RBUTTONUP, WM_USER, WNDCLASSW,
};

use crate::daemon::{Daemon, Executed};
use crate::log_line;

const WM_TRAY: u32 = WM_USER + 1;

const ID_STATUS: usize = 1;
const ID_LOG: usize = 2;
const ID_FOLDER: usize = 3;
const ID_RESTART: usize = 4;
const ID_QUIT: usize = 5;

const CREATE_NO_WINDOW: u32 = 0x0800_0000;

const ICON_BYTES: &[u8] = include_bytes!("../assets/icon.ico");

struct Ctx {
    root: PathBuf,
    log_path: PathBuf,
    executed: Executed,
    started: Instant,
    hwnd: AtomicIsize,
}

static CTX: OnceLock<Ctx> = OnceLock::new();

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    if msg == WM_TRAY {
        if lparam == WM_RBUTTONUP as LPARAM {
            unsafe { show_menu(hwnd) };
        } else if lparam == WM_LBUTTONDBLCLK as LPARAM {
            unsafe { command(hwnd, ID_LOG) };
        }
        return 0;
    }
    if msg == WM_DESTROY {
        unsafe { PostQuitMessage(0) };
        return 0;
    }
    unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) }
}

unsafe fn show_menu(hwnd: HWND) {
    let Some(ctx) = CTX.get() else { return };
    let menu = unsafe { CreatePopupMenu() };
    if menu.is_null() {
        return;
    }
    let executed = ctx.executed.lock().map(|m| m.len()).unwrap_or(0);
    let up = ctx.started.elapsed().as_secs() / 60;
    let status = format!(
        "filepipe running \u{00b7} pid {} \u{00b7} executed {} \u{00b7} up {}m",
        std::process::id(),
        executed,
        up
    );
    let s_status = wide(&status);
    let s_log = wide("Open log");
    let s_folder = wide("Open folder");
    let s_restart = wide("Restart daemon");
    let s_quit = wide("Quit");
    unsafe {
        AppendMenuW(menu, MF_STRING | MF_GRAYED, ID_STATUS, s_status.as_ptr());
        AppendMenuW(menu, MF_SEPARATOR, 0, std::ptr::null());
        AppendMenuW(menu, MF_STRING, ID_LOG, s_log.as_ptr());
        AppendMenuW(menu, MF_STRING, ID_FOLDER, s_folder.as_ptr());
        AppendMenuW(menu, MF_STRING, ID_RESTART, s_restart.as_ptr());
        AppendMenuW(menu, MF_STRING, ID_QUIT, s_quit.as_ptr());

        let mut pt = POINT { x: 0, y: 0 };
        GetCursorPos(&mut pt);
        SetForegroundWindow(hwnd);
        let cmd = TrackPopupMenu(menu, TPM_RETURNCMD, pt.x, pt.y, 0, hwnd, std::ptr::null());
        DestroyMenu(menu);
        command(hwnd, cmd as usize);
    }
}

unsafe fn command(hwnd: HWND, cmd: usize) {
    let Some(ctx) = CTX.get() else { return };
    match cmd {
        ID_LOG => unsafe { open_path(&ctx.log_path) },
        ID_FOLDER => unsafe { open_path(&ctx.root) },
        ID_RESTART => {
            log_line("filepipe.tray", "restart requested from tray");
            unsafe { remove_icon(hwnd) };
            let exe = std::env::current_exe().unwrap_or_default();
            let args: Vec<String> = std::env::args().skip(1).collect();
            let _ = std::process::Command::new(exe)
                .args(&args)
                .creation_flags(CREATE_NO_WINDOW)
                .spawn();
            std::process::exit(0);
        }
        ID_QUIT => {
            log_line("filepipe.tray", "quit requested from tray");
            unsafe { remove_icon(hwnd) };
            std::process::exit(0);
        }
        _ => {}
    }
}

unsafe fn open_path(path: &std::path::Path) {
    let op = wide("open");
    let file = wide(&path.to_string_lossy());
    unsafe {
        ShellExecuteW(
            std::ptr::null_mut(),
            op.as_ptr(),
            file.as_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            SW_SHOWNORMAL,
        );
    }
}

unsafe fn remove_icon(hwnd: HWND) {
    let mut nid: NOTIFYICONDATAW = unsafe { std::mem::zeroed() };
    nid.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
    nid.hWnd = hwnd;
    nid.uID = 1;
    unsafe { Shell_NotifyIconW(NIM_DELETE, &nid) };
}

use std::os::windows::process::CommandExt;

pub fn run(root: PathBuf, secret: Vec<u8>) {
    let state = root.join("state");
    let _ = std::fs::create_dir_all(&state);
    let log_path = state.join("daemon.log");

    let daemon = Daemon::new(&root, secret);
    let executed = daemon.executed.clone();

    let _ = CTX.set(Ctx {
        root: root.clone(),
        log_path,
        executed,
        started: Instant::now(),
        hwnd: AtomicIsize::new(0),
    });
    log_line(
        "filepipe.tray",
        &format!(
            "tray started, daemon thread running, root={}",
            root.display()
        ),
    );

    std::thread::spawn(move || {
        let mut d = daemon;
        d.run_forever();
    });

    unsafe {
        let hinst = GetModuleHandleW(std::ptr::null());
        let class = wide("filepipeTray");
        let title = wide("filepipe");
        let wc = WNDCLASSW {
            style: 0,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: hinst,
            hIcon: std::ptr::null_mut(),
            hCursor: std::ptr::null_mut(),
            hbrBackground: std::ptr::null_mut(),
            lpszMenuName: std::ptr::null(),
            lpszClassName: class.as_ptr(),
        };
        RegisterClassW(&wc);
        let hwnd = CreateWindowExW(
            0,
            class.as_ptr(),
            title.as_ptr(),
            0,
            0,
            0,
            0,
            0,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            hinst,
            std::ptr::null_mut(),
        );
        if let Some(c) = CTX.get() {
            c.hwnd.store(hwnd as isize, Ordering::SeqCst);
        }

        let ico_path = state.join("filepipe.ico");
        if !ico_path.exists() {
            let _ = std::fs::write(&ico_path, ICON_BYTES);
        }
        let ico_w = wide(&ico_path.to_string_lossy());
        let img = LoadImageW(
            hinst,
            ico_w.as_ptr(),
            IMAGE_ICON,
            0,
            0,
            LR_LOADFROMFILE | LR_DEFAULTSIZE,
        );
        let hicon = if !img.is_null() {
            img
        } else {
            LoadIconW(std::ptr::null_mut(), IDI_APPLICATION)
        };

        let mut nid: NOTIFYICONDATAW = std::mem::zeroed();
        nid.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
        nid.hWnd = hwnd;
        nid.uID = 1;
        nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
        nid.uCallbackMessage = WM_TRAY;
        nid.hIcon = hicon;
        let tip = "filepipe daemon";
        for (i, ch) in tip.encode_utf16().enumerate() {
            if i < nid.szTip.len() {
                nid.szTip[i] = ch;
            }
        }
        Shell_NotifyIconW(NIM_ADD, &nid);

        let mut msg: MSG = std::mem::zeroed();
        while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
}
