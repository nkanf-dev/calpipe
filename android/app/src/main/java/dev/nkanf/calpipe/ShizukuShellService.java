package dev.nkanf.calpipe;

import android.content.Context;
import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * Shizuku UserService: instantiated by the Shizuku server via app_process
 * from our APK, running as shell (uid 2000) or root (uid 0) depending on
 * how Shizuku was started. Not declared in the manifest; Shizuku loads
 * the class by name (see Backends.ShizukuBackend.args).
 *
 * One transact: EXEC(cmd:String, timeoutSec:int) ->
 * (exit:int, stdout:String, stderr:String, truncated:int, timedOut:int).
 * Hand-written instead of AIDL so the manual build chain needs no aidl
 * step; both sides share this descriptor/code.
 *
 * Execution reuses the persistent-shell engine (Shell) with `sh`:
 * this process already holds the shell identity, so no su needed.
 * Note: LogBus here is this process's own copy; logs do not reach the
 * app UI. Results travel back in the reply parcel only.
 */
public class ShizukuShellService extends Binder {
    static final String DESCRIPTOR = "dev.nkanf.calpipe.IShellUserService";
    static final int TRANSACT_EXEC = 1;

    public ShizukuShellService() {
        attachInterface(null, DESCRIPTOR);
        Shell.configure(new String[]{"sh"}, "shizuku");
    }

    // Shizuku may instantiate with a Context constructor if present.
    public ShizukuShellService(Context ctx) {
        this();
    }

    @Override protected boolean onTransact(int code, Parcel data,
                                           Parcel reply, int flags)
            throws RemoteException {
        if (code == TRANSACT_EXEC) {
            data.enforceInterface(DESCRIPTOR);
            String cmd = data.readString();
            int timeout = data.readInt();
            Shell.Result r = Shell.run(cmd == null ? "" : cmd,
                    timeout <= 0 ? 30 : Math.min(timeout, 300));
            reply.writeNoException();
            reply.writeInt(r.exit);
            reply.writeString(r.stdout == null ? "" : r.stdout);
            reply.writeString(r.stderr == null ? "" : r.stderr);
            reply.writeInt(r.truncated ? 1 : 0);
            reply.writeInt(r.timedOut ? 1 : 0);
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }

    /** Called by Shizuku when unbinding with remove=true (by name). */
    public void destroy() {
        Shell.shutdown();
        System.exit(0);
    }
}
