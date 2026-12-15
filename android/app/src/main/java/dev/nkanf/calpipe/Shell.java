package dev.nkanf.calpipe;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Root shell execution with output cap and process-tree kill on timeout. */
public final class Shell {
    public static final int OUTPUT_CAP = 256 * 1024;

    public static final class Result {
        public int exit = -1;
        public String stdout = "";
        public String stderr = "";
        public boolean truncated = false;
        public boolean timedOut = false;
        public long durationMs = 0;
    }

    private Shell() {}

    public static Result run(String cmd, int timeoutSec) {
        Result r = new Result();
        long t0 = System.currentTimeMillis();
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", cmd).start();
            final Process proc = p;
            StreamCap out = new StreamCap(proc.getInputStream());
            StreamCap err = new StreamCap(proc.getErrorStream());
            Thread tOut = new Thread(out); tOut.setDaemon(true); tOut.start();
            Thread tErr = new Thread(err); tErr.setDaemon(true); tErr.start();
            boolean done = proc.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!done) {
                r.timedOut = true;
                killTree(proc);
                proc.waitFor(5, TimeUnit.SECONDS);
            } else {
                r.exit = proc.exitValue();
            }
            tOut.join(2000); tErr.join(2000);
            r.stdout = out.text();
            r.stderr = err.text();
            r.truncated = out.truncated || err.truncated;
        } catch (Exception e) {
            r.stderr = "exec failed: " + e;
            r.exit = -1;
        } finally {
            if (p != null) p.destroyForcibly();
            r.durationMs = System.currentTimeMillis() - t0;
        }
        return r;
    }

    /** Reads a stream fully (draining past cap) but keeps only OUTPUT_CAP. */
    private static final class StreamCap implements Runnable {
        private final InputStream in;
        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        volatile boolean truncated = false;
        StreamCap(InputStream in) { this.in = in; }
        @Override public void run() {
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    int room = OUTPUT_CAP - kept.size();
                    if (room > 0) kept.write(buf, 0, Math.min(room, n));
                    if (n > room) truncated = true;
                }
            } catch (Exception ignored) {}
        }
        String text() { return new String(kept.toByteArray(), StandardCharsets.UTF_8); }
    }

    private static void killTree(Process proc) {
        int pid = pidOf(proc);
        if (pid > 0) {
            // BFS descendants via /proc, kill leaves-up, then the root.
            String script = "kill_tree() { for c in $(for d in /proc/[0-9]*; do "
                    + "awk -v p=$1 '$4==p{print $1}' $d/stat 2>/dev/null; done); "
                    + "do kill_tree $c; done; kill -9 $1 2>/dev/null; }; "
                    + "kill_tree " + pid;
            try {
                Process k = new ProcessBuilder("su", "-c", script)
                        .redirectErrorStream(true).start();
                k.waitFor(5, TimeUnit.SECONDS);
                k.destroyForcibly();
            } catch (Exception e) {
                LogBus.log("killTree failed: " + e);
            }
        }
        proc.destroyForcibly();
    }

    private static int pidOf(Process p) {
        try {
            java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            return f.getInt(p);
        } catch (Exception e) {
            return -1;
        }
    }
}
