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
import android.view.animation.DecelerateInterpolator;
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
    private TextView panelBody;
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
        Notification n = new Notification.Builder(this, "calpipe")
                .setContentTitle("calpipe overlay")
                .setContentText("floating status ball; long-press ball to close")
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

        // Ball: dark disc + status dot + "cp" glyph.
        FrameLayout ballWrap = new FrameLayout(this);
        int ballSize = Md3.dp(this, 52);
        Md3.Scheme scheme = Md3.scheme(this);
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(scheme.primaryContainer);
        ballWrap.setBackground(disc);
        TextView glyph = new TextView(this);
        glyph.setText("cp");
        Md3.applyType(glyph, Md3.Type.TITLE_MEDIUM);
        glyph.setTextColor(scheme.onPrimaryContainer);
        glyph.setGravity(Gravity.CENTER);
        ballWrap.addView(glyph, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        ballDot = new View(this);
        int dotSize = Md3.dp(this, 12);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dotSize, dotSize);
        dlp.gravity = Gravity.TOP | Gravity.END;
        dlp.setMargins(0, Md3.dp(this, 2), Md3.dp(this, 2), 0);
        ballWrap.addView(ballDot, dlp);
        ball = ballWrap;
        root.addView(ball, new FrameLayout.LayoutParams(ballSize, ballSize));

        // Panel (hidden until tap).
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Md3.shape(this, scheme.surfaceContainerHigh, Md3.SHAPE_XL));
        panel.setElevation(Md3.dp(this, 3));
        int pp = Md3.dp(this, 24);
        panel.setPadding(pp, pp, pp, pp);
        panelHeader = new TextView(this);
        Md3.applyType(panelHeader, Md3.Type.TITLE_MEDIUM);
        panelHeader.setTextColor(scheme.onSurface);
        panel.addView(panelHeader);
        panelBody = new TextView(this);
        panelBody.setTextColor(scheme.onSurfaceVariant);
        panelBody.setTextSize(12);
        panelBody.setLineSpacing(0, 1.45f);
        panelBody.setTypeface(android.graphics.Typeface.MONOSPACE);
        panelBody.setMaxLines(10);
        panelBody.setPadding(0, Md3.dp(this, 12), 0, Md3.dp(this, 16));
        panel.addView(panelBody);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView open = panelButton("Open app", v -> {
            Intent i = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        });
        TextView collapse = panelButton("Collapse", v -> setExpanded(false));
        TextView close = panelButton("Close", v -> {
            new Store(this).setOverlayEnabled(false);
            stopSelf();
        });
        actions.addView(open, weightLp());
        actions.addView(collapse, weightLp());
        actions.addView(close, weightLp());
        panel.addView(actions);
        panel.setVisibility(View.GONE);
        root.addView(panel, new FrameLayout.LayoutParams(
                Md3.dp(this, 300), FrameLayout.LayoutParams.WRAP_CONTENT));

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
        t.setPadding(0, Md3.dp(this, 10), 0, Md3.dp(this, 10));
        t.setOnClickListener(cb);
        return t;
    }

    private void setExpanded(boolean e) {
        expanded = e;
        panel.setVisibility(e ? View.VISIBLE : View.GONE);
        ball.setVisibility(e ? View.GONE : View.VISIBLE);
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
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = (int) e.getRawX() - start[2];
                    int dy = (int) e.getRawY() - start[3];
                    if (Math.abs(dx) > 10 || Math.abs(dy) > 10) moved[0] = true;
                    if (moved[0]) {
                        params.x = start[0] + dx;
                        params.y = start[1] + dy;
                        wm.updateViewLayout(root, params);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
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
        panelHeader.setOnTouchListener(drag);
    }

    private void snapToEdge() {
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int w = root.getWidth();
        int targetX = (params.x + w / 2 < screenW / 2)
                ? Md3.dp(this, 8)
                : screenW - w - Md3.dp(this, 8);
        ValueAnimator anim = ValueAnimator.ofInt(params.x, targetX);
        anim.setDuration(220);
        anim.setInterpolator(new DecelerateInterpolator());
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
            });
            breathe.start();
        } else if (!executing && breathe != null) {
            breathe.cancel();
            breathe = null;
            if (ball != null) { ball.setScaleX(1f); ball.setScaleY(1f); }
        }

        if (!expanded || panelHeader == null) return;
        long now = System.currentTimeMillis();
        long hbAge = LogBus.lastHbMs == 0 ? -1 : (now - LogBus.lastHbMs) / 1000;
        panelHeader.setText("calpipe · "
                + (running ? (executing ? "executing" : "running") : "stopped")
                + " · " + LogBus.backendInfo);
        StringBuilder sb = new StringBuilder();
        sb.append("hb ").append(hbAge < 0 ? "—" : hbAge + "s ago")
          .append(" · last ").append(DaemonService.lastExecInfo).append('\n');
        List<String> lines = LogBus.snapshot();
        int from = Math.max(0, lines.size() - 8);
        for (int i = from; i < lines.size(); i++)
            sb.append(lines.get(i)).append('\n');
        panelBody.setText(sb.toString().trim());
    }

    @Override public void onLog(String line) {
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
