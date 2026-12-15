package dev.nkanf.calpipe;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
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
 * calpipe control panel, Material Design 3 (tokens/components in Md3).
 * Small top app bar, three pages behind an MD3 navigation bar
 * (80dp, indicator pill, icon + labelMedium).
 */
public class MainActivity extends Activity implements LogBus.Listener {
    private Store store;
    private Md3.Scheme s;
    private FrameLayout pages;
    private FrameLayout snackbarHost;
    private View[] pageViews = new View[3];
    private LinearLayout[] navItems = new LinearLayout[3];
    private View[] navIndicators = new View[3];
    private Md3.IconView[] navIcons = new Md3.IconView[3];
    private TextView[] navLabels = new TextView[3];
    private int currentPage = 0;

    // status page
    private TextView statusHeadline, statusBackend, statusMeta, statusLastExec;
    private View statusDot;
    private LinearLayout startStopRow;
    // log page
    private TextView logView;
    private ScrollView logScroll;
    // settings page
    private EditText secretInput;
    private TextView segRoot, segShizuku, shizukuStatus;
    private Md3.IconView segRootCheck, segShizukuCheck;
    private Md3.SwitchView overlaySwitch;
    private TextView overlaySub, batterySub, permSub;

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
        s = Md3.scheme(this);
        getWindow().setStatusBarColor(s.surface);
        getWindow().setNavigationBarColor(s.surfaceContainer);
        if (!s.dark) {
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            getWindow().getDecorView().setSystemUiVisibility(flags
                    | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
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
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(s.surface);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(buildTopAppBar());

        pages = new FrameLayout(this);
        pageViews[0] = buildStatusPage();
        pageViews[1] = buildLogPage();
        pageViews[2] = buildSettingsPage();
        for (View p : pageViews) pages.addView(p);
        col.addView(pages, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        col.addView(buildNavBar());
        root.addView(col, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        snackbarHost = new FrameLayout(this);
        root.addView(snackbarHost, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    /** MD3 small top app bar: 64dp, surface, titleLarge. */
    private View buildTopAppBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(s.surface);
        bar.setPadding(Md3.dp(this, 16), Md3.dp(this, 24),
                Md3.dp(this, 16), 0);
        bar.setMinimumHeight(Md3.dp(this, 88)); // 24 status inset + 64 bar
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Md3.text(this, "calpipe",
                Md3.Type.TITLE_LARGE, s.onSurface));
        texts.addView(Md3.text(this,
                "shell over calendar · v" + DaemonService.VERSION,
                Md3.Type.BODY_MEDIUM, s.onSurfaceVariant));
        bar.addView(texts);
        return bar;
    }

    /** MD3 navigation bar: 80dp, surfaceContainer, 64x32 indicator. */
    private View buildNavBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(s.surfaceContainer);
        bar.setPadding(0, Md3.dp(this, 12), 0, Md3.dp(this, 16));
        bar.setMinimumHeight(Md3.dp(this, 80));
        String[] names = {"Status", "Log", "Settings"};
        Md3.Icon[] icons = {Md3.Icon.ACTIVITY, Md3.Icon.LIST,
                Md3.Icon.SETTINGS};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setOnClickListener(v -> showPage(idx));

            FrameLayout indicator = new FrameLayout(this);
            navIndicators[i] = indicator;
            navIcons[i] = new Md3.IconView(this, icons[i], s.onSurfaceVariant);
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                    Md3.dp(this, 24), Md3.dp(this, 24));
            ilp.gravity = Gravity.CENTER;
            indicator.addView(navIcons[i], ilp);
            item.addView(indicator, new LinearLayout.LayoutParams(
                    Md3.dp(this, 64), Md3.dp(this, 32)));

            navLabels[i] = Md3.text(this, names[i],
                    Md3.Type.LABEL_MEDIUM, s.onSurfaceVariant);
            navLabels[i].setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            llp.setMargins(0, Md3.dp(this, 4), 0, 0);
            item.addView(navLabels[i], llp);

            navItems[i] = item;
            bar.addView(item, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        return bar;
    }

    private void showPage(int idx) {
        currentPage = idx;
        for (int i = 0; i < 3; i++) {
            pageViews[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            boolean sel = i == idx;
            navIndicators[i].setBackground(sel
                    ? Md3.shape(this, s.secondaryContainer, 16) : null);
            navIcons[i].setColor(sel
                    ? s.onSecondaryContainer : s.onSurfaceVariant);
            navLabels[i].setTextColor(sel ? s.onSurface : s.onSurfaceVariant);
        }
        if (idx == 1) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        refreshStatus();
    }

    private ScrollView pageScroll(LinearLayout content) {
        ScrollView sc = new ScrollView(this);
        int p = Md3.dp(this, 16);
        content.setPadding(p, Md3.dp(this, 16), p, Md3.dp(this, 24));
        sc.addView(content);
        return sc;
    }

    private TextView sectionLabel(String text) {
        TextView t = Md3.text(this, text, Md3.Type.TITLE_SMALL, s.primary);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Md3.dp(this, 4), 0, 0, Md3.dp(this, 8));
        t.setLayoutParams(lp);
        return t;
    }

    private View buildStatusPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout card = Md3.elevatedCard(this);
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = Md3.dot(this, s.outline, 12);
        headRow.addView(statusDot);
        statusHeadline = Md3.text(this, "", Md3.Type.HEADLINE_SMALL,
                s.onSurface);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.setMarginStart(Md3.dp(this, 12));
        headRow.addView(statusHeadline, hlp);
        card.addView(headRow);
        statusBackend = Md3.text(this, "", Md3.Type.BODY_LARGE, s.onSurface);
        statusBackend.setPadding(0, Md3.dp(this, 12), 0, 0);
        card.addView(statusBackend);
        statusMeta = Md3.text(this, "", Md3.Type.BODY_MEDIUM,
                s.onSurfaceVariant);
        statusMeta.setPadding(0, Md3.dp(this, 4), 0, 0);
        card.addView(statusMeta);
        col.addView(card);

        col.addView(sectionLabel("Last execution"));
        LinearLayout execCard = Md3.filledCard(this);
        statusLastExec = Md3.text(this, "none yet", Md3.Type.BODY_LARGE,
                s.onSurface);
        execCard.addView(statusLastExec);
        col.addView(execCard);

        startStopRow = new LinearLayout(this);
        startStopRow.setOrientation(LinearLayout.VERTICAL);
        col.addView(startStopRow);
        col.addView(spacer(16));
        col.addView(Md3.row(this,
                Md3.tonalButton(this, "Scan now", v -> scanNow()),
                Md3.outlinedButton(this, "Overlay", v -> toggleOverlay())));
        return pageScroll(col);
    }

    private View spacer(int dp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Md3.dp(this, dp)));
        return v;
    }

    private View buildLogPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Md3.row(this,
                Md3.tonalButton(this, "Copy log", v -> {
                    copyText(String.join("\n", LogBus.snapshot()));
                    snackbar("Log copied");
                }),
                Md3.outlinedButton(this, "Clear", v -> {
                    LogBus.clear();
                    logView.setText("");
                })));
        col.addView(spacer(16));
        LinearLayout card = Md3.filledCard(this);
        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setLineSpacing(0, 1.45f);
        logView.setTextColor(s.onSurface);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        card.addView(logView);
        col.addView(card);
        ScrollView sc = pageScroll(col);
        logScroll = sc;
        return sc;
    }

    private View buildSettingsPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Shell backend: MD3 segmented button (single-select).
        col.addView(sectionLabel("Shell backend"));
        LinearLayout backendCard = Md3.filledCard(this);
        backendCard.addView(buildSegmented());
        shizukuStatus = Md3.text(this, "", Md3.Type.BODY_MEDIUM,
                s.onSurfaceVariant);
        shizukuStatus.setPadding(0, Md3.dp(this, 12), 0, Md3.dp(this, 4));
        backendCard.addView(shizukuStatus);
        LinearLayout reqRow = new LinearLayout(this);
        reqRow.setGravity(Gravity.END);
        reqRow.addView(Md3.textButton(this, "Request Shizuku permission",
                v -> {
                    Backends.shizuku().requestPermission();
                    refreshStatus();
                }));
        backendCard.addView(reqRow);
        col.addView(backendCard);

        // Pairing secret: MD3 outlined text field.
        col.addView(sectionLabel("Pairing secret"));
        LinearLayout secretCard = Md3.filledCard(this);
        secretCard.addView(Md3.text(this, "Secret",
                Md3.Type.LABEL_MEDIUM, s.onSurfaceVariant));
        secretInput = new EditText(this);
        secretInput.setHint("Paste secret here");
        secretInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        Md3.applyType(secretInput, Md3.Type.BODY_LARGE);
        secretInput.setTextColor(s.onSurface);
        secretInput.setHintTextColor(s.onSurfaceVariant);
        secretInput.setBackground(Md3.shapeStroke(this, Color.TRANSPARENT,
                s.outline, Md3.SHAPE_XS));
        secretInput.setPadding(Md3.dp(this, 16), Md3.dp(this, 16),
                Md3.dp(this, 16), Md3.dp(this, 16));
        secretInput.setOnFocusChangeListener((v, focused) ->
                secretInput.setBackground(Md3.shapeStroke(this,
                        Color.TRANSPARENT,
                        focused ? s.primary : s.outline, Md3.SHAPE_XS)));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.setMargins(0, Md3.dp(this, 8), 0, Md3.dp(this, 16));
        secretInput.setLayoutParams(ilp);
        secretCard.addView(secretInput);
        secretCard.addView(Md3.row(this,
                Md3.filledButton(this, "Save pasted", v -> saveSecret()),
                Md3.tonalButton(this, "Generate + copy", v -> genSecret())));
        LinearLayout clearRow = new LinearLayout(this);
        clearRow.setGravity(Gravity.END);
        clearRow.addView(Md3.textButton(this, "Clear secret", v -> {
            store.setSecret("");
            LogBus.log("secret cleared; daemon will ignore reqs");
            snackbar("Secret cleared");
            refreshStatus();
        }));
        secretCard.addView(clearRow);
        col.addView(secretCard);

        // System list items.
        col.addView(sectionLabel("System"));
        LinearLayout sysCard = Md3.filledCard(this);
        sysCard.setPadding(0, Md3.dp(this, 8), 0, Md3.dp(this, 8));
        overlaySwitch = new Md3.SwitchView(this);
        overlaySwitch.setOnClickListener(v -> toggleOverlay());
        overlaySub = listItem(sysCard, "Overlay ball", "", overlaySwitch);
        sysCard.addView(insetDivider());
        batterySub = listItem(sysCard, "Battery exemption", "",
                Md3.textButton(this, "Request",
                        v -> requestBatteryExemption()));
        sysCard.addView(insetDivider());
        permSub = listItem(sysCard, "Calendar permission", "",
                Md3.textButton(this, "App settings", v -> startActivity(
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())))));
        col.addView(sysCard);
        return pageScroll(col);
    }

    /** MD3 list item: 16dp side padding, headline + supporting text. */
    private TextView listItem(LinearLayout parent, String headline,
                              String supporting, View trailing) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(Md3.dp(this, 16), Md3.dp(this, 12),
                Md3.dp(this, 16), Md3.dp(this, 12));
        item.setMinimumHeight(Md3.dp(this, 56));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Md3.text(this, headline, Md3.Type.BODY_LARGE,
                s.onSurface));
        TextView sub = Md3.text(this, supporting, Md3.Type.BODY_MEDIUM,
                s.onSurfaceVariant);
        texts.addView(sub);
        item.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (trailing != null) item.addView(trailing);
        parent.addView(item);
        return sub;
    }

    private View insetDivider() {
        View v = new View(this);
        v.setBackgroundColor(s.outlineVariant);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, Md3.dp(this, 1)));
        lp.setMarginStart(Md3.dp(this, 16));
        v.setLayoutParams(lp);
        return v;
    }

    /** MD3 segmented button: outlined container, full shape, check on
     *  the selected segment, secondaryContainer fill. */
    private View buildSegmented() {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(Md3.shapeStroke(this, Color.TRANSPARENT,
                s.outline, 20));
        seg.setMinimumHeight(Md3.dp(this, 40));

        segRootCheck = new Md3.IconView(this, Md3.Icon.CHECK,
                s.onSecondaryContainer);
        segRoot = segmentLabel("Root · uid 0");
        seg.addView(segment(segRootCheck, segRoot, v -> setBackend("root")),
                new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        View div = new View(this);
        div.setBackgroundColor(s.outline);
        seg.addView(div, new LinearLayout.LayoutParams(
                Math.max(1, Md3.dp(this, 1)),
                LinearLayout.LayoutParams.MATCH_PARENT));

        segShizukuCheck = new Md3.IconView(this, Md3.Icon.CHECK,
                s.onSecondaryContainer);
        segShizuku = segmentLabel("Shizuku · uid 2000");
        seg.addView(segment(segShizukuCheck, segShizuku,
                        v -> setBackend("shizuku")),
                new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        return seg;
    }

    private LinearLayout segment(Md3.IconView check, TextView label,
                                 View.OnClickListener cb) {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setGravity(Gravity.CENTER);
        seg.setPadding(Md3.dp(this, 12), Md3.dp(this, 10),
                Md3.dp(this, 12), Md3.dp(this, 10));
        seg.setOnClickListener(cb);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                Md3.dp(this, 18), Md3.dp(this, 18));
        clp.setMarginEnd(Md3.dp(this, 8));
        seg.addView(check, clp);
        seg.addView(label);
        seg.setTag(new View[]{check, label});
        return seg;
    }

    private TextView segmentLabel(String text) {
        return Md3.text(this, text, Md3.Type.LABEL_LARGE, s.onSurface);
    }

    private void paintSegment(View seg, boolean selected, boolean first) {
        int radius = 20;
        GradientDrawable g = new GradientDrawable();
        g.setColor(selected ? s.secondaryContainer : Color.TRANSPARENT);
        float r = Md3.dp(this, radius);
        g.setCornerRadii(first
                ? new float[]{r, r, 0, 0, 0, 0, r, r}
                : new float[]{0, 0, r, r, r, r, 0, 0});
        seg.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(
                        Md3.withAlpha(s.onSurface, 0.12f)), g, g));
        View[] parts = (View[]) seg.getTag();
        parts[0].setVisibility(selected ? View.VISIBLE : View.GONE);
        ((TextView) parts[1]).setTextColor(selected
                ? s.onSecondaryContainer : s.onSurface);
    }

    /** MD3 snackbar: inverseSurface, shape extraSmall, 16dp margin. */
    private void snackbar(String message) {
        snackbarHost.removeAllViews();
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Md3.shape(this, s.inverseSurface, Md3.SHAPE_XS));
        bar.setElevation(Md3.dp(this, 3));
        bar.setPadding(Md3.dp(this, 16), Md3.dp(this, 14),
                Md3.dp(this, 8), Md3.dp(this, 14));
        TextView t = Md3.text(this, message, Md3.Type.BODY_MEDIUM,
                s.inverseOnSurface);
        bar.addView(t, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView dismiss = Md3.text(this, "Dismiss", Md3.Type.LABEL_LARGE,
                s.inversePrimary);
        dismiss.setPadding(Md3.dp(this, 12), Md3.dp(this, 6),
                Md3.dp(this, 12), Md3.dp(this, 6));
        dismiss.setOnClickListener(v -> snackbarHost.removeAllViews());
        bar.addView(dismiss);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM;
        lp.setMargins(Md3.dp(this, 16), 0, Md3.dp(this, 16),
                Md3.dp(this, 96)); // above navigation bar
        snackbarHost.addView(bar, lp);
        uiHandler.postDelayed(() -> snackbarHost.removeView(bar), 4000);
    }

    // --- actions --------------------------------------------------------------
    private void setBackend(String b) {
        if (b.equals(store.backend())) return;
        store.setBackend(b);
        LogBus.log("backend switched to " + b
                + (DaemonService.running ? "; restart daemon to apply warmup" : ""));
        if (DaemonService.running) {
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
            snackbar("Daemon is not running");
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
                refreshStatus();
                return;
            }
            store.setOverlayEnabled(true);
            startForegroundService(new Intent(this, OverlayService.class));
        }
        refreshStatus();
    }

    private void saveSecret() {
        String sec = secretInput.getText().toString().trim();
        if (sec.isEmpty()) { LogBus.log("secret input empty"); return; }
        store.setSecret(sec);
        secretInput.setText("");
        LogBus.log("secret saved (" + sec.length() + " chars)");
        snackbar("Secret saved");
        refreshStatus();
    }

    private void genSecret() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        String sec = Base64.encodeToString(b, Base64.NO_WRAP);
        store.setSecret(sec);
        copyText(sec);
        LogBus.log("new secret generated, saved, copied to clipboard. "
                + "Paste it into agent secret store (not chat). "
                + "Old secret is now invalid.");
        snackbar("New secret generated and copied");
        refreshStatus();
    }

    private void requestBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            LogBus.log("battery exemption already granted");
            snackbar("Battery exemption already granted");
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
        int dotColor = !running ? s.outline
                : executing ? s.tertiary : s.primary;
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(dotColor);
        statusDot.setBackground(g);

        Backends.Backend backend = Backends.current(store);
        statusBackend.setText("Backend: " + backend.status());
        long hbAge = LogBus.lastHbMs == 0 ? -1
                : (System.currentTimeMillis() - LogBus.lastHbMs) / 1000;
        statusMeta.setText(
                "Secret " + (store.secret().isEmpty() ? "NOT SET" : "set")
                + " · scan " + (running ? "2s + observer" : "off")
                + " · battery " + batteryPercent() + "%\n"
                + "Heartbeat " + (hbAge < 0 ? "not written yet"
                        : hbAge + "s ago")
                + " · calendar permission "
                + (hasCalPerm() && hasWritePerm() ? "granted" : "MISSING"));
        statusLastExec.setText(DaemonService.lastExecInfo);

        startStopRow.removeAllViews();
        if (running) {
            startStopRow.addView(Md3.row(this,
                    Md3.errorFilledButton(this, "Stop daemon (kill switch)",
                            v -> stopDaemon())));
        } else {
            startStopRow.addView(Md3.row(this,
                    Md3.filledButton(this, "Start daemon",
                            v -> startDaemon())));
        }

        // Settings page state.
        paintSegment((View) segRoot.getParent(),
                "root".equals(store.backend()), true);
        paintSegment((View) segShizuku.getParent(),
                "shizuku".equals(store.backend()), false);
        shizukuStatus.setText(Backends.shizuku().status());
        if (overlaySwitch.isChecked() != store.overlayEnabled())
            overlaySwitch.setChecked(store.overlayEnabled(), false);
        overlaySub.setText((store.overlayEnabled() ? "On" : "Off")
                + " · permission " + (Settings.canDrawOverlays(this)
                        ? "granted" : "missing"));
        PowerManager pm = getSystemService(PowerManager.class);
        boolean exempt = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        batterySub.setText(exempt ? "Granted" : "Not granted");
        permSub.setText(hasCalPerm() && hasWritePerm()
                ? "Granted" : "MISSING");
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
