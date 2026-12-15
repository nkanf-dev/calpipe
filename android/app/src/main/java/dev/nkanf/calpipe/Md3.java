package dev.nkanf.calpipe;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Material Design 3 design tokens + components, self-drawn.
 *
 * Why not com.google.android.material: the manual build chain
 * (aapt2 link -> javac -> d8) has no dependency resolution. The
 * material AAR drags appcompat/fragment/activity/coordinatorlayout/
 * recyclerview/transition/lifecycle, each with resources that would
 * need aapt2 compile+merge and R-class generation per package, and
 * its components require AppCompatActivity + a Material3 theme.
 * That is a build-system rewrite for a 70KB app. Instead this file
 * implements the MD3 spec directly: full color scheme roles,
 * dynamic color on API 31+, typography scale, shape scale,
 * state layers (ripple), and component metrics from m3.material.io.
 */
final class Md3 {
    private Md3() {}

    // ------------------------------------------------------------------
    // Color scheme (MD3 baseline purple; dynamic color overrides on 31+)
    // ------------------------------------------------------------------
    static final class Scheme {
        int primary, onPrimary, primaryContainer, onPrimaryContainer;
        int secondary, onSecondary, secondaryContainer, onSecondaryContainer;
        int tertiary, onTertiary, tertiaryContainer, onTertiaryContainer;
        int error, onError, errorContainer, onErrorContainer;
        int surface, onSurface, onSurfaceVariant;
        int surfaceDim, surfaceBright;
        int surfaceContainerLowest, surfaceContainerLow, surfaceContainer;
        int surfaceContainerHigh, surfaceContainerHighest;
        int outline, outlineVariant;
        int inverseSurface, inverseOnSurface, inversePrimary;
        int scrim, shadow;
        boolean dark;
    }

    private static Scheme cached;
    private static int cachedKey;

    static boolean dark(Context c) {
        return (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static Scheme scheme(Context c) {
        boolean dark = dark(c);
        int key = (dark ? 1 : 0) | (Build.VERSION.SDK_INT >= 31 ? 2 : 0);
        if (cached != null && cachedKey == key) return cached;
        Scheme s = dark ? baselineDark() : baselineLight();
        if (Build.VERSION.SDK_INT >= 31) applyDynamic(c, s, dark);
        cached = s;
        cachedKey = key;
        return s;
    }

    private static Scheme baselineLight() {
        Scheme s = new Scheme();
        s.dark = false;
        s.primary = 0xFF6750A4; s.onPrimary = 0xFFFFFFFF;
        s.primaryContainer = 0xFFEADDFF; s.onPrimaryContainer = 0xFF21005D;
        s.secondary = 0xFF625B71; s.onSecondary = 0xFFFFFFFF;
        s.secondaryContainer = 0xFFE8DEF8; s.onSecondaryContainer = 0xFF1D192B;
        s.tertiary = 0xFF7D5260; s.onTertiary = 0xFFFFFFFF;
        s.tertiaryContainer = 0xFFFFD8E4; s.onTertiaryContainer = 0xFF31111D;
        s.error = 0xFFB3261E; s.onError = 0xFFFFFFFF;
        s.errorContainer = 0xFFF9DEDC; s.onErrorContainer = 0xFF410E0B;
        s.surface = 0xFFFEF7FF; s.onSurface = 0xFF1D1B20;
        s.onSurfaceVariant = 0xFF49454F;
        s.surfaceDim = 0xFFDED8E1; s.surfaceBright = 0xFFFEF7FF;
        s.surfaceContainerLowest = 0xFFFFFFFF;
        s.surfaceContainerLow = 0xFFF7F2FA;
        s.surfaceContainer = 0xFFF3EDF7;
        s.surfaceContainerHigh = 0xFFECE6F0;
        s.surfaceContainerHighest = 0xFFE6E0E9;
        s.outline = 0xFF79747E; s.outlineVariant = 0xFFCAC4D0;
        s.inverseSurface = 0xFF322F35; s.inverseOnSurface = 0xFFF5EFF7;
        s.inversePrimary = 0xFFD0BCFF;
        s.scrim = 0xFF000000; s.shadow = 0xFF000000;
        return s;
    }

    private static Scheme baselineDark() {
        Scheme s = new Scheme();
        s.dark = true;
        s.primary = 0xFFD0BCFF; s.onPrimary = 0xFF381E72;
        s.primaryContainer = 0xFF4F378B; s.onPrimaryContainer = 0xFFEADDFF;
        s.secondary = 0xFFCCC2DC; s.onSecondary = 0xFF332D41;
        s.secondaryContainer = 0xFF4A4458; s.onSecondaryContainer = 0xFFE8DEF8;
        s.tertiary = 0xFFEFB8C8; s.onTertiary = 0xFF633B48;
        s.tertiaryContainer = 0xFF7D5260; s.onTertiaryContainer = 0xFFFFD8E4;
        s.error = 0xFFF2B8B5; s.onError = 0xFF601410;
        s.errorContainer = 0xFF8C1D18; s.onErrorContainer = 0xFFF9DEDC;
        s.surface = 0xFF141218; s.onSurface = 0xFFE6E0E9;
        s.onSurfaceVariant = 0xFFCAC4D0;
        s.surfaceDim = 0xFF141218; s.surfaceBright = 0xFF3B383E;
        s.surfaceContainerLowest = 0xFF0F0D13;
        s.surfaceContainerLow = 0xFF1D1B20;
        s.surfaceContainer = 0xFF211F26;
        s.surfaceContainerHigh = 0xFF2B2930;
        s.surfaceContainerHighest = 0xFF36343B;
        s.outline = 0xFF938F99; s.outlineVariant = 0xFF49454F;
        s.inverseSurface = 0xFFE6E0E9; s.inverseOnSurface = 0xFF322F35;
        s.inversePrimary = 0xFF6750A4;
        s.scrim = 0xFF000000; s.shadow = 0xFF000000;
        return s;
    }

    /**
     * Dynamic color: map the system tonal palettes
     * (android.R.color.system_accent1/2/3, system_neutral1/2) onto MD3
     * roles by tone, following the AOSP dynamic-color mapping.
     * Palette suffix -> tone: 0=100, 10=99, 50=95, 100=90, 200=80,
     * 300=70, 400=60, 500=50, 600=40, 700=30, 800=20, 900=10, 1000=0.
     */
    private static void applyDynamic(Context c, Scheme s, boolean dark) {
        try {
            int[] a1 = palette(c, "system_accent1");
            int[] a2 = palette(c, "system_accent2");
            int[] a3 = palette(c, "system_accent3");
            int[] n1 = palette(c, "system_neutral1");
            int[] n2 = palette(c, "system_neutral2");
            if (a1 == null || n1 == null) return; // keep baseline
            if (a2 == null) a2 = a1;
            if (a3 == null) a3 = a1;
            if (n2 == null) n2 = n1;
            // index by tone: [0]=100 [1]=99 [2]=95 [3]=90 [4]=80 [5]=70
            // [6]=60 [7]=50 [8]=40 [9]=30 [10]=20 [11]=10 [12]=0
            if (!dark) {
                s.primary = a1[8]; s.onPrimary = a1[0];
                s.primaryContainer = a1[3]; s.onPrimaryContainer = a1[11];
                s.secondary = a2[8]; s.onSecondary = a2[0];
                s.secondaryContainer = a2[3]; s.onSecondaryContainer = a2[11];
                s.tertiary = a3[8]; s.onTertiary = a3[0];
                s.tertiaryContainer = a3[3]; s.onTertiaryContainer = a3[11];
                s.surface = n1[1]; s.surfaceBright = n1[1];
                s.surfaceDim = mix(n1[2], n1[3], 0.5f);
                s.surfaceContainerLowest = n1[0];
                s.surfaceContainerLow = mix(n1[1], n1[2], 0.55f);
                s.surfaceContainer = n1[2];
                s.surfaceContainerHigh = mix(n1[2], n1[3], 0.55f);
                s.surfaceContainerHighest = n1[3];
                s.onSurface = n1[11];
                s.onSurfaceVariant = n2[9];
                s.outline = n2[7]; s.outlineVariant = n2[4];
                s.inverseSurface = n1[10]; s.inverseOnSurface = n1[2];
                s.inversePrimary = a1[4];
            } else {
                s.primary = a1[4]; s.onPrimary = a1[10];
                s.primaryContainer = a1[9]; s.onPrimaryContainer = a1[3];
                s.secondary = a2[4]; s.onSecondary = a2[10];
                s.secondaryContainer = a2[9]; s.onSecondaryContainer = a2[3];
                s.tertiary = a3[4]; s.onTertiary = a3[10];
                s.tertiaryContainer = a3[9]; s.onTertiaryContainer = a3[3];
                s.surface = mix(n1[11], n1[12], 0.45f); // tone ~6
                s.surfaceDim = s.surface;
                s.surfaceBright = mix(n1[10], n1[11], 0.5f); // tone ~15
                s.surfaceContainerLowest = mix(n1[11], n1[12], 0.75f);
                s.surfaceContainerLow = n1[11];
                s.surfaceContainer = mix(n1[10], n1[11], 0.55f);
                s.surfaceContainerHigh = mix(n1[10], n1[11], 0.25f);
                s.surfaceContainerHighest = n1[10];
                s.onSurface = n1[3];
                s.onSurfaceVariant = n2[4];
                s.outline = n2[6]; s.outlineVariant = n2[9];
                s.inverseSurface = n1[3]; s.inverseOnSurface = n1[10];
                s.inversePrimary = a1[8];
            }
        } catch (Exception ignored) {
            // Dynamic color unavailable (some OEM builds): baseline stands.
        }
    }

    private static int[] palette(Context c, String prefix) {
        String[] suffix = {"0", "10", "50", "100", "200", "300", "400",
                "500", "600", "700", "800", "900", "1000"};
        int[] out = new int[suffix.length];
        for (int i = 0; i < suffix.length; i++) {
            int id = c.getResources().getIdentifier(
                    prefix + "_" + suffix[i], "color", "android");
            if (id == 0) return null;
            out[i] = c.getColor(id);
        }
        return out;
    }

    static int mix(int a, int b, float t) {
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return Color.rgb(r, g, bl);
    }

    /** State-layer overlay: color at alpha over base. */
    static int stateLayer(int base, int layer, float alpha) {
        return mix(base, layer, alpha);
    }

    // ------------------------------------------------------------------
    // Shape scale (dp): extraSmall 4, small 8, medium 12, large 16,
    // extraLarge 28, full = pill.
    // ------------------------------------------------------------------
    static final int SHAPE_XS = 4, SHAPE_S = 8, SHAPE_M = 12,
            SHAPE_L = 16, SHAPE_XL = 28;

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable shape(Context c, int fill, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static GradientDrawable shapeStroke(Context c, int fill, int stroke,
                                       int radiusDp) {
        GradientDrawable g = shape(c, fill, radiusDp);
        g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    /** Ripple state layer clipped to the component shape. */
    static Drawable ripple(Context c, int fill, int rippleColor, int radiusDp) {
        GradientDrawable mask = shape(c, Color.WHITE, radiusDp);
        GradientDrawable content = shape(c, fill, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                content, mask);
    }

    static Drawable rippleStroke(Context c, int fill, int stroke,
                                 int rippleColor, int radiusDp) {
        GradientDrawable mask = shape(c, Color.WHITE, radiusDp);
        GradientDrawable content = shapeStroke(c, fill, stroke, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                content, mask);
    }

    // ------------------------------------------------------------------
    // Typography scale (size sp / line height sp / weight / tracking em)
    // ------------------------------------------------------------------
    enum Type {
        DISPLAY_SMALL(36, 44, 400, 0f),
        HEADLINE_MEDIUM(28, 36, 400, 0f),
        HEADLINE_SMALL(24, 32, 400, 0f),
        TITLE_LARGE(22, 28, 400, 0f),
        TITLE_MEDIUM(16, 24, 500, 0.15f / 16),
        TITLE_SMALL(14, 20, 500, 0.1f / 14),
        BODY_LARGE(16, 24, 400, 0.5f / 16),
        BODY_MEDIUM(14, 20, 400, 0.25f / 14),
        BODY_SMALL(12, 16, 400, 0.4f / 12),
        LABEL_LARGE(14, 20, 500, 0.1f / 14),
        LABEL_MEDIUM(12, 16, 500, 0.5f / 12),
        LABEL_SMALL(11, 16, 500, 0.5f / 11);

        final float size, lineHeight, tracking;
        final int weight;
        Type(float size, float lh, int weight, float tracking) {
            this.size = size; this.lineHeight = lh;
            this.weight = weight; this.tracking = tracking;
        }
    }

    static void applyType(TextView t, Type type) {
        t.setTextSize(type.size);
        t.setLineSpacing(0, type.lineHeight / type.size);
        t.setLetterSpacing(type.tracking);
        t.setTypeface(typeface(type.weight));
    }

    /**
     * Pin the family explicitly. Never Typeface.DEFAULT: OEM font
     * themes (some OEM skins) can remap the default to a serif/italic
     * face, which is exactly what showed up on device in v2.2.
     * Every TextView in the app goes through applyType/text below,
     * or monoTypeface for command output.
     */
    static Typeface typeface(int weight) {
        if (weight >= 500) return Typeface.create("sans-serif-medium",
                Typeface.NORMAL);
        return Typeface.create("sans-serif", Typeface.NORMAL);
    }

    static Typeface monoTypeface() {
        return Typeface.create("monospace", Typeface.NORMAL);
    }

    static TextView text(Context c, String s, Type type, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        applyType(t, type);
        t.setTextColor(color);
        return t;
    }

    // ------------------------------------------------------------------
    // Buttons: height 40dp, pill (full shape), labelLarge, 24dp padding.
    // ------------------------------------------------------------------
    private static Button baseButton(Context c, String label,
                                     View.OnClickListener cb) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        applyType(b, Type.LABEL_LARGE);
        b.setMinHeight(dp(c, 40));
        b.setMinimumHeight(dp(c, 40));
        b.setPadding(dp(c, 24), 0, dp(c, 24), 0);
        b.setStateListAnimator(null);
        b.setOnClickListener(cb);
        // Press feedback: ripple state layer (background) + a small
        // scale dip. Return false so click handling is untouched.
        b.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    v.animate().scaleX(0.97f).scaleY(0.97f)
                            .setDuration(DUR_SHORT)
                            .setInterpolator(EMPHASIZED).start();
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(DUR_SHORT)
                            .setInterpolator(EMPHASIZED).start();
                    break;
            }
            return false;
        });
        return b;
    }

    static Button filledButton(Context c, String label,
                               View.OnClickListener cb) {
        Scheme s = scheme(c);
        Button b = baseButton(c, label, cb);
        b.setTextColor(s.onPrimary);
        b.setBackground(ripple(c, s.primary,
                withAlpha(s.onPrimary, 0.12f), 20));
        return b;
    }

    static Button tonalButton(Context c, String label,
                              View.OnClickListener cb) {
        Scheme s = scheme(c);
        Button b = baseButton(c, label, cb);
        b.setTextColor(s.onSecondaryContainer);
        b.setBackground(ripple(c, s.secondaryContainer,
                withAlpha(s.onSecondaryContainer, 0.12f), 20));
        return b;
    }

    static Button outlinedButton(Context c, String label,
                                 View.OnClickListener cb) {
        Scheme s = scheme(c);
        Button b = baseButton(c, label, cb);
        b.setTextColor(s.primary);
        b.setBackground(rippleStroke(c, Color.TRANSPARENT, s.outline,
                withAlpha(s.primary, 0.12f), 20));
        return b;
    }

    static Button textButton(Context c, String label,
                             View.OnClickListener cb) {
        Scheme s = scheme(c);
        Button b = baseButton(c, label, cb);
        b.setTextColor(s.primary);
        b.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        b.setBackground(ripple(c, Color.TRANSPARENT,
                withAlpha(s.primary, 0.12f), 20));
        return b;
    }

    static Button errorFilledButton(Context c, String label,
                                    View.OnClickListener cb) {
        Scheme s = scheme(c);
        Button b = baseButton(c, label, cb);
        b.setTextColor(s.onError);
        b.setBackground(ripple(c, s.error, withAlpha(s.onError, 0.12f), 20));
        return b;
    }

    static int withAlpha(int color, float alpha) {
        return Color.argb(Math.round(alpha * 255), Color.red(color),
                Color.green(color), Color.blue(color));
    }

    // ------------------------------------------------------------------
    // Cards: filled card = surfaceContainerHighest, shape medium (12),
    // padding 16. Elevated = surfaceContainerLow + elevation 1.
    // ------------------------------------------------------------------
    static LinearLayout filledCard(Context c) {
        Scheme s = scheme(c);
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(shape(c, s.surfaceContainerHighest, SHAPE_M));
        int p = dp(c, 16);
        l.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(c, 16));
        l.setLayoutParams(lp);
        return l;
    }

    static LinearLayout elevatedCard(Context c) {
        Scheme s = scheme(c);
        LinearLayout l = filledCard(c);
        l.setBackground(shape(c, s.surfaceContainerLow, SHAPE_M));
        l.setElevation(dp(c, 1));
        return l;
    }

    static View divider(Context c) {
        Scheme s = scheme(c);
        View v = new View(c);
        v.setBackgroundColor(s.outlineVariant);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1)));
        lp.setMargins(0, dp(c, 12), 0, dp(c, 12));
        v.setLayoutParams(lp);
        return v;
    }

    static LinearLayout row(Context c, View... views) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.setMarginStart(dp(c, 8));
            l.addView(views[i], lp);
        }
        return l;
    }

    static View dot(Context c, int color, int sizeDp) {
        View v = new View(c);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        v.setBackground(g);
        int s = dp(c, sizeDp);
        v.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return v;
    }

    // ------------------------------------------------------------------
    // Icons: 24dp, 2dp stroke, round caps — drawn, no assets.
    // ------------------------------------------------------------------
    enum Icon { ACTIVITY, LIST, SETTINGS, CHECK, CLOSE,
            GRID, PLUG, GLOBE, FILE, TERMINAL }

    static final class IconView extends View {
        private final Icon icon;
        private int color;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconView(Context c, Icon icon, int color) {
            super(c);
            this.icon = icon;
            this.color = color;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setColor(int color) { this.color = color; invalidate(); }

        @Override protected void onMeasure(int w, int h) {
            int s = dp(getContext(), 24);
            setMeasuredDimension(s, s);
        }

        @Override protected void onDraw(Canvas canvas) {
            float u = getWidth() / 24f;
            paint.setColor(color);
            paint.setStrokeWidth(2f * u);
            Path p = new Path();
            switch (icon) {
                case ACTIVITY:
                    p.moveTo(3 * u, 12 * u);
                    p.lineTo(8 * u, 12 * u);
                    p.lineTo(11 * u, 5 * u);
                    p.lineTo(14 * u, 19 * u);
                    p.lineTo(16 * u, 12 * u);
                    p.lineTo(21 * u, 12 * u);
                    canvas.drawPath(p, paint);
                    break;
                case LIST:
                    for (int i = 0; i < 3; i++) {
                        float y = (6 + i * 6) * u;
                        canvas.drawLine(9 * u, y, 20 * u, y, paint);
                        paint.setStyle(Paint.Style.FILL);
                        canvas.drawCircle(4.5f * u, y, 1.4f * u, paint);
                        paint.setStyle(Paint.Style.STROKE);
                    }
                    break;
                case SETTINGS: {
                    canvas.drawCircle(12 * u, 12 * u, 3.2f * u, paint);
                    for (int i = 0; i < 8; i++) {
                        double a = i * Math.PI / 4;
                        float x1 = 12 * u + (float) Math.cos(a) * 6.2f * u;
                        float y1 = 12 * u + (float) Math.sin(a) * 6.2f * u;
                        float x2 = 12 * u + (float) Math.cos(a) * 9f * u;
                        float y2 = 12 * u + (float) Math.sin(a) * 9f * u;
                        canvas.drawLine(x1, y1, x2, y2, paint);
                    }
                    break;
                }
                case CHECK:
                    p.moveTo(5 * u, 12.5f * u);
                    p.lineTo(10 * u, 17.5f * u);
                    p.lineTo(19 * u, 6.5f * u);
                    canvas.drawPath(p, paint);
                    break;
                case GRID:
                    // four rounded squares: extensions / features
                    for (int gx = 0; gx < 2; gx++)
                        for (int gy = 0; gy < 2; gy++)
                            canvas.drawRoundRect((4 + gx * 9) * u,
                                    (4 + gy * 9) * u, (11 + gx * 9) * u,
                                    (11 + gy * 9) * u, 2 * u, 2 * u, paint);
                    break;
                case TERMINAL:
                    canvas.drawRoundRect(3 * u, 5 * u, 21 * u, 19 * u,
                            2 * u, 2 * u, paint);
                    p.moveTo(7 * u, 10 * u);
                    p.lineTo(10.5f * u, 12.5f * u);
                    p.lineTo(7 * u, 15 * u);
                    canvas.drawPath(p, paint);
                    canvas.drawLine(12.5f * u, 15.5f * u, 17 * u, 15.5f * u,
                            paint);
                    break;
                case PLUG:
                    canvas.drawLine(9 * u, 3 * u, 9 * u, 8 * u, paint);
                    canvas.drawLine(15 * u, 3 * u, 15 * u, 8 * u, paint);
                    p.moveTo(6 * u, 8 * u);
                    p.lineTo(18 * u, 8 * u);
                    p.lineTo(18 * u, 12 * u);
                    p.quadTo(18 * u, 17 * u, 12 * u, 17 * u);
                    p.quadTo(6 * u, 17 * u, 6 * u, 12 * u);
                    p.close();
                    canvas.drawPath(p, paint);
                    canvas.drawLine(12 * u, 17 * u, 12 * u, 21 * u, paint);
                    break;
                case GLOBE:
                    canvas.drawCircle(12 * u, 12 * u, 8.5f * u, paint);
                    canvas.drawLine(3.5f * u, 12 * u, 20.5f * u, 12 * u,
                            paint);
                    canvas.drawOval(8 * u, 3.5f * u, 16 * u, 20.5f * u,
                            paint);
                    break;
                case FILE:
                    p.moveTo(6 * u, 3 * u);
                    p.lineTo(14 * u, 3 * u);
                    p.lineTo(18 * u, 7 * u);
                    p.lineTo(18 * u, 21 * u);
                    p.lineTo(6 * u, 21 * u);
                    p.close();
                    canvas.drawPath(p, paint);
                    p.reset();
                    p.moveTo(14 * u, 3 * u);
                    p.lineTo(14 * u, 7 * u);
                    p.lineTo(18 * u, 7 * u);
                    canvas.drawPath(p, paint);
                    canvas.drawLine(12 * u, 17 * u, 12 * u, 11 * u, paint);
                    p.reset();
                    p.moveTo(9.5f * u, 13.5f * u);
                    p.lineTo(12 * u, 11 * u);
                    p.lineTo(14.5f * u, 13.5f * u);
                    canvas.drawPath(p, paint);
                    break;
                case CLOSE:
                    canvas.drawLine(6 * u, 6 * u, 18 * u, 18 * u, paint);
                    canvas.drawLine(18 * u, 6 * u, 6 * u, 18 * u, paint);
                    break;
            }
        }
    }

    // ------------------------------------------------------------------
    // Motion (MD3): emphasized easing cubic-bezier(0.2, 0, 0, 1);
    // short 150-200ms for small/local, medium 250-300ms for page-level.
    // ------------------------------------------------------------------
    static final Interpolator EMPHASIZED = new PathInterpolator(0.2f, 0f, 0f, 1f);
    static final int DUR_SHORT = 180;
    static final int DUR_MEDIUM = 300;

    /** Fade + slide a view in from dxDp horizontally (sign = direction). */
    static void enterSlide(View v, float dxDp) {
        v.animate().cancel();
        v.setAlpha(0f);
        v.setTranslationX(dp(v.getContext(), dxDp));
        v.animate().alpha(1f).translationX(0f)
                .setDuration(DUR_MEDIUM).setInterpolator(EMPHASIZED).start();
    }

    /** Stagger fade+rise over a container's direct children. */
    static void staggerIn(LinearLayout parent) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            child.animate().cancel();
            child.setAlpha(0f);
            child.setTranslationY(dp(parent.getContext(), 12));
            child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(i * 40L)
                    .setDuration(DUR_MEDIUM).setInterpolator(EMPHASIZED)
                    .start();
        }
    }

    // ------------------------------------------------------------------
    // MD3 segmented button (single-select): height fixed 40dp, outlined
    // full-shape container, secondaryContainer thumb that slides to the
    // selected segment, check icon on the selected segment.
    //
    // Height is pinned in onMeasure AND in the LayoutParams we hand
    // out: v2.2 let segment children ask for MATCH_PARENT height
    // inside a wrap-content container, which in a fixed-height parent
    // (the guide column) resolved to the full available height and
    // ate half the screen.
    // ------------------------------------------------------------------
    static final class SegmentedView extends FrameLayout {
        interface Listener { void onSelect(int index); }

        private final View thumb;
        private final LinearLayout row;
        private final IconView[] checks;
        private final TextView[] labels;
        private final LinearLayout[] segments;
        private int selected;
        private Listener listener;

        SegmentedView(Context c, String[] texts, int initial) {
            super(c);
            Scheme s = scheme(c);
            selected = initial;
            setBackground(shapeStroke(c, Color.TRANSPARENT, s.outline, 20));
            setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 40)));

            thumb = new View(c);
            thumb.setBackground(shape(c, s.secondaryContainer, 20));
            addView(thumb, new FrameLayout.LayoutParams(0,
                    FrameLayout.LayoutParams.MATCH_PARENT));

            row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            checks = new IconView[texts.length];
            labels = new TextView[texts.length];
            segments = new LinearLayout[texts.length];
            for (int i = 0; i < texts.length; i++) {
                final int idx = i;
                if (i > 0) {
                    View div = new View(c);
                    div.setBackgroundColor(s.outline);
                    row.addView(div, new LinearLayout.LayoutParams(
                            Math.max(1, dp(c, 1)),
                            LinearLayout.LayoutParams.MATCH_PARENT));
                }
                LinearLayout seg = new LinearLayout(c);
                seg.setOrientation(LinearLayout.HORIZONTAL);
                seg.setGravity(Gravity.CENTER);
                seg.setPadding(dp(c, 8), 0, dp(c, 8), 0);
                seg.setBackground(ripple(c, Color.TRANSPARENT,
                        withAlpha(s.onSurface, 0.12f), 20));
                seg.setOnClickListener(v -> {
                    if (selected != idx) {
                        setSelected(idx, true);
                        if (listener != null) listener.onSelect(idx);
                    }
                });
                checks[i] = new IconView(c, Icon.CHECK,
                        s.onSecondaryContainer);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        dp(c, 18), dp(c, 18));
                clp.setMarginEnd(dp(c, 6));
                seg.addView(checks[i], clp);
                labels[i] = text(c, texts[i], Type.LABEL_LARGE, s.onSurface);
                labels[i].setSingleLine(true);
                seg.addView(labels[i]);
                segments[i] = seg;
                row.addView(seg, new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.MATCH_PARENT, 1f));
            }
            addView(row, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            paint();
            // Position the thumb once laid out (no animation first time).
            row.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                    moveThumb(false));
        }

        void setListener(Listener l) { listener = l; }
        int selected() { return selected; }

        void setSelected(int idx, boolean animate) {
            selected = idx;
            paint();
            moveThumb(animate);
        }

        private void paint() {
            Scheme s = scheme(getContext());
            for (int i = 0; i < segments.length; i++) {
                boolean sel = i == selected;
                checks[i].setVisibility(sel ? View.VISIBLE : View.GONE);
                labels[i].setTextColor(sel
                        ? s.onSecondaryContainer : s.onSurface);
            }
        }

        private void moveThumb(boolean animate) {
            if (segments.length == 0) return;
            View seg = segments[selected];
            if (seg.getWidth() == 0) return; // layout listener will retry
            float targetX = seg.getLeft() + row.getLeft();
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) thumb.getLayoutParams();
            if (lp.width != seg.getWidth()) {
                lp.width = seg.getWidth();
                thumb.setLayoutParams(lp);
            }
            thumb.animate().cancel();
            if (animate) {
                thumb.animate().translationX(targetX)
                        .setDuration(DUR_MEDIUM)
                        .setInterpolator(EMPHASIZED).start();
            } else {
                thumb.setTranslationX(targetX);
            }
        }

        @Override protected void onMeasure(int w, int h) {
            // 40dp, always. Never let a parent stretch this control.
            int height = dp(getContext(), 40);
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(height,
                    MeasureSpec.EXACTLY));
        }
    }

    // ------------------------------------------------------------------
    // MD3 switch: track 52x32, thumb 16 (off) / 24 (on, with check),
    // on = primary track; off = surfaceContainerHighest + outline.
    // ------------------------------------------------------------------
    static final class SwitchView extends View {
        private boolean checked;
        private float anim; // 0 off, 1 on
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private OnClickListener listener;

        SwitchView(Context c) {
            super(c);
            setClickable(true);
            super.setOnClickListener(v -> {
                setChecked(!checked, true);
                if (listener != null) listener.onClick(this);
            });
        }

        @Override public void setOnClickListener(OnClickListener l) {
            listener = l;
        }

        boolean isChecked() { return checked; }

        void setChecked(boolean value, boolean animate) {
            checked = value;
            if (animate) {
                animate().cancel();
                final float from = anim, to = value ? 1f : 0f;
                android.animation.ValueAnimator va =
                        android.animation.ValueAnimator.ofFloat(from, to);
                va.setDuration(DUR_SHORT);
                va.setInterpolator(EMPHASIZED);
                va.addUpdateListener(a -> {
                    anim = (float) a.getAnimatedValue();
                    invalidate();
                });
                va.start();
            } else {
                anim = value ? 1f : 0f;
                invalidate();
            }
        }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(dp(getContext(), 52), dp(getContext(), 32));
        }

        @Override protected void onDraw(Canvas canvas) {
            Context c = getContext();
            Scheme s = scheme(c);
            float w = getWidth(), h = getHeight();
            float r = h / 2f;
            int track = mix(s.surfaceContainerHighest, s.primary, anim);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(track);
            canvas.drawRoundRect(0, 0, w, h, r, r, paint);
            if (anim < 1f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1, dp(c, 2)));
                paint.setColor(withAlpha(s.outline, 1f - anim));
                float inset = paint.getStrokeWidth() / 2f;
                canvas.drawRoundRect(inset, inset, w - inset, h - inset,
                        r, r, paint);
            }
            float thumbR = dp(c, 8) + (dp(c, 12) - dp(c, 8)) * anim;
            float cx = r + (w - 2 * r) * anim;
            int thumb = mix(s.outline, s.onPrimary, anim);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(thumb);
            canvas.drawCircle(cx, h / 2f, thumbR, paint);
            if (anim > 0.5f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(c, 2));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setColor(withAlpha(s.onPrimaryContainer,
                        (anim - 0.5f) * 2f));
                float u = dp(c, 1);
                Path p = new Path();
                p.moveTo(cx - 5 * u, h / 2f);
                p.lineTo(cx - 1.5f * u, h / 2f + 3.5f * u);
                p.lineTo(cx + 5 * u, h / 2f - 3.5f * u);
                canvas.drawPath(p, paint);
            }
        }
    }
}
