package dev.nkanf.calpipe;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.Parcel;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;

/**
 * Shell execution backends. One tool (shell), two identities:
 *  - root: persistent `su` process in this app (uid 0).
 *  - shizuku: a Shizuku UserService process running as shell (uid 2000,
 *    or uid 0 if Shizuku itself was started via root). For devices
 *    without root; Shizuku started via ADB/wireless debugging.
 *
 * Shizuku integration uses the official API 13.1.5 (api/aidl/shared/
 * provider classes.jar vendored in android/libs, MIT). Shizuku.newProcess
 * is private/deprecated, so execution goes through a UserService:
 * ShizukuShellService, spawned by Shizuku via app_process from our APK,
 * exposing one Binder transact (exec). No AIDL compiler needed; the
 * transact protocol is hand-written on both sides (see that class).
 */
public final class Backends {
    private Backends() {}

    public interface Backend {
        String name();          // "root" | "shizuku"
        int uid();              // expected identity uid
        Shell.Result run(String cmd, int timeoutSec);
        void warmUp();
        void shutdown();
        /** Human status for UI/cap: ready, or why not. */
        String status();
    }

    private static final Backend ROOT = new Backend() {
        @Override public String name() { return "root"; }
        @Override public int uid() { return 0; }
        @Override public Shell.Result run(String cmd, int timeoutSec) {
            Shell.configure(new String[]{"su"}, "root");
            return Shell.run(cmd, timeoutSec);
        }
        @Override public void warmUp() {
            Shell.configure(new String[]{"su"}, "root");
            Shell.warmUp();
        }
        @Override public void shutdown() { Shell.shutdown(); }
        @Override public String status() { return "root via su (uid 0)"; }
    };

    private static final ShizukuBackend SHIZUKU = new ShizukuBackend();

    public static Backend current(Store store) {
        return "shizuku".equals(store.backend()) ? SHIZUKU : ROOT;
    }

    public static Backend root() { return ROOT; }
    public static ShizukuBackend shizuku() { return SHIZUKU; }

    // --- Shizuku -----------------------------------------------------------
    public static final class ShizukuBackend implements Backend {
        private volatile IBinder service;
        private volatile boolean binding = false;
        private Context appCtx;

        private final ServiceConnection conn = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder b) {
                service = b;
                binding = false;
                LogBus.log("shizuku user service connected");
                synchronized (ShizukuBackend.this) { ShizukuBackend.this.notifyAll(); }
            }
            @Override public void onServiceDisconnected(ComponentName n) {
                service = null;
                binding = false;
                LogBus.log("shizuku user service disconnected");
            }
        };

        private Shizuku.UserServiceArgs args() {
            return new Shizuku.UserServiceArgs(new ComponentName(
                    "dev.nkanf.calpipe",
                    "dev.nkanf.calpipe.ShizukuShellService"))
                    .daemon(false)
                    .tag("calpipe-shell")
                    .version(1)
                    .processNameSuffix("shell");
        }

        /** Binder alive = Shizuku server running and delivered its binder
         *  to us via ShizukuProvider. */
        public boolean binderAlive() {
            try { return Shizuku.pingBinder(); }
            catch (Throwable t) { return false; }
        }

        public boolean granted() {
            try {
                return binderAlive()
                        && Shizuku.checkSelfPermission()
                                == PackageManager.PERMISSION_GRANTED;
            } catch (Throwable t) { return false; }
        }

        public void requestPermission() {
            try { Shizuku.requestPermission(42); }
            catch (Throwable t) { LogBus.log("shizuku requestPermission: " + t); }
        }

        public void init(Context ctx) {
            appCtx = ctx.getApplicationContext();
            try {
                Shizuku.addBinderReceivedListenerSticky(() ->
                        LogBus.log("shizuku binder received uid=" + safeUid()));
                Shizuku.addBinderDeadListener(() -> {
                    service = null;
                    LogBus.log("shizuku binder dead (server stopped?)");
                });
                Shizuku.addRequestPermissionResultListener((code, result) ->
                        LogBus.log("shizuku permission result=" + result
                                + (result == PackageManager.PERMISSION_GRANTED
                                        ? " granted" : " denied")));
            } catch (Throwable t) {
                LogBus.log("shizuku init: " + t);
            }
        }

        private int safeUid() {
            try { return Shizuku.getUid(); } catch (Throwable t) { return -1; }
        }

        @Override public String name() { return "shizuku"; }
        @Override public int uid() {
            int u = safeUid();
            return u >= 0 ? u : 2000;
        }

        @Override public String status() {
            if (!binderAlive())
                return "shizuku NOT RUNNING (install/start Shizuku app)";
            if (!granted())
                return "shizuku running, permission NOT GRANTED (uid "
                        + safeUid() + ")";
            return "shizuku ready (uid " + safeUid() + ")"
                    + (service != null ? ", user service bound" : "");
        }

        private IBinder ensureService(long waitMs) {
            if (service != null && service.isBinderAlive()) return service;
            if (!granted()) return null;
            synchronized (this) {
                if (service != null && service.isBinderAlive()) return service;
                if (!binding) {
                    binding = true;
                    try {
                        Shizuku.bindUserService(args(), conn);
                    } catch (Throwable t) {
                        binding = false;
                        LogBus.log("shizuku bindUserService failed: " + t);
                        return null;
                    }
                }
                long deadline = System.currentTimeMillis() + waitMs;
                while (service == null) {
                    long left = deadline - System.currentTimeMillis();
                    if (left <= 0) break;
                    try { wait(left); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                return service;
            }
        }

        @Override public void warmUp() {
            new Thread(() -> {
                IBinder b = ensureService(15_000);
                LogBus.log(b != null ? "shizuku shell ready"
                        : "shizuku shell warmup: " + status());
            }, "calpipe-shizuku-warmup").start();
        }

        @Override public Shell.Result run(String cmd, int timeoutSec) {
            Shell.Result r = new Shell.Result();
            long t0 = System.currentTimeMillis();
            LogBus.executing = true;
            try {
                IBinder b = ensureService(15_000);
                if (b == null) {
                    r.exit = -1;
                    r.stderr = "shizuku backend unavailable: " + status();
                    return r;
                }
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(ShizukuShellService.DESCRIPTOR);
                    data.writeString(cmd);
                    data.writeInt(timeoutSec);
                    // Binder call blocks until exec finishes; the service
                    // enforces timeoutSec internally and kills its tree.
                    b.transact(ShizukuShellService.TRANSACT_EXEC, data, reply, 0);
                    reply.readException();
                    r.exit = reply.readInt();
                    r.stdout = reply.readString();
                    r.stderr = reply.readString();
                    r.truncated = reply.readInt() != 0;
                    r.timedOut = reply.readInt() != 0;
                } finally {
                    data.recycle();
                    reply.recycle();
                }
            } catch (Throwable t) {
                r.exit = -1;
                r.stderr = "shizuku exec failed: " + t;
                service = null; // force rebind next time
            } finally {
                LogBus.executing = false;
                r.durationMs = System.currentTimeMillis() - t0;
            }
            return r;
        }

        @Override public void shutdown() {
            try {
                if (binderAlive())
                    Shizuku.unbindUserService(args(), conn, true);
            } catch (Throwable ignored) {}
            service = null;
            binding = false;
        }
    }
}
