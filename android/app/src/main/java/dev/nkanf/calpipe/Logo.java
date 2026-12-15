package dev.nkanf.calpipe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * calpipe mark, drawn from the same geometry as the launcher icon
 * (res/drawable/ic_launcher_foreground.xml): a calendar page whose
 * body holds a terminal prompt, with a pipe elbow leaving the page
 * at the lower right — calendar in, shell out.
 */
final class Logo {
    private Logo() {}

    static final class LogoView extends View {
        private final int pageColor, bandColor, glyphColor;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        LogoView(Context c, int pageColor, int bandColor, int glyphColor) {
            super(c);
            this.pageColor = pageColor;
            this.bandColor = bandColor;
            this.glyphColor = glyphColor;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Logo.draw(canvas, getWidth() / 2f, getHeight() / 2f,
                    Math.min(getWidth(), getHeight()),
                    pageColor, bandColor, glyphColor, paint);
        }
    }

    /** Draw the mark centered at (cx, cy) inside a square of {@code size} px.
     *  Geometry mirrors the 108-unit adaptive-icon foreground, scaled. */
    static void draw(Canvas canvas, float cx, float cy, float size,
                     int pageColor, int bandColor, int glyphColor, Paint p) {
        float u = size / 108f;
        float ox = cx - 54 * u, oy = cy - 54 * u;
        p.setStyle(Paint.Style.FILL);

        // Pipe elbow behind the page: vertical drop + horizontal run,
        // round joints, leaving the page at lower right.
        p.setColor(bandColor);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(7 * u);
        Path pipe = new Path();
        pipe.moveTo(ox + 82 * u, oy + 58 * u);
        pipe.lineTo(ox + 82 * u, oy + 84 * u);
        pipe.lineTo(ox + 58 * u, oy + 84 * u);
        canvas.drawPath(pipe, p);
        // Pipe mouth.
        p.setStyle(Paint.Style.FILL);
        canvas.drawCircle(ox + 58 * u, oy + 84 * u, 5.5f * u, p);

        // Calendar page.
        p.setColor(pageColor);
        RectF page = new RectF(ox + 28 * u, oy + 30 * u,
                ox + 80 * u, oy + 78 * u);
        canvas.drawRoundRect(page, 8 * u, 8 * u, p);
        // Header band (clipped to page top corners by overdrawing page
        // color below the band's lower edge is unnecessary: band is a
        // rounded-top rect drawn inside the page bounds).
        p.setColor(bandColor);
        RectF band = new RectF(ox + 28 * u, oy + 30 * u,
                ox + 80 * u, oy + 44 * u);
        canvas.drawRoundRect(band, 8 * u, 8 * u, p);
        canvas.drawRect(ox + 28 * u, oy + 38 * u, ox + 80 * u, oy + 44 * u, p);
        // Binder rings.
        p.setStrokeWidth(5 * u);
        p.setStyle(Paint.Style.STROKE);
        canvas.drawLine(ox + 40 * u, oy + 24 * u, ox + 40 * u, oy + 36 * u, p);
        canvas.drawLine(ox + 68 * u, oy + 24 * u, ox + 68 * u, oy + 36 * u, p);

        // Terminal prompt: chevron + underscore.
        p.setColor(glyphColor);
        p.setStrokeWidth(6 * u);
        p.setStrokeJoin(Paint.Join.ROUND);
        Path chev = new Path();
        chev.moveTo(ox + 40 * u, oy + 54 * u);
        chev.lineTo(ox + 50 * u, oy + 61 * u);
        chev.lineTo(ox + 40 * u, oy + 68 * u);
        canvas.drawPath(chev, p);
        canvas.drawLine(ox + 55 * u, oy + 68 * u, ox + 68 * u, oy + 68 * u, p);
        p.setStyle(Paint.Style.FILL);
    }
}
