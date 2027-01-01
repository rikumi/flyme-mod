package dev.rikumi.flymemod;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.PathInterpolator;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

final class CombinedExpandSinkHooks implements MergedShadeTranslation.SinkProvider {
    private static final String IMPL = "com.flyme.systemui.qs.MzQSImpl";
    private static final long EDIT_ANIM_DURATION_MS = 300L;

    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final IntSupplier sinkDp;
    private final BiConsumer<String, Throwable> log;

    private final Class<?> implClass, componentClass;
    private final Field rootField, headerField, containerField, shadeField, editingField;
    private final Method isClassicsMode, flowValue, isKeyguardState;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<Object, State> states = new WeakHashMap<>();

    CombinedExpandSinkHooks(ClassLoader loader, Consumer<Context> settings,
                            BooleanSupplier enabled, IntSupplier sinkDp,
                            BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings;
        this.enabled = enabled;
        this.sinkDp = sinkDp;
        this.log = log;

        implClass = loader.loadClass(IMPL);
        componentClass = loader.loadClass("com.flyme.systemui.qs.dagger.MzQsFragmentComponent");
        rootField = field(implClass, "mRootView");
        headerField = field(implClass, "mHeader");
        containerField = StepOsCompat.declaredField(implClass, "mMzQSContainer", "mStepOSQSContainer");
        shadeField = field(implClass, "mShadeInteractor");
        editingField = optionalField(implClass, "mIsQSEditing");
        isClassicsMode = loader.loadClass("com.android.systemui.shade.domain.interactor.ShadeInteractor")
                .getMethod("isClassicsMode");
        flowValue = loader.loadClass("kotlinx.coroutines.flow.StateFlow").getMethod("getValue");
        isKeyguardState = optionalMethod(implClass, "isKeyguardState");
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ReflectiveOperationException {
        installer.hook(IMPL, "onComponentCreated", chain -> {
            Object result = chain.proceed();
            Object owner = chain.getThisObject();
            State state = stateFor(owner);
            updateSink(owner, state);
            return result;
        }, componentClass, Bundle.class);

        installer.hook(IMPL, "setQsExpansion", chain -> {
            Object result = chain.proceed();
            Object owner = chain.getThisObject();
            float f = ((Number) chain.getArg(0)).floatValue();
            if (Float.isFinite(f)) {
                View root = (View) rootField.get(owner);
                if (root != null) settings.accept(root.getContext());
                State state = stateFor(owner);
                state.fraction = clamp(f);
                updateSink(owner, state);
            }
            return result;
        }, float.class, float.class, float.class, float.class);

        if (optionalMethod(implClass, "onConfigurationChanged", Configuration.class) != null) {
            installer.hook(IMPL, "onConfigurationChanged", chain -> {
                Object result = chain.proceed();
                Object owner = chain.getThisObject();
                updateSink(owner, stateFor(owner));
                return result;
            }, Configuration.class);
        }

        if (optionalMethod(implClass, "onEditingStateChanged", boolean.class) != null) {
            installer.hook(IMPL, "onEditingStateChanged", chain -> {
                Object result = chain.proceed();
                Object owner = chain.getThisObject();
                boolean editing = Boolean.TRUE.equals(chain.getArg(0));
                animateEditFactor(owner, stateFor(owner), editing ? 0f : 1f);
                return result;
            }, boolean.class);
        }

        if (optionalMethod(implClass, "getQsMinCollapsedExpansionHeight") != null) {
            installer.hook(IMPL, "getQsMinCollapsedExpansionHeight", chain -> {
                float original = ((Number) chain.proceed()).floatValue();
                State state = states.get(chain.getThisObject());
                return state != null && state.appliedDelta != 0f ? original - 2f * state.appliedDelta : original;
            });
        }

        if (optionalMethod(implClass, "startQsHeaderAnimator", float.class) != null) {
            installer.hook(IMPL, "startQsHeaderAnimator", chain -> {
                Object owner = chain.getThisObject();
                State state = states.get(owner);
                if (state != null && state.appliedDelta > 0.5f) {
                    View header = (View) headerField.get(owner);
                    if (header != null && Math.abs(header.getTranslationY() - state.appliedDelta) < 0.5f) {
                        return null;
                    }
                }
                return chain.proceed();
            }, float.class);
        }

        for (Method m : implClass.getDeclaredMethods()) {
            String n = m.getName();
            if (n.equals("setQsExpansion") || n.equals("getQsMinCollapsedExpansionHeight")
                    || n.equals("onEditingStateChanged") || n.equals("startQsHeaderAnimator")) {
                deoptimize.accept(m);
            }
        }
    }

    void refresh() {
        mainHandler.post(() -> {
            for (Object owner : new ArrayList<>(states.keySet())) {
                if (owner == null) continue;
                State state = states.get(owner);
                if (state != null) updateSink(owner, state);
            }
        });
    }

    @Override
    public float sinkFor(Object owner) {
        if (owner == null) return 0f;
        State state = states.get(owner);
        if (state == null) return 0f;
        return computeTargetDelta(owner, state);
    }

    @Override
    public void onSinkApplied(Object owner, float applied) {
        if (owner == null) return;
        State state = states.get(owner);
        if (state != null) state.appliedDelta = applied;
    }

    private void animateEditFactor(Object owner, State state, float target) {
        if (state.editAnimator != null) {
            state.editAnimator.cancel();
            state.editAnimator = null;
        }
        if (Math.abs(state.editFactor - target) < 0.001f) {
            state.editFactor = target;
            updateSink(owner, state);
            return;
        }
        ValueAnimator animator = ValueAnimator.ofFloat(state.editFactor, target);
        animator.setDuration(EDIT_ANIM_DURATION_MS);
        animator.setInterpolator(new PathInterpolator(0.25f, 0.1f, 0.25f, 1f));
        animator.addUpdateListener(anim -> {
            state.editFactor = (Float) anim.getAnimatedValue();
            updateSink(owner, state);
        });
        state.editAnimator = animator;
        animator.start();
    }

    private void updateSink(Object owner, State state) {
        try {
            float newDelta = computeTargetDelta(owner, state);
            float oldDelta = state.appliedDelta;
            if (Math.abs(newDelta - oldDelta) <= 0.01f) return;
            View header = (View) headerField.get(owner);
            View container = (View) containerField.get(owner);
            if (header != null) {
                header.setTranslationY(header.getTranslationY() - oldDelta + newDelta);
            }
            if (container != null) {
                container.setTranslationY(container.getTranslationY() - 2f * oldDelta + 2f * newDelta);
            }
            state.appliedDelta = newDelta;
        } catch (Throwable t) {
            log.accept("Cannot update combined expand sink offset", t);
        }
    }

    private float computeTargetDelta(Object owner, State state) {
        try {
            if (!enabled.getAsBoolean()) return 0f;
            int dpValue = ModuleSettings.combinedExpandSinkDp(sinkDp.getAsInt());
            if (dpValue <= 0) return 0f;
            View root = (View) rootField.get(owner);
            if (root == null) return 0f;
            Context ctx = root.getContext();
            if (ctx == null) return 0f;
            if (ctx.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) {
                return 0f;
            }
            Object interactor = shadeField.get(owner);
            if (interactor == null || !Boolean.TRUE.equals(flowValue.invoke(isClassicsMode.invoke(interactor)))) {
                return 0f;
            }
            if (isKeyguardState != null && Boolean.TRUE.equals(isKeyguardState.invoke(owner))) {
                return 0f;
            }
            if (editingField != null && editingField.getBoolean(owner) && state.editAnimator == null) {
                return 0f;
            }
            float density = ctx.getResources().getDisplayMetrics().density;
            return dpValue * density * clamp(state.fraction) * clamp(state.editFactor);
        } catch (Throwable ignored) {
            return 0f;
        }
    }

    private State stateFor(Object owner) {
        return states.computeIfAbsent(owner, ignored -> new State());
    }

    private static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Field optionalField(Class<?> c, String name) {
        try {
            return field(c, name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Method optionalMethod(Class<?> c, String name, Class<?>... params) {
        try {
            Method m = c.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static final class State {
        float fraction;
        float editFactor = 1f;
        float appliedDelta;
        ValueAnimator editAnimator;
    }
}
