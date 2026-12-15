package dev.nkanf.calpipe;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/**
 * Persistent root shell: one long-lived `su` process reused across commands,
 * instead of spawning su per command (~110ms each measured on device).
 *
 * Each command runs in a subshell via eval of a base64-decoded string:
 *   __calpipe_cmd=$(printf %s '<b64>' | base64 -d)
 *   ( eval "$__calpipe_cmd" ) </dev/null
 *   __calpipe_ec=$?
 *   printf '__CALPIPE_OUT_<nonce> %s\n' "$__calpipe_ec"
 *   printf '__CALPIPE_ERR_<nonce>\n' >&2
 * The nonce markers on stdout/stderr delimit the command's output and carry
 * the exit code, so stdout/stderr/exit stay separate fields. The subshell
 * gives the same isolation as a fresh `su -c`: cd/env/functions/aliases set
 * by a command do not leak into the next one, `exit` ends only the subshell,
 * and a syntax error fails the subshell instead of killing the parent shell.
 * Command stdin is /dev/null so a command cannot eat the marker lines
 * (stdin-reading commands hung under the old su -c too; not a regression).
 *
 * Known limits: background jobs that outlive the command keep the pipes and
 * their late output lands in the next command's buffer; a command that
 * kills the parent shell (kill $$) forces a respawn and reports shell died.
 * Timeout kills the whole process tree and respawns the shell.
 */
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

    private static final Object LOCK = new Object();
    private static final SecureRandom RNG = new SecureRandom();
    private static String[] processCmd = {"su"};
    private static String label = "root";
    private static Process proc;
    private static OutputStream stdin;
    private static MarkerReader outReader;
    private static MarkerReader errReader;
    private static int shellPid = -1; // self-reported via $$; reflection
                                      // into Process is unreliable

    /** Configure which process backs this shell (su for root backend,
     *  sh inside the Shizuku UserService process). Call before warmUp. */
    public static void configure(String[] cmd, String lbl) {
        synchronized (LOCK) {
            if (java.util.Arrays.equals(processCmd, cmd)) { label = lbl; return; }
            teardownLocked();
            processCmd = cmd;
            label = lbl;
        }
    }

    public static String label() { return label; }

    /** Spawn the shell ahead of first use (daemon start). Blocking; call
     *  from a background thread. */
    public static void warmUp() {
        synchronized (LOCK) {
            try {
                ensureShellLocked();
            } catch (Exception e) {
                LogBus.log(label + " shell warmup failed: " + e);
            }
        }
    }

    /** Kill the persistent shell (daemon stop / kill switch). Next run()
     *  respawns lazily. */
    public static void shutdown() {
        synchronized (LOCK) {
            teardownLocked();
        }
    }

    public static Result run(String cmd, int timeoutSec) {
        synchronized (LOCK) {
            LogBus.executing = true;
            try {
                return runLocked(cmd, timeoutSec);
            } finally {
                LogBus.executing = false;
            }
        }
    }

    private static Result runLocked(String cmd, int timeoutSec) {
        Result r = new Result();
        long t0 = System.currentTimeMillis();
        try {
            ensureShellLocked();
            String nonce = nonce();
            String outMarker = "__CALPIPE_OUT_" + nonce + " ";
            String errMarker = "__CALPIPE_ERR_" + nonce;
            outReader.arm(outMarker.getBytes(StandardCharsets.UTF_8), true);
            errReader.arm(errMarker.getBytes(StandardCharsets.UTF_8), false);
            String b64 = Base64.getEncoder()
                    .encodeToString(cmd.getBytes(StandardCharsets.UTF_8));
            String script = "__calpipe_cmd=$(printf %s '" + b64
                    + "' | base64 -d)\n"
                    + "( eval \"$__calpipe_cmd\" ) </dev/null\n"
                    + "__calpipe_ec=$?\n"
                    + "printf '" + outMarker + "%s\\n' \"$__calpipe_ec\"\n"
                    + "printf '" + errMarker + "\\n' >&2\n";
            stdin.write(script.getBytes(StandardCharsets.UTF_8));
            stdin.flush();

            long deadline = t0 + timeoutSec * 1000L;
            boolean outDone = outReader.await(deadline);
            boolean errDone = errReader.await(deadline);
            if (!outDone || !errDone) {
                if (outReader.eof && errReader.eof) {
                    // Shell died mid-command (kill $$, exec, OOM...).
                    r.exit = -1;
                    r.stdout = outReader.outputText();
                    r.stderr = errReader.outputText()
                            + "\n[calpipe] " + label + " shell died; respawning";
                    r.truncated = outReader.truncated || errReader.truncated;
                    teardownLocked();
                    LogBus.log(label + " shell died mid-command; will respawn");
                    return r;
                }
                r.timedOut = true;
                r.stdout = outReader.outputText();
                r.stderr = errReader.outputText();
                r.truncated = outReader.truncated || errReader.truncated;
                LogBus.log("shell timeout; killing process tree and respawning");
                killTree(proc, shellPid);
                teardownLocked();
                return r;
            }
            r.exit = outReader.exitCode;
            r.stdout = outReader.outputText();
            r.stderr = errReader.outputText();
            r.truncated = outReader.truncated || errReader.truncated;
        } catch (Exception e) {
            r.stderr = "exec failed: " + e;
            r.exit = -1;
            teardownLocked();
        } finally {
            r.durationMs = System.currentTimeMillis() - t0;
        }
        return r;
    }

    private static String nonce() {
        byte[] b = new byte[12];
        RNG.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static void ensureShellLocked() throws Exception {
        if (proc != null && proc.isAlive()
                && outReader != null && !outReader.eof
                && errReader != null && !errReader.eof) {
            return;
        }
        teardownLocked();
        long t0 = System.currentTimeMillis();
        ProcessBuilder pb = new ProcessBuilder(processCmd);
        pb.environment().put("ENV", ""); // no mksh rc file
        proc = pb.start();
        stdin = proc.getOutputStream();
        outReader = new MarkerReader(proc.getInputStream(), "stdout");
        errReader = new MarkerReader(proc.getErrorStream(), "stderr");
        Thread t1 = new Thread(outReader, "calpipe-shell-out");
        Thread t2 = new Thread(errReader, "calpipe-shell-err");
        t1.setDaemon(true); t2.setDaemon(true);
        t1.start(); t2.start();
        // Clean, known starting state for every subshell to inherit.
        // Append, never replace: su's PATH is authoritative, and clobbering
        // it can lose base64 (the marker protocol depends on it).
        stdin.write(("cd /\n"
                + "export PATH=$PATH:/system/bin:/system/xbin:/vendor/bin:"
                + "/product/bin:/odm/bin\n"
                + "umask 022\n").getBytes(StandardCharsets.UTF_8));
        stdin.flush();
        // Round-trip a no-op through the full marker path: proves su grant,
        // base64, and marker parsing before the first real req pays for it.
        Result probe = runLocked("echo calpipe-shell-ok $$", 15);
        if (probe.exit != 0 || !probe.stdout.startsWith("calpipe-shell-ok ")) {
            teardownLocked();
            throw new IllegalStateException(
                    label + " shell probe failed exit=" + probe.exit
                            + " stderr=" + probe.stderr.trim());
        }
        try {
            shellPid = Integer.parseInt(
                    probe.stdout.trim().split("\\s+")[1]);
        } catch (Exception ignored) { shellPid = pidOf(proc); }
        LogBus.log(label + " shell spawned pid=" + shellPid + " ready in "
                + (System.currentTimeMillis() - t0) + "ms");
    }

    private static void teardownLocked() {
        if (proc != null) {
            try { if (stdin != null) stdin.close(); } catch (Exception ignored) {}
            proc.destroyForcibly();
        }
        proc = null;
        shellPid = -1;
        stdin = null;
        outReader = null;
        errReader = null;
    }

    /**
     * Long-lived stream reader. Between commands it discards bytes (late
     * output from background jobs). When armed with a marker it accumulates
     * up to OUTPUT_CAP (plus slack for the marker), keeps scanning a tail
     * window for the marker past the cap, and signals when the marker (and,
     * for stdout, the exit code after it) has arrived.
     */
    private static final class MarkerReader implements Runnable {
        private final InputStream in;
        private final String name;
        volatile boolean eof = false;

        // Per-command state; guarded by this.
        private byte[] marker;
        private boolean parseExit;
        private ByteArrayOutputStream kept;
        private byte[] tail;
        private long tailStart;   // stream offset of tail[0] within command
        private long total;       // bytes seen since arm
        private boolean found;
        private long outputLen;   // bytes before marker
        volatile boolean truncated;
        volatile int exitCode;

        MarkerReader(InputStream in, String name) {
            this.in = in;
            this.name = name;
        }

        synchronized void arm(byte[] marker, boolean parseExit) {
            this.marker = marker;
            this.parseExit = parseExit;
            this.kept = new ByteArrayOutputStream();
            this.tail = new byte[0];
            this.tailStart = 0;
            this.total = 0;
            this.found = false;
            this.outputLen = -1;
            this.truncated = false;
            this.exitCode = -1;
        }

        /** Wait until marker found or EOF or deadline. True if marker found. */
        synchronized boolean await(long deadlineMs) {
            while (!found && !eof) {
                long left = deadlineMs - System.currentTimeMillis();
                if (left <= 0) break;
                try { wait(left); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return found;
        }

        synchronized String outputText() {
            if (kept == null) return "";
            byte[] b = kept.toByteArray();
            int len = b.length;
            if (outputLen < 0 && total > OUTPUT_CAP) truncated = true;
            if (outputLen >= 0) len = (int) Math.min(len, outputLen);
            len = Math.min(len, OUTPUT_CAP);
            return new String(b, 0, len, StandardCharsets.UTF_8);
        }

        @Override public void run() {
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    synchronized (this) {
                        if (marker == null || found) {
                            // Idle / post-marker: discard (background junk).
                            continue;
                        }
                        int room = OUTPUT_CAP + 4096 - kept.size();
                        if (room > 0) kept.write(buf, 0, Math.min(room, n));
                        // Append to tail window (last 8KB) for marker search.
                        byte[] nt = new byte[Math.min(8192, tail.length + n)];
                        int fromTail = nt.length - Math.min(n, nt.length);
                        if (fromTail > 0)
                            System.arraycopy(tail, tail.length - fromTail,
                                    nt, 0, fromTail);
                        System.arraycopy(buf, n - (nt.length - fromTail),
                                nt, fromTail, nt.length - fromTail);
                        tailStart = total + n - nt.length;
                        tail = nt;
                        total += n;
                        scanLocked();
                    }
                }
            } catch (Exception ignored) {
            } finally {
                synchronized (this) {
                    eof = true;
                    notifyAll();
                }
            }
        }

        private void scanLocked() {
            int idx = indexOf(tail, marker);
            if (idx < 0) return;
            long markerPos = tailStart + idx;
            if (parseExit) {
                // Need digits + '\n' after marker before signalling.
                int p = idx + marker.length;
                int q = p;
                while (q < tail.length && tail[q] != '\n') q++;
                if (q >= tail.length) return; // exit code not complete yet
                try {
                    exitCode = Integer.parseInt(new String(tail, p, q - p,
                            StandardCharsets.UTF_8).trim());
                } catch (Exception e) {
                    exitCode = -1;
                }
            }
            outputLen = markerPos;
            truncated = outputLen > OUTPUT_CAP;
            found = true;
            notifyAll();
        }

        private static int indexOf(byte[] hay, byte[] needle) {
            outer:
            for (int i = 0; i + needle.length <= hay.length; i++) {
                for (int j = 0; j < needle.length; j++)
                    if (hay[i + j] != needle[j]) continue outer;
                return i;
            }
            return -1;
        }
    }

    private static void killTree(Process proc, int knownPid) {
        int pid = knownPid > 0 ? knownPid : pidOf(proc);
        if (pid > 0) {
            // BFS descendants via /proc, kill leaves-up, then the root.
            String script = "kill_tree() { for c in $(for d in /proc/[0-9]*; do "
                    + "awk -v p=$1 '$4==p{print $1}' $d/stat 2>/dev/null; done); "
                    + "do kill_tree $c; done; kill -9 $1 2>/dev/null; }; "
                    + "kill_tree " + pid;
            try {
                Process k = new ProcessBuilder(processCmd[0], "-c", script)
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
            Object pid = p.getClass().getMethod("pid").invoke(p);
            if (pid instanceof Number) return ((Number) pid).intValue();
        } catch (Exception ignored) {}
        try {
            java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            return f.getInt(p);
        } catch (Exception e) {
            return -1;
        }
    }
}
