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
    // Pages: 0 status, 1 features, 2 log, 3 settings.
    private static final int PAGE_LOG = 2;
    private View[] pageViews = new View[4];
    private LinearLayout[] navItems = new LinearLayout[4];
    private View navIndicator;
    private Md3.IconView[] navIcons = new Md3.IconView[4];
    private TextView[] navLabels = new TextView[4];
    private int currentPage = 0;

    // status page
    private TextView statusHeadline, statusBackend, statusMeta, statusLastExec;
    private View statusDot;
    private LinearLayout startStopRow;
    // log page
    private LinearLayout logContainer;
    private ScrollView logScroll;
    private int logFilter = 0; // 0 all, 1 commands, 2 system
    // guide
    private FrameLayout guideHost;
    private int guideStep = 0;
    // settings page
    private EditText secretInput;
    private Md3.SegmentedView backendSeg, guideBackendSeg, langSeg;
    private TextView shizukuStatus;
    private Md3.SwitchView overlaySwitch;
    private TextView overlaySub, batterySub, permSub, guideSub;
    private android.animation.ValueAnimator dotPulse;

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
        Strings.init(this);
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
        rebuildLog();
        LogBus.log("calpipe v" + DaemonService.VERSION + " panel");
        showPage(0, false);
        if (!store.guideDone()) {
            showGuide(0);
        } else if (!hasCalPerm() || !hasWritePerm()) {
            requestCalPerms();
        }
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
        pageViews[1] = buildFeaturesPage();
        pageViews[2] = buildLogPage();
        pageViews[3] = buildSettingsPage();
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
        guideHost = new FrameLayout(this);
        guideHost.setVisibility(View.GONE);
        root.addView(guideHost, new FrameLayout.LayoutParams(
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
        Logo.LogoView logo = new Logo.LogoView(this,
                s.surface, s.primary, s.onSurface);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                Md3.dp(this, 44), Md3.dp(this, 44));
        logoLp.setMarginEnd(Md3.dp(this, 8));
        bar.addView(logo, logoLp);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Md3.text(this, "calpipe",
                Md3.Type.TITLE_LARGE, s.onSurface));
        texts.addView(Md3.text(this,
                Strings.f("tagline", DaemonService.VERSION),
                Md3.Type.BODY_MEDIUM, s.onSurfaceVariant));
        bar.addView(texts);
        return bar;
    }

    /** MD3 navigation bar: 80dp, surfaceContainer, one 64x32
     *  indicator pill that slides between destinations. */
    private View buildNavBar() {
        FrameLayout bar = new FrameLayout(this);
        bar.setBackgroundColor(s.surfaceContainer);
        bar.setMinimumHeight(Md3.dp(this, 80));

        navIndicator = new View(this);
        navIndicator.setBackground(Md3.shape(this, s.secondaryContainer, 16));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                Md3.dp(this, 64), Md3.dp(this, 32));
        ilp.gravity = Gravity.TOP | Gravity.START;
        ilp.setMargins(0, Md3.dp(this, 12), 0, 0);
        bar.addView(navIndicator, ilp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Md3.dp(this, 12), 0, Md3.dp(this, 16));
        String[] names = {Strings.t("nav_status"),
                Strings.t("nav_features"), Strings.t("nav_log"),
                Strings.t("nav_settings")};
        Md3.Icon[] icons = {Md3.Icon.ACTIVITY, Md3.Icon.GRID,
                Md3.Icon.LIST, Md3.Icon.SETTINGS};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setOnClickListener(v -> showPage(idx, true));

            FrameLayout iconBox = new FrameLayout(this);
            navIcons[i] = new Md3.IconView(this, icons[i], s.onSurfaceVariant);
            FrameLayout.LayoutParams xlp = new FrameLayout.LayoutParams(
                    Md3.dp(this, 24), Md3.dp(this, 24));
            xlp.gravity = Gravity.CENTER;
            iconBox.addView(navIcons[i], xlp);
            item.addView(iconBox, new LinearLayout.LayoutParams(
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
            row.addView(item, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        bar.addView(row, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        bar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                moveNavIndicator(false));
        return bar;
    }

    private void moveNavIndicator(boolean animate) {
        if (navIndicator == null || navItems[currentPage] == null) return;
        View item = navItems[currentPage];
        if (item.getWidth() == 0) return; // layout listener retries
        float target = item.getLeft()
                + (item.getWidth() - navIndicator.getWidth()) / 2f;
        navIndicator.animate().cancel();
        if (animate) {
            navIndicator.animate().translationX(target)
                    .setDuration(Md3.DUR_MEDIUM)
                    .setInterpolator(Md3.EMPHASIZED).start();
        } else {
            navIndicator.setTranslationX(target);
        }
    }

    private void showPage(int idx, boolean animate) {
        int from = currentPage;
        currentPage = idx;
        for (int i = 0; i < pageViews.length; i++) {
            boolean sel = i == idx;
            navIcons[i].setColor(sel
                    ? s.onSecondaryContainer : s.onSurfaceVariant);
            navLabels[i].setTextColor(sel ? s.onSurface : s.onSurfaceVariant);
            if (!sel && i != from) pageViews[i].setVisibility(View.GONE);
        }
        moveNavIndicator(animate);
        View incoming = pageViews[idx];
        incoming.setVisibility(View.VISIBLE);
        if (animate && from != idx) {
            // Crossfade + slide in the direction of travel.
            View outgoing = pageViews[from];
            outgoing.animate().cancel();
            outgoing.animate().alpha(0f)
                    .setDuration(Md3.DUR_SHORT)
                    .setInterpolator(Md3.EMPHASIZED)
                    .withEndAction(() -> {
                        outgoing.setVisibility(View.GONE);
                        outgoing.setAlpha(1f);
                    }).start();
            Md3.enterSlide(incoming, idx > from ? 32 : -32);
        } else {
            incoming.setAlpha(1f);
            incoming.setTranslationX(0f);
        }
        if (animate && incoming instanceof ScrollView) {
            View content = ((ScrollView) incoming).getChildAt(0);
            if (content instanceof LinearLayout)
                Md3.staggerIn((LinearLayout) content);
        }
        if (idx == PAGE_LOG) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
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

        col.addView(sectionLabel(Strings.t("last_execution")));
        LinearLayout execCard = Md3.filledCard(this);
        statusLastExec = Md3.text(this, Strings.t("none_yet"), Md3.Type.BODY_LARGE,
                s.onSurface);
        execCard.addView(statusLastExec);
        col.addView(execCard);

        startStopRow = new LinearLayout(this);
        startStopRow.setOrientation(LinearLayout.VERTICAL);
        col.addView(startStopRow);
        col.addView(spacer(16));
        col.addView(Md3.row(this,
                Md3.tonalButton(this, Strings.t("scan_now"), v -> scanNow()),
                Md3.outlinedButton(this, Strings.t("overlay"),
                        v -> toggleOverlay())));
        return pageScroll(col);
    }

    private View spacer(int dp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Md3.dp(this, dp)));
        return v;
    }

    // --- features page ------------------------------------------------------
    /**
     * xxx over calpipe extensions. Data-driven card list: adding an
     * extension is one Feature entry (icon, strings, status, optional
     * action). Status: 0 available, 1 experimental, 2 planned.
     * No fake switches: entries without a real daemon-side toggle
     * show a status chip and, where useful, an entry action.
     */
    private static final class Feature {
        final Md3.Icon icon;
        final String titleKey, descKey;
        final int status;
        Feature(Md3.Icon icon, String titleKey, String descKey, int status) {
            this.icon = icon; this.titleKey = titleKey;
            this.descKey = descKey; this.status = status;
        }
    }

    private View buildFeaturesPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView intro = Md3.text(this, Strings.t("features_intro"),
                Md3.Type.BODY_MEDIUM, s.onSurfaceVariant);
        intro.setPadding(Md3.dp(this, 4), 0, Md3.dp(this, 4),
                Md3.dp(this, 16));
        col.addView(intro);

        Feature[] features = {
                new Feature(Md3.Icon.TERMINAL, "feat_shell_title",
                        "feat_shell_desc", 0),
                new Feature(Md3.Icon.PLUG, "feat_mcp_title",
                        "feat_mcp_desc", 1),
                new Feature(Md3.Icon.GLOBE, "feat_http_title",
                        "feat_http_desc", 2),
                new Feature(Md3.Icon.FILE, "feat_file_title",
                        "feat_file_desc", 1),
                new Feature(Md3.Icon.GRID, "feat_more_title",
                        "feat_more_desc", 2),
        };
        for (Feature f : features) col.addView(featureCard(f));
        return pageScroll(col);
    }

    private View featureCard(Feature f) {
        LinearLayout card = Md3.filledCard(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, 0, 0, Md3.dp(this, 12));
        card.setLayoutParams(clp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        // Icon in a tonal container, MD3 list-leading style.
        FrameLayout iconBox = new FrameLayout(this);
        iconBox.setBackground(Md3.shape(this, s.secondaryContainer,
                Md3.SHAPE_S));
        Md3.IconView icon = new Md3.IconView(this, f.icon,
                s.onSecondaryContainer);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                Md3.dp(this, 24), Md3.dp(this, 24));
        ilp.gravity = Gravity.CENTER;
        iconBox.addView(icon, ilp);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                Md3.dp(this, 40), Md3.dp(this, 40));
        blp.setMarginEnd(Md3.dp(this, 12));
        head.addView(iconBox, blp);
        TextView title = Md3.text(this, Strings.t(f.titleKey),
                Md3.Type.TITLE_MEDIUM, s.onSurface);
        head.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(statusChip(f.status));
        card.addView(head);

        TextView desc = Md3.text(this, Strings.t(f.descKey),
                Md3.Type.BODY_MEDIUM, s.onSurfaceVariant);
        desc.setPadding(0, Md3.dp(this, 12), 0, 0);
        card.addView(desc);

        // Entry actions only where they do something real today.
        View action = null;
        if ("feat_shell_title".equals(f.titleKey)) {
            action = Md3.textButton(this, Strings.t("feat_shell_action"),
                    v -> showPage(3, true));
        } else if ("feat_mcp_title".equals(f.titleKey)) {
            action = Md3.textButton(this, Strings.t("feat_mcp_action"),
                    v -> {
                        copyText("python3 -m calpipe mcp");
                        snackbar(Strings.t("feat_mcp_copied"));
                    });
        }
        if (action != null) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.END);
            row.setPadding(0, Md3.dp(this, 8), 0, 0);
            row.addView(action);
            card.addView(row);
        }
        return card;
    }

    /** Status chip: available (primaryContainer), experimental
     *  (tertiaryContainer), planned (outlined, muted). */
    private View statusChip(int status) {
        String[] keys = {"feat_available", "feat_experimental",
                "feat_planned"};
        TextView chip = Md3.text(this, Strings.t(keys[status]),
                Md3.Type.LABEL_MEDIUM, s.onSurfaceVariant);
        chip.setPadding(Md3.dp(this, 10), Md3.dp(this, 5),
                Md3.dp(this, 10), Md3.dp(this, 5));
        switch (status) {
            case 0:
                chip.setTextColor(s.onPrimaryContainer);
                chip.setBackground(Md3.shape(this, s.primaryContainer, 12));
                break;
            case 1:
                chip.setTextColor(s.onTertiaryContainer);
                chip.setBackground(Md3.shape(this, s.tertiaryContainer, 12));
                break;
            default:
                chip.setBackground(Md3.shapeStroke(this, Color.TRANSPARENT,
                        s.outlineVariant, 12));
                break;
        }
        return chip;
    }

    private View buildLogPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Md3.row(this,
                Md3.tonalButton(this, Strings.t("copy_log"), v -> {
                    copyText(fullLogText());
                    snackbar(Strings.t("log_copied"));
                }),
                Md3.outlinedButton(this, Strings.t("clear"), v -> {
                    LogBus.clear();
                    LogBus.clearCmds();
                    rebuildLog();
                })));
        col.addView(spacer(12));
        col.addView(buildLogFilter());
        col.addView(spacer(12));
        logContainer = new LinearLayout(this);
        logContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(logContainer);
        ScrollView sc = pageScroll(col);
        logScroll = sc;
        return sc;
    }

    /** Filter: all / commands / system. Command entries are the point
     *  of this page; system lines are secondary. */
    private View buildLogFilter() {
        Md3.SegmentedView seg = new Md3.SegmentedView(this, new String[]{
                Strings.t("filter_all"), Strings.t("filter_commands"),
                Strings.t("filter_system")}, logFilter);
        seg.setListener(idx -> {
            logFilter = idx;
            rebuildLog();
        });
        return seg;
    }

    private String fullLogText() {
        StringBuilder sb = new StringBuilder();
        for (LogBus.CmdEntry e : LogBus.cmdSnapshot())
            sb.append(e.toText()).append("\n\n");
        sb.append(String.join("\n", LogBus.snapshot()));
        return sb.toString();
    }

    /** Rebuild the log list: structured command cards (input + output)
     *  interleaved by time with system lines, per filter. */
    private void rebuildLog() {
        if (logContainer == null) return;
        logContainer.removeAllViews();
        java.util.List<LogBus.CmdEntry> cmds = LogBus.cmdSnapshot();
        java.util.List<String> lines = LogBus.snapshot();
        if (logFilter == 1 && cmds.isEmpty()) {
            logContainer.addView(Md3.text(this, Strings.t("no_commands"),
                    Md3.Type.BODY_MEDIUM, s.onSurfaceVariant));
            return;
        }
        if (logFilter != 2) {
            // newest command first: that is what you opened the log for
            for (int i = cmds.size() - 1; i >= 0; i--)
                logContainer.addView(cmdCard(cmds.get(i)));
        }
        if (logFilter != 1) {
            LinearLayout card = Md3.filledCard(this);
            TextView tv = new TextView(this);
            tv.setTextSize(12);
            tv.setLineSpacing(0, 1.45f);
            tv.setTextColor(s.onSurface);
            tv.setTypeface(Md3.monoTypeface());
            tv.setTextIsSelectable(true);
            tv.setText(String.join("\n", lines));
            card.addView(tv);
            logContainer.addView(card);
        }
    }

    private View cmdCard(LogBus.CmdEntry e) {
        LinearLayout card = Md3.filledCard(this);
        android.animation.LayoutTransition lt =
                new android.animation.LayoutTransition();
        lt.setDuration(Md3.DUR_MEDIUM);
        lt.setInterpolator(android.animation.LayoutTransition.CHANGING,
                Md3.EMPHASIZED);
        card.setLayoutTransition(lt);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, 0, 0, Md3.dp(this, 12));
        card.setLayoutParams(clp);

        boolean okExit = e.exit == 0 && "ok".equals(e.status);
        String head = e.time() + "  " + e.id + "  [" + e.backend + "]  "
                + Strings.f("exit_label", e.exit) + "  " + e.durationMs + "ms"
                + ("ok".equals(e.status) ? "" : "  " + e.status)
                + (e.truncated ? "  " + Strings.t("truncated") : "");
        card.addView(Md3.text(this, head, Md3.Type.LABEL_MEDIUM,
                okExit ? s.onSurfaceVariant : s.error));

        TextView cmd = monoText("$ " + e.cmd, s.onSurface);
        cmd.setPadding(0, Md3.dp(this, 8), 0, 0);
        card.addView(cmd);

        String out = e.stdout;
        String err = e.stderr;
        boolean hasOut = !out.isEmpty() || !err.isEmpty();
        TextView outView = monoText("", s.onSurfaceVariant);
        outView.setPadding(0, Md3.dp(this, 8), 0, 0);
        card.addView(outView);
        if (!hasOut) {
            outView.setText(Strings.t("no_output"));
            return card;
        }
        String full = (out + (err.isEmpty() ? ""
                : (out.isEmpty() ? "" : "\n") + "[stderr] " + err))
                .stripTrailing();
        String preview = previewOf(full);
        boolean[] expanded = {false};
        outView.setText(preview);
        if (!preview.equals(full)) {
            TextView toggle = Md3.text(this, Strings.t("expand"),
                    Md3.Type.LABEL_LARGE, s.primary);
            toggle.setPadding(0, Md3.dp(this, 8), 0, 0);
            toggle.setOnClickListener(v -> {
                expanded[0] = !expanded[0];
                outView.setText(expanded[0] ? full : preview);
                toggle.setText(expanded[0]
                        ? Strings.t("collapse") : Strings.t("expand"));
            });
            card.addView(toggle);
        }
        return card;
    }

    private TextView monoText(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setLineSpacing(0, 1.4f);
        tv.setTextColor(color);
        tv.setTypeface(Md3.monoTypeface());
        tv.setTextIsSelectable(true);
        return tv;
    }

    /** First 6 lines / 600 chars, whichever comes first. */
    private static String previewOf(String full) {
        String[] ls = full.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ls.length && i < 6; i++) {
            if (i > 0) sb.append('\n');
            sb.append(ls[i]);
            if (sb.length() > 600) break;
        }
        String p = sb.toString();
        if (p.length() > 600) p = p.substring(0, 600);
        return p.equals(full) ? full : p + "\n…";
    }

    private View buildSettingsPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Shell backend: MD3 segmented button (single-select).
        col.addView(sectionLabel(Strings.t("shell_backend")));
        LinearLayout backendCard = Md3.filledCard(this);
        backendSeg = buildBackendSegmented();
        backendCard.addView(backendSeg);
        shizukuStatus = Md3.text(this, "", Md3.Type.BODY_MEDIUM,
                s.onSurfaceVariant);
        shizukuStatus.setPadding(0, Md3.dp(this, 12), 0, Md3.dp(this, 4));
        backendCard.addView(shizukuStatus);
        LinearLayout reqRow = new LinearLayout(this);
        reqRow.setGravity(Gravity.END);
        reqRow.addView(Md3.textButton(this, Strings.t("request_shizuku"),
                v -> {
                    Backends.shizuku().requestPermission();
                    refreshStatus();
                }));
        backendCard.addView(reqRow);
        col.addView(backendCard);

        // Pairing secret: MD3 outlined text field.
        col.addView(sectionLabel(Strings.t("pairing_secret")));
        LinearLayout secretCard = Md3.filledCard(this);
        secretCard.addView(Md3.text(this, Strings.t("secret"),
                Md3.Type.LABEL_MEDIUM, s.onSurfaceVariant));
        secretInput = new EditText(this);
        secretInput.setHint(Strings.t("paste_secret_hint"));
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
                Md3.filledButton(this, Strings.t("save_pasted"), v -> saveSecret()),
                Md3.tonalButton(this, Strings.t("generate_copy"), v -> genSecret())));
        LinearLayout clearRow = new LinearLayout(this);
        clearRow.setGravity(Gravity.END);
        clearRow.addView(Md3.textButton(this, Strings.t("clear_secret"), v -> {
            store.setSecret("");
            LogBus.log("secret cleared; daemon will ignore reqs");
            snackbar(Strings.t("secret_cleared"));
            refreshStatus();
        }));
        secretCard.addView(clearRow);
        col.addView(secretCard);

        // System list items.
        col.addView(sectionLabel(Strings.t("system")));
        LinearLayout sysCard = Md3.filledCard(this);
        sysCard.setPadding(0, Md3.dp(this, 8), 0, Md3.dp(this, 8));
        overlaySwitch = new Md3.SwitchView(this);
        overlaySwitch.setOnClickListener(v -> toggleOverlay());
        overlaySub = listItem(sysCard, Strings.t("overlay_ball"), "", overlaySwitch);
        sysCard.addView(insetDivider());
        batterySub = listItem(sysCard, Strings.t("battery_exemption"), "",
                Md3.textButton(this, Strings.t("request"),
                        v -> requestBatteryExemption()));
        sysCard.addView(insetDivider());
        permSub = listItem(sysCard, Strings.t("calendar_permission"), "",
                Md3.textButton(this, Strings.t("app_settings"), v -> startActivity(
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())))));
        sysCard.addView(insetDivider());
        guideSub = listItem(sysCard, Strings.t("guide"),
                Strings.t("guide_sub"),
                Md3.textButton(this, Strings.t("open"),
                        v -> showGuide(0)));
        col.addView(sysCard);

        // Language: system / zh / en segmented.
        col.addView(sectionLabel(Strings.t("language")));
        LinearLayout langCard = Md3.filledCard(this);
        langCard.addView(buildLangSegmented());
        col.addView(langCard);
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

    /** Backend picker. Labels use parentheses, not dot separators. */
    private Md3.SegmentedView buildBackendSegmented() {
        Md3.SegmentedView seg = new Md3.SegmentedView(this, new String[]{
                "Root (uid 0)", "Shizuku (uid 2000)"},
                "shizuku".equals(store.backend()) ? 1 : 0);
        seg.setListener(idx -> setBackend(idx == 0 ? "root" : "shizuku"));
        return seg;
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
        TextView dismiss = Md3.text(this, Strings.t("dismiss"), Md3.Type.LABEL_LARGE,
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
        bar.setAlpha(0f);
        bar.setTranslationY(Md3.dp(this, 24));
        bar.animate().alpha(1f).translationY(0f)
                .setDuration(Md3.DUR_MEDIUM)
                .setInterpolator(Md3.EMPHASIZED).start();
        uiHandler.postDelayed(() -> bar.animate().alpha(0f)
                .translationY(Md3.dp(this, 24))
                .setDuration(Md3.DUR_SHORT)
                .setInterpolator(Md3.EMPHASIZED)
                .withEndAction(() -> snackbarHost.removeView(bar))
                .start(), 4000);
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
            snackbar(Strings.t("daemon_not_running"));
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
        snackbar(Strings.t("secret_saved"));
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
        snackbar(Strings.t("secret_generated"));
        refreshStatus();
    }

    private void requestBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            LogBus.log("battery exemption already granted");
            snackbar(Strings.t("battery_granted"));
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
                ? (executing ? Strings.t("executing") : Strings.t("running"))
                : Strings.t("stopped"));
        int dotColor = !running ? s.outline
                : executing ? s.tertiary : s.primary;
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(dotColor);
        statusDot.setBackground(g);
        if (executing && dotPulse == null) {
            dotPulse = android.animation.ValueAnimator.ofFloat(1f, 1.35f);
            dotPulse.setDuration(550);
            dotPulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            dotPulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            dotPulse.setInterpolator(Md3.EMPHASIZED);
            dotPulse.addUpdateListener(a -> {
                float sc = (float) a.getAnimatedValue();
                statusDot.setScaleX(sc);
                statusDot.setScaleY(sc);
            });
            dotPulse.start();
        } else if (!executing && dotPulse != null) {
            dotPulse.cancel();
            dotPulse = null;
            statusDot.setScaleX(1f);
            statusDot.setScaleY(1f);
        }

        Backends.Backend backend = Backends.current(store);
        statusBackend.setText(Strings.f("backend_line", backend.status()));
        long hbAge = LogBus.lastHbMs == 0 ? -1
                : (System.currentTimeMillis() - LogBus.lastHbMs) / 1000;
        statusMeta.setText(Strings.f("meta_line",
                store.secret().isEmpty() ? Strings.t("secret_not_set")
                        : Strings.t("secret_set"),
                running ? Strings.t("scan_on") : Strings.t("scan_off"),
                batteryPercent(),
                hbAge < 0 ? Strings.t("hb_never")
                        : Strings.f("hb_ago", hbAge),
                hasCalPerm() && hasWritePerm() ? Strings.t("granted")
                        : Strings.t("missing")));
        statusLastExec.setText("none yet".equals(DaemonService.lastExecInfo)
                ? Strings.t("none_yet") : DaemonService.lastExecInfo);

        startStopRow.removeAllViews();
        if (running) {
            startStopRow.addView(Md3.row(this,
                    Md3.errorFilledButton(this, Strings.t("stop_daemon"),
                            v -> stopDaemon())));
        } else {
            startStopRow.addView(Md3.row(this,
                    Md3.filledButton(this, Strings.t("start_daemon"),
                            v -> startDaemon())));
        }

        // Settings page state. Sync segmented controls without
        // animation when the change came from elsewhere (guide).
        int backendIdx = "shizuku".equals(store.backend()) ? 1 : 0;
        if (backendSeg != null && backendSeg.selected() != backendIdx)
            backendSeg.setSelected(backendIdx, false);
        if (guideBackendSeg != null
                && guideBackendSeg.selected() != backendIdx)
            guideBackendSeg.setSelected(backendIdx, false);
        shizukuStatus.setText(Backends.shizuku().status());
        if (overlaySwitch.isChecked() != store.overlayEnabled())
            overlaySwitch.setChecked(store.overlayEnabled(), false);
        overlaySub.setText((store.overlayEnabled()
                        ? Strings.t("on") : Strings.t("off"))
                + " (" + Strings.t("permission") + " "
                + (Settings.canDrawOverlays(this)
                        ? Strings.t("granted") : Strings.t("missing")) + ")");
        PowerManager pm = getSystemService(PowerManager.class);
        boolean exempt = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        batterySub.setText(exempt ? Strings.t("granted")
                : Strings.t("not_granted"));
        permSub.setText(hasCalPerm() && hasWritePerm()
                ? Strings.t("granted") : Strings.t("missing"));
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
        runOnUiThread(() -> { rebuildLog(); refreshStatus(); });
    }

    @Override public void onCmd(LogBus.CmdEntry e) {
        runOnUiThread(() -> { rebuildLog(); refreshStatus(); });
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

    // --- language -------------------------------------------------------------
    private View buildLangSegmented() {
        String[] modes = {"system", "zh", "en"};
        int initial = 0;
        for (int i = 0; i < modes.length; i++)
            if (modes[i].equals(Strings.mode(this))) initial = i;
        langSeg = new Md3.SegmentedView(this, new String[]{
                Strings.t("lang_system"), "中文", "English"}, initial);
        langSeg.setListener(idx -> {
            if (!modes[idx].equals(Strings.mode(this))) {
                Strings.setMode(this, modes[idx]);
                recreate();
            }
        });
        return langSeg;
    }

    // --- first-run guide --------------------------------------------------------
    private void showGuide(int step) { showGuide(step, 0); }

    /**
     * One guide step. Content column is capped at 560dp and centered,
     * top-anchored with a fixed vertical rhythm; only the body text
     * scrolls. Controls keep their spec heights (segmented 40dp,
     * buttons 40dp) and never absorb leftover space. dir: +1 forward,
     * -1 back, 0 first show; drives the slide direction.
     */
    private void showGuide(int step, int dir) {
        guideStep = step;
        guideHost.removeAllViews();
        guideHost.setVisibility(View.VISIBLE);
        guideHost.setBackgroundColor(s.surface);

        String[] titles = {"g1_title", "g2_title", "g3_title",
                "g4_title", "g5_title"};
        String[] bodies = {"g1_body", "g2_body", "g3_body",
                "g4_body", "g5_body"};

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = Md3.dp(this, 24);
        col.setPadding(pad, Md3.dp(this, 56), pad, Md3.dp(this, 24));

        Logo.LogoView logo = new Logo.LogoView(this,
                s.surface, s.primary, s.onSurface);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                Md3.dp(this, 80), Md3.dp(this, 80));
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(logo, logoLp);
        col.addView(spacer(24));

        TextView title = Md3.text(this, Strings.t(titles[step]),
                Md3.Type.HEADLINE_SMALL, s.onSurface);
        title.setGravity(Gravity.CENTER);
        col.addView(title);
        col.addView(spacer(16));
        TextView body = Md3.text(this, Strings.t(bodies[step]),
                Md3.Type.BODY_LARGE, s.onSurfaceVariant);
        body.setLineSpacing(0, 1.5f);
        ScrollView bodyScroll = new ScrollView(this);
        bodyScroll.addView(body, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        col.addView(bodyScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        col.addView(spacer(24));

        // Step action (each skippable via Next/Skip). Fixed heights.
        switch (step) {
            case 1:
                col.addView(Md3.row(this, Md3.filledButton(this,
                        Strings.t("g2_action"), v -> requestCalPerms())));
                col.addView(spacer(8));
                col.addView(Md3.row(this, Md3.tonalButton(this,
                        Strings.t("g2_action2"),
                        v -> requestBatteryExemption())));
                break;
            case 2:
                col.addView(Md3.row(this, Md3.filledButton(this,
                        Strings.t("g3_action"), v -> genSecret())));
                break;
            case 3:
                guideBackendSeg = buildBackendSegmented();
                col.addView(guideBackendSeg, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        Md3.dp(this, 40)));
                break;
            case 4:
                col.addView(Md3.row(this, Md3.filledButton(this,
                        Strings.t("g5_action"), v -> {
                            startDaemon();
                            finishGuide();
                        })));
                break;
            default:
                break;
        }
        col.addView(spacer(24));

        // Dots.
        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        for (int i = 0; i < 5; i++) {
            View d = Md3.dot(this, i == step ? s.primary : s.outlineVariant,
                    i == step ? 10 : 8);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    Md3.dp(this, i == step ? 10 : 8),
                    Md3.dp(this, i == step ? 10 : 8));
            dlp.setMargins(Md3.dp(this, 4), 0, Md3.dp(this, 4), 0);
            dots.addView(d, dlp);
            if (i == step) {
                d.setScaleX(0.4f);
                d.setScaleY(0.4f);
                d.animate().scaleX(1f).scaleY(1f)
                        .setDuration(Md3.DUR_MEDIUM)
                        .setInterpolator(Md3.EMPHASIZED).start();
            }
        }
        col.addView(dots);
        col.addView(spacer(16));

        // Back / Skip / Next.
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        if (step > 0) {
            nav.addView(Md3.textButton(this, Strings.t("guide_back"),
                    v -> showGuide(step - 1, -1)));
        }
        View flex = new View(this);
        nav.addView(flex, new LinearLayout.LayoutParams(0, 1, 1f));
        nav.addView(Md3.textButton(this, Strings.t("guide_skip"),
                v -> finishGuide()));
        boolean last = step == 4;
        android.widget.Button next = Md3.filledButton(this,
                last ? Strings.t("guide_done") : Strings.t("guide_next"),
                v -> {
                    if (last) finishGuide();
                    else showGuide(step + 1, 1);
                });
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.setMarginStart(Md3.dp(this, 8));
        nav.addView(next, nlp);
        col.addView(nav);

        int screenW = getResources().getDisplayMetrics().widthPixels;
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                Math.min(screenW, Md3.dp(this, 560)),
                FrameLayout.LayoutParams.MATCH_PARENT);
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        guideHost.addView(col, clp);
        Md3.enterSlide(col, dir == 0 ? 0 : dir * 40);
        if (step == 3) refreshStatus();
    }

    private void finishGuide() {
        store.setGuideDone(true);
        guideBackendSeg = null;
        guideHost.animate().alpha(0f)
                .setDuration(Md3.DUR_SHORT)
                .setInterpolator(Md3.EMPHASIZED)
                .withEndAction(() -> {
                    guideHost.setVisibility(View.GONE);
                    guideHost.setAlpha(1f);
                    guideHost.removeAllViews();
                }).start();
        refreshStatus();
    }
}
