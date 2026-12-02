package dev.rikumi.flymemod;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

/** Small RAT text using Rubik, with native ImageView tint/state. */
final class NetworkTypeDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ColorStateList tint = ColorStateList.valueOf(Color.WHITE);
    private String text = "";
    private Typeface face;
    private float size;
    private int limit, width = 1, height = 1, alpha = 255;

    NetworkTypeDrawable() { paint.setFakeBoldText(true); }

    boolean update(String value, Typeface typeface, float textSize, int maxWidth) {
        if (text.equals(value) && face == typeface && size == textSize && limit == maxWidth) return false;
        text = value; face = typeface; size = textSize; limit = maxWidth;
        paint.setTypeface(typeface); paint.setTextSize(textSize); paint.setTextScaleX(1f);
        float measured = paint.measureText(text);
        if (measured > maxWidth && maxWidth > 0) paint.setTextScaleX(maxWidth / measured);
        width = Math.max(1, (int) Math.ceil(paint.measureText(text)));
        height = Math.max(1, (int) Math.ceil(paint.descent() - paint.ascent()));
        invalidateSelf();
        return true;
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty() || text.isEmpty()) return;
        paint.setColor(tint.getColorForState(getState(), tint.getDefaultColor()));
        paint.setAlpha(Color.alpha(paint.getColor()) * alpha / 255);
        float scale = Math.min(bounds.width() / (float) width, bounds.height() / (float) height);
        int saved = canvas.save();
        try {
            canvas.translate(bounds.left + (bounds.width() - width * scale) / 2f,
                    bounds.top + (bounds.height() - height * scale) / 2f);
            canvas.scale(scale, scale);
            canvas.drawText(text, 0f, -paint.ascent(), paint);
        } finally { canvas.restoreToCount(saved); }
    }
    @Override public int getIntrinsicWidth() { return width; }
    @Override public int getIntrinsicHeight() { return height; }
    @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public void setTintList(ColorStateList colors) { tint = colors == null ? ColorStateList.valueOf(Color.WHITE) : colors; invalidateSelf(); }
    @Override public boolean isStateful() { return tint.isStateful(); }
    @Override protected boolean onStateChange(int[] state) { invalidateSelf(); return true; }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
