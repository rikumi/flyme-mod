package dev.rikumi.flymemod;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/** Extracted SystemUI vectors in native bounds, including the merged SIM rendering path. */
final class StatusBarSignalDrawable extends Drawable implements Drawable.Callback {
    private static volatile Class<?> cellularClass;
    private StatusBarIconStyle.Signal signal;
    private int lastCellularLevel = Integer.MIN_VALUE;
    private final Drawable source;
    private final boolean liveCellular;
    private final int style, width, height;
    private final float horizontalInset;
    private final StatusBarIconAssets assets;
    private final Rect areaRect = new Rect();
    private Drawable artwork;
    private StatusBarIconStyle.Signal rendered;
    private ColorFilter filter;
    private ColorStateList tint = ColorStateList.valueOf(Color.WHITE);
    private int alpha = 255;
    private WifiIconDetails wifiDetails;
    private float density;
    void wifiDetails(WifiIconDetails details, float density) {
        wifiDetails = details; this.density = density; invalidateSelf();
    }
    void updateSignal(StatusBarIconStyle.Signal next) {
        if (liveCellular) {
            syncLiveCellular();
            return;
        }
        if (next != null && !next.equals(signal)) {
            signal = next;
            invalidateSelf();
        }
    }

    StatusBarSignalDrawable(StatusBarIconAssets assets, StatusBarIconStyle.Signal signal, int style, Drawable original) {
        this.assets = assets; this.signal = signal; this.style = style; source = original; liveCellular = isCellular(original);
        Drawable full = style == 0 ? original : assets.signal(style, new StatusBarIconStyle.Signal(signal.wifi(), 4, 4, false));
        int sourceWidth = full == null ? original.getIntrinsicWidth() : full.getIntrinsicWidth();
        horizontalInset = style == 0 ? 0f : Math.min(Math.max(0, sourceWidth / 4), assets.signalInset(style));
        width = sourceWidth - Math.round(2 * horizontalInset);
        height = full == null ? original.getIntrinsicHeight() : full.getIntrinsicHeight();
    }
    static boolean isCellular(Drawable source) {
        if (source == null) return false;
        Class<?> cls = cellularClass;
        if (cls != null) return cls.isInstance(source);
        if (source.getClass().getName().equals("com.android.settingslib.graph.SignalDrawable")) {
            cellularClass = source.getClass();
            return true;
        }
        return false;
    }
    boolean wraps(Drawable original, int targetStyle) {
        return liveCellular && source == original && style == targetStyle;
    }
    void syncLiveCellular() {
        if (!liveCellular) return;
        int level = source.getLevel();
        StatusBarIconStyle.Signal current = StatusBarIconStyle.cellular(level);
        lastCellularLevel = level;
        if (!current.equals(signal)) {
            signal = current;
        }
        invalidateSelf();
    }
    void syncTint(ColorStateList colors) {
        if (colors != null && colors != tint) {
            tint = colors;
        }
    }
    void connect() { if (liveCellular) source.setCallback(this); }
    int nativeHeight() { return source.getIntrinsicHeight(); }
    static boolean unavailable(Drawable drawable) {
        if (drawable instanceof StatusBarSignalDrawable styled) {
            StatusBarIconStyle.Signal current = styled.liveCellular
                    ? StatusBarIconStyle.cellular(styled.source.getLevel()) : styled.signal;
            return !current.wifi() && current.unavailable();
        }
        return isCellular(drawable) && StatusBarIconStyle.cellular(drawable.getLevel()).unavailable();
    }
    boolean colorOs() { return style == StatusBarIconStyle.COLOR_OS || style == StatusBarIconStyle.COLOR_OS_VERTICAL; }
    @Override public void invalidateDrawable(Drawable who) {
        if (liveCellular && who == source) {
            int level = source.getLevel();
            if (level != lastCellularLevel) {
                signal = StatusBarIconStyle.cellular(level);
                lastCellularLevel = level;
            }
        }
        invalidateSelf();
    }
    @Override public void scheduleDrawable(Drawable who, Runnable what, long when) { scheduleSelf(what, when); }
    @Override public void unscheduleDrawable(Drawable who, Runnable what) { unscheduleSelf(what); }
    @Override public void draw(Canvas canvas) {
        if (liveCellular) {
            int level = source.getLevel();
            if (level != lastCellularLevel) {
                signal = StatusBarIconStyle.cellular(level);
                lastCellularLevel = level;
            }
        }
        Rect bounds = getBounds(); if (bounds.isEmpty()) return;
        if (!signal.equals(rendered)) { artwork = style == 0 ? source : assets.signal(style, signal); rendered = signal; }
        if (artwork == null) return;
        // Trim transparent side padding while keeping the source glyph's size.
        // Translate the canvas to preserve the source glyph size.
        Rect area = bounds;
        float offset = 0f;
        if (horizontalInset > 0 && !signal.unavailable()) {
            float scale = Math.min(bounds.width() / (float) Math.max(1, width),
                    bounds.height() / (float) Math.max(1, height));
            offset = horizontalInset * scale;
            areaRect.left = bounds.left;
            areaRect.top = bounds.top;
            areaRect.right = bounds.right + Math.round(2 * offset);
            areaRect.bottom = bounds.bottom;
            area = areaRect;
        }
        StatusBarIconAssets.fit(artwork, area);
        artwork.setTintList(tint); artwork.setAlpha(alpha); artwork.setColorFilter(filter);
        int saved = canvas.save();
        try {
            if (offset != 0f) canvas.translate(-offset, 0);
            if (signal.wifi() && style != StatusBarIconStyle.DEFAULT)
                canvas.translate(.5f * density, colorOs() ? 0f : -.5f * density);
            artwork.draw(canvas);
        } finally {
            canvas.restoreToCount(saved);
        }
        if (signal.wifi() && wifiDetails != null && !signal.unavailable())
            wifiDetails.draw(canvas, bounds, density, tint.getColorForState(getState(), tint.getDefaultColor()), alpha, style);
    }
    @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter filter) { this.filter = filter; invalidateSelf(); }
    @Override public void setTintList(ColorStateList colors) { tint = colors == null ? ColorStateList.valueOf(Color.WHITE) : colors; invalidateSelf(); }
    @Override public boolean isStateful() { return tint.isStateful(); }
    @Override protected boolean onStateChange(int[] state) { invalidateSelf(); return true; }
    @Override public int getIntrinsicWidth() { return width; }
    @Override public int getIntrinsicHeight() { return height; }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
