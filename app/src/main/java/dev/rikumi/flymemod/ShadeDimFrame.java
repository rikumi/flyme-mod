package dev.rikumi.flymemod;

import java.lang.reflect.Field;

final class ShadeDimFrame {
    private Object surface;
    private float fraction;
    private int color;

    static float effectiveFraction(float blurFraction) {
        // The native blur flow already contains the reveal/exit timing. Reusing
        // content visibility as a gate makes the dim surface appear in one step.
        return Float.isFinite(blurFraction) ? Math.max(0f, Math.min(1f, blurFraction)) : 0f;
    }

    static void removeImmediately(Object owner, Field surfaceField) throws ReflectiveOperationException {
        Object surface = surfaceField.get(owner);
        if (surface == null) return;
        Class<?> type = Class.forName("android.view.SurfaceControl$Transaction");
        Object transaction = type.getConstructor().newInstance();
        try {
            type.getMethod("remove", surfaceField.getType()).invoke(transaction, surface);
            type.getMethod("apply").invoke(transaction);
            surfaceField.set(owner, null);
        } finally {
            type.getMethod("close").invoke(transaction);
        }
    }

    boolean matches(Object currentSurface, float currentFraction, int currentColor) {
        return currentSurface != null && currentSurface == surface
                && currentFraction > 0f && currentFraction == fraction && currentColor == color;
    }

    void record(Object currentSurface, float currentFraction, int currentColor) {
        surface = currentSurface;
        fraction = currentFraction;
        color = currentColor;
    }
}
