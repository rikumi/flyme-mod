package dev.rikumi.flymemod;

import android.content.Context;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class BackGestureImeHooks {
    static void install(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
                        BiConsumer<String, Throwable> log, SignalHooks.Installer installer,
                        Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> handler = loader.loadClass("com.android.systemui.navigationbar.gestural.EdgeBackGestureHandler");
        Field context = handler.getField("mContext");
        Field manager = handler.getField("mWindowManager");
        Method admission = handler.getDeclaredMethod("isWithinTouchRegion", MotionEvent.class);
        final long[] cachedDownTime = {Long.MIN_VALUE};
        final int[] cachedBounds = new int[5]; // left, top, right, bottom, height
        final boolean[] cachedVisible = {false};
        installer.hook(handler.getName(), admission.getName(), chain -> {
            Object owner = chain.getThisObject();
            settings.accept((Context) context.get(owner));
            Object result = chain.proceed();
            if (!enabled.getAsBoolean() || !Boolean.TRUE.equals(result)) return result;
            try {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                long downTime = event.getDownTime();
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN || cachedDownTime[0] != downTime) {
                    WindowMetrics metrics = ((WindowManager) manager.get(owner)).getCurrentWindowMetrics();
                    WindowInsets insets = metrics.getWindowInsets();
                    Rect bounds = metrics.getBounds();
                    cachedBounds[0] = bounds.left;
                    cachedBounds[1] = bounds.top;
                    cachedBounds[2] = bounds.right;
                    cachedBounds[3] = bounds.bottom;
                    cachedBounds[4] = insets.getInsets(WindowInsets.Type.ime()).bottom;
                    cachedVisible[0] = insets.isVisible(WindowInsets.Type.ime());
                    cachedDownTime[0] = downTime;
                }
                return !inKeyboard(event.getX(), event.getY(), cachedBounds[0], cachedBounds[1],
                        cachedBounds[2], cachedBounds[3], cachedVisible[0], cachedBounds[4]);
            } catch (RuntimeException error) {
                log.accept("Cannot read keyboard bounds for back gesture", error);
                return result;
            }
        }, MotionEvent.class);
        // Direct input and Flyme's system_server forwarding both consult this method.
        deoptimize.accept(handler.getDeclaredMethod("onMotionEvent", MotionEvent.class));
        Class<?> listener = loader.loadClass(handler.getName() + "$SystemUIGestureListener");
        deoptimize.accept(listener.getDeclaredMethod("onGesturePreTriggerBefore", int.class, MotionEvent.class));
    }

    static boolean inKeyboard(float x, float y, int left, int top, int right, int bottom,
                              boolean visible, int height) {
        return visible && height > 0 && right > left && bottom > top
                && x >= left && x < right && y >= Math.max(top, bottom - height) && y < bottom;
    }
}
