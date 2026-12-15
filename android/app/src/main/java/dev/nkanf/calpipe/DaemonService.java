package dev.nkanf.calpipe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.CalendarContract;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;

/**
 * calpipe daemon: foreground service, ContentObserver realtime scan
 * (50ms coalesce) + fixed 2s poll fallback, no backoff,
 * HMAC-verified req execution (single tool: shell, root or Shizuku backend), ack/res writeback
 * into the req's calendar, hb/cap reserved slots in the calpipe calendar.
 */
public class DaemonService extends Service {
    public static final String VERSION = "2.2";
    public static final String ACTION_SCAN_NOW = "dev.nkanf.calpipe.SCAN_NOW";
    static final long ALL_DAY_2099_UTC = 4070908800000L;
    static final long POLL_MS = 2_000;
    private static final long HB_MS = 5 * 60_000;

    public static volatile boolean running = false;
    public static volatile String lastExecInfo = "none yet";
    /** Next scan delay; mirrored to LogBus for overlay/panel display. */
    public static volatile long currentPollMs = POLL_MS;

    private Store store;
    private Handler handler;
    private ContentObserver observer;
    private ExecutorService executor;
    // Reserved-slot (hb/cap) writes run here, never on the scan/exec
    // executor, so a slow calendar provider cannot delay req execution
    // or res writeback. Coalesced: at most one pending write.
    private ExecutorService hbExecutor;
    private final java.util.concurrent.atomic.AtomicBoolean hbPending =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final Set<String> inFlight = new HashSet<>();
    private final Set<Long> badMacLogged = new HashSet<>();
    private long dedicatedCalId = -1;
    private boolean noSecretLogged = false;
    // scanInFlight/rescanPending are handler-thread only.
    private boolean scanInFlight = false;
    private boolean rescanPending = false;

    private final Runnable poller = new Runnable() {
        @Override public void run() {
            scanInFlight = true;
            executor.execute(() -> {
                boolean acted = doScan();
                handler.post(() -> onScanDone(acted));
            });
        }
    };

    private void publishPollInterval() {
        currentPollMs = POLL_MS;
        LogBus.scanIntervalMs = POLL_MS;
    }

    private void onScanDone(boolean acted) {
        scanInFlight = false;
        if (!running) return;
        if (rescanPending) {
            rescanPending = false;
            handler.postDelayed(poller, 50);
        } else {
            handler.postDelayed(poller, POLL_MS);
        }
    }

    /** Scan after delayMs (observer coalesce). Handler thread only. */
    private void triggerScan(long delayMs) {
        handler.removeCallbacks(poller);
        if (scanInFlight) {
            rescanPending = true;
        } else {
            handler.postDelayed(poller, delayMs);
        }
    }
    private final Runnable hbTicker = new Runnable() {
        @Override public void run() {
            writeReservedSlots();
            handler.postDelayed(this, HB_MS);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        store = new Store(this);
        handler = new Handler(Looper.getMainLooper());
        executor = Executors.newSingleThreadExecutor();
        hbExecutor = Executors.newSingleThreadExecutor();
        // Warm the selected shell backend off-thread so the first req does
        // not pay spawn/bind latency.
        Backends.shizuku().init(this);
        Backends.Backend backend = Backends.current(store);
        LogBus.backendInfo = backend.status();
        new Thread(backend::warmUp, "calpipe-shell-warmup").start();
        startForeground(2, buildNotification());
        running = true;
        LogBus.daemonState = "running";
        dedicatedCalId = ensureDedicatedCalendar();
        writeReservedSlots();
        observer = new ContentObserver(handler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                LogBus.lastObserverMs = System.currentTimeMillis();
                triggerScan(50);
            }
        };
        getContentResolver().registerContentObserver(
                CalendarContract.Events.CONTENT_URI, true, observer);
        publishPollInterval();
        handler.post(poller);
        handler.postDelayed(hbTicker, HB_MS);
        LogBus.log("daemon v" + VERSION + " started, dedicatedCal=" + dedicatedCalId
                + ", secret=" + (store.secret().isEmpty() ? "NOT SET (reqs ignored)"
                        : "set"));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_SCAN_NOW.equals(intent.getAction())) {
            startForeground(2, buildNotification());
            LogBus.log("manual scan trigger");
            triggerScan(0);
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        LogBus.daemonState = "stopped";
        handler.removeCallbacks(poller);
        handler.removeCallbacks(hbTicker);
        LogBus.scanIntervalMs = 0;
        if (observer != null)
            getContentResolver().unregisterContentObserver(observer);
        if (executor != null) executor.shutdownNow();
        if (hbExecutor != null) hbExecutor.shutdownNow();
        Backends.root().shutdown(); // kill switch drops both backends
        Backends.shizuku().shutdown();
        LogBus.log("daemon stopped");
        super.onDestroy();
    }

    private Notification buildNotification() {
        NotificationChannel ch = new NotificationChannel(
                "calpipe-daemon", "calpipe daemon", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "calpipe-daemon")
                .setContentTitle("calpipe daemon")
                .setContentText("shell over calendar; tap to manage")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    // --- dedicated calendar ------------------------------------------------
    private long ensureDedicatedCalendar() {
        long existing = findCalendarByName("calpipe");
        if (existing > 0) {
            LogBus.log("reusing calpipe calendar id=" + existing);
            return existing;
        }
        try {
            Uri uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
                    .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                    .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, "calpipe")
                    .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE,
                            CalendarContract.ACCOUNT_TYPE_LOCAL)
                    .build();
            ContentValues v = new ContentValues();
            v.put(CalendarContract.Calendars.NAME, "calpipe");
            v.put(CalendarContract.Calendars.ACCOUNT_NAME, "calpipe");
            v.put(CalendarContract.Calendars.ACCOUNT_TYPE,
                    CalendarContract.ACCOUNT_TYPE_LOCAL);
            v.put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, "calpipe");
            v.put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF2E7D32);
            v.put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                    CalendarContract.Calendars.CAL_ACCESS_OWNER);
            v.put(CalendarContract.Calendars.OWNER_ACCOUNT, "calpipe");
            // Visible=1: events are 2099 all-day so they never pollute views,
            // and hidden calendars may be skipped by agent-side search.
            // Owner can hide it in the calendar app.
            v.put(CalendarContract.Calendars.VISIBLE, 1);
            v.put(CalendarContract.Calendars.SYNC_EVENTS, 1);
            Uri out = getContentResolver().insert(uri, v);
            if (out != null) {
                long id = ContentUris.parseId(out);
                LogBus.log("created calpipe calendar id=" + id + " (local account)");
                return id;
            }
            LogBus.log("calpipe calendar insert returned null; falling back");
        } catch (Exception e) {
            LogBus.log("calpipe calendar create FAILED (" + e + "); falling back");
        }
        long local = findCalendarByType(CalendarContract.ACCOUNT_TYPE_LOCAL);
        if (local > 0) {
            LogBus.log("fallback: using local calendar id=" + local
                    + " for reserved slots");
            return local;
        }
        long any = firstCalendar();
        LogBus.log("fallback: using first calendar id=" + any + " for reserved slots");
        return any;
    }

    private long queryCalendarId(String selection, String[] args) {
        try (Cursor c = getContentResolver().query(
                CalendarContract.Calendars.CONTENT_URI,
                new String[]{CalendarContract.Calendars._ID},
                selection, args, CalendarContract.Calendars._ID + " ASC")) {
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (Exception e) {
            LogBus.log("calendar query failed: " + e);
        }
        return -1;
    }

    private long findCalendarByName(String name) {
        return queryCalendarId(
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME + "=?",
                new String[]{name});
    }

    private long findCalendarByType(String type) {
        return queryCalendarId(CalendarContract.Calendars.ACCOUNT_TYPE + "=?",
                new String[]{type});
    }

    private long firstCalendar() { return queryCalendarId(null, null); }

    // --- event writing -------------------------------------------------------
    private long writeEvent(long calId, String title, String description) {
        ContentValues v = new ContentValues();
        v.put(CalendarContract.Events.CALENDAR_ID, calId);
        v.put(CalendarContract.Events.TITLE, title);
        v.put(CalendarContract.Events.DESCRIPTION, description);
        v.put(CalendarContract.Events.DTSTART, ALL_DAY_2099_UTC);
        v.put(CalendarContract.Events.DTEND, ALL_DAY_2099_UTC + 86400000L);
        v.put(CalendarContract.Events.ALL_DAY, 1);
        v.put(CalendarContract.Events.EVENT_TIMEZONE, "UTC");
        v.put(CalendarContract.Events.AVAILABILITY,
                CalendarContract.Events.AVAILABILITY_FREE);
        v.put(CalendarContract.Events.HAS_ALARM, 0);
        Uri out = getContentResolver().insert(CalendarContract.Events.CONTENT_URI, v);
        return out == null ? -1 : ContentUris.parseId(out);
    }

    private boolean eventTitleExists(String title) {
        try (Cursor c = getContentResolver().query(
                CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID},
                CalendarContract.Events.TITLE + "=?", new String[]{title}, null)) {
            return c != null && c.moveToFirst();
        } catch (Exception e) {
            return false;
        }
    }

    private void upsertReserved(String title, String description) {
        if (dedicatedCalId <= 0) return;
        List<Long> ids = new ArrayList<>();
        try (Cursor c = getContentResolver().query(
                CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID},
                CalendarContract.Events.TITLE + "=? AND "
                        + CalendarContract.Events.CALENDAR_ID + "=?",
                new String[]{title, String.valueOf(dedicatedCalId)}, null)) {
            while (c != null && c.moveToNext()) ids.add(c.getLong(0));
        } catch (Exception e) {
            LogBus.log("reserved query failed: " + e);
        }
        if (ids.isEmpty()) {
            writeEvent(dedicatedCalId, title, description);
        } else {
            ContentValues v = new ContentValues();
            v.put(CalendarContract.Events.DESCRIPTION, description);
            getContentResolver().update(
                    ContentUris.withAppendedId(
                            CalendarContract.Events.CONTENT_URI, ids.get(0)),
                    v, null, null);
            for (int i = 1; i < ids.size(); i++)
                getContentResolver().delete(
                        ContentUris.withAppendedId(
                                CalendarContract.Events.CONTENT_URI, ids.get(i)),
                        null, null);
        }
    }

    private void writeReservedSlots() {
        if (hbExecutor == null || !hbPending.compareAndSet(false, true)) return;
        hbExecutor.execute(() -> {
            try {
                String secret = store.secret();
                JSONObject cap = new JSONObject();
                cap.put("v", 1);
                cap.put("seq", store.nextSeq());
                cap.put("daemon", "calpipe-daemon");
                cap.put("version", VERSION);
                cap.put("protocol", 1);
                cap.put("secret_set", !secret.isEmpty());
                Backends.Backend backend = Backends.current(store);
                LogBus.backendInfo = backend.status();
                JSONObject shell = new JSONObject();
                shell.put("name", "shell");
                shell.put("backend", backend.name());
                shell.put("uid", backend.uid());
                shell.put("root", backend.uid() == 0);
                shell.put("timeout_default", 30);
                shell.put("timeout_max", 300);
                JSONObject schema = new JSONObject();
                schema.put("type", "object");
                JSONObject props = new JSONObject();
                props.put("cmd", new JSONObject().put("type", "string"));
                props.put("timeout", new JSONObject().put("type", "integer"));
                schema.put("properties", props);
                schema.put("required", new JSONArray().put("cmd"));
                shell.put("args_schema", schema);
                cap.put("tools", new JSONArray().put(shell));
                upsertReserved("calpipe/1 cap phone",
                        Protocol.signToDescription(cap, secret));

                JSONObject hb = new JSONObject();
                hb.put("v", 1);
                hb.put("seq", store.nextSeq());
                hb.put("version", VERSION);
                hb.put("battery", batteryPercent());
                hb.put("last_executed_id", store.lastExecutedId());
                hb.put("ts", System.currentTimeMillis() / 1000);
                hb.put("poll_interval_s", POLL_MS / 1000);
                hb.put("secret_set", !secret.isEmpty());
                hb.put("backend", backend.name());
                hb.put("uid", backend.uid());
                LogBus.lastHbMs = System.currentTimeMillis();
                upsertReserved("calpipe/1 hb phone",
                        Protocol.signToDescription(hb, secret));
            } catch (Exception e) {
                LogBus.log("reserved slots write failed: " + e);
            } finally {
                hbPending.set(false);
            }
        });
    }

    private int batteryPercent() {
        try {
            Intent i = registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) return -1;
            int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            return level < 0 ? -1 : level * 100 / scale;
        } catch (Exception e) {
            return -1;
        }
    }

    // --- req scanning / execution ---------------------------------------------
    private static final class ReqEvent {
        long eventId, calId;
        String id, description;
    }

    /** One scan pass. Returns true if any req was acted on (executed or
     *  result rewritten); already-done/ignored reqs count as empty so a
     *  lingering req event does not pin the interval at 1s. */
    private boolean doScan() {
            long scanT0 = System.currentTimeMillis();
            List<ReqEvent> reqs = new ArrayList<>();
            try (Cursor c = getContentResolver().query(
                    CalendarContract.Events.CONTENT_URI,
                    new String[]{CalendarContract.Events._ID,
                            CalendarContract.Events.CALENDAR_ID,
                            CalendarContract.Events.TITLE,
                            CalendarContract.Events.DESCRIPTION},
                    CalendarContract.Events.TITLE + " LIKE ?",
                    new String[]{"calpipe/1 req %"}, null)) {
                while (c != null && c.moveToNext()) {
                    Matcher m = Protocol.matchTitle(c.getString(2));
                    if (m == null || !"req".equals(m.group(1))) continue;
                    ReqEvent r = new ReqEvent();
                    r.eventId = c.getLong(0);
                    r.calId = c.getLong(1);
                    r.id = m.group(2);
                    r.description = c.getString(3);
                    reqs.add(r);
                }
            } catch (Exception e) {
                LogBus.log("scan failed: " + e);
                return false;
            }
            long scanMs = System.currentTimeMillis() - scanT0;
            if (!reqs.isEmpty())
                LogBus.log("scan query " + scanMs + "ms found " + reqs.size()
                        + " req");
            boolean acted = false;
            for (ReqEvent r : reqs) acted |= handleReq(r, scanMs);
            return acted;
    }

    private boolean handleReq(ReqEvent r, long scanMs) {
        long reqT0 = System.currentTimeMillis();
        String secret = store.secret();
        if (secret.isEmpty()) {
            if (!noSecretLogged) {
                LogBus.log("req " + r.id + " seen but no secret set; ignoring reqs");
                noSecretLogged = true;
            }
            return false;
        }
        noSecretLogged = false;
        JSONObject env;
        long verifyT0 = System.currentTimeMillis();
        try {
            env = new JSONObject(r.description == null ? "" : r.description);
        } catch (Exception e) {
            if (badMacLogged.add(r.eventId))
                LogBus.log("req " + r.id + " description not JSON; ignoring");
            return false;
        }
        if (env.optInt("v", 0) != 1 || !Protocol.verify(env, secret)) {
            // No res for bad MAC: no oracle for injectors (PROTOCOL.md s6).
            if (badMacLogged.add(r.eventId))
                LogBus.log("req " + r.id + " bad MAC/version; ignoring");
            return false;
        }
        long verifyMs = System.currentTimeMillis() - verifyT0;
        long nowSec = System.currentTimeMillis() / 1000;
        long notBefore = env.optLong("not_before", 0);
        if (notBefore > nowSec) return false; // future-scheduled; later scan picks it up

        synchronized (inFlight) {
            if (inFlight.contains(r.id)) return false;
        }
        JSONObject rec = store.executedRecord(r.id);
        if (rec != null && rec.optBoolean("done")) {
            if (rec.optLong("req_event_id") == r.eventId) {
                // Same req event still present; res already written unless the
                // agent deleted res but not req. Rewrite only if res missing.
                if (!eventTitleExists("calpipe/1 res " + r.id)
                        && !anyChunkExists(r.id)) {
                    writeAckAndRes(r, rec.optString("status", "ok"),
                            rec.optString("body", ""));
                }
                return false;
            }
            // Duplicate req (new event, same id): rewrite stored result,
            // never re-execute.
            LogBus.log("duplicate req " + r.id + "; rewriting stored result");
            writeAckAndRes(r, rec.optString("status", "ok"),
                    rec.optString("body", ""));
            store.putRecord(r.id, rec.optString("status", "ok"),
                    rec.optString("body", ""), r.eventId, true);
            return true;
        }
        if (rec != null && !rec.optBoolean("done")) {
            // Crashed mid-execution previously: definitive error, no retry.
            String body = "exec_error:interrupted";
            writeAckAndRes(r, "error", body);
            store.putRecord(r.id, "error", body, r.eventId, true);
            return true;
        }

        synchronized (inFlight) { inFlight.add(r.id); }
        try {
            long exp = env.optLong("exp", 0);
            if (exp > 0 && nowSec > exp) {
                logTiming(r, scanMs, verifyMs, 0, 0,
                        finish(r, "error", "expired"), reqT0);
                return true;
            }
            String tool = env.optString("tool", "");
            if (!"shell".equals(tool)) {
                logTiming(r, scanMs, verifyMs, 0, 0,
                        finish(r, "error", "unknown_tool"), reqT0);
                writeReservedSlots(); // self-heal stale cap view
                return true;
            }
            JSONObject args = env.optJSONObject("args");
            String cmd = args == null ? "" : args.optString("cmd", "");
            if (cmd.isEmpty()) {
                logTiming(r, scanMs, verifyMs, 0, 0,
                        finish(r, "error", "bad_args"), reqT0);
                return true;
            }
            int timeout = args.optInt("timeout", 30);
            if (timeout <= 0) timeout = 30;
            if (timeout > 300) timeout = 300;

            // Persist in-progress before ack: crash => ack-without-res is
            // detectable and never blindly re-executed.
            store.putRecord(r.id, "running", "", r.eventId, false);
            long ackT0 = System.currentTimeMillis();
            writeAck(r, false); // fresh req: ack cannot exist yet, skip query
            long ackMs = System.currentTimeMillis() - ackT0;
            LogBus.log("exec " + r.id + " shell timeout=" + timeout + "s cmd="
                    + (cmd.length() > 120 ? cmd.substring(0, 120) + "..." : cmd));
            Shell.Result res = Backends.current(store).run(cmd, timeout);
            if (res.timedOut) {
                LogBus.logCmd(new LogBus.CmdEntry(r.id, store.backend(), cmd,
                        "timeout", res.exit, res.durationMs,
                        res.stdout, res.stderr, res.truncated));
                LogBus.log("exec " + r.id + " TIMEOUT after " + timeout + "s");
                logTiming(r, scanMs, verifyMs, ackMs, res.durationMs,
                        finish(r, "error", "timeout"), reqT0);
                return true;
            }
            JSONObject body = new JSONObject();
            body.put("exit", res.exit);
            body.put("stdout", res.stdout);
            body.put("stderr", res.stderr);
            body.put("truncated", res.truncated);
            body.put("duration_ms", res.durationMs);
            LogBus.logCmd(new LogBus.CmdEntry(r.id, store.backend(), cmd,
                    "ok", res.exit, res.durationMs,
                    res.stdout, res.stderr, res.truncated));
            lastExecInfo = r.id + " exit=" + res.exit + " " + res.durationMs + "ms";
            LogBus.log("exec " + r.id + " done exit=" + res.exit
                    + " " + res.durationMs + "ms"
                    + (res.truncated ? " truncated" : ""));
            logTiming(r, scanMs, verifyMs, ackMs, res.durationMs,
                    finish(r, "ok", body.toString()), reqT0);
        } catch (Exception e) {
            LogBus.log("handleReq " + r.id + " failed: " + e);
            try { finish(r, "error", "exec_error:" + e.getMessage()); }
            catch (Exception ignored) {}
        } finally {
            synchronized (inFlight) { inFlight.remove(r.id); }
        }
        return true;
    }

    private boolean anyChunkExists(String id) {
        try (Cursor c = getContentResolver().query(
                CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID},
                CalendarContract.Events.TITLE + " LIKE ?",
                new String[]{"calpipe/1 res " + id + " %"}, null)) {
            return c != null && c.moveToFirst();
        } catch (Exception e) {
            return false;
        }
    }

    private void writeAck(ReqEvent r) { writeAck(r, true); }

    private void writeAck(ReqEvent r, boolean checkExists) {
        if (checkExists && eventTitleExists("calpipe/1 ack " + r.id)) return;
        try {
            JSONObject env = new JSONObject();
            env.put("v", 1);
            env.put("seq", store.nextSeq());
            writeEvent(r.calId, "calpipe/1 ack " + r.id,
                    Protocol.signToDescription(env, store.secret()));
        } catch (Exception e) {
            LogBus.log("ack write failed: " + e);
        }
    }

    private void writeAckAndRes(ReqEvent r, String status, String body) {
        writeAck(r);
        List<Protocol.Event> events = Protocol.makeResEvents(r.id,
                body.getBytes(StandardCharsets.UTF_8), store.secret(),
                store.nextSeq(), status);
        for (Protocol.Event e : events) writeEvent(r.calId, e.title, e.description);
    }

    /** Persist result, write ack+res, then refresh hb asynchronously on
     *  hbExecutor (never blocks the res path). Returns ack+res write ms. */
    private long finish(ReqEvent r, String status, String body) {
        store.putRecord(r.id, status, body, r.eventId, true);
        long t0 = System.currentTimeMillis();
        writeAckAndRes(r, status, body);
        long resMs = System.currentTimeMillis() - t0;
        lastExecInfo = r.id + " " + status;
        writeReservedSlots();
        return resMs;
    }

    private void logTiming(ReqEvent r, long scanMs, long verifyMs,
                           long ackMs, long execMs, long resMs, long reqT0) {
        LogBus.log("timing " + r.id + " scan=" + scanMs + "ms verify="
                + verifyMs + "ms ack=" + ackMs + "ms exec=" + execMs
                + "ms res=" + resMs + "ms total="
                + (System.currentTimeMillis() - reqT0) + "ms");
    }
}
