package dev.rikumi.flymemod;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Restores full mBack (tap-to-back, navigation mode recognition, and tap ripple feedback) on
 * StepAOS SystemUI, where R.bool.config_support_mback_tap_back defaults to false and
 * MBackButtonView.updateResources() creates mRipple without attaching it as the view background.
 * Only activates when running inside StepAOS SystemUI and the user enables the switch.
 */
final class StepOsMBackHooks {
    private static final String CONTROLLER = "com.stepos.systemui.navigationbar.MBackButtonController";
    private static final String BUTTON_VIEW = "com.stepos.systemui.navigationbar.MBackButtonView";
    private static final String UTILS = "com.stepos.systemui.navigationbar.utils.MBackUtils";
    private static final String CONTRACT = "com.android.systemui.shared.system.QuickStepContract";

    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final BiConsumer<String, Throwable> log;
    private final Field tapBackField;
    private final Field controllerContextField;
    private final Class<?> buttonViewClass;
    private final Field buttonRippleField;
    private final Method rippleSetDelayMethod;
    private final Class<?> navBarViewClass;
    private final Set<Object> controllers = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<View, RippleViewState> buttonViews = new WeakHashMap<>();
    private volatile Boolean originalTapBack;

    StepOsMBackHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
                     BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings;
        this.enabled = enabled;
        this.log = log;
        Class<?> ctrlClass = loader.loadClass(CONTROLLER);
        tapBackField = StepOsCompat.declaredField(ctrlClass, "mTapBackEnable", null);
        controllerContextField = StepOsCompat.declaredField(ctrlClass, "mContext", null);

        Class<?> btnCls = StepOsCompat.tryLoadClass(loader, BUTTON_VIEW);
        Field rippleF = null;
        Method delayM = null;
        if (btnCls != null) {
            try {
                rippleF = StepOsCompat.declaredField(btnCls, "mRipple", null);
            } catch (ReflectiveOperationException ignored) {}
            try {
                Class<?> rippleCls = loader.loadClass("com.android.systemui.shared.navigationbar.KeyButtonRipple");
                delayM = rippleCls.getDeclaredMethod("setDelayTouchFeedback", boolean.class);
                delayM.setAccessible(true);
            } catch (ReflectiveOperationException ignored) {}
        }
        buttonViewClass = btnCls;
        buttonRippleField = rippleF;
        rippleSetDelayMethod = delayM;
        navBarViewClass = StepOsCompat.tryLoadClass(loader,
                "com.android.systemui.navigationbar.views.NavigationBarView");
    }

    void install(ClassLoader loader, SignalHooks.Installer installer,
                 XposedModuleHooker ctorHooker, Consumer<Method> deoptimize) {
        try {
            Class<?> ctrlClass = loader.loadClass(CONTROLLER);
            Constructor<?> ctor = ctrlClass.getDeclaredConstructor(Context.class);
            ctorHooker.hookConstructor(ctor, chain -> {
                Object result = chain.proceed();
                Object ctrl = chain.getThisObject();
                if (ctrl != null) {
                    controllers.add(ctrl);
                    Context ctx = (Context) chain.getArg(0);
                    if (ctx != null) settings.accept(ctx);
                    applyToController(ctrl);
                }
                return result;
            });
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot hook StepAOS MBackButtonController constructor", error);
        }

        if (buttonViewClass != null && buttonRippleField != null) {
            installButtonRippleHooks(installer, deoptimize);
        }

        try {
            Class<?> utilsClass = loader.loadClass(UTILS);
            Method isMBackMode = utilsClass.getDeclaredMethod("isMBackMode", Context.class, int.class);
            if (isMBackMode != null) {
                installer.hook(UTILS, "isMBackMode", chain -> {
                    Context ctx = (Context) chain.getArg(0);
                    if (ctx != null) settings.accept(ctx);
                    Object result = chain.proceed();
                    if (Boolean.TRUE.equals(result) || !enabled.getAsBoolean() || ctx == null) {
                        return result;
                    }
                    int navMode = ((Number) chain.getArg(1)).intValue();
                    if (navMode == 2 && isMBackSelected(ctx)) {
                        return Boolean.TRUE;
                    }
                    return result;
                }, Context.class, int.class);
            }
        } catch (ReflectiveOperationException ignored) {}

        try {
            Class<?> contractClass = loader.loadClass(CONTRACT);
            Method isMBackEnable = contractClass.getDeclaredMethod("isMBackEnable", Resources.class);
            if (isMBackEnable != null) {
                installer.hook(CONTRACT, "isMBackEnable", chain -> {
                    Object result = chain.proceed();
                    if (Boolean.TRUE.equals(result) || !enabled.getAsBoolean()) {
                        return result;
                    }
                    Resources res = (Resources) chain.getArg(0);
                    if (res != null && isMBackOverlayEnabled(res)) {
                        return Boolean.TRUE;
                    }
                    return result;
                }, Resources.class);
            }
        } catch (ReflectiveOperationException ignored) {}
    }

    private void installButtonRippleHooks(SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        for (String methodName : new String[]{"updateResources", "onAttachedToWindow"}) {
            try {
                Method m = buttonViewClass.getDeclaredMethod(methodName);
                installer.hook(BUTTON_VIEW, methodName, chain -> {
                    Object result = chain.proceed();
                    if (chain.getThisObject() instanceof View view) {
                        Context ctx = view.getContext();
                        if (ctx != null) settings.accept(ctx);
                        applyRippleToView(view);
                    }
                    return result;
                });
                if (deoptimize != null) deoptimize.accept(m);
            } catch (NoSuchMethodException ignored) {}
        }
        try {
            Method setDelay = buttonViewClass.getDeclaredMethod("setDelayTouchFeedback", boolean.class);
            installer.hook(BUTTON_VIEW, "setDelayTouchFeedback", chain -> {
                if (chain.getThisObject() instanceof View view) {
                    Context ctx = view.getContext();
                    if (ctx != null) settings.accept(ctx);
                    RippleViewState state = stateFor(view);
                    state.originalDelayTouchFeedback = Boolean.TRUE.equals(chain.getArg(0));
                    state.delayCaptured = true;
                    if (enabled.getAsBoolean()) {
                        return chain.proceed(new Object[]{Boolean.FALSE});
                    }
                }
                return chain.proceed();
            }, boolean.class);
            if (deoptimize != null) deoptimize.accept(setDelay);
        } catch (NoSuchMethodException ignored) {}
        try {
            Method onTouch = buttonViewClass.getDeclaredMethod("onTouchEvent", MotionEvent.class);
            installer.hook(BUTTON_VIEW, "onTouchEvent", chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() instanceof View view && chain.getArg(0) instanceof MotionEvent event) {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        view.postDelayed(() -> {
                            if (!view.isPressed() && (Math.abs(view.getScaleX() - 1f) > 0.01f
                                    || Math.abs(view.getScaleY() - 1f) > 0.01f)) {
                                view.animate().scaleX(1f).scaleY(1f).setDuration(150).start();
                            }
                        }, 350L);
                    }
                }
                return result;
            }, MotionEvent.class);
            if (deoptimize != null) deoptimize.accept(onTouch);
        } catch (NoSuchMethodException ignored) {}
    }

    void refresh() {
        for (Object ctrl : controllers) {
            if (ctrl == null) continue;
            try {
                Context ctx = (Context) controllerContextField.get(ctrl);
                if (ctx != null) settings.accept(ctx);
                applyToController(ctrl);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot refresh StepAOS mBack state", error);
            }
        }
        for (View view : new ArrayList<>(buttonViews.keySet())) {
            if (view == null) continue;
            Runnable task = () -> {
                Context ctx = view.getContext();
                if (ctx != null) settings.accept(ctx);
                applyRippleToView(view);
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                task.run();
            } else {
                view.post(task);
            }
        }
    }

    private RippleViewState stateFor(View view) {
        RippleViewState state = buttonViews.get(view);
        if (state == null) {
            state = new RippleViewState();
            buttonViews.put(view, state);
        }
        return state;
    }

    private void applyRippleToView(View view) {
        if (view == null || buttonRippleField == null) return;
        try {
            RippleViewState state = stateFor(view);
            Object rippleObj = buttonRippleField.get(view);
            if (!(rippleObj instanceof Drawable ripple)) return;

            if (enabled.getAsBoolean()) {
                Drawable currentBg = view.getBackground();
                if (!state.bgCaptured && currentBg != ripple) {
                    state.originalBackground = currentBg;
                    state.bgCaptured = true;
                }
                if (currentBg != ripple) {
                    view.setBackground(ripple);
                }
                if (rippleSetDelayMethod != null) {
                    rippleSetDelayMethod.invoke(ripple, Boolean.FALSE);
                }
                for (var parent = view.getParent(); parent instanceof ViewGroup group; parent = group.getParent()) {
                    if (group.getClipChildren()) group.setClipChildren(false);
                    if (group.getClipToPadding()) group.setClipToPadding(false);
                    if (navBarViewClass != null && navBarViewClass.isInstance(group)) break;
                }
                view.invalidate();
            } else {
                if (view.getBackground() == ripple) {
                    view.setBackground(state.bgCaptured ? state.originalBackground : null);
                }
                if (state.delayCaptured && rippleSetDelayMethod != null) {
                    rippleSetDelayMethod.invoke(ripple, state.originalDelayTouchFeedback);
                }
                view.invalidate();
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot apply StepAOS mBack ripple feedback", error);
        }
    }

    private void applyToController(Object ctrl) {
        try {
            boolean current = tapBackField.getBoolean(ctrl);
            if (originalTapBack == null) {
                originalTapBack = current;
            }
            boolean target = enabled.getAsBoolean() ? true : originalTapBack;
            if (current != target) {
                tapBackField.setBoolean(ctrl, target);
            }
        } catch (IllegalAccessException | RuntimeException error) {
            log.accept("Cannot apply StepAOS mBack tap-back state", error);
        }
    }

    private static boolean isMBackSelected(Context ctx) {
        try {
            int showBar = Settings.System.getInt(ctx.getContentResolver(), "mz_show_navigation_bar", 0);
            int useFlyme = Settings.System.getInt(ctx.getContentResolver(), "mz_use_flyme_navigation_bar", 0);
            if (showBar != 0 || useFlyme != 0) return true;
        } catch (Throwable ignored) {}
        return isMBackOverlayEnabled(ctx.getResources());
    }

    private static boolean isMBackOverlayEnabled(Resources res) {
        try {
            int id = res.getIdentifier("config_navBarInteractionMode", "integer", "android");
            if (id != 0 && res.getInteger(id) == 2) {
                int mbackId = res.getIdentifier("config_navBarMBackEnable", "integer", "android");
                if (mbackId != 0 && res.getInteger(mbackId) == 1) return true;
                int mzId = res.getIdentifier("mz_config_mback_enable", "integer", "android");
                if (mzId != 0 && res.getInteger(mzId) == 1) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static final class RippleViewState {
        Drawable originalBackground;
        boolean bgCaptured;
        boolean originalDelayTouchFeedback;
        boolean delayCaptured;
    }

    interface XposedModuleHooker {
        void hookConstructor(Constructor<?> constructor, io.github.libxposed.api.XposedInterface.Hooker hooker);
    }
}
