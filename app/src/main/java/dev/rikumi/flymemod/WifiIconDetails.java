package dev.rikumi.flymemod;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;

/** Small status indicators kept within the Wi-Fi icon's existing measured slot. */
final class WifiIconDetails {
    private static final Typeface BOLD_SANS = Typeface.create("sans-serif", Typeface.BOLD);
    private static final java.util.regex.Pattern VERSION_PATTERN = java.util.regex.Pattern.compile("stat_sys_wifi_(\\d+)_signal_.*");
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    boolean incoming, outgoing, showActivity, showVersion;
    int version;

    void draw(Canvas canvas, Rect bounds, float density, int color, int alpha, int style) {
        paint.setColor(color);
        paint.setAlpha(android.graphics.Color.alpha(color) * alpha / 255);
        float unit = Math.min(density, Math.min(bounds.width() / 16f, bounds.height() / 16f));
        boolean colorOs = style == StatusBarIconStyle.COLOR_OS || style == StatusBarIconStyle.COLOR_OS_VERTICAL;
        boolean hyper = style == StatusBarIconStyle.HYPER_OS;
        float activityOffset = density * (colorOs || hyper ? .5f : 1f);
        float activityOffsetY = density * (colorOs ? 1f : hyper ? 2.5f : 2f);
        float versionOffset = density * (colorOs ? 0f : hyper ? .5f : 1f);
        float versionOffsetY = density * (colorOs ? 0f : hyper ? 1.5f : 1f);
        float bottom = bounds.bottom - unit;
        if (showActivity) {
            if (outgoing) triangle(canvas, bounds.left + unit + activityOffset, bottom - activityOffsetY - 5f * unit, unit, true);
            if (incoming) triangle(canvas, bounds.left + unit + activityOffset, bottom - activityOffsetY - 2f * unit, unit, false);
        }
        if (showVersion && version > 0) {
            paint.setTypeface(BOLD_SANS);
            paint.setTextSize(5f * unit);
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(Integer.toString(version), bounds.right - unit - versionOffset, bottom - versionOffsetY - paint.descent(), paint);
        }
    }

    private void triangle(Canvas canvas, float left, float top, float unit, boolean up) {
        float bottom = top + 2f * unit;
        path.reset();
        path.moveTo(left, up ? bottom : top);
        path.lineTo(left + 1.5f * unit, up ? top : bottom);
        path.lineTo(left + 3f * unit, up ? bottom : top);
        path.close(); canvas.drawPath(path, paint);
    }

    static int version(String resource) {
        java.util.regex.Matcher match = VERSION_PATTERN.matcher(resource);
        return match.matches() ? Integer.parseInt(match.group(1)) : 0;
    }
}
