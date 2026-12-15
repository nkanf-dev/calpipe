package dev.nkanf.calpipe;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * calpipe measurement demo. Not the daemon: every button measures one
 * assumption from PROTOCOL.md / DAEMON.md on the real device.
 */
public class MainActivity extends Activity implements LogBus.Listener {
    private TextView logView;
    private ScrollView scroll;
    private Spinner calendarSpinner;
    private final List<Long> calendarIds = new ArrayList<>();
    private ContentObserver observer;
    private boolean observing = false;
    private String lastSecret = "";

    private static final long ALL_DAY_2099_UTC = 4070908800000L; // 2099-01-01T00:00:00Z

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        buildUi();
        LogBus.addListener(this);
        for (String line : LogBus.snapshot()) appendLine(line);
        requestPermissions(new String[]{
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR,
                Manifest.permission.POST_NOTIFICATIONS}, 1);
        LogBus.log("demo started; grant calendar permission, then list calendars");
    }

    @Override protected void onDestroy() {
        LogBus.removeListener(this);
        if (observing) getContentResolver().unregisterContentObserver(observer);
        super.onDestroy();
    }

    private Button btn(LinearLayout parent, String text, View.OnClickListener cb) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(cb);
        parent.addView(b);
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 48, 32, 32);

        TextView title = new TextView(this);
        title.setText("calpipe demo — measurements");
        title.setTextSize(18);
        root.addView(title);

        calendarSpinner = new Spinner(this);
        root.addView(calendarSpinner);

        btn(root, "1. List calendars", v -> listCalendars());
        btn(root, "2. Probe description sizes 1K/4K/16K/64K/256K", v -> probeSizes());
        btn(root, "3. Probe all-day 2099-01-01 fields", v -> probeAllDay());
        btn(root, "4. Toggle ContentObserver", v -> toggleObserver());
        btn(root, "5a. su -c id", v -> runSu("id"));
        btn(root, "5b. su pm list | grep dm", v ->
                runSu("pm list packages | grep -iE 'dm|regservice|richinfo'"));
        btn(root, "6. Generate secret (copy)", v -> genSecret());
        btn(root, "7. Start overlay (needs permission)", v -> startOverlay());
        btn(root, "8. Delete all probe events", v -> deleteProbes());
        btn(root, "Copy log", v -> copyText(String.join("\n", LogBus.snapshot())));

        scroll = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTextIsSelectable(true);
        scroll.addView(logView);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override public void onLog(String line) {
        runOnUiThread(() -> appendLine(line));
    }

    private void appendLine(String line) {
        logView.append(line + "\n");
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void copyText(String text) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        cm.setPrimaryClip(ClipData.newPlainText("calpipe", text));
        LogBus.log("copied " + text.length() + " chars to clipboard");
    }

    private boolean hasCalPerm() {
        return checkSelfPermission(Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED;
    }

    // 1. Calendars ------------------------------------------------------
    private void listCalendars() {
        if (!hasCalPerm()) { LogBus.log("no calendar permission"); return; }
        String[] proj = {
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.VISIBLE,
                CalendarContract.Calendars.SYNC_EVENTS,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.OWNER_ACCOUNT};
        calendarIds.clear();
        List<String> labels = new ArrayList<>();
        try (Cursor c = getContentResolver().query(
                CalendarContract.Calendars.CONTENT_URI, proj, null, null, null)) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                String line = "cal id=" + id + " name=" + c.getString(1)
                        + " account=" + c.getString(2) + " type=" + c.getString(3)
                        + " visible=" + c.getInt(4) + " sync=" + c.getInt(5)
                        + " access=" + c.getInt(6) + " owner=" + c.getString(7);
                LogBus.log(line);
                calendarIds.add(id);
                labels.add(id + ": " + c.getString(1) + " (" + c.getString(3) + ")");
            }
        }
        calendarSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, labels));
        LogBus.log("calendars listed: " + calendarIds.size()
                + "; pick target in spinner before probes");
    }

    private long selectedCalendar() {
        int pos = calendarSpinner.getSelectedItemPosition();
        return (pos >= 0 && pos < calendarIds.size()) ? calendarIds.get(pos) : -1;
    }

    // 2. Description size probe ----------------------------------------
    private void probeSizes() {
        long cal = selectedCalendar();
        if (cal < 0) { LogBus.log("list calendars first"); return; }
        new Thread(() -> {
            int[] sizes = {1024, 4096, 16384, 65536, 262144};
            for (int n : sizes) {
                StringBuilder sb = new StringBuilder(n);
                for (int i = 0; i < n; i++) sb.append((char) ('a' + (i % 26)));
                String desc = sb.toString();
                ContentValues v = baseEvent(cal, "calpipe-probe-size-" + n);
                v.put(CalendarContract.Events.DESCRIPTION, desc);
                try {
                    Uri uri = getContentResolver().insert(
                            CalendarContract.Events.CONTENT_URI, v);
                    long id = ContentUris.parseId(uri);
                    String back = readDescription(id);
                    LogBus.log("size " + n + ": wrote " + desc.length()
                            + " read " + (back == null ? "null" : back.length())
                            + " hashMatch=" + sha(desc).equals(sha(back == null ? "" : back))
                            + " eventId=" + id);
                } catch (Exception e) {
                    LogBus.log("size " + n + " FAILED: " + e);
                }
            }
            LogBus.log("size probe done");
        }).start();
    }

    private ContentValues baseEvent(long cal, String title) {
        ContentValues v = new ContentValues();
        v.put(CalendarContract.Events.CALENDAR_ID, cal);
        v.put(CalendarContract.Events.TITLE, title);
        v.put(CalendarContract.Events.DTSTART, ALL_DAY_2099_UTC);
        v.put(CalendarContract.Events.DTEND, ALL_DAY_2099_UTC + 86400000L);
        v.put(CalendarContract.Events.ALL_DAY, 1);
        v.put(CalendarContract.Events.EVENT_TIMEZONE, "UTC");
        v.put(CalendarContract.Events.AVAILABILITY,
                CalendarContract.Events.AVAILABILITY_FREE);
        v.put(CalendarContract.Events.HAS_ALARM, 0);
        return v;
    }

    private String readDescription(long eventId) {
        try (Cursor c = getContentResolver().query(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
                new String[]{CalendarContract.Events.DESCRIPTION}, null, null, null)) {
            return (c != null && c.moveToFirst()) ? c.getString(0) : null;
        }
    }

    private static String sha(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString().substring(0, 16);
        } catch (Exception e) { return "?"; }
    }

    // 3. All-day fields --------------------------------------------------
    private void probeAllDay() {
        long cal = selectedCalendar();
        if (cal < 0) { LogBus.log("list calendars first"); return; }
        Uri uri = getContentResolver().insert(CalendarContract.Events.CONTENT_URI,
                baseEvent(cal, "calpipe-probe-allday"));
        long id = ContentUris.parseId(uri);
        String[] proj = {
                CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND,
                CalendarContract.Events.ALL_DAY, CalendarContract.Events.EVENT_TIMEZONE,
                CalendarContract.Events.EVENT_END_TIMEZONE,
                CalendarContract.Events.AVAILABILITY};
        try (Cursor c = getContentResolver().query(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id),
                proj, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                LogBus.log("allday readback id=" + id
                        + " dtstart=" + c.getLong(0) + " dtend=" + c.getLong(1)
                        + " allDay=" + c.getInt(2) + " tz=" + c.getString(3)
                        + " endTz=" + c.getString(4) + " avail=" + c.getInt(5)
                        + " deviceTz=" + java.util.TimeZone.getDefault().getID());
            }
        }
    }

    // 4. ContentObserver -------------------------------------------------
    private void toggleObserver() {
        if (observing) {
            getContentResolver().unregisterContentObserver(observer);
            observing = false;
            LogBus.log("observer OFF");
            return;
        }
        observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                LogBus.lastObserverMs = System.currentTimeMillis();
                LogBus.log("observer onChange self=" + selfChange + " uri=" + uri);
            }
        };
        getContentResolver().registerContentObserver(
                CalendarContract.Events.CONTENT_URI, true, observer);
        observing = true;
        LogBus.log("observer ON; now create an event externally and watch latency");
    }

    // 5. su ---------------------------------------------------------------
    private void runSu(String cmd) {
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                Process p = new ProcessBuilder("su", "-c", cmd)
                        .redirectErrorStream(true).start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) out.append(line).append('\n');
                }
                boolean done = p.waitFor(30, TimeUnit.SECONDS);
                LogBus.log("su [" + cmd + "] exit=" + (done ? p.exitValue() : "timeout")
                        + " " + (System.currentTimeMillis() - t0) + "ms out:\n"
                        + out.toString().trim());
            } catch (Exception e) {
                LogBus.log("su [" + cmd + "] FAILED: " + e);
            }
        }).start();
    }

    // 6. Secret -----------------------------------------------------------
    private void genSecret() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        lastSecret = Base64.encodeToString(b, Base64.NO_WRAP);
        LogBus.log("secret generated (32B base64), copied to clipboard");
        copyText(lastSecret);
    }

    // 7. Overlay ----------------------------------------------------------
    private void startOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            LogBus.log("overlay permission missing; opening settings");
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        startForegroundService(new Intent(this, OverlayService.class));
    }

    // 8. Cleanup ----------------------------------------------------------
    private void deleteProbes() {
        int n = getContentResolver().delete(CalendarContract.Events.CONTENT_URI,
                CalendarContract.Events.TITLE + " LIKE ?", new String[]{"calpipe-probe-%"});
        LogBus.log("deleted probe events: " + n);
    }
}
