package dev.rikumi.flymemod;

import android.animation.Animator;
import android.content.Context;
import android.view.View;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Limits the maximum slew rate of the control center's own expand/collapse height updates
 * (both separate CenterController and merged NotificationPanelViewController) so fast swipes
 * remain visually legible while slow drags stay 1:1 with the finger.
 */
final class ShadeExpansionRateHooks {
    private static final String CENTER = "com.flyme.systemui.controlcenter.phone.CenterController";
    private static final String PANEL = "com.android.systemui.shade.NotificationPanelViewController";
    private static final float CRITICAL_RATE_DP_PER_SEC = 240f;
    private static final float FULL_HEIGHT_RATE_PER_SEC = 2.4f;
    // Native collapse starts right at 0.10f (CenterController) and 0.07f (merged NPVC), while
    // native overscroll translation triggers strictly above those thresholds. Trigger the
    // dead-zone jump with a small tolerance above the native threshold, and snap slightly below it
    // so the very first collapse frame never stays near 1.0f and fires a downward overscroll jump.
    private static final float CENTER_NATIVE_CRITICAL_FRACTION = 0.10f;
    private static final float CENTER_CRITICAL_FRACTION = 0.0995f;
    private static final float PANEL_NATIVE_CRITICAL_FRACTION = 0.07f;
    private static final float PANEL_CRITICAL_FRACTION = 0.0695f;
    private static final float CRITICAL_ENTRY_TOLERANCE_PX = 2f;

    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final BiConsumer<String, Throwable> log;

    private final Field centerView, centerTracking, centerFlinging, centerHeightAnim, centerExpandAnim, centerExpandedHeight;
    private final Method centerMaxHeight, centerSetHeight;

    private final Field panelView, panelBarState, panelFilter, panelHeadsUpPinned;
    private final Field panelFlinging, panelHeightAnim, panelMzHeightAnim, panelInteractor, panelExpandedHeight;
    private final Method panelTracking, panelMaxDistance, panelMaxHeight, panelSetHeight;
    private final Method expandToQsEnabled, flowValue;

    private final Map<Object, RateLimitedSmoother> centerSmoothers = new WeakHashMap<>();
    private final Map<Object, RateLimitedSmoother> panelSmoothers = new WeakHashMap<>();
    private final ThreadLocal<Boolean> dispatching = new ThreadLocal<>();
    private final ThreadLocal<Boolean> snapping = new ThreadLocal<>();
    private final ThreadLocal<Boolean> inFling = new ThreadLocal<>();

    ShadeExpansionRateHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
                            BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings;
        this.enabled = enabled;
        this.log = log;

        Class<?> center = loader.loadClass(CENTER);
        centerView = field(center, "mControlCenterPanelView");
        centerTracking = field(center, "mTracking");
        centerFlinging = optionalField(center, "mIsFlinging");
        centerHeightAnim = optionalField(center, "mHeightAnimator");
        centerExpandAnim = optionalField(center, "mExpandFlingAnim");
        centerExpandedHeight = optionalField(center, "mExpandedHeight");
        centerMaxHeight = method(center, "getMaxPanelHeight");
        centerSetHeight = method(center, "setExpandedHeightInternal", float.class);

        Class<?> panel = loader.loadClass(PANEL);
        panelView = field(panel, "mView");
        panelBarState = field(panel, "mBarState");
        panelFilter = optionalField(panel, "mShowingFilterPanel");
        panelHeadsUpPinned = optionalField(panel, "mHeadsUpPinnedMode");
        panelFlinging = optionalField(panel, "mIsFlinging");
        panelHeightAnim = optionalField(panel, "mHeightAnimator");
        panelMzHeightAnim = optionalField(panel, "mMzHeightAnimator");
        panelInteractor = field(panel, "mShadeInteractor");
        panelExpandedHeight = optionalField(panel, "mExpandedHeight");
        panelTracking = method(panel, "isTracking");
        panelMaxDistance = method(panel, "getMaxPanelTransitionDistance");
        panelMaxHeight = optionalMethod(panel, "getMaxPanelHeight");
        panelSetHeight = method(panel, "setExpandedHeightInternal", float.class);
        expandToQsEnabled = loader.loadClass("com.android.systemui.shade.domain.interactor.ShadeInteractor")
                .getMethod("isExpandToQsEnabled");
        flowValue = loader.loadClass("kotlinx.coroutines.flow.StateFlow").getMethod("getValue");
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ReflectiveOperationException {
        ClassLoader loader = centerSetHeight.getDeclaringClass().getClassLoader();
        for (String methodName : new String[]{"instantCollapse", "abortAnimations"}) {
            if (optionalMethod(centerSetHeight.getDeclaringClass(), methodName) != null) {
                installer.hook(CENTER, methodName, chain -> runSnapping(centerSmoothers, centerView, chain));
            }
        }
        for (String methodName : new String[]{"cancelHeightAnimator", "onTrackingStarted"}) {
            if (optionalMethod(centerSetHeight.getDeclaringClass(), methodName) != null) {
                installer.hook(CENTER, methodName, chain -> {
                    syncSmootherToCurrentHeight(centerSmoothers, centerView, centerExpandedHeight, chain.getThisObject());
                    return chain.proceed();
                });
            }
        }
        if (optionalMethod(centerSetHeight.getDeclaringClass(), "fling", float.class, boolean.class) != null) {
            installer.hook(CENTER, "fling", chain -> {
                if (!((Boolean) chain.getArg(1))) {
                    syncIfExpanding(centerSmoothers, centerView, centerExpandedHeight, chain.getThisObject());
                }
                Boolean prev = inFling.get();
                inFling.set(Boolean.TRUE);
                try {
                    return chain.proceed();
                } finally {
                    if (prev == null) inFling.remove(); else inFling.set(prev);
                }
            }, float.class, boolean.class);
        }
        for (String methodName : new String[]{"instantCollapse", "instantCollapsePanel", "abortAnimations"}) {
            if (optionalMethod(panelSetHeight.getDeclaringClass(), methodName) != null) {
                installer.hook(PANEL, methodName, chain -> runSnapping(panelSmoothers, panelView, chain));
            }
        }
        for (String methodName : new String[]{"cancelHeightAnimator", "onTrackingStarted"}) {
            if (optionalMethod(panelSetHeight.getDeclaringClass(), methodName) != null) {
                installer.hook(PANEL, methodName, chain -> {
                    syncSmootherToCurrentHeight(panelSmoothers, panelView, panelExpandedHeight, chain.getThisObject());
                    return chain.proceed();
                });
            }
        }
        if (optionalMethod(panelSetHeight.getDeclaringClass(), "fling",
                float.class, boolean.class, float.class, boolean.class) != null) {
            installer.hook(PANEL, "fling", chain -> {
                if (!((Boolean) chain.getArg(1))) {
                    syncIfExpanding(panelSmoothers, panelView, panelExpandedHeight, chain.getThisObject());
                }
                Boolean prev = inFling.get();
                inFling.set(Boolean.TRUE);
                try {
                    return chain.proceed();
                } finally {
                    if (prev == null) inFling.remove(); else inFling.set(prev);
                }
            }, float.class, boolean.class, float.class, boolean.class);
        }

        if (optionalMethod(centerSetHeight.getDeclaringClass(), "onFlingEnd") != null) {
            installer.hook(CENTER, "onFlingEnd", chain -> {
                flushSmootherBeforeFlingEnd(centerSmoothers, centerView, centerSetHeight, chain.getThisObject());
                return chain.proceed();
            });
        }
        if (optionalMethod(panelSetHeight.getDeclaringClass(), "onFlingEnd", boolean.class) != null) {
            installer.hook(PANEL, "onFlingEnd", chain -> {
                if (!Boolean.TRUE.equals(chain.getArg(0))) {
                    flushSmootherBeforeFlingEnd(panelSmoothers, panelView, panelSetHeight, chain.getThisObject());
                }
                return chain.proceed();
            }, boolean.class);
        }

        installer.hook(CENTER, "setExpandedHeightInternal", chain -> {
            Object center = chain.getThisObject();
            float requested = ((Number) chain.getArg(0)).floatValue();
            if (!Float.isFinite(requested) || Boolean.TRUE.equals(dispatching.get())) {
                return chain.proceed();
            }
            View host = (View) centerView.get(center);
            if (host != null) settings.accept(host.getContext());
            RateLimitedSmoother smoother = centerSmoothers.get(center);
            if (!enabled.getAsBoolean() || Boolean.TRUE.equals(snapping.get())
                    || host == null || !host.isAttachedToWindow()) {
                if (smoother != null) smoother.snap(host, requested);
                return chain.proceed();
            }
            float maxHeight = ((Number) centerMaxHeight.invoke(center)).floatValue();
            boolean interactive = maxHeight > 1f
                    && (isCenterInteractive(center) || Boolean.TRUE.equals(inFling.get())
                    || (smoother != null && smoother.isSettling()));
            if (!interactive) {
                if (smoother != null) smoother.snap(host, requested);
                return chain.proceed();
            }
            if (smoother == null) {
                smoother = new RateLimitedSmoother(0.5f);
                centerSmoothers.put(center, smoother);
            }
            // Do not rate-limit upward/expanding height so opening vertical translation tracks 1:1.
            if (requested >= smoother.current()) {
                smoother.snap(host, requested);
                return chain.proceed();
            }
            if (Boolean.TRUE.equals(inFling.get()) && Math.abs(requested - smoother.current()) <= 1f) {
                return chain.proceed(new Object[]{smoother.current()});
            }
            float nativeStartPx = maxHeight * CENTER_NATIVE_CRITICAL_FRACTION;
            float criticalPx = maxHeight * CENTER_CRITICAL_FRACTION;
            // Skip the invisible dead zone above nativeStartPx when collapsing from fully expanded
            // height (including the first frame at exact 0.10f) so native updateHeightAnimation
            // never sees mExpandedFraction > 0.10f and applies a downward overscroll translation.
            if (smoother.current() > nativeStartPx + CRITICAL_ENTRY_TOLERANCE_PX
                    && requested <= nativeStartPx + CRITICAL_ENTRY_TOLERANCE_PX) {
                float snapped = Math.min(requested, criticalPx);
                smoother.snap(host, snapped);
                if (requested >= criticalPx) {
                    return chain.proceed(new Object[]{snapped});
                }
            }
            float ratePx = computeRatePx(host, maxHeight, smoother, requested, CENTER_CRITICAL_FRACTION);
            RateLimitedSmoother active = smoother;
            WeakReference<Object> ref = new WeakReference<>(center);
            float smoothed = active.update(host, requested, ratePx, () -> {
                Object owner = ref.get();
                if (owner == null || !enabled.getAsBoolean()) {
                    active.cancel(host);
                    return;
                }
                active.setMaxRate(computeRatePx(host, maxHeight, active, active.target(), CENTER_CRITICAL_FRACTION));
                dispatch(centerSetHeight, owner, active.current());
            });
            return chain.proceed(new Object[]{smoothed});
        }, float.class);

        installer.hook(PANEL, "setExpandedHeightInternal", chain -> {
            Object panel = chain.getThisObject();
            float requested = ((Number) chain.getArg(0)).floatValue();
            if (!Float.isFinite(requested) || Boolean.TRUE.equals(dispatching.get())) {
                return chain.proceed();
            }
            View host = (View) panelView.get(panel);
            if (host != null) settings.accept(host.getContext());
            RateLimitedSmoother smoother = panelSmoothers.get(panel);
            if (!enabled.getAsBoolean() || Boolean.TRUE.equals(snapping.get())
                    || host == null || !host.isAttachedToWindow()
                    || !isEligibleMergedShade(panel)) {
                if (smoother != null) smoother.snap(host, requested);
                return chain.proceed();
            }
            float maxHeight = ((Number) panelMaxDistance.invoke(panel)).floatValue();
            boolean interactive = maxHeight > 1f
                    && (isPanelInteractive(panel) || Boolean.TRUE.equals(inFling.get())
                    || (smoother != null && smoother.isSettling()));
            if (!interactive) {
                if (smoother != null) smoother.snap(host, requested);
                return chain.proceed();
            }
            if (smoother == null) {
                smoother = new RateLimitedSmoother(0.5f);
                panelSmoothers.put(panel, smoother);
            }
            // Do not rate-limit expanding height so opening vertical translation tracks 1:1.
            if (requested >= smoother.current()) {
                smoother.snap(host, requested);
                return chain.proceed();
            }
            if (Boolean.TRUE.equals(inFling.get()) && Math.abs(requested - smoother.current()) <= 1f) {
                return chain.proceed(new Object[]{smoother.current()});
            }
            float maxPanelPx = maxHeight;
            if (panelMaxHeight != null) {
                float candidate = ((Number) panelMaxHeight.invoke(panel)).floatValue();
                if (Float.isFinite(candidate) && candidate > 1f) {
                    maxPanelPx = candidate;
                }
            }
            float nativeStartPx = Math.max(maxHeight, maxPanelPx) * PANEL_NATIVE_CRITICAL_FRACTION;
            float criticalPx = Math.min(maxHeight, maxPanelPx) * PANEL_CRITICAL_FRACTION;
            if (smoother.current() > nativeStartPx + CRITICAL_ENTRY_TOLERANCE_PX
                    && requested <= nativeStartPx + CRITICAL_ENTRY_TOLERANCE_PX) {
                float snapped = Math.min(requested, criticalPx);
                smoother.snap(host, snapped);
                if (requested >= criticalPx) {
                    return chain.proceed(new Object[]{snapped});
                }
            }
            float ratePx = computeRatePx(host, maxHeight, smoother, requested, PANEL_CRITICAL_FRACTION);
            RateLimitedSmoother active = smoother;
            WeakReference<Object> ref = new WeakReference<>(panel);
            float smoothed = active.update(host, requested, ratePx, () -> {
                Object owner = ref.get();
                if (owner == null || !enabled.getAsBoolean()) {
                    active.cancel(host);
                    return;
                }
                try {
                    if (!isEligibleMergedShade(owner)) {
                        active.cancel(host);
                        return;
                    }
                } catch (ReflectiveOperationException ignored) {
                    active.cancel(host);
                    return;
                }
                active.setMaxRate(computeRatePx(host, maxHeight, active, active.target(), PANEL_CRITICAL_FRACTION));
                dispatch(panelSetHeight, owner, active.current());
            });
            return chain.proceed(new Object[]{smoothed});
        }, float.class);

        deoptimizeCallers(loader, deoptimize);
    }

    private void flushSmootherBeforeFlingEnd(Map<Object, RateLimitedSmoother> map, Field hostField,
                                             Method setter, Object owner) {
        RateLimitedSmoother smoother = map.get(owner);
        if (smoother == null) return;
        float target = smoother.target();
        boolean needsFlush = smoother.isSettling() || Math.abs(smoother.current() - target) > 0.5f;
        try {
            View host = (View) hostField.get(owner);
            smoother.snap(host, target);
        } catch (IllegalAccessException ignored) {
            smoother.cancel(null);
        }
        if (needsFlush) {
            dispatch(setter, owner, target);
        }
    }

    private void syncIfExpanding(Map<Object, RateLimitedSmoother> map, Field hostField,
                                 Field heightField, Object owner) {
        RateLimitedSmoother smoother = map.get(owner);
        if (smoother == null || smoother.target() <= smoother.current()) return;
        syncSmootherToCurrentHeight(map, hostField, heightField, owner);
    }

    private void syncSmootherToCurrentHeight(Map<Object, RateLimitedSmoother> map, Field hostField,
                                             Field heightField, Object owner) {
        RateLimitedSmoother smoother = map.get(owner);
        if (smoother == null) return;
        try {
            View host = (View) hostField.get(owner);
            float currentHeight = heightField != null ? heightField.getFloat(owner) : smoother.current();
            smoother.snap(host, currentHeight);
        } catch (IllegalAccessException ignored) {
            smoother.cancel(null);
        }
    }

    private Object runSnapping(Map<Object, RateLimitedSmoother> map, Field hostField,
                               io.github.libxposed.api.XposedInterface.Chain chain) throws Throwable {
        Object owner = chain.getThisObject();
        RateLimitedSmoother smoother = map.get(owner);
        if (smoother != null) {
            View host = (View) hostField.get(owner);
            smoother.cancel(host);
        }
        Boolean prev = snapping.get();
        snapping.set(Boolean.TRUE);
        try {
            return chain.proceed();
        } finally {
            if (prev == null) snapping.remove();
            else snapping.set(prev);
        }
    }

    private boolean isCenterInteractive(Object center) throws IllegalAccessException {
        if (centerTracking.getBoolean(center)) return true;
        if (centerFlinging != null && centerFlinging.getBoolean(center)) return true;
        if (centerHeightAnim != null && centerHeightAnim.get(center) != null) return true;
        if (centerExpandAnim != null) {
            Object anim = centerExpandAnim.get(center);
            if (anim instanceof Animator a && a.isRunning()) return true;
        }
        return false;
    }

    private boolean isEligibleMergedShade(Object panel) throws ReflectiveOperationException {
        // Only apply on unlocked shade (StatusBarState.SHADE == 0), never on keyguard unlock.
        if (panelBarState.getInt(panel) != 0) return false;
        if (panelFilter != null && panelFilter.getBoolean(panel)) return false;
        if (panelHeadsUpPinned != null && panelHeadsUpPinned.getBoolean(panel)) return false;
        return Boolean.TRUE.equals(flowValue.invoke(expandToQsEnabled.invoke(panelInteractor.get(panel))));
    }

    private boolean isPanelInteractive(Object panel) throws ReflectiveOperationException {
        if (Boolean.TRUE.equals(panelTracking.invoke(panel))) return true;
        if (panelFlinging != null && panelFlinging.getBoolean(panel)) return true;
        if (panelHeightAnim != null && panelHeightAnim.get(panel) != null) return true;
        if (panelMzHeightAnim != null && panelMzHeightAnim.get(panel) != null) return true;
        return false;
    }

    private static float computeRatePx(View host, float maxHeight, RateLimitedSmoother smoother,
                                       float target, float criticalFraction) {
        float density = host.getResources().getDisplayMetrics().density;
        float criticalPx = maxHeight * criticalFraction;
        float current = smoother.current();
        boolean inCritical = current <= criticalPx;
        if (inCritical) {
            return Math.min(maxHeight * FULL_HEIGHT_RATE_PER_SEC, CRITICAL_RATE_DP_PER_SEC * density);
        }
        return maxHeight * FULL_HEIGHT_RATE_PER_SEC;
    }

    private void dispatch(Method setter, Object owner, float value) {
        Boolean prev = dispatching.get();
        dispatching.set(Boolean.TRUE);
        try {
            setter.invoke(owner, value);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot dispatch smoothed shade height", error);
        } finally {
            if (prev == null) dispatching.remove();
            else dispatching.set(prev);
        }
    }

    private void deoptimizeCallers(ClassLoader loader, Consumer<Method> deoptimize) {
        String[] classes = {
                CENTER,
                CENTER + "$TouchHandler",
                CENTER + "$9",
                CENTER + "$10",
                CENTER + "$11",
                PANEL,
                PANEL + "$TouchHandler",
                PANEL + "$16",
        };
        for (String name : classes) {
            try {
                for (Method m : loader.loadClass(name).getDeclaredMethods()) {
                    String mn = m.getName();
                    if (mn.equals("setExpandedHeight") || mn.equals("setExpandedFraction")
                            || mn.equals("onTouch") || mn.equals("handleTouch")
                            || mn.equals("onAnimationUpdate")
                            || mn.contains("flingToHeightExpandAnimation")
                            || mn.contains("startMzHeightAnimator")
                            || mn.equals("onFlingEnd") || mn.equals("onAnimationEnd")
                            || mn.equals("instantCollapse") || mn.equals("instantCollapsePanel")) {
                        deoptimize.accept(m);
                    }
                }
            } catch (ClassNotFoundException ignored) {}
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Field optionalField(Class<?> type, String name) {
        try { return field(type, name); }
        catch (NoSuchFieldException ignored) { return null; }
    }

    private static Method method(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException {
        Method m = type.getDeclaredMethod(name, params);
        m.setAccessible(true);
        return m;
    }

    private static Method optionalMethod(Class<?> type, String name, Class<?>... params) {
        try { return method(type, name, params); }
        catch (NoSuchMethodException ignored) { return null; }
    }
}
