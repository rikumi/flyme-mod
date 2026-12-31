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

    static final int TARGET_NONE = ShadeCloseTouchReleasePolicy.TARGET_NONE;
    static final int TARGET_PANEL = ShadeCloseTouchReleasePolicy.TARGET_PANEL;
    static final int TARGET_CENTER = ShadeCloseTouchReleasePolicy.TARGET_CENTER;
    static final int TARGET_ANY = ShadeCloseTouchReleasePolicy.TARGET_ANY;
    private static final long PASS_THROUGH_TIMEOUT_MS = 900L;

    private final BiConsumer<String, Throwable> log;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final Field windowCurrentState, windowLpChanged;
    private final Method windowApply, windowIsExpanded;
    private final Method windowSetPanelVisible, windowSetControlCenterVisible;
    private final Field stateKeyguardShowing, stateBouncerShowing, stateDozing;
    private final Field stateHeadsUpShowing, stateLiveNotifShowing, stateStatusBarState;
    private final Field statePanelVisible, stateCenterVisible;

    private final Field panelWindowCtrl, panelBarState, panelHeadsUpPinned, panelShowingFilter;
    private final Field panelExpandedHeight, panelExpandedFraction, panelIsFlinging;
    private final Method panelIsFullyCollapsed, panelIsTracking, panelIsClosing, panelCancelHeightAnimator, panelSetClosing;
    private final Method panelOnFlingEnd, panelOnExpandingFinished, panelOnFinishInflate;

    private final Field centerKeyguard, centerTracking;
    private final Field centerExpandedHeight, centerExpandedFraction, centerIsFlinging;
    private final Method keyguardIsShowing;
    private final Method centerIsFullyCollapsed, centerCancelHeightAnimator, centerSetIsClosing;
    private final Method centerOnFlingEnd, centerIsClosing;

    private final Field shadeWindowCtrl, shadeStatusBarState;
    private final Method statusBarStateGet;

    private WeakReference<Object> activeWindowController = new WeakReference<>(null);
    private WeakReference<Object> activePanel = new WeakReference<>(null);
    private WeakReference<Object> activeCenter = new WeakReference<>(null);
    private boolean closingPassThrough;
    private int closingTarget = TARGET_NONE;
    private int inFlingDepth;
    private boolean lastPanelVisible;
    private boolean lastControlCenterVisible;
    private final Runnable passThroughWatchdog = () -> clearPassThrough(activeWindowController.get());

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
        statePanelVisible = optionalField(winState, "panelVisible");
        stateCenterVisible = optionalField(winState, "centerControllerVisible");

        Class<?> panel = loader.loadClass(PANEL);
        panelWindowCtrl = field(panel, "mNotificationShadeWindowController");
        panelBarState = field(panel, "mBarState");
        panelHeadsUpPinned = optionalField(panel, "mHeadsUpPinnedMode");
        panelShowingFilter = optionalField(panel, "mShowingFilterPanel");
        panelExpandedHeight = optionalField(panel, "mExpandedHeight");
        panelExpandedFraction = optionalField(panel, "mExpandedFraction");
        panelIsFlinging = optionalField(panel, "mIsFlinging");
        panelIsFullyCollapsed = optionalMethod(panel, "isFullyCollapsed");
        panelIsTracking = optionalMethod(panel, "isTracking");
        panelIsClosing = optionalMethod(panel, "isClosing");
        panelCancelHeightAnimator = optionalMethod(panel, "cancelHeightAnimator");
        panelSetClosing = optionalMethod(panel, "setClosing", boolean.class);
        panelOnFlingEnd = optionalMethod(panel, "onFlingEnd", boolean.class);
        panelOnExpandingFinished = optionalMethod(panel, "onExpandingFinished");
        panelOnFinishInflate = optionalMethod(panel, "onFinishInflate");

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
        centerOnFlingEnd = optionalMethod(center, "onFlingEnd");
        centerIsClosing = optionalMethod(center, "isClosing");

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
                resetPassThroughState();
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

        if (windowSetPanelVisible != null) {
            installer.hook(WINDOW_CTRL, "setPanelVisible", chain -> {
                Object ctrl = chain.getThisObject();
                rememberController(ctrl);
                boolean visible = Boolean.TRUE.equals(chain.getArg(0));
                lastPanelVisible = visible;
                if (closingPassThrough && shouldClearOnVisibilityChange(closingTarget, true, visible,
                        isCenterVisibleInState(windowCurrentState.get(ctrl)))) {
                    resetPassThroughState();
                }
                return chain.proceed();
            }, boolean.class);
        }

        if (windowSetControlCenterVisible != null) {
            installer.hook(WINDOW_CTRL, "setControlCenterVisible", chain -> {
                Object ctrl = chain.getThisObject();
                rememberController(ctrl);
                boolean visible = Boolean.TRUE.equals(chain.getArg(0));
                lastControlCenterVisible = visible;
                if (closingPassThrough && shouldClearOnVisibilityChange(closingTarget, false, visible,
                        isPanelVisibleInState(windowCurrentState.get(ctrl)))) {
                    resetPassThroughState();
                }
                return chain.proceed();
            }, boolean.class);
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

        if (panelOnFinishInflate != null) {
            installer.hook(PANEL, "onFinishInflate", chain -> {
                rememberPanel(chain.getThisObject());
                return chain.proceed();
            });
        }

        installer.hook(PANEL, "startInputFocusTransfer", chain -> {
            Object panel = chain.getThisObject();
            rememberPanel(panel);
            Object ctrl = panelWindowCtrl.get(panel);
            clearPassThrough(ctrl);
            preparePanelForTransfer(panel, ctrl);
            return chain.proceed();
        });

        if (optionalMethod(panelWindowCtrl.getDeclaringClass(), "handleExternalTouch", MotionEvent.class) != null) {
            installer.hook(PANEL, "handleExternalTouch", chain -> {
                Object panel = chain.getThisObject();
                rememberPanel(panel);
                MotionEvent event = (MotionEvent) chain.getArg(0);
                if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    clearPassThrough(panelWindowCtrl.get(panel));
                }
                return chain.proceed();
            }, MotionEvent.class);
        }

        installer.hook(PANEL, "onTrackingStarted", chain -> {
            Object panel = chain.getThisObject();
            rememberPanel(panel);
            clearPassThrough(panelWindowCtrl.get(panel));
            return chain.proceed();
        });

        installer.hook(PANEL, "fling", chain -> {
            Object panel = chain.getThisObject();
            rememberPanel(panel);
            Object ctrl = panelWindowCtrl.get(panel);
            boolean expand = Boolean.TRUE.equals(chain.getArg(1));
            if (expand) {
                clearPassThrough(ctrl);
            } else if (panelBarState.getInt(panel) == 0
                    && (panelHeadsUpPinned == null || !panelHeadsUpPinned.getBoolean(panel))
                    && (panelShowingFilter == null || !panelShowingFilter.getBoolean(panel))) {
                setPassThrough(ctrl, TARGET_PANEL);
            } else {
                clearPassThrough(ctrl);
            }
            inFlingDepth++;
            try {
                return chain.proceed();
            } finally {
                inFlingDepth--;
            }
        }, float.class, boolean.class, float.class, boolean.class);

        if (panelOnFlingEnd != null) {
            installer.hook(PANEL, "onFlingEnd", chain -> {
                Object result = chain.proceed();
                if (closingPassThrough && (closingTarget == TARGET_PANEL || closingTarget == TARGET_ANY)) {
                    clearPassThrough(panelWindowCtrl.get(chain.getThisObject()));
                }
                return result;
            }, boolean.class);
        }

        if (panelOnExpandingFinished != null) {
            installer.hook(PANEL, "onExpandingFinished", chain -> {
                Object result = chain.proceed();
                if (closingPassThrough && (closingTarget == TARGET_PANEL || closingTarget == TARGET_ANY)) {
                    clearPassThrough(panelWindowCtrl.get(chain.getThisObject()));
                }
                return result;
            });
        }

        if (panelCancelHeightAnimator != null) {
            installer.hook(PANEL, "cancelHeightAnimator", chain -> {
                if (inFlingDepth == 0 && closingPassThrough && closingTarget == TARGET_PANEL) {
                    clearPassThrough(panelWindowCtrl.get(chain.getThisObject()));
                }
                return chain.proceed();
            });
        }

        installer.hook(CENTER, "startInputFocusTransfer", chain -> {
            Object center = chain.getThisObject();
            rememberCenter(center);
            Object ctrl = activeWindowController.get();
            clearPassThrough(ctrl);
            prepareCenterForTransfer(center, ctrl);
            return chain.proceed();
        });

        if (optionalMethod(centerKeyguard.getDeclaringClass(), "handleExternalTouch", MotionEvent.class) != null) {
            installer.hook(CENTER, "handleExternalTouch", chain -> {
                rememberCenter(chain.getThisObject());
                MotionEvent event = (MotionEvent) chain.getArg(0);
                if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    clearPassThrough(activeWindowController.get());
                }
                return chain.proceed();
            }, MotionEvent.class);
        }

        installer.hook(CENTER, "onTrackingStarted", chain -> {
            rememberCenter(chain.getThisObject());
            clearPassThrough(activeWindowController.get());
            return chain.proceed();
        });

        installer.hook(CENTER, "fling", chain -> {
            Object center = chain.getThisObject();
            rememberCenter(center);
            boolean expand = Boolean.TRUE.equals(chain.getArg(1));
            if (expand) {
                clearPassThrough(activeWindowController.get());
            } else {
                Object kg = centerKeyguard.get(center);
                if (kg == null || !Boolean.TRUE.equals(keyguardIsShowing.invoke(kg))) {
                    setPassThrough(activeWindowController.get(), TARGET_CENTER);
                } else {
                    clearPassThrough(activeWindowController.get());
                }
            }
            inFlingDepth++;
            try {
                return chain.proceed();
            } finally {
                inFlingDepth--;
            }
        }, float.class, boolean.class);

        if (centerOnFlingEnd != null) {
            installer.hook(CENTER, "onFlingEnd", chain -> {
                Object result = chain.proceed();
                if (closingPassThrough && (closingTarget == TARGET_CENTER || closingTarget == TARGET_ANY)) {
                    clearPassThrough(activeWindowController.get());
                }
                return result;
            });
        }

        if (centerCancelHeightAnimator != null) {
            installer.hook(CENTER, "cancelHeightAnimator", chain -> {
                if (inFlingDepth == 0 && closingPassThrough && closingTarget == TARGET_CENTER) {
                    clearPassThrough(activeWindowController.get());
                }
                return chain.proceed();
            });
        }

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
                Object result = chain.proceed();
                Object shade = chain.getThisObject();
                int state = ((Number) statusBarStateGet.invoke(shadeStatusBarState.get(shade))).intValue();
                if (state == 0 && !closingPassThrough && isAnyClosingInProgress()) {
                    setPassThrough(shadeWindowCtrl.get(shade), TARGET_ANY);
                }
                return result;
            }, int.class, boolean.class, boolean.class, float.class);
        }

        if (optionalMethod(shadeWindowCtrl.getDeclaringClass(), "animateCollapseQsPanel") != null) {
            installer.hook(SHADE_CTRL, "animateCollapseQsPanel", chain -> {
                Object result = chain.proceed();
                Object shade = chain.getThisObject();
                int state = ((Number) statusBarStateGet.invoke(shadeStatusBarState.get(shade))).intValue();
                if (state == 0 && !closingPassThrough && isCenterClosingInProgress()) {
                    setPassThrough(shadeWindowCtrl.get(shade), TARGET_CENTER);
                }
                return result;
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

    private void rememberPanel(Object panel) {
        if (panel != null && activePanel.get() != panel) {
            activePanel = new WeakReference<>(panel);
        }
    }

    private void rememberCenter(Object center) {
        if (center != null && activeCenter.get() != center) {
            activeCenter = new WeakReference<>(center);
        }
    }

    private boolean isBlockedByState(Object state) throws ReflectiveOperationException {
        if (state == null) return true;
        if (stateStatusBarState.getInt(state) != 0) return true;
        if (stateKeyguardShowing.getBoolean(state)
                || stateBouncerShowing.getBoolean(state)
                || stateDozing.getBoolean(state)
                || stateHeadsUpShowing.getBoolean(state)) {
            return true;
        }
        return stateLiveNotifShowing != null && stateLiveNotifShowing.getBoolean(state);
    }

    private boolean isPanelVisibleInState(Object state) throws IllegalAccessException {
        if (state != null && statePanelVisible != null) {
            return statePanelVisible.getBoolean(state);
        }
        return lastPanelVisible;
    }

    private boolean isCenterVisibleInState(Object state) throws IllegalAccessException {
        if (state != null && stateCenterVisible != null) {
            return stateCenterVisible.getBoolean(state);
        }
        return lastControlCenterVisible;
    }

    private boolean isPanelOpen(Object state) throws ReflectiveOperationException {
        if (isPanelVisibleInState(state)) return true;
        Object panel = activePanel.get();
        if (panel == null) return false;
        if (panelIsFullyCollapsed != null && !Boolean.TRUE.equals(panelIsFullyCollapsed.invoke(panel))) {
            return true;
        }
        if (panelExpandedFraction != null && panelExpandedFraction.getFloat(panel) > 0.001f) {
            return true;
        }
        return panelExpandedHeight != null && panelExpandedHeight.getFloat(panel) > 0.5f;
    }

    private boolean isCenterOpen(Object state) throws ReflectiveOperationException {
        if (isCenterVisibleInState(state)) return true;
        Object center = activeCenter.get();
        if (center == null) return false;
        if (centerIsFullyCollapsed != null && !Boolean.TRUE.equals(centerIsFullyCollapsed.invoke(center))) {
            return true;
        }
        if (centerExpandedFraction != null && centerExpandedFraction.getFloat(center) > 0.001f) {
            return true;
        }
        return centerExpandedHeight != null && centerExpandedHeight.getFloat(center) > 0.5f;
    }

    private boolean isCenterClosingInProgress() throws ReflectiveOperationException {
        Object center = activeCenter.get();
        if (center == null) return false;
        if (centerIsFlinging != null && centerIsFlinging.getBoolean(center)) return true;
        return centerIsClosing != null && Boolean.TRUE.equals(centerIsClosing.invoke(center));
    }

    private boolean isAnyClosingInProgress() throws ReflectiveOperationException {
        if (isCenterClosingInProgress()) return true;
        Object panel = activePanel.get();
        if (panel == null) return false;
        if (panelIsFlinging != null && panelIsFlinging.getBoolean(panel)) return true;
        return panelIsClosing != null && Boolean.TRUE.equals(panelIsClosing.invoke(panel));
    }

    private boolean shouldClearPassThrough(Object ctrl, Object state) throws ReflectiveOperationException {
        boolean blocked = isBlockedByState(state);
        boolean expanded = state != null && Boolean.TRUE.equals(windowIsExpanded.invoke(ctrl, state));
        boolean panelVisible = isPanelVisibleInState(state);
        boolean centerVisible = isCenterVisibleInState(state);
        return shouldClearInApply(closingTarget, blocked, expanded, panelVisible, centerVisible);
    }

    static boolean shouldAllowPassThrough(int target, boolean panelOpen, boolean centerOpen, boolean blockedByState) {
        return ShadeCloseTouchReleasePolicy.shouldAllowPassThrough(target, panelOpen, centerOpen, blockedByState);
    }

    static boolean shouldClearOnVisibilityChange(int closingTarget, boolean isPanel, boolean visible,
                                                 boolean otherPanelOpen) {
        return ShadeCloseTouchReleasePolicy.shouldClearOnVisibilityChange(closingTarget, isPanel, visible, otherPanelOpen);
    }

    static boolean shouldClearInApply(int closingTarget, boolean blockedByState, boolean windowExpanded,
                                      boolean panelVisible, boolean centerVisible) {
        return ShadeCloseTouchReleasePolicy.shouldClearInApply(closingTarget, blockedByState, windowExpanded, panelVisible, centerVisible);
    }

    private void resetPassThroughState() {
        closingPassThrough = false;
        closingTarget = TARGET_NONE;
        mainHandler.removeCallbacks(passThroughWatchdog);
    }

    private void setPassThrough(Object ctrl, int target) {
        if (ctrl == null || !windowApply.getDeclaringClass().isInstance(ctrl)) return;
        rememberController(ctrl);
        try {
            Object state = windowCurrentState.get(ctrl);
            boolean blocked = isBlockedByState(state);
            boolean expanded = state != null && Boolean.TRUE.equals(windowIsExpanded.invoke(ctrl, state));
            if (blocked || !expanded || !shouldAllowPassThrough(target, isPanelOpen(state), isCenterOpen(state), false)) {
                if (closingPassThrough) {
                    resetPassThroughState();
                    if (state != null) windowApply.invoke(ctrl, state);
                }
                return;
            }
            boolean changed = !closingPassThrough;
            closingPassThrough = true;
            closingTarget = target;
            mainHandler.removeCallbacks(passThroughWatchdog);
            mainHandler.postDelayed(passThroughWatchdog, PASS_THROUGH_TIMEOUT_MS);
            if (changed) {
                windowApply.invoke(ctrl, state);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot enable shade close touch pass-through", error);
        }
    }

    private void clearPassThrough(Object ctrl) {
        if (!closingPassThrough) return;
        resetPassThroughState();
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
                            || mn.equals("fling") || mn.equals("onFlingEnd") || mn.equals("onExpandingFinished")
                            || mn.equals("cancelHeightAnimator") || mn.equals("onTrackingStarted")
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
