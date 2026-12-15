package dev.nkanf.calpipe;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.security.SecureRandom;

/**
 * calpipe daemon v1 control panel: daemon status, secret pairing
 * (generate/copy or paste), kill switch, overlay, battery exemption.
 * A few demo probes remain at the bottom.
 */
public class MainActivity extends Activity implements LogBus.Listener {
    private TextView logView;
    private TextView statusView;
    private ScrollView scroll;
    private EditText secretInput;
    private Store store;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable statusTicker = new Runnable() {
        @Override public void run() {
            refreshStatus();
            uiHandler.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new Store(this);
        buildUi();
        LogBus.addListener(this);
        for (String line : LogBus.snapshot()) appendLine(line);
        LogBus.log("calpipe daemon v" + DaemonService.VERSION + " panel");
        if (!hasCalPerm()) requestCalPerms();
        refreshStatus();
        uiHandler.post(statusTicker);
    }

    @Override protected void onDestroy() {
        uiHandler.removeCallbacks(statusTicker);
        LogBus.removeListener(this);
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshStatus();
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
        title.setText("calpipe daemon v" + DaemonService.VERSION);
        title.setTextSize(18);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setTextSize(13);
        root.addView(statusView);

        btn(root, "Start daemon", v -> startDaemon());
        btn(root, "Stop daemon (kill switch)", v -> stopDaemon());
        btn(root, "Scan now (reset backoff)", v -> scanNow());

        secretInput = new EditText(this);
        secretInput.setHint("paste secret here");
        secretInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(secretInput);
        btn(root, "Save pasted secret", v -> {
            String s = secretInput.getText().toString().trim();
            if (s.isEmpty()) { LogBus.log("secret input empty"); return; }
            store.setSecret(s);
            secretInput.setText("");
            LogBus.log("secret saved (" + s.length() + " chars)");
            refreshStatus();
        });
        btn(root, "Generate secret + copy (paste to agent side)", v -> genSecret());
        btn(root, "Clear secret", v -> {
            store.setSecret("");
            LogBus.log("secret cleared; daemon will ignore reqs");
            refreshStatus();
        });

        btn(root, "Start overlay", v -> startOverlay());
        btn(root, "Stop overlay", v ->
                stopService(new Intent(this, OverlayService.class)));
        btn(root, "Battery optimization exemption", v -> requestBatteryExemption());
        btn(root, "Open app settings (permissions)", v -> startActivity(
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()))));
        btn(root, "Copy log", v -> copyText(String.join("\n", LogBus.snapshot())));

        // leftover demo probes
        btn(root, "Probe: su -c id", v -> runSu("id"));
        btn(root, "Probe: delete calpipe-probe-* events", v -> deleteProbes());

        scroll = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTextIsSelectable(true);
        scroll.addView(logView);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private void refreshStatus() {
        if (statusView == null) return;
        PowerManager pm = getSystemService(PowerManager.class);
        boolean exempt = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        statusView.setText(
                "daemon: " + (DaemonService.running ? "RUNNING" : "stopped")
                + " (enabled=" + store.enabled() + ")\n"
                + "secret: " + (store.secret().isEmpty() ? "NOT SET" : "set")
                + "  calendar perm: " + (hasCalPerm() && hasWritePerm()
                        ? "granted" : "MISSING") + "\n"
                + "battery exemption: " + (exempt ? "yes" : "NO")
                + "  overlay perm: " + (Settings.canDrawOverlays(this)
                        ? "yes" : "no") + "\n"
                + "scan interval: " + (DaemonService.running
                        ? DaemonService.currentPollMs / 1000 + "s (backoff 1-16s)"
                        : "off") + "\n"
                + "last exec: " + DaemonService.lastExecInfo);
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

    private void scanNow() {
        if (!DaemonService.running) {
            LogBus.log("scan now: daemon not running");
            return;
        }
        Intent i = new Intent(this, DaemonService.class)
                .setAction(DaemonService.ACTION_SCAN_NOW);
        startForegroundService(i);
        LogBus.log("manual scan requested");
    }

    private void stopDaemon() {
        store.setEnabled(false);
        stopService(new Intent(this, DaemonService.class));
        LogBus.log("daemon stop requested (kill switch)");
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

    private void startOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            LogBus.log("overlay permission missing; opening settings");
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        startForegroundService(new Intent(this, OverlayService.class));
    }

    private void requestBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            LogBus.log("battery exemption already granted");
            return;
        }
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            LogBus.log("battery exemption intent failed: " + e);
            startActivity(new Intent(
                    Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void runSu(String cmd) {
        new Thread(() -> {
            Shell.Result r = Shell.run(cmd, 30);
            LogBus.log("su [" + cmd + "] exit=" + r.exit + " " + r.durationMs
                    + "ms out:\n" + (r.stdout + r.stderr).trim());
        }).start();
    }

    private void deleteProbes() {
        new Thread(() -> {
            int n = getContentResolver().delete(
                    android.provider.CalendarContract.Events.CONTENT_URI,
                    android.provider.CalendarContract.Events.TITLE + " LIKE ?",
                    new String[]{"calpipe-probe-%"});
            LogBus.log("deleted probe events: " + n);
        }).start();
    }

    @Override public void onLog(String line) {
        runOnUiThread(() -> { appendLine(line); refreshStatus(); });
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
