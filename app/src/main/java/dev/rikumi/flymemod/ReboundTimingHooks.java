package dev.rikumi.flymemod;

import android.view.View;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

final class ReboundTimingHooks {
    private static final float TIME_SCALE = 1.4f;
    private static final float MAX_TRANSLATION_RATE_DP = 360f;
    private final BooleanSupplier enabled;
    private final ThreadLocal<Boolean> releaseSpring = new ThreadLocal<>();
    private final ThreadLocal<Boolean> applyingSmoothed = new ThreadLocal<>();
    private final Map<Object, RateLimitedSmoother> collapseSmoothers = new WeakHashMap<>();

    ReboundTimingHooks(BooleanSupplier enabled) { this.enabled = enabled; }

    static long duration(long nativeDuration, boolean enabled) {
        return enabled ? Math.round(nativeDuration * TIME_SCALE) : nativeDuration;
    }

    void install(SignalHooks.Installer installer) {
        String[] owners = {"com.flyme.systemui.controlcenter.phone.CenterController",
                "com.flyme.systemui.qs.MzQSImpl"};
        String[] methods = {"startSpringBack", "startQsHeaderAnimator"};
        for (int i = 0; i < owners.length; i++) {
            installer.hook(owners[i], methods[i], chain -> {
                Boolean previous = releaseSpring.get();
                releaseSpring.set(enabled.getAsBoolean());
                try { return chain.proceed(); }
                finally {
                    if (previous == null) releaseSpring.remove(); else releaseSpring.set(previous);
                }
            }, float.class);
        }
        installer.hook("androidx.dynamicanimation.animation.SpringForce", "setStiffness", chain -> {
            if (!Boolean.TRUE.equals(releaseSpring.get())) return chain.proceed();
            // Spring frequency is proportional to sqrt(stiffness).
            return chain.proceed(new Object[]{(Float) chain.getArg(0) / (TIME_SCALE * TIME_SCALE)});
        }, float.class);
        installer.hook("androidx.dynamicanimation.animation.DynamicAnimation", "setStartVelocity", chain -> {
            if (!Boolean.TRUE.equals(releaseSpring.get())) return chain.proceed();
            return chain.proceed(new Object[]{(Float) chain.getArg(0) / TIME_SCALE});
        }, float.class);
    }

    void installRowStretch(ClassLoader loader, SignalHooks.Installer installer) throws ReflectiveOperationException {
        // MzQSImpl.setQSTranslationY is handled exclusively by CombinedShadeAnimationHooks (with both
        // row-stretch reduction and rate limiting) so it is never short-circuited by an earlier hook.
        String name = "com.flyme.systemui.controlcenter.phone.CenterController";
        Class<?> owner = loader.loadClass(name);
        Field sequence;
        try {
            sequence = owner.getDeclaredField("FIBONACCI_SEQUENCE");
        } catch (NoSuchFieldException ignored) {
            return;
        }
        sequence.setAccessible(true);
        float[] coefficients = (float[]) sequence.get(null);
        float[] originals = coefficients.clone();
        float[] reduced = coefficients.clone();
        // Preserve the card area's .54 movement and halve differences between rows/header.
        for (int i = 0; i < reduced.length; i++) reduced[i] = .54f + (reduced[i] - .54f) * .5f;
        Field centerHostHeader = optionalField(owner, "mHeader");
        Field centerHostStatus = optionalField(owner, "mQSStatusBar");
        Method setCollapseTranslation = optionalMethod(owner, "setCollapseAnimationTranslationY", float.class);
        for (String cancelName : new String[]{"onTrackingStarted", "cancelHeightAnimator", "instantCollapse", "abortAnimations"}) {
            if (optionalMethod(owner, cancelName) != null) {
                installer.hook(name, cancelName, chain -> {
                    Object target = chain.getThisObject();
                    View host = resolveHostView(target, centerHostHeader, centerHostStatus);
                    RateLimitedSmoother col = collapseSmoothers.get(target);
                    if (col != null) col.snap(host, col.current());
                    return chain.proceed();
                });
            }
        }
        installer.hook(name, "setQSTranslationY", chain -> {
            if (!enabled.getAsBoolean()) return chain.proceed();
            System.arraycopy(reduced, 0, coefficients, 0, reduced.length);
            try {
                return chain.proceed();
            } finally { System.arraycopy(originals, 0, coefficients, 0, originals.length); }
        }, float.class);
        if (setCollapseTranslation != null) {
            installer.hook(name, "setCollapseAnimationTranslationY", chain -> {
                Object target = chain.getThisObject();
                if (!enabled.getAsBoolean()) {
                    RateLimitedSmoother stale = collapseSmoothers.remove(target);
                    if (stale != null) stale.reset();
                    return chain.proceed();
                }
                if (Boolean.TRUE.equals(applyingSmoothed.get())) {
                    return chain.proceed();
                }
                float value = (Float) chain.getArg(0);
                View host = resolveHostView(target, centerHostHeader, centerHostStatus);
                if (host == null || !host.isAttachedToWindow()) {
                    return chain.proceed();
                }
                RateLimitedSmoother smoother = collapseSmoothers.computeIfAbsent(target,
                        ignored -> new RateLimitedSmoother(0.5f));
                float maxRatePx = MAX_TRANSLATION_RATE_DP * host.getResources().getDisplayMetrics().density;
                WeakReference<Object> ref = new WeakReference<>(target);
                float smoothed = smoother.update(host, value, maxRatePx, () -> {
                    Object currentTarget = ref.get();
                    if (currentTarget == null || !enabled.getAsBoolean()) {
                        smoother.cancel(host);
                        return;
                    }
                    dispatchSmoothed(setCollapseTranslation, currentTarget, smoother.current());
                });
                return chain.proceed(new Object[]{smoothed});
            }, float.class);
        }
    }

    private void dispatchSmoothed(Method setter, Object target, float value) {
        Boolean prev = applyingSmoothed.get();
        applyingSmoothed.set(Boolean.TRUE);
        try { setter.invoke(target, value); }
        catch (ReflectiveOperationException | RuntimeException ignored) {}
        finally {
            if (prev == null) applyingSmoothed.remove();
            else applyingSmoothed.set(prev);
        }
    }

    private static View resolveHostView(Object owner, Field primary, Field fallback) {
        try {
            if (primary != null) {
                Object v = primary.get(owner);
                if (v instanceof View view) return view;
            }
            if (fallback != null) {
                Object v = fallback.get(owner);
                if (v instanceof View view) return view;
            }
        } catch (IllegalAccessException ignored) {}
        return null;
    }

    private static Field optionalField(Class<?> type, String name) {
        try {
            Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Method optionalMethod(Class<?> type, String name, Class<?>... params) {
        try {
            Method m = type.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}
