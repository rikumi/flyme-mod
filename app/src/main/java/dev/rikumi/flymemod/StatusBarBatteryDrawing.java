package dev.rikumi.flymemod;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

/** Dynamic charge fill and percentage over the source SystemUI's unmodified artwork. */
final class StatusBarBatteryDrawing {
    private static final Typeface BOLD_SANS = Typeface.create("sans-serif", Typeface.BOLD);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final PorterDuffXfermode knockout = new PorterDuffXfermode(PorterDuff.Mode.CLEAR);
    private final Rect progressRect = new Rect();
    private final Rect boltRect = new Rect();
    private StatusBarIconAssets source;
    private int lastStyle = -1;
    private boolean lastInside;
    private Drawable frame, fill, inactiveFill, bolt;

    void draw(StatusBarIconAssets assets, Canvas canvas, int style, int width, int height, int level, int tint,
              boolean charging, boolean powerSave, boolean percentage) {
        boolean hyper = style == StatusBarIconStyle.HYPER_OS;
        boolean inside = hyper && percentage;
        if (source != assets || lastStyle != style || lastInside != inside) {
            source = assets; lastStyle = style; lastInside = inside;
            frame = assets.battery(style, inside ? "inside_frame" : "frame");
            fill = assets.battery(style, inside ? "inside_fill" : "fill");
            inactiveFill = assets.battery(style, inside ? "inside_fill" : "fill");
            bolt = assets.battery(style, "charging");
        }
        if (frame == null || fill == null || width <= 0 || height <= 0) return;
        boolean vertical = style == StatusBarIconStyle.COLOR_OS_VERTICAL;
        int saved = percentage && !vertical ? canvas.saveLayer(0f, 0f, width, height, null) : canvas.save();
        int fillColor = assets.batteryColor(style, charging, powerSave, level, tint);
        int contrast = Color.red(fillColor) * 299 + Color.green(fillColor) * 587 + Color.blue(fillColor) * 114 >= 128000 ? Color.BLACK : Color.WHITE;
        frame.setBounds(0, 0, width, height); fill.setBounds(0, 0, width, height);
        frame.setTint(tint);
        if (hyper) {
            // Match the native layer-list: translucent background first, core on top.
            frame.draw(canvas);
        }
        if (!hyper) {
            // ColorOS uses the solid silhouette for both charge layers;
            // its separate frame asset is an unwanted opaque hairline outline.
            // A hardware canvas can retain the vector tree until RenderThread
            // draws it. Never mutate the background tree into the opaque fill.
            inactiveFill.setBounds(0, 0, width, height);
            inactiveFill.setTint(tint); inactiveFill.setAlpha(102); inactiveFill.draw(canvas);
        }
        fill.setTint(fillColor); fill.setAlpha(255);
        Rect progressBounds = frame.getBounds();
        // HyperOS vectors already contain their native padding. Clip in the
        // actual core, keeping the normal and internal-percentage artwork intact.
        if (hyper) {
            progressRect.left = Math.round(width * (inside ? 2.6f : 4.954f) / 28f);
            progressRect.top = Math.round(height * (inside ? 3.88f : 6.47f) / 20f);
            progressRect.right = Math.round(width * (inside ? 25.594f : 21.515f) / 28f);
            progressRect.bottom = Math.round(height * (inside ? 16.12f : 13.531f) / 20f);
            progressBounds = progressRect;
        }
        float fraction = Math.max(0f, Math.min(1f, level / 100f));
        int progress = canvas.save();
        clipProgress(canvas, vertical, progressBounds, fraction);
        fill.draw(canvas); canvas.restoreToCount(progress);
        if (percentage && !vertical) {
            String text = Integer.toString(Math.max(0, Math.min(100, level)));
            paint.setColor(tint); paint.setTypeface(BOLD_SANS);
            paint.setTextAlign(Paint.Align.CENTER); paint.setTextSize(hyper ? height * 9.599976f / 20f : height * (vertical ? .36f : .75f));
            float measuredWidth = paint.measureText(text);
            if (measuredWidth > width * .77f) paint.setTextSize(paint.getTextSize() * width * .77f / measuredWidth);
            float x = width * (hyper ? (28f - 1.3399963f) / 56f : .477f);
            float y = (height - paint.ascent() - paint.descent()) / 2f;
            // Clear the digits out of this isolated battery layer, uniformly
            // across charged and uncharged areas. Never clear the parent status bar.
            paint.setColor(Color.BLACK);
            paint.setXfermode(knockout);
            try { canvas.drawText(text, x, y, paint); }
            finally { paint.setXfermode(null); }
        } else if (charging && bolt != null) {
            int w = hyper ? width : Math.round(width * (vertical ? .6f : .3f));
            int h = hyper ? height : Math.round(height * .8f);
            boltRect.left = (width - w) / 2;
            boltRect.top = (height - h) / 2;
            boltRect.right = (width + w) / 2;
            boltRect.bottom = (height + h) / 2;
            StatusBarIconAssets.fit(bolt, boltRect); bolt.setTint(contrast); bolt.draw(canvas);
        }
        canvas.restoreToCount(saved);
    }
    private static void clipProgress(Canvas canvas, boolean vertical, Rect bounds, float fraction) {
        if (vertical) {
            // The 8x16 source vector's body runs from y=2.33 to y=14.
            // Its empty top/bottom padding must not count towards charge progress.
            // Include the terminal (y=1.33) only when the battery is actually full.
            float top = bounds.top + bounds.height() * (fraction >= 1f ? 1.33f : 2.33f) / 16f;
            float bottom = bounds.top + bounds.height() * 14f / 16f;
            canvas.clipRect(bounds.left, bottom - (bottom - top) * fraction, bounds.right, bottom);
        }
        else canvas.clipRect(bounds.left, bounds.top, bounds.left + bounds.width() * fraction, bounds.bottom);
    }
}
