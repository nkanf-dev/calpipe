package dev.nkanf.calpipe;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** Shared in-process log: MainActivity and OverlayService both render it. */
public final class LogBus {
    public interface Listener {
        void onLog(String line);
        default void onCmd(CmdEntry e) {}
    }

    /** One executed (or rejected) shell command: input and output.
     *  This is what the log page is for. */
    public static final class CmdEntry {
        public final long ts;
        public final String id, backend, cmd, status, stdout, stderr;
        public final int exit;
        public final long durationMs;
        public final boolean truncated;
        public CmdEntry(String id, String backend, String cmd, String status,
                        int exit, long durationMs, String stdout, String stderr,
                        boolean truncated) {
            this.ts = System.currentTimeMillis();
            this.id = id; this.backend = backend; this.cmd = cmd;
            this.status = status; this.exit = exit;
            this.durationMs = durationMs;
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
            this.truncated = truncated;
        }
        public String time() {
            return new SimpleDateFormat("HH:mm:ss", Locale.US)
                    .format(new Date(ts));
        }
        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append(time()).append(' ').append(id)
              .append(" [").append(backend).append("] exit=").append(exit)
              .append(' ').append(durationMs).append("ms");
            if (!"ok".equals(status)) sb.append(' ').append(status);
            if (truncated) sb.append(" truncated");
            sb.append("\n$ ").append(cmd);
            if (!stdout.isEmpty()) sb.append("\n").append(stdout.stripTrailing());
            if (!stderr.isEmpty()) sb.append("\n[stderr] ")
                    .append(stderr.stripTrailing());
            return sb.toString();
        }
    }

    private static final List<CmdEntry> CMDS = new ArrayList<>();

    public static synchronized void logCmd(CmdEntry e) {
        CMDS.add(e);
        if (CMDS.size() > 100) CMDS.remove(0);
        for (Listener l : LISTENERS) l.onCmd(e);
    }

    public static synchronized List<CmdEntry> cmdSnapshot() {
        return new ArrayList<>(CMDS);
    }

    public static synchronized void clearCmds() { CMDS.clear(); }

    private static final List<String> LINES = new ArrayList<>();
    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    public static volatile long lastObserverMs = 0;
    public static volatile long serviceStartMs = 0;
    public static volatile String daemonState = "stopped";
    /** Current daemon scan interval ms; 0 when daemon stopped. */
    public static volatile long scanIntervalMs = 0;
    /** True while a shell command is executing (overlay breathing dot). */
    public static volatile boolean executing = false;
    /** Last heartbeat write time (ms), for hb age display. */
    public static volatile long lastHbMs = 0;
    public static volatile String backendInfo = "root (uid 0)";

    public static synchronized void clear() { LINES.clear(); }

    private LogBus() {}

    public static synchronized void log(String msg) {
        String line = FMT.format(new Date()) + " " + msg;
        LINES.add(line);
        if (LINES.size() > 300) LINES.remove(0);
        for (Listener l : LISTENERS) l.onLog(line);
    }

    public static synchronized List<String> snapshot() {
        return new ArrayList<>(LINES);
    }

    public static void addListener(Listener l) { LISTENERS.add(l); }
    public static void removeListener(Listener l) { LISTENERS.remove(l); }
}
