package dev.nkanf.calpipe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** Foreground service carrying a draggable status overlay. */
public class OverlayService extends Service implements LogBus.Listener {
    private WindowManager wm;
    private LinearLayout root;
    private TextView body;
    private TextView header;
    private boolean expanded = true;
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
        Notification n = new Notification.Builder(this, "calpipe")
                .setContentTitle("calpipe overlay")
                .setContentText("overlay running")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .build();
        startForeground(1, n);
        buildOverlay();
        LogBus.addListener(this);
        handler.post(ticker);
        LogBus.log("overlay service started");
    }

    private void buildOverlay() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.argb(220, 20, 20, 24));
        root.setPadding(24, 16, 24, 16);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        header = new TextView(this);
        header.setText("calpipe");
        header.setTextColor(Color.WHITE);
        header.setTextSize(14);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        top.addView(header, hp);
        Button close = new Button(this);
        close.setText("×");
        close.setOnClickListener(v -> stopSelf());
        top.addView(close);
        root.addView(top);

        body = new TextView(this);
        body.setTextColor(Color.rgb(180, 255, 180));
        body.setTextSize(11);
        body.setMaxLines(12);
        root.addView(body);

        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        p.x = 40; p.y = 200;

        // Drag to move; a tap (minimal movement) toggles expand/collapse.
        final int[] start = new int[4];
        final long[] downAt = new long[1];
        root.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = p.x; start[1] = p.y;
                    start[2] = (int) e.getRawX(); start[3] = (int) e.getRawY();
                    downAt[0] = System.currentTimeMillis();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    p.x = start[0] + (int) e.getRawX() - start[2];
                    p.y = start[1] + (int) e.getRawY() - start[3];
                    wm.updateViewLayout(root, p);
                    return true;
                case MotionEvent.ACTION_UP:
                    int dx = Math.abs((int) e.getRawX() - start[2]);
                    int dy = Math.abs((int) e.getRawY() - start[3]);
                    if (dx < 12 && dy < 12
                            && System.currentTimeMillis() - downAt[0] < 400) {
                        expanded = !expanded;
                        body.setVisibility(expanded ? View.VISIBLE : View.GONE);
                    }
                    return true;
            }
            return false;
        });
        wm.addView(root, p);
        refresh();
    }

    private void refresh() {
        if (body == null) return;
        long now = System.currentTimeMillis();
        long up = (now - LogBus.serviceStartMs) / 1000;
        String hb = LogBus.lastObserverMs == 0 ? "no observer event yet"
                : "last observer " + (now - LogBus.lastObserverMs) / 1000 + "s ago";
        String scan = LogBus.scanIntervalMs == 0 ? "scan off"
                : "scan " + LogBus.scanIntervalMs / 1000 + "s";
        header.setText("calpipe daemon=" + LogBus.daemonState + " · " + scan
                + " · up " + up + "s · " + hb);
        List<String> lines = LogBus.snapshot();
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, lines.size() - 10);
        for (int i = from; i < lines.size(); i++) sb.append(lines.get(i)).append('\n');
        body.setText(sb.toString().trim());
    }

    @Override public void onLog(String line) {
        handler.post(this::refresh);
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(ticker);
        LogBus.removeListener(this);
        if (root != null) wm.removeView(root);
        LogBus.log("overlay service stopped");
        super.onDestroy();
    }
}
