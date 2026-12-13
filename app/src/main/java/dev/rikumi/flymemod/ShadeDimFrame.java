package dev.rikumi.flymemod;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

final class ShadeDimFrame {
    private static volatile Constructor<?> txCtor;
    private static volatile Method txRemove, txApply, txClose;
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
        Constructor<?> ctor = txCtor;
        Method remove = txRemove, apply = txApply, close = txClose;
        if (ctor == null || remove == null || apply == null || close == null) {
            Class<?> type = Class.forName("android.view.SurfaceControl$Transaction");
            ctor = type.getConstructor();
            remove = type.getMethod("remove", surfaceField.getType());
            apply = type.getMethod("apply");
            close = type.getMethod("close");
            txCtor = ctor;
            txRemove = remove;
            txApply = apply;
            txClose = close;
        }
        Object transaction = ctor.newInstance();
        try {
            remove.invoke(transaction, surface);
            apply.invoke(transaction);
            surfaceField.set(owner, null);
        } finally {
            close.invoke(transaction);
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
