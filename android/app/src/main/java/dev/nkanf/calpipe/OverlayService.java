package dev.nkanf.calpipe;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * Floating ball overlay. Collapsed: a small ball whose dot shows daemon
 * state (green running / amber executing, breathing / grey stopped).
 * Tap expands a panel with status + recent log; tap again (or the
 * collapse affordance) shrinks back. Draggable, snaps to the nearest
 * screen edge on release. Long-press closes.
 */
public class OverlayService extends Service implements LogBus.Listener {
    private WindowManager wm;
    private FrameLayout root;
    private View ball;
    private View ballDot;
    private LinearLayout panel;
    private TextView panelHeader;
    private TextView panelSub;
    private LinearLayout panelCmds;
    private String lastPanelSignature = "";
    private boolean expanded = false;
    private WindowManager.LayoutParams params;
    private ValueAnimator breathe;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() { refresh(); handler.postDelayed(this, 1000); }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        LogBus.serviceStartMs = System.currentTimeMillis();
        NotificationChannel ch = new NotificationChannel(
                "calpipe", "calpipe", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        Strings.init(this);
        Notification n = new Notification.Builder(this, "calpipe")
                .setContentTitle("calpipe overlay")
                .setContentText(Strings.t("overlay_notif"))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        startForeground(1, n);
        buildOverlay();
        LogBus.addListener(this);
        handler.post(ticker);
        LogBus.log("overlay ball started");
    }

    private void buildOverlay() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        root = new FrameLayout(this);

        // Ball: translucent disc + status dot + calpipe mark.
        FrameLayout ballWrap = new FrameLayout(this);
        int ballSize = Md3.dp(this, 44);
        Md3.Scheme scheme = Md3.scheme(this);
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(Md3.withAlpha(scheme.primaryContainer, 0.92f));
        disc.setStroke(Math.max(1, Md3.dp(this, 1)),
                Md3.withAlpha(scheme.outline, 0.55f));
        ballWrap.setBackground(disc);
        ballWrap.setElevation(Md3.dp(this, 3));
        Logo.LogoView glyph = new Logo.LogoView(this,
                Color.TRANSPARENT, scheme.primary,
                scheme.onPrimaryContainer);
        int glyphSize = Md3.dp(this, 36);
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(
                glyphSize, glyphSize);
        glp.gravity = Gravity.CENTER;
        ballWrap.addView(glyph, glp);
        ballDot = new View(this);
        int dotSize = Md3.dp(this, 10);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dotSize, dotSize);
        dlp.gravity = Gravity.TOP | Gravity.END;
        dlp.setMargins(0, Md3.dp(this, 2), Md3.dp(this, 2), 0);
        ballWrap.addView(ballDot, dlp);
        ball = ballWrap;
        root.addView(ball, new FrameLayout.LayoutParams(ballSize, ballSize));

        // Panel (hidden until tap). Translucent but readable:
        // 92% surfaceContainerHigh + hairline outline, so text keeps
        // contrast over both light and dark backgrounds underneath.
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable panelBg = Md3.shape(this,
                Md3.withAlpha(scheme.surfaceContainerHigh, 0.92f),
                Md3.SHAPE_L);
        panelBg.setStroke(Math.max(1, Md3.dp(this, 1)),
                Md3.withAlpha(scheme.outlineVariant, 0.8f));
        panel.setBackground(panelBg);
        panel.setElevation(Md3.dp(this, 4));
        int pp = Md3.dp(this, 14);
        panel.setPadding(pp, Md3.dp(this, 12), pp, Md3.dp(this, 10));

        // Header row: mark + title/state, generous drag target.
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(0, Md3.dp(this, 2), 0, Md3.dp(this, 2));
        Logo.LogoView mark = new Logo.LogoView(this, Color.TRANSPARENT,
                scheme.primary, scheme.onSurface);
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(
                Md3.dp(this, 28), Md3.dp(this, 28));
        markLp.setMarginEnd(Md3.dp(this, 8));
        headerRow.addView(mark, markLp);
        panelHeader = new TextView(this);
        Md3.applyType(panelHeader, Md3.Type.TITLE_MEDIUM);
        panelHeader.setTextColor(scheme.onSurface);
        headerRow.addView(panelHeader);
        panel.addView(headerRow);
        panelHeader.setTag(headerRow); // drag target resolved in attachTouch

        panelSub = new TextView(this);
        Md3.applyType(panelSub, Md3.Type.BODY_SMALL);
        panelSub.setTextColor(scheme.onSurfaceVariant);
        panelSub.setPadding(0, Md3.dp(this, 2), 0, 0);
        panel.addView(panelSub);

        View hairline = new View(this);
        hairline.setBackgroundColor(
                Md3.withAlpha(scheme.outlineVariant, 0.9f));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, Md3.dp(this, 1)));
        hlp.setMargins(0, Md3.dp(this, 10), 0, Md3.dp(this, 10));
        panel.addView(hairline, hlp);

        // Recent commands: structured blocks, input in onSurface,
        // output muted, meta line small. Rebuilt only on change.
        panelCmds = new LinearLayout(this);
        panelCmds.setOrientation(LinearLayout.VERTICAL);
        panel.addView(panelCmds);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, Md3.dp(this, 8), 0, 0);
        TextView open = panelButton(Strings.t("open_app"), v -> {
            Intent i = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        });
        TextView collapse = panelButton(Strings.t("collapse"), v -> setExpanded(false));
        TextView close = panelButton(Strings.t("close"), v -> {
            new Store(this).setOverlayEnabled(false);
            stopSelf();
        });
        actions.addView(open, weightLp());
        actions.addView(collapse, weightLp());
        actions.addView(close, weightLp());
        panel.addView(actions);
        panel.setVisibility(View.GONE);
        root.addView(panel, new FrameLayout.LayoutParams(
                Md3.dp(this, 280), FrameLayout.LayoutParams.WRAP_CONTENT));

        params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = Md3.dp(this, 12);
        params.y = Md3.dp(this, 160);

        attachTouch();
        wm.addView(root, params);
        refresh();
    }

    private LinearLayout.LayoutParams weightLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(Md3.dp(this, 4), 0, Md3.dp(this, 4), 0);
        return lp;
    }

    private TextView panelButton(String text, View.OnClickListener cb) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        Md3.Scheme scheme = Md3.scheme(this);
        Md3.applyType(t, Md3.Type.LABEL_LARGE);
        t.setTextColor(scheme.primary);
        t.setBackground(Md3.ripple(this, Color.TRANSPARENT,
                Md3.withAlpha(scheme.primary, 0.12f), 20));
        t.setPadding(0, Md3.dp(this, 7), 0, Md3.dp(this, 7));
        t.setMinHeight(Md3.dp(this, 36));
        t.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN)
                v.animate().scaleX(0.95f).scaleY(0.95f)
                        .setDuration(Md3.DUR_SHORT)
                        .setInterpolator(Md3.EMPHASIZED).start();
            else if (e.getActionMasked() == MotionEvent.ACTION_UP
                    || e.getActionMasked() == MotionEvent.ACTION_CANCEL)
                v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(Md3.DUR_SHORT)
                        .setInterpolator(Md3.EMPHASIZED).start();
            return false;
        });
        t.setOnClickListener(cb);
        return t;
    }

    private void setExpanded(boolean e) {
        expanded = e;
        View showing = e ? panel : ball;
        View hiding = e ? ball : panel;
        hiding.setVisibility(View.GONE);
        showing.setVisibility(View.VISIBLE);
        // Scale + fade, pivoting from the screen edge the ball
        // is snapped to, so it grows out of the ball's corner.
        int screenW = getResources().getDisplayMetrics().widthPixels;
        boolean leftSide = params.x + root.getWidth() / 2 < screenW / 2;
        showing.setPivotX(leftSide ? 0f : Md3.dp(this, e ? 280 : 44));
        showing.setPivotY(0f);
        showing.animate().cancel();
        showing.setAlpha(0f);
        showing.setScaleX(0.85f);
        showing.setScaleY(0.85f);
        showing.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(Md3.DUR_MEDIUM)
                .setInterpolator(Md3.EMPHASIZED).start();
        refresh();
    }

    private void attachTouch() {
        final int[] start = new int[4];
        final long[] downAt = new long[1];
        final boolean[] moved = new boolean[1];
        View.OnTouchListener drag = (v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = params.x; start[1] = params.y;
                    start[2] = (int) e.getRawX(); start[3] = (int) e.getRawY();
                    downAt[0] = System.currentTimeMillis();
                    moved[0] = false;
                    if (!expanded)
                        ball.animate().scaleX(0.92f).scaleY(0.92f)
                                .setDuration(Md3.DUR_SHORT)
                                .setInterpolator(Md3.EMPHASIZED).start();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = (int) e.getRawX() - start[2];
                    int dy = (int) e.getRawY() - start[3];
                    int slop = Md3.dp(OverlayService.this, 6);
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop)
                        moved[0] = true;
                    if (moved[0]) {
                        params.x = start[0] + dx;
                        params.y = start[1] + dy;
                        wm.updateViewLayout(root, params);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!expanded && breathe == null)
                        ball.animate().scaleX(1f).scaleY(1f)
                                .setDuration(Md3.DUR_SHORT)
                                .setInterpolator(Md3.EMPHASIZED).start();
                    long held = System.currentTimeMillis() - downAt[0];
                    if (!moved[0] && held > 600 && !expanded) {
                        new Store(this).setOverlayEnabled(false);
                        LogBus.log("overlay closed by long-press");
                        stopSelf();
                    } else if (!moved[0] && held < 400) {
                        setExpanded(!expanded);
                    } else if (moved[0]) {
                        snapToEdge();
                    }
                    return true;
            }
            return false;
        };
        ball.setOnTouchListener(drag);
        // Whole header row drags the panel, not just the title text.
        ((View) panelHeader.getTag()).setOnTouchListener(drag);
    }

    private void snapToEdge() {
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int w = root.getWidth();
        int targetX = (params.x + w / 2 < screenW / 2)
                ? Md3.dp(this, 8)
                : screenW - w - Md3.dp(this, 8);
        ValueAnimator anim = ValueAnimator.ofInt(params.x, targetX);
        int dist = Math.abs(targetX - params.x);
        anim.setDuration(Math.max(180, Math.min(320, 140 + dist / 4)));
        anim.setInterpolator(Md3.EMPHASIZED);
        anim.addUpdateListener(a -> {
            params.x = (int) a.getAnimatedValue();
            try { wm.updateViewLayout(root, params); } catch (Exception ignored) {}
        });
        anim.start();
    }

    private void refresh() {
        boolean running = DaemonService.running;
        boolean executing = LogBus.executing;
        Md3.Scheme scheme = Md3.scheme(this);
        int color = !running ? scheme.outline
                : executing ? scheme.tertiary : scheme.primary;
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        dot.setStroke(Md3.dp(this, 2), scheme.surface);
        if (ballDot != null) ballDot.setBackground(dot);

        // Breathing while executing.
        if (executing && breathe == null && ball != null) {
            breathe = ValueAnimator.ofFloat(1f, 1.14f);
            breathe.setDuration(550);
            breathe.setRepeatMode(ValueAnimator.REVERSE);
            breathe.setRepeatCount(ValueAnimator.INFINITE);
            breathe.addUpdateListener(a -> {
                float s = (float) a.getAnimatedValue();
                ball.setScaleX(s);
                ball.setScaleY(s);
                if (ballDot != null) {
                    float d = 1f + (s - 1f) * 2.2f;
                    ballDot.setScaleX(d);
                    ballDot.setScaleY(d);
                }
            });
            breathe.start();
        } else if (!executing && breathe != null) {
            breathe.cancel();
            breathe = null;
            if (ball != null) { ball.setScaleX(1f); ball.setScaleY(1f); }
            if (ballDot != null) { ballDot.setScaleX(1f); ballDot.setScaleY(1f); }
        }

        if (!expanded || panelHeader == null) return;
        long now = System.currentTimeMillis();
        long hbAge = LogBus.lastHbMs == 0 ? -1 : (now - LogBus.lastHbMs) / 1000;
        panelHeader.setText("calpipe "
                + (running ? (executing ? "executing" : "running") : "stopped"));
        panelSub.setText(LogBus.backendInfo
                + ", hb " + (hbAge < 0 ? "—" : hbAge + "s ago")
                + ", " + DaemonService.lastExecInfo);

        java.util.List<LogBus.CmdEntry> cmds = LogBus.cmdSnapshot();
        StringBuilder sig = new StringBuilder();
        int from = Math.max(0, cmds.size() - 3);
        for (int i = cmds.size() - 1; i >= from; i--)
            sig.append(cmds.get(i).id).append(';');
        if (cmds.isEmpty()) sig.append(LogBus.snapshot().size());
        if (sig.toString().equals(lastPanelSignature)) return;
        lastPanelSignature = sig.toString();

        panelCmds.removeAllViews();
        if (!cmds.isEmpty()) {
            TextView label = new TextView(this);
            Md3.applyType(label, Md3.Type.LABEL_MEDIUM);
            label.setTextColor(scheme.onSurfaceVariant);
            label.setText(Strings.t("recent_commands"));
            panelCmds.addView(label);
            for (int i = cmds.size() - 1; i >= from; i--)
                panelCmds.addView(cmdBlock(cmds.get(i), scheme,
                        i == cmds.size() - 1));
        } else {
            List<String> lines = LogBus.snapshot();
            TextView tv = new TextView(this);
            tv.setTextColor(scheme.onSurfaceVariant);
            tv.setTextSize(11);
            tv.setLineSpacing(0, 1.35f);
            tv.setTypeface(Md3.monoTypeface());
            tv.setMaxLines(6);
            int f = Math.max(0, lines.size() - 6);
            tv.setText(String.join("\n", lines.subList(f, lines.size())));
            panelCmds.addView(tv);
        }
    }

    /** One command in the panel: meta line, $ input (full contrast),
     *  first output line muted. Long text ellipsizes, never wraps
     *  the panel taller. */
    private View cmdBlock(LogBus.CmdEntry e, Md3.Scheme scheme,
                          boolean first) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(0, Md3.dp(this, first ? 8 : 10), 0, 0);

        TextView meta = new TextView(this);
        Md3.applyType(meta, Md3.Type.LABEL_SMALL);
        meta.setTextColor(e.exit == 0 && "ok".equals(e.status)
                ? scheme.onSurfaceVariant : scheme.error);
        meta.setText(e.time() + "  exit " + e.exit + "  "
                + e.durationMs + "ms");
        block.addView(meta);

        TextView cmd = new TextView(this);
        cmd.setText("$ " + oneLine(e.cmd, 80));
        cmd.setTextColor(scheme.onSurface);
        cmd.setTextSize(11.5f);
        cmd.setTypeface(Md3.monoTypeface());
        cmd.setMaxLines(2);
        cmd.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cmd.setPadding(0, Md3.dp(this, 2), 0, 0);
        block.addView(cmd);

        String out = !e.stdout.isEmpty() ? e.stdout : e.stderr;
        if (!out.isEmpty()) {
            TextView outView = new TextView(this);
            outView.setText(oneLine(out.strip(), 110));
            outView.setTextColor(scheme.onSurfaceVariant);
            outView.setTextSize(11);
            outView.setTypeface(Md3.monoTypeface());
            outView.setMaxLines(2);
            outView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            outView.setPadding(0, Md3.dp(this, 2), 0, 0);
            block.addView(outView);
        }
        return block;
    }

    private static String oneLine(String s, int max) {
        String t = s.replace('\n', ' ').strip();
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }

    @Override public void onLog(String line) {
        handler.post(this::refresh);
    }

    @Override public void onCmd(LogBus.CmdEntry e) {
        handler.post(this::refresh);
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(ticker);
        if (breathe != null) breathe.cancel();
        LogBus.removeListener(this);
        if (root != null) {
            try { wm.removeView(root); } catch (Exception ignored) {}
        }
        LogBus.log("overlay ball stopped");
        super.onDestroy();
    }
}
