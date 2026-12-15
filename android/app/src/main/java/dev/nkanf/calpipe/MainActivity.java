package dev.nkanf.calpipe;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.security.SecureRandom;

/**
 * calpipe 2.0 control panel. Three pages (status / log / settings)
 * behind a bottom tab bar. No demo probes; the daemon is the product.
 */
public class MainActivity extends Activity implements LogBus.Listener {
    private Store store;
    private FrameLayout pages;
    private View[] pageViews = new View[3];
    private TextView[] tabViews = new TextView[3];
    private int currentPage = 0;

    // status page widgets
    private TextView statusHeadline, statusBackend, statusMeta, statusLastExec;
    private View statusDot;
    private LinearLayout startStopRow;
    // log page
    private TextView logView;
    private ScrollView logScroll;
    // settings page
    private EditText secretInput;
    private TextView backendRootBtn, backendShizukuBtn, shizukuStatus;
    private TextView overlayToggle, batteryStatus, permStatus;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            refreshStatus();
            uiHandler.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new Store(this);
        Backends.shizuku().init(this);
        buildUi();
        LogBus.addListener(this);
        for (String line : LogBus.snapshot()) appendLine(line);
        LogBus.log("calpipe v" + DaemonService.VERSION + " panel");
        if (!hasCalPerm() || !hasWritePerm()) requestCalPerms();
        showPage(0);
        refreshStatus();
        uiHandler.post(ticker);
    }

    @Override protected void onDestroy() {
        uiHandler.removeCallbacks(ticker);
        LogBus.removeListener(this);
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    // --- layout -------------------------------------------------------------
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.bg(this));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        int hp = Ui.dp(this, 20);
        header.setPadding(hp, Ui.dp(this, 28), hp, Ui.dp(this, 8));
        header.addView(Ui.title(this, "calpipe"));
        TextView sub = new TextView(this);
        sub.setText("shell over calendar · v" + DaemonService.VERSION);
        sub.setTextColor(Ui.muted(this));
        sub.setTextSize(13);
        header.addView(sub);
        root.addView(header);

        pages = new FrameLayout(this);
        pageViews[0] = buildStatusPage();
        pageViews[1] = buildLogPage();
        pageViews[2] = buildSettingsPage();
        for (View p : pageViews) pages.addView(p);
        root.addView(pages, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(buildTabBar());
        setContentView(root);
    }

    private View buildTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Ui.card(this));
        bar.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 10));
        String[] names = {"Status", "Log", "Settings"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setGravity(Gravity.CENTER);
            t.setTextSize(14);
            t.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
            t.setOnClickListener(v -> showPage(idx));
            tabViews[i] = t;
            bar.addView(t, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        return bar;
    }

    private void showPage(int idx) {
        currentPage = idx;
        for (int i = 0; i < 3; i++) {
            pageViews[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            tabViews[i].setTextColor(i == idx ? Ui.accent(this) : Ui.muted(this));
            tabViews[i].setTypeface(null, i == idx
                    ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
        }
        if (idx == 1) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        refreshStatus();
    }

    private ScrollView pageScroll(LinearLayout content) {
        ScrollView s = new ScrollView(this);
        int p = Ui.dp(this, 16);
        content.setPadding(p, Ui.dp(this, 8), p, p);
        s.addView(content);
        return s;
    }

    private View buildStatusPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout card = Ui.cardLayout(this);
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = Ui.dot(this, Ui.muted(this), 14);
        headRow.addView(statusDot);
        statusHeadline = new TextView(this);
        statusHeadline.setTextSize(20);
        statusHeadline.setTextColor(Ui.text(this));
        statusHeadline.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(Ui.dp(this, 10), 0, 0, 0);
        headRow.addView(statusHeadline, hlp);
        card.addView(headRow);
        statusBackend = Ui.value(this, "");
        statusBackend.setPadding(0, Ui.dp(this, 8), 0, 0);
        card.addView(statusBackend);
        statusMeta = new TextView(this);
        statusMeta.setTextColor(Ui.muted(this));
        statusMeta.setTextSize(13);
        statusMeta.setPadding(0, Ui.dp(this, 6), 0, 0);
        card.addView(statusMeta);
        col.addView(card);

        LinearLayout execCard = Ui.cardLayout(this);
        execCard.addView(Ui.label(this, "Last execution"));
        statusLastExec = Ui.value(this, "none yet");
        statusLastExec.setPadding(0, Ui.dp(this, 6), 0, 0);
        execCard.addView(statusLastExec);
        col.addView(execCard);

        startStopRow = new LinearLayout(this);
        startStopRow.setOrientation(LinearLayout.VERTICAL);
        col.addView(startStopRow);

        col.addView(Ui.row(this,
                Ui.ghost(this, "Scan now", v -> scanNow()),
                Ui.ghost(this, "Overlay", v -> toggleOverlay())));
        return pageScroll(col);
    }

    private View buildLogPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Ui.row(this,
                Ui.ghost(this, "Copy log", v ->
                        copyText(String.join("\n", LogBus.snapshot()))),
                Ui.ghost(this, "Clear", v -> {
                    LogBus.clear();
                    logView.setText("");
                })));
        LinearLayout card = Ui.cardLayout(this);
        logView = new TextView(this);
        logView.setTextSize(11.5f);
        logView.setTextColor(Ui.text(this));
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        card.addView(logView);
        col.addView(card);
        ScrollView s = pageScroll(col);
        logScroll = s;
        return s;
    }

    private View buildSettingsPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Backend
        LinearLayout backendCard = Ui.cardLayout(this);
        backendCard.addView(Ui.label(this, "Shell backend"));
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 6));
        backendRootBtn = segment("Root (uid 0)", v -> setBackend("root"));
        backendShizukuBtn = segment("Shizuku (uid 2000)", v -> setBackend("shizuku"));
        seg.addView(backendRootBtn, segLp());
        seg.addView(backendShizukuBtn, segLp());
        backendCard.addView(seg);
        shizukuStatus = new TextView(this);
        shizukuStatus.setTextSize(13);
        shizukuStatus.setTextColor(Ui.muted(this));
        backendCard.addView(shizukuStatus);
        backendCard.addView(Ui.row(this,
                Ui.ghost(this, "Request Shizuku permission", v -> {
                    Backends.shizuku().requestPermission();
                    refreshStatus();
                })));
        col.addView(backendCard);

        // Secret
        LinearLayout secretCard = Ui.cardLayout(this);
        secretCard.addView(Ui.label(this, "Pairing secret"));
        secretInput = new EditText(this);
        secretInput.setHint("paste secret here");
        secretInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secretInput.setTextColor(Ui.text(this));
        secretCard.addView(secretInput);
        secretCard.addView(Ui.row(this,
                Ui.primary(this, "Save pasted", v -> saveSecret()),
                Ui.ghost(this, "Generate + copy", v -> genSecret())));
        secretCard.addView(Ui.row(this,
                Ui.ghost(this, "Clear secret", v -> {
                    store.setSecret("");
                    LogBus.log("secret cleared; daemon will ignore reqs");
                    refreshStatus();
                })));
        col.addView(secretCard);

        // System
        LinearLayout sysCard = Ui.cardLayout(this);
        sysCard.addView(Ui.label(this, "System"));
        overlayToggle = Ui.value(this, "");
        overlayToggle.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        sysCard.addView(overlayToggle);
        sysCard.addView(Ui.row(this,
                Ui.ghost(this, "Toggle overlay ball", v -> toggleOverlay())));
        batteryStatus = Ui.value(this, "");
        batteryStatus.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        sysCard.addView(batteryStatus);
        sysCard.addView(Ui.row(this,
                Ui.ghost(this, "Battery exemption", v -> requestBatteryExemption())));
        permStatus = Ui.value(this, "");
        permStatus.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        sysCard.addView(permStatus);
        sysCard.addView(Ui.row(this,
                Ui.ghost(this, "App settings", v -> startActivity(
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName()))))));
        col.addView(sysCard);
        return pageScroll(col);
    }

    private LinearLayout.LayoutParams segLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        return lp;
    }

    private TextView segment(String text, View.OnClickListener cb) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(14);
        t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        t.setOnClickListener(cb);
        return t;
    }

    private void paintSegment(TextView t, boolean selected) {
        t.setBackground(Ui.rounded(this,
                selected ? Ui.accent(this) : Ui.bg(this), 12));
        t.setTextColor(selected ? 0xFFFFFFFF : Ui.muted(this));
    }

    // --- actions --------------------------------------------------------------
    private void setBackend(String b) {
        if (b.equals(store.backend())) return;
        store.setBackend(b);
        LogBus.log("backend switched to " + b
                + (DaemonService.running ? "; restart daemon to apply warmup" : ""));
        if (DaemonService.running) {
            // Apply immediately: warm the new backend, cap/hb rewrite on
            // next reserved-slot write; force one via scan trigger path.
            Backends.current(store).warmUp();
            scanNow();
        }
        refreshStatus();
    }

    private void startDaemon() {
        if (!hasCalPerm() || !hasWritePerm()) {
            LogBus.log("calendar permission missing; requesting");
            requestCalPerms();
            return;
        }
        store.setEnabled(true);
        startForegroundService(new Intent(this, DaemonService.class));
        LogBus.log("daemon start requested");
        refreshStatus();
    }

    private void stopDaemon() {
        store.setEnabled(false);
        stopService(new Intent(this, DaemonService.class));
        LogBus.log("daemon stop requested (kill switch)");
        refreshStatus();
    }

    private void scanNow() {
        if (!DaemonService.running) {
            LogBus.log("scan now: daemon not running");
            return;
        }
        startForegroundService(new Intent(this, DaemonService.class)
                .setAction(DaemonService.ACTION_SCAN_NOW));
        LogBus.log("manual scan requested");
    }

    private void toggleOverlay() {
        if (store.overlayEnabled()) {
            store.setOverlayEnabled(false);
            stopService(new Intent(this, OverlayService.class));
        } else {
            if (!Settings.canDrawOverlays(this)) {
                LogBus.log("overlay permission missing; opening settings");
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                return;
            }
            store.setOverlayEnabled(true);
            startForegroundService(new Intent(this, OverlayService.class));
        }
        refreshStatus();
    }

    private void saveSecret() {
        String s = secretInput.getText().toString().trim();
        if (s.isEmpty()) { LogBus.log("secret input empty"); return; }
        store.setSecret(s);
        secretInput.setText("");
        LogBus.log("secret saved (" + s.length() + " chars)");
        refreshStatus();
    }

    private void genSecret() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        String s = Base64.encodeToString(b, Base64.NO_WRAP);
        store.setSecret(s);
        copyText(s);
        LogBus.log("new secret generated, saved, copied to clipboard. "
                + "Paste it into agent secret store (not chat). "
                + "Old secret is now invalid.");
        refreshStatus();
    }

    private void requestBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            LogBus.log("battery exemption already granted");
            return;
        }
        try {
            startActivity(new Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            LogBus.log("battery exemption intent failed: " + e);
            startActivity(new Intent(
                    Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    // --- status -----------------------------------------------------------------
    private void refreshStatus() {
        if (statusHeadline == null) return;
        boolean running = DaemonService.running;
        boolean executing = LogBus.executing;
        statusHeadline.setText(running
                ? (executing ? "Executing" : "Running") : "Stopped");
        int dotColor = !running ? Ui.muted(this)
                : executing ? Ui.warn(this) : Ui.accent(this);
        android.graphics.drawable.GradientDrawable g =
                new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(dotColor);
        statusDot.setBackground(g);

        Backends.Backend backend = Backends.current(store);
        statusBackend.setText("Backend: " + backend.status());
        long hbAge = LogBus.lastHbMs == 0 ? -1
                : (System.currentTimeMillis() - LogBus.lastHbMs) / 1000;
        statusMeta.setText(
                "secret " + (store.secret().isEmpty() ? "NOT SET" : "set")
                + " · scan " + (running ? "2s + observer" : "off")
                + " · battery " + batteryPercent() + "%\n"
                + "heartbeat " + (hbAge < 0 ? "not written yet"
                        : hbAge + "s ago")
                + " · calendar perm "
                + (hasCalPerm() && hasWritePerm() ? "granted" : "MISSING"));
        statusLastExec.setText(DaemonService.lastExecInfo);

        // Start/stop button reflects state.
        startStopRow.removeAllViews();
        if (running) {
            startStopRow.addView(Ui.row(this,
                    Ui.dangerBtn(this, "Stop daemon (kill switch)",
                            v -> stopDaemon())));
        } else {
            startStopRow.addView(Ui.row(this,
                    Ui.primary(this, "Start daemon", v -> startDaemon())));
        }

        // Settings page state.
        paintSegment(backendRootBtn, "root".equals(store.backend()));
        paintSegment(backendShizukuBtn, "shizuku".equals(store.backend()));
        shizukuStatus.setText(Backends.shizuku().status());
        overlayToggle.setText("Overlay ball: "
                + (store.overlayEnabled() ? "on" : "off")
                + " (permission " + (Settings.canDrawOverlays(this)
                        ? "granted" : "missing") + ")");
        PowerManager pm = getSystemService(PowerManager.class);
        boolean exempt = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        batteryStatus.setText("Battery exemption: " + (exempt ? "yes" : "NO"));
        permStatus.setText("Calendar permission: "
                + (hasCalPerm() && hasWritePerm() ? "granted" : "MISSING"));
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

    // --- log / misc ---------------------------------------------------------------
    @Override public void onLog(String line) {
        runOnUiThread(() -> { appendLine(line); refreshStatus(); });
    }

    private void appendLine(String line) {
        if (logView == null) return;
        logView.append(line + "\n");
        if (currentPage == 1)
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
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

    private boolean hasWritePerm() {
        return checkSelfPermission(Manifest.permission.WRITE_CALENDAR)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestCalPerms() {
        requestPermissions(new String[]{
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR,
                Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms,
                                                     int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        for (int i = 0; i < perms.length; i++)
            LogBus.log("perm " + perms[i] + "="
                    + (results[i] == PackageManager.PERMISSION_GRANTED
                       ? "GRANTED" : "DENIED"));
        refreshStatus();
    }
}
