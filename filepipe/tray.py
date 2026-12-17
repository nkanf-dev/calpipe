"""filepipe tray app (Windows): daemon in a thread, no console window.

Run with pythonw:  pythonw -m filepipe.tray
Tray menu: status, open log, open folder, restart, quit.
Zero dependencies: Shell_NotifyIcon via ctypes.
"""
from __future__ import annotations

import argparse
import ctypes
import ctypes.wintypes as wt
import logging
import os
import subprocess
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from filepipe.daemon import Daemon, load_secret  # noqa: E402

log = logging.getLogger("filepipe.tray")

WM_USER = 0x0400
WM_TRAY = WM_USER + 1
WM_RBUTTONUP = 0x0205
WM_LBUTTONDBLCLK = 0x0203
WM_COMMAND = 0x0111
WM_DESTROY = 0x0002
NIM_ADD, NIM_DELETE = 0, 2
NIF_MESSAGE, NIF_ICON, NIF_TIP = 0x01, 0x02, 0x04
MF_STRING, MF_SEPARATOR, MF_GRAYED = 0x00, 0x800, 0x01
TPM_RETURNCMD = 0x0100
IDI_APPLICATION = 32512

ID_STATUS, ID_LOG, ID_FOLDER, ID_RESTART, ID_QUIT = 1, 2, 3, 4, 5

user32 = ctypes.windll.user32
shell32 = ctypes.windll.shell32
kernel32 = ctypes.windll.kernel32

# Without argtypes ctypes passes Python str as bytes; the W APIs then
# read it as UTF-16 and menu text comes out blank. Declare them.
user32.AppendMenuW.argtypes = [wt.HMENU, wt.UINT, ctypes.c_size_t,
                               wt.LPCWSTR]
user32.CreatePopupMenu.restype = wt.HMENU
user32.TrackPopupMenu.argtypes = [wt.HMENU, wt.UINT, ctypes.c_int,
                                  ctypes.c_int, ctypes.c_int, wt.HWND,
                                  ctypes.c_void_p]
user32.LoadImageW.argtypes = [wt.HINSTANCE, wt.LPCWSTR, wt.UINT,
                              ctypes.c_int, ctypes.c_int, wt.UINT]
user32.LoadImageW.restype = wt.HANDLE


class NOTIFYICONDATA(ctypes.Structure):
    _fields_ = [
        ("cbSize", wt.DWORD), ("hWnd", wt.HWND), ("uID", wt.UINT),
        ("uFlags", wt.UINT), ("uCallbackMessage", wt.UINT),
        ("hIcon", wt.HICON), ("szTip", wt.WCHAR * 128),
        ("dwState", wt.DWORD), ("dwStateMask", wt.DWORD),
        ("szInfo", wt.WCHAR * 256), ("uVersion", wt.UINT),
        ("szInfoTitle", wt.WCHAR * 64), ("dwInfoFlags", wt.DWORD),
        ("guidItem", ctypes.c_byte * 16), ("hBalloonIcon", wt.HICON),
    ]


class WNDCLASS(ctypes.Structure):
    _fields_ = [
        ("style", wt.UINT), ("lpfnWndProc", ctypes.c_void_p),
        ("cbClsExtra", ctypes.c_int), ("cbWndExtra", ctypes.c_int),
        ("hInstance", wt.HINSTANCE), ("hIcon", wt.HICON),
        ("hCursor", wt.HANDLE), ("hbrBackground", wt.HBRUSH),
        ("lpszMenuName", wt.LPCWSTR), ("lpszClassName", wt.LPCWSTR),
    ]


WNDPROC = ctypes.WINFUNCTYPE(ctypes.c_long, wt.HWND, wt.UINT,
                             wt.WPARAM, wt.LPARAM)


class Tray:
    def __init__(self, daemon: Daemon, root: Path):
        self.daemon = daemon
        self.root = root
        self.started = time.time()
        self.hwnd = None
        self._proc = WNDPROC(self._wndproc)  # keep alive

    def _status_text(self) -> str:
        up = int(time.time() - self.started)
        return (f"filepipe running · pid {os.getpid()} · "
                f"executed {len(self.daemon.executed)} · up {up // 60}m")

    def _menu(self) -> None:
        menu = user32.CreatePopupMenu()
        r = user32.AppendMenuW(menu, MF_STRING | MF_GRAYED, ID_STATUS,
                               self._status_text())
        buf = ctypes.create_unicode_buffer(256)
        n = user32.GetMenuStringW(menu, ID_STATUS, buf, 256, 0)
        log.info("menu debug append=%s readback n=%s text=%r", r, n,
                 buf.value)
        user32.AppendMenuW(menu, MF_SEPARATOR, 0, None)
        user32.AppendMenuW(menu, MF_STRING, ID_LOG, "Open log")
        user32.AppendMenuW(menu, MF_STRING, ID_FOLDER, "Open folder")
        user32.AppendMenuW(menu, MF_STRING, ID_RESTART, "Restart daemon")
        user32.AppendMenuW(menu, MF_STRING, ID_QUIT, "Quit")
        pt = wt.POINT()
        user32.GetCursorPos(ctypes.byref(pt))
        user32.SetForegroundWindow(self.hwnd)
        cmd = user32.TrackPopupMenu(menu, TPM_RETURNCMD, pt.x, pt.y,
                                     0, self.hwnd, None)
        user32.DestroyMenu(menu)
        self._command(cmd)

    def _command(self, cmd: int) -> None:
        if cmd == ID_LOG:
            os.startfile(self.root / "state" / "daemon.log")
        elif cmd == ID_FOLDER:
            os.startfile(self.root)
        elif cmd == ID_RESTART:
            log.info("restart requested from tray")
            self._remove_icon()
            subprocess.Popen([sys.executable, "-m", "filepipe.tray"],
                             cwd=str(Path(__file__).resolve().parent.parent))
            os._exit(0)
        elif cmd == ID_QUIT:
            log.info("quit requested from tray")
            self._remove_icon()
            os._exit(0)

    def _remove_icon(self) -> None:
        nid = NOTIFYICONDATA()
        nid.cbSize = ctypes.sizeof(NOTIFYICONDATA)
        nid.hWnd = self.hwnd
        nid.uID = 1
        shell32.Shell_NotifyIconW(NIM_DELETE, ctypes.byref(nid))

    def _wndproc(self, hwnd, msg, wparam, lparam):
        if msg == WM_TRAY:
            if lparam == WM_RBUTTONUP:
                self._menu()
            elif lparam == WM_LBUTTONDBLCLK:
                self._command(ID_LOG)
            return 0
        if msg == WM_DESTROY:
            user32.PostQuitMessage(0)
            return 0
        return user32.DefWindowProcW(hwnd, msg, wparam, lparam)

    def run(self) -> None:
        hinst = kernel32.GetModuleHandleW(None)
        wc = WNDCLASS()
        wc.lpfnWndProc = ctypes.cast(self._proc, ctypes.c_void_p)
        wc.hInstance = hinst
        wc.lpszClassName = "filepipeTray"
        user32.RegisterClassW(ctypes.byref(wc))
        self.hwnd = user32.CreateWindowExW(
            0, "filepipeTray", "filepipe", 0, 0, 0, 0, 0,
            None, None, hinst, None)
        nid = NOTIFYICONDATA()
        nid.cbSize = ctypes.sizeof(NOTIFYICONDATA)
        nid.hWnd = self.hwnd
        nid.uID = 1
        nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP
        nid.uCallbackMessage = WM_TRAY
        ico = Path(__file__).resolve().parent / "assets" / "icon.ico"
        nid.hIcon = user32.LoadImageW(None, str(ico), 1, 0, 0,
                                      0x0010 | 0x0040)  # LOADFROMFILE|DEFAULTSIZE
        if not nid.hIcon:
            nid.hIcon = user32.LoadIconW(None, IDI_APPLICATION)
        nid.szTip = "filepipe daemon"
        shell32.Shell_NotifyIconW(NIM_ADD, ctypes.byref(nid))
        msg = wt.MSG()
        while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
            user32.TranslateMessage(ctypes.byref(msg))
            user32.DispatchMessageW(ctypes.byref(msg))


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=str(Path.home() / "filepipe"))
    ap.add_argument("--secret-file",
                    default=str(Path.home() / ".filepipe" / "secret"))
    args = ap.parse_args()
    root = Path(args.root)
    (root / "state").mkdir(parents=True, exist_ok=True)
    logging.basicConfig(
        filename=root / "state" / "daemon.log", level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s %(message)s")
    secret = load_secret(Path(args.secret_file))
    daemon = Daemon(root, secret)
    threading.Thread(target=daemon.run_forever, daemon=True,
                     name="filepipe-daemon").start()
    log.info("tray started, daemon thread running, root=%s", root)
    Tray(daemon, root).run()


if __name__ == "__main__":
    main()
