package dev.rikumi.flymemod;

import android.graphics.PointF;
import android.view.MotionEvent;

final class BackGestureMotion {
    private BackGestureMotion() {}

    static PointF firstDisplacement(MotionEvent event, float startX, float startY, boolean raw, float slop) {
        float[] out = new float[2];
        return firstDisplacement(event, startX, startY, raw, slop, out) ? new PointF(out[0], out[1]) : null;
    }

    static boolean firstDisplacement(MotionEvent event, float startX, float startY, boolean raw, float slop, float[] out) {
        float offsetX = raw ? event.getRawX() - event.getX() : 0f;
        float offsetY = raw ? event.getRawY() - event.getY() : 0f;
        float slopSq = slop * slop;
        int historySize = event.getHistorySize();
        for (int i = 0; i < historySize; i++) {
            float dx = event.getHistoricalX(i) + offsetX - startX;
            float dy = event.getHistoricalY(i) + offsetY - startY;
            if (dx * dx + dy * dy > slopSq) {
                out[0] = dx;
                out[1] = dy;
                return true;
            }
        }
        float dx = event.getX() + offsetX - startX;
        float dy = event.getY() + offsetY - startY;
        if (dx * dx + dy * dy > slopSq) {
            out[0] = dx;
            out[1] = dy;
            return true;
        }
        return false;
    }
}
