package dev.rikumi.flymemod;

import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.WindowManager;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Releases touch and focus ownership from the notification shade window immediately once a
 * collapse gesture is committed on release (or via programmatic collapse), while allowing
 * the collapse visuals and blur fade-out to finish uninterrupted above the underlying app.
 * Also allows an immediate fresh pull-down from the launcher or status bar to interrupt any
 * in-flight collapse and reclaim touch input without waiting for collapse/blur completion.
 */
final class ShadeCloseTouchReleaseHooks {
    private static final String WINDOW_CTRL = "com.android.systemui.shade.NotificationShadeWindowControllerImpl";
    private static final String WINDOW_STATE = "com.android.systemui.shade.NotificationShadeWindowState";
    private static final String SHADE_CTRL = "com.android.systemui.shade.ShadeControllerImpl";
    private static final String PROXY_BINDER = "com.android.systemui.recents.LauncherProxyService$1";
    private static final String PANEL = "com.android.systemui.shade.NotificationPanelViewController";
    private static final String CENTER = "com.flyme.systemui.controlcenter.phone.CenterController";

    private final BiConsumer<String, Throwable> log;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final Field windowCurrentState, windowLpChanged;
    private final Method windowApply, windowIsExpanded;
    private final Method windowSetPanelVisible, windowSetControlCenterVisible;
    private final Field stateKeyguardShowing, stateBouncerShowing, stateDozing;
    private final Field stateHeadsUpShowing, stateLiveNotifShowing, stateStatusBarState;

    private final Field panelWindowCtrl, panelBarState, panelHeadsUpPinned;
    private final Field panelExpandedHeight, panelExpandedFraction, panelIsFlinging;
    private final Method panelIsFullyCollapsed, panelIsTracking, panelCancelHeightAnimator, panelSetClosing;

    private final Field centerKeyguard, centerTracking;
    private final Field centerExpandedHeight, centerExpandedFraction, centerIsFlinging;
    private final Method keyguardIsShowing;
    private final Method centerIsFullyCollapsed, centerCancelHeightAnimator, centerSetIsClosing;

    private final Field shadeWindowCtrl, shadeStatusBarState;
    private final Method statusBarStateGet;

    private WeakReference<Object> activeWindowController = new WeakReference<>(null);
    private boolean closingPassThrough;

    ShadeCloseTouchReleaseHooks(ClassLoader loader, BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        this.log = log;

        Class<?> winCtrl = loader.loadClass(WINDOW_CTRL);
        Class<?> winState = loader.loadClass(WINDOW_STATE);
        windowCurrentState = field(winCtrl, "mCurrentState");
        windowLpChanged = field(winCtrl, "mLpChanged");
        windowApply = method(winCtrl, "apply", winState);
        windowIsExpanded = method(winCtrl, "isExpanded", winState);
        windowSetPanelVisible = optionalMethod(winCtrl, "setPanelVisible", boolean.class);
        windowSetControlCenterVisible = optionalMethod(winCtrl, "setControlCenterVisible", boolean.class);

        stateKeyguardShowing = field(winState, "keyguardShowing");
        stateBouncerShowing = field(winState, "bouncerShowing");
        stateDozing = field(winState, "dozing");
        stateHeadsUpShowing = field(winState, "headsUpNotificationShowing");
        stateLiveNotifShowing = optionalField(winState, "liveNotificationListShowing");
        stateStatusBarState = field(winState, "statusBarState");

        Class<?> panel = loader.loadClass(PANEL);
        panelWindowCtrl = field(panel, "mNotificationShadeWindowController");
        panelBarState = field(panel, "mBarState");
        panelHeadsUpPinned = optionalField(panel, "mHeadsUpPinnedMode");
        panelExpandedHeight = optionalField(panel, "mExpandedHeight");
        panelExpandedFraction = optionalField(panel, "mExpandedFraction");
        panelIsFlinging = optionalField(panel, "mIsFlinging");
        panelIsFullyCollapsed = optionalMethod(panel, "isFullyCollapsed");
        panelIsTracking = optionalMethod(panel, "isTracking");
        panelCancelHeightAnimator = optionalMethod(panel, "cancelHeightAnimator");
        panelSetClosing = optionalMethod(panel, "setClosing", boolean.class);

        Class<?> center = loader.loadClass(CENTER);
        centerKeyguard = field(center, "mKeyguardStateController");
        centerTracking = optionalField(center, "mTracking");
        centerExpandedHeight = optionalField(center, "mExpandedHeight");
        centerExpandedFraction = optionalField(center, "mExpandedFraction");
        centerIsFlinging = optionalField(center, "mIsFlinging");
        keyguardIsShowing = loader.loadClass("com.android.systemui.statusbar.policy.KeyguardStateController")
                .getMethod("isShowing");
        centerIsFullyCollapsed = optionalMethod(center, "isFullyCollapsed");
        centerCancelHeightAnimator = optionalMethod(center, "cancelHeightAnimator");
        centerSetIsClosing = optionalMethod(center, "setIsClosing", boolean.class);

        Class<?> shade = loader.loadClass(SHADE_CTRL);
        shadeWindowCtrl = field(shade, "mNotificationShadeWindowController");
        shadeStatusBarState = field(shade, "mStatusBarStateController");
        statusBarStateGet = loader.loadClass("com.android.systemui.plugins.statusbar.StatusBarStateController")
                .getMethod("getState");
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        installer.hook(WINDOW_CTRL, "apply", chain -> {
            Object ctrl = chain.getThisObject();
            rememberController(ctrl);
            Object state = chain.getArg(0);
            if (closingPassThrough && shouldClearPassThrough(ctrl, state)) {
                closingPassThrough = false;
            }
            return chain.proceed();
        }, windowCurrentState.getType());

        installer.hook(WINDOW_CTRL, "applyNotTouchable", chain -> {
            Object result = chain.proceed();
            if (closingPassThrough) {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) windowLpChanged.get(chain.getThisObject());
                if (lp != null) {
                    lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                }
            }
            return result;
        }, windowCurrentState.getType());

        installer.hook(WINDOW_CTRL, "applyFocusableFlag", chain -> {
            Object result = chain.proceed();
            if (closingPassThrough) {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) windowLpChanged.get(chain.getThisObject());
                if (lp != null) {
                    lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                    lp.flags &= ~WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
                }
            }
            return result;
        }, windowCurrentState.getType());

        for (String visibleSetter : new String[]{"setPanelVisible", "setControlCenterVisible"}) {
            if (optionalMethod(windowApply.getDeclaringClass(), visibleSetter, boolean.class) != null) {
                installer.hook(WINDOW_CTRL, visibleSetter, chain -> {
                    Object ctrl = chain.getThisObject();
                    rememberController(ctrl);
                    if (Boolean.TRUE.equals(chain.getArg(0))) {
                        closingPassThrough = false;
                    }
                    return chain.proceed();
                }, boolean.class);
            }
        }

        // Reclaim shade window touchability ahead of normal handler messages when launcher
        // initiates a new pull-down transfer so FLAG_SLIPPERY can enter immediately.
        try {
            loader.loadClass(PROXY_BINDER);
            installer.hook(PROXY_BINDER, "onStatusBarTouchEvent", chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    mainHandler.postAtFrontOfQueue(() -> clearPassThrough(activeWindowController.get()));
                }
                return chain.proceed();
            }, MotionEvent.class);
        } catch (ClassNotFoundException ignored) {}

        installer.hook(PANEL, "startInputFocusTransfer", chain -> {
            Object panel = chain.getThisObject();
            Object ctrl = panelWindowCtrl.get(panel);
            clearPassThrough(ctrl);
            preparePanelForTransfer(panel, ctrl);
            return chain.proceed();
        });

        if (optionalMethod(panelWindowCtrl.getDeclaringClass(), "handleExternalTouch", MotionEvent.class) != null) {
            installer.hook(PANEL, "handleExternalTouch", chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    clearPassThrough(panelWindowCtrl.get(chain.getThisObject()));
                }
                return chain.proceed();
            }, MotionEvent.class);
        }

        installer.hook(PANEL, "onTrackingStarted", chain -> {
            clearPassThrough(panelWindowCtrl.get(chain.getThisObject()));
            return chain.proceed();
        });

        installer.hook(PANEL, "fling", chain -> {
            Object panel = chain.getThisObject();
            Object ctrl = panelWindowCtrl.get(panel);
            boolean expand = Boolean.TRUE.equals(chain.getArg(1));
            if (expand) {
                clearPassThrough(ctrl);
            } else if (panelBarState.getInt(panel) == 0
                    && (panelHeadsUpPinned == null || !panelHeadsUpPinned.getBoolean(panel))) {
                setPassThrough(ctrl);
            }
            return chain.proceed();
        }, float.class, boolean.class, float.class, boolean.class);

        installer.hook(CENTER, "startInputFocusTransfer", chain -> {
            Object center = chain.getThisObject();
            Object ctrl = activeWindowController.get();
            clearPassThrough(ctrl);
            prepareCenterForTransfer(center, ctrl);
            return chain.proceed();
        });

        if (optionalMethod(centerKeyguard.getDeclaringClass(), "handleExternalTouch", MotionEvent.class) != null) {
            installer.hook(CENTER, "handleExternalTouch", chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    clearPassThrough(activeWindowController.get());
                }
                return chain.proceed();
            }, MotionEvent.class);
        }

        installer.hook(CENTER, "onTrackingStarted", chain -> {
            clearPassThrough(activeWindowController.get());
            return chain.proceed();
        });

        installer.hook(CENTER, "fling", chain -> {
            Object center = chain.getThisObject();
            boolean expand = Boolean.TRUE.equals(chain.getArg(1));
            if (expand) {
                clearPassThrough(activeWindowController.get());
            } else {
                Object kg = centerKeyguard.get(center);
                if (kg == null || !Boolean.TRUE.equals(keyguardIsShowing.invoke(kg))) {
                    setPassThrough(activeWindowController.get());
                }
            }
            return chain.proceed();
        }, float.class, boolean.class);

        installer.hook(SHADE_CTRL, "makeExpandedVisible", chain -> {
            clearPassThrough(shadeWindowCtrl.get(chain.getThisObject()));
            return chain.proceed();
        }, boolean.class);

        if (optionalMethod(shadeWindowCtrl.getDeclaringClass(), "makeControlCenterVisible", boolean.class) != null) {
            installer.hook(SHADE_CTRL, "makeControlCenterVisible", chain -> {
                clearPassThrough(shadeWindowCtrl.get(chain.getThisObject()));
                return chain.proceed();
            }, boolean.class);
        }

        if (optionalMethod(shadeWindowCtrl.getDeclaringClass(), "animateCollapseShade",
                int.class, boolean.class, boolean.class, float.class) != null) {
            installer.hook(SHADE_CTRL, "animateCollapseShade", chain -> {
                Object shade = chain.getThisObject();
                int state = ((Number) statusBarStateGet.invoke(shadeStatusBarState.get(shade))).intValue();
                if (state == 0) {
                    setPassThrough(shadeWindowCtrl.get(shade));
                }
                return chain.proceed();
            }, int.class, boolean.class, boolean.class, float.class);
        }

        if (optionalMethod(shadeWindowCtrl.getDeclaringClass(), "animateCollapseQsPanel") != null) {
            installer.hook(SHADE_CTRL, "animateCollapseQsPanel", chain -> {
                Object shade = chain.getThisObject();
                int state = ((Number) statusBarStateGet.invoke(shadeStatusBarState.get(shade))).intValue();
                if (state == 0) {
                    setPassThrough(shadeWindowCtrl.get(shade));
                }
                return chain.proceed();
            });
        }

        deoptimizeCallers(loader, deoptimize);
    }

    private void preparePanelForTransfer(Object panel, Object ctrl) {
        try {
            if (panelBarState.getInt(panel) != 0) return;
            if (panelHeadsUpPinned != null && panelHeadsUpPinned.getBoolean(panel)) return;
            boolean collapsed = panelIsFullyCollapsed == null
                    || Boolean.TRUE.equals(panelIsFullyCollapsed.invoke(panel));
            boolean tracking = panelIsTracking != null
                    && Boolean.TRUE.equals(panelIsTracking.invoke(panel));
            if (!collapsed && !tracking) {
                if (panelCancelHeightAnimator != null) panelCancelHeightAnimator.invoke(panel);
                if (panelSetClosing != null) panelSetClosing.invoke(panel, false);
                if (panelIsFlinging != null) panelIsFlinging.setBoolean(panel, false);
                if (panelExpandedHeight != null) panelExpandedHeight.setFloat(panel, 0f);
                if (panelExpandedFraction != null) panelExpandedFraction.setFloat(panel, 0f);
            }
            if (ctrl != null && windowSetPanelVisible != null && windowApply.getDeclaringClass().isInstance(ctrl)) {
                windowSetPanelVisible.invoke(ctrl, true);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot prepare panel for immediate launcher pull-down", error);
        }
    }

    private void prepareCenterForTransfer(Object center, Object ctrl) {
        try {
            Object kg = centerKeyguard.get(center);
            if (kg != null && Boolean.TRUE.equals(keyguardIsShowing.invoke(kg))) return;
            boolean collapsed = centerIsFullyCollapsed == null
                    || Boolean.TRUE.equals(centerIsFullyCollapsed.invoke(center));
            boolean tracking = centerTracking != null && centerTracking.getBoolean(center);
            if (!collapsed && !tracking) {
                if (centerCancelHeightAnimator != null) centerCancelHeightAnimator.invoke(center);
                if (centerSetIsClosing != null) centerSetIsClosing.invoke(center, false);
                if (centerIsFlinging != null) centerIsFlinging.setBoolean(center, false);
                if (centerExpandedHeight != null) centerExpandedHeight.setFloat(center, 0f);
                if (centerExpandedFraction != null) centerExpandedFraction.setFloat(center, 0f);
            }
            if (ctrl != null && windowSetControlCenterVisible != null
                    && windowApply.getDeclaringClass().isInstance(ctrl)) {
                windowSetControlCenterVisible.invoke(ctrl, true);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot prepare center for immediate launcher pull-down", error);
        }
    }

    private void rememberController(Object ctrl) {
        if (ctrl != null && activeWindowController.get() != ctrl) {
            activeWindowController = new WeakReference<>(ctrl);
        }
    }

    private boolean shouldClearPassThrough(Object ctrl, Object state) throws ReflectiveOperationException {
        if (state == null) return true;
        if (stateStatusBarState.getInt(state) != 0) return true;
        if (stateKeyguardShowing.getBoolean(state)
                || stateBouncerShowing.getBoolean(state)
                || stateDozing.getBoolean(state)
                || stateHeadsUpShowing.getBoolean(state)) {
            return true;
        }
        if (stateLiveNotifShowing != null && stateLiveNotifShowing.getBoolean(state)) {
            return true;
        }
        return !Boolean.TRUE.equals(windowIsExpanded.invoke(ctrl, state));
    }

    private void setPassThrough(Object ctrl) {
        if (ctrl == null || !windowApply.getDeclaringClass().isInstance(ctrl)) return;
        rememberController(ctrl);
        try {
            Object state = windowCurrentState.get(ctrl);
            if (shouldClearPassThrough(ctrl, state)) {
                if (closingPassThrough) {
                    closingPassThrough = false;
                    windowApply.invoke(ctrl, state);
                }
                return;
            }
            if (!closingPassThrough) {
                closingPassThrough = true;
                windowApply.invoke(ctrl, state);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot enable shade close touch pass-through", error);
        }
    }

    private void clearPassThrough(Object ctrl) {
        if (!closingPassThrough) return;
        closingPassThrough = false;
        if (ctrl == null || !windowApply.getDeclaringClass().isInstance(ctrl)) return;
        try {
            Object state = windowCurrentState.get(ctrl);
            if (state != null) {
                windowApply.invoke(ctrl, state);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot restore shade window touchability", error);
        }
    }

    private void deoptimizeCallers(ClassLoader loader, Consumer<Method> deoptimize) {
        for (String name : new String[]{WINDOW_CTRL, PANEL, CENTER, SHADE_CTRL, PROXY_BINDER}) {
            try {
                for (Method m : loader.loadClass(name).getDeclaredMethods()) {
                    String mn = m.getName();
                    if (mn.equals("apply") || mn.equals("setPanelVisible") || mn.equals("setControlCenterVisible")
                            || mn.equals("setBackgroundBlurRadius") || mn.equals("setScrimsVisibility")
                            || mn.equals("setNotTouchable") || mn.equals("endMotionEvent")
                            || mn.equals("fling") || mn.equals("onTrackingStarted")
                            || mn.equals("startInputFocusTransfer") || mn.equals("handleExternalTouch")
                            || mn.equals("onStatusBarTouchEvent")
                            || mn.equals("animateCollapseShade") || mn.equals("animateCollapseQsPanel")) {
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
