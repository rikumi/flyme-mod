package dev.rikumi.flymemod;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.MotionEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class BackGestureServiceHooks {
    private static final int FIRST_MOVE_VERTICAL = 0;
    private static final int FIRST_MOVE_HORIZONTAL = 1;
    // Retain strong reference to listener in system_server.
    private static SharedPreferences.OnSharedPreferenceChangeListener activeListener;
    private static volatile boolean widthEnabled;
    private static volatile int widthDp = ModuleSettings.BACK_GESTURE_WIDTH_DEFAULT;
    private static volatile boolean removeSmart;
    private static boolean installed;

    static void install(ClassLoader loader, SharedPreferences preferences, SignalHooks.Installer installer,
                        Consumer<Method> deoptimize, BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        readPrefs(preferences);
        if (activeListener == null) {
            activeListener = (prefs, key) -> {
                if (key == null || ModuleSettings.BACK_GESTURE_WIDTH_ENABLED.equals(key)
                        || ModuleSettings.BACK_GESTURE_WIDTH_DP.equals(key)
                        || ModuleSettings.BACK_GESTURE_REMOVE_SMART.equals(key)) {
                    readPrefs(prefs);
                    if ((widthEnabled || removeSmart) && !installed) {
                        try { installHooks(loader, installer, deoptimize, log); }
                        catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                            log.accept("Cannot lazily install system side gesture hooks", error);
                        }
                    }
                }
            };
            preferences.registerOnSharedPreferenceChangeListener(activeListener);
        }
        if (widthEnabled || removeSmart) {
            installHooks(loader, installer, deoptimize, log);
        }
    }

    private static void readPrefs(SharedPreferences preferences) {
        widthEnabled = preferences.getBoolean(ModuleSettings.BACK_GESTURE_WIDTH_ENABLED, false);
        widthDp = Math.max(0, Math.min(ModuleSettings.BACK_GESTURE_WIDTH_MAX_DEFAULT,
                preferences.getInt(ModuleSettings.BACK_GESTURE_WIDTH_DP, ModuleSettings.BACK_GESTURE_WIDTH_DEFAULT)));
        removeSmart = preferences.getBoolean(ModuleSettings.BACK_GESTURE_REMOVE_SMART, false);
    }

    private static synchronized void installHooks(ClassLoader loader, SignalHooks.Installer installer,
                                                  Consumer<Method> deoptimize, BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        if (installed) return;
        installed = true;
        Class<?> stepOsSide = StepOsCompat.tryLoadClass(loader,
                "com.android.server.policy.gesture.StepOSSlideFromSideLeftRightDetect");
        boolean stepOs = stepOsSide != null;
        Class<?> recent = stepOs ? stepOsSide
                : loader.loadClass("com.android.server.policy.gesture.RecentGestureListener");
        Class<?> side = stepOs ? stepOsSide
                : loader.loadClass("com.android.server.policy.gesture.LeftRightGestureListener");
        deoptimize.accept(recent.getDeclaredMethod("interceptMotionBeforeQueueing", MotionEvent.class, int.class));
        deoptimize.accept(loader.loadClass("com.android.server.policy.gesture.SystemGesture")
                .getDeclaredMethod("interceptMotionBeforeQueueing", MotionEvent.class, int.class));
        Field edgeWidth = recent.getDeclaredField(stepOs ? "mSideEdgeOffset" : "GESTURE_VALID_LEFT_OFFSET");
        edgeWidth.setAccessible(true);
        Field context = recent.getSuperclass().getDeclaredField("mContext"); context.setAccessible(true);
        Field direction = recent.getDeclaredField("mDir"); direction.setAccessible(true);
        Field startX = recent.getDeclaredField(stepOs ? "mDownX" : "mRecentPanelDownPosX"); startX.setAccessible(true);
        Field startY = recent.getDeclaredField(stepOs ? "mDownY" : "mRecentPanelDownPosY"); startY.setAccessible(true);
        Field slop = recent.getDeclaredField(stepOs ? "mTouchSlop" : "RECENT_GESTURE_TOUCH_SLOP"); slop.setAccessible(true);
        Field landscapeSlop = stepOs ? slop : recent.getDeclaredField("mDeviceBottomTouchSlop");
        landscapeSlop.setAccessible(true);
        Field state = recent.getSuperclass().getDeclaredField("mGestureState"); state.setAccessible(true);
        Field downTime = recent.getSuperclass().getDeclaredField("mMotionDownTime"); downTime.setAccessible(true);
        Map<Object, Integer> firstMoveAxes = Collections.synchronizedMap(new WeakHashMap<>());
        ThreadLocal<float[]> scratch = ThreadLocal.withInitial(() -> new float[2]);
        Object pending = null, triggered = null, canceled = null;
        for (Object value : state.getType().getEnumConstants()) {
            if (((Enum<?>) value).name().equals("PENDING_CHECK")) pending = value;
            if (((Enum<?>) value).name().equals("TRIGGERED")) triggered = value;
            if (((Enum<?>) value).name().equals("CANCELED")) canceled = value;
        }
        if (pending == null || triggered == null || canceled == null) throw new NoSuchFieldException("GestureState");
        Object pendingState = pending, triggeredState = triggered, canceledState = canceled;
        installer.hook(recent.getName(), "interceptMotionBeforeQueueing", chain -> {
            boolean customWidth = widthEnabled;
            boolean relaxed = removeSmart;
            if (!customWidth && !relaxed) return chain.proceed();
            Object owner = chain.getThisObject();
            if (!side.isInstance(owner)) return chain.proceed();
            MotionEvent event = (MotionEvent) chain.getArg(0);
            int action = event.getActionMasked();
            synchronized (owner) {
                int nativeWidth = 0;
                if (customWidth) {
                    nativeWidth = edgeWidth.getInt(owner);
                    edgeWidth.setInt(owner, Math.round(widthDp * ((Context) context.get(owner)).getResources().getDisplayMetrics().density));
                }
                if (relaxed) {
                    if (action == MotionEvent.ACTION_DOWN) {
                        firstMoveAxes.remove(owner);
                    } else if (action == MotionEvent.ACTION_MOVE && state.get(owner) == pendingState
                            && !firstMoveAxes.containsKey(owner)) {
                        String dir = ((Enum<?>) direction.get(owner)).name();
                        int threshold = (stepOs || dir.startsWith("HORIZONTAL")) ? slop.getInt(owner) : landscapeSlop.getInt(owner);
                        float[] out = scratch.get();
                        if (BackGestureMotion.firstDisplacement(event, startX.getFloat(owner), startY.getFloat(owner), true, threshold, out)) {
                            boolean horizontal = BackGestureDirectionPolicy.isInwardFirstMove(out[0], out[1], dir.endsWith("LEFT"));
                            firstMoveAxes.put(owner, horizontal ? FIRST_MOVE_HORIZONTAL : FIRST_MOVE_VERTICAL);
                        }
                    }
                }
                try {
                    return chain.proceed();
                } finally {
                    if (customWidth) edgeWidth.setInt(owner, nativeWidth);
                    if (relaxed) clearFirstMoveAxis(action, owner, firstMoveAxes);
                }
            }
        }, MotionEvent.class, int.class);
        installer.hook(recent.getName(), stepOs ? "checkSlideDirection" : "checkRecentsGesture", chain -> {
            if (!removeSmart) return chain.proceed();
            Object owner = chain.getThisObject();
            if (!side.isInstance(owner)) return chain.proceed();
            Integer firstAxis = firstMoveAxes.get(owner);
            if (System.currentTimeMillis() - downTime.getLong(owner) > 300) {
                state.set(owner, canceledState);
                return null;
            }
            if (firstAxis == null) return null;
            if (firstAxis == FIRST_MOVE_VERTICAL) {
                state.set(owner, canceledState);
                return null;
            }
            String dir = ((Enum<?>) direction.get(owner)).name();
            if (!dir.endsWith("LEFT") && !dir.endsWith("RIGHT")) return chain.proceed();
            MotionEvent event = (MotionEvent) chain.getArg(0);
            int threshold = (stepOs || dir.startsWith("HORIZONTAL")) ? slop.getInt(owner) : landscapeSlop.getInt(owner);
            float dx = event.getRawX() - startX.getFloat(owner);
            float dy = event.getRawY() - startY.getFloat(owner);
            if (dx * dx + dy * dy > (float) threshold * threshold) {
                state.set(owner, triggeredState);
            }
            return null;
        }, MotionEvent.class);
        log.accept("System side gesture direction hooks registered: relaxed=" + removeSmart, null);
    }

    private static void clearFirstMoveAxis(int action, Object owner, Map<Object, Integer> firstMoveAxes) {
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) firstMoveAxes.remove(owner);
    }
}
