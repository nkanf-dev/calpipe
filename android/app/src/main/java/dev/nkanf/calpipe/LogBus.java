package dev.nkanf.calpipe;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** Shared in-process log: MainActivity and OverlayService both render it. */
public final class LogBus {
    public interface Listener { void onLog(String line); }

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
