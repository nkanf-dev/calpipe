package dev.nkanf.calpipe;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared visual language: clean cards, one accent, dark-mode aware.
 *  Pure system widgets + self-drawn shapes, zero dependencies. */
final class Ui {
    private Ui() {}

    static boolean dark(Context c) {
        return (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static int bg(Context c)      { return dark(c) ? 0xFF101418 : 0xFFF4F6F8; }
    static int card(Context c)    { return dark(c) ? 0xFF1A2129 : 0xFFFFFFFF; }
    static int text(Context c)    { return dark(c) ? 0xFFE8EEF4 : 0xFF16202A; }
    static int muted(Context c)   { return dark(c) ? 0xFF8FA3B5 : 0xFF5C7186; }
    static int accent(Context c)  { return 0xFF2E9E5B; }
    static int warn(Context c)    { return 0xFFE0A100; }
    static int danger(Context c)  { return 0xFFD64545; }
    static int divider(Context c) { return dark(c) ? 0xFF26313D : 0xFFE1E8EF; }

    static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rounded(Context c, int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static LinearLayout cardLayout(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(rounded(c, card(c), 16));
        int p = dp(c, 16);
        l.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(c, 12));
        l.setLayoutParams(lp);
        return l;
    }

    static TextView label(Context c, String s) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(12);
        t.setTextColor(muted(c));
        t.setAllCaps(true);
        t.setLetterSpacing(0.08f);
        return t;
    }

    static TextView value(Context c, String s) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(15);
        t.setTextColor(text(c));
        return t;
    }

    static TextView title(Context c, String s) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(22);
        t.setTextColor(text(c));
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    static Button primary(Context c, String s, View.OnClickListener cb) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setBackground(rounded(c, accent(c), 12));
        b.setOnClickListener(cb);
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        return b;
    }

    static Button ghost(Context c, String s, View.OnClickListener cb) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(text(c));
        GradientDrawable g = rounded(c, Color.TRANSPARENT, 12);
        g.setStroke(dp(c, 1), divider(c));
        b.setBackground(g);
        b.setOnClickListener(cb);
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        return b;
    }

    static Button dangerBtn(Context c, String s, View.OnClickListener cb) {
        Button b = primary(c, s, cb);
        b.setBackground(rounded(c, danger(c), 12));
        return b;
    }

    static LinearLayout row(Context c, View... views) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        for (View v : views) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4));
            l.addView(v, lp);
        }
        return l;
    }

    /** Status dot view. */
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
}
