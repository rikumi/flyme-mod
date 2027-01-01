package dev.rikumi.flymemod;

import android.content.Context;
import android.os.Handler;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class CombinedEmptyShadeHooks {
    private static final String PANEL = "com.android.systemui.shade.NotificationPanelViewController";
    private static final String QS = "com.android.systemui.shade.QuickSettingsControllerImpl";
    private static final String STACK = "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout";
    private final Consumer<Context> settings;
    private final BooleanSupplier keepOpenEnabled;
    private final BooleanSupplier alwaysCollapsedEnabled;
    private final BiConsumer<String, Throwable> log;
    private final Class<?> centralSurfaceUtil, notifStatsType, stackControllerClass, stackClass;
    private final Method dependencyGet, centralForUtil, panelForSurfaces, isCombinedMode, modeValue, flingQs, notifCount;
    private final Field expandedFraction, expandedHeight, barState, panelView, shadeInteractor, qsController;
    private final Field stackController, closeHandler, closeRunnable, notifStats, stackView, clearInProgress, mediaDismiss;
    private final Field expansionAnimator, animatorExpand, qsBarState, qsShadeInteractor, qsPanelView, qsExpansionHeight;
    private final Field qsCollapsedToMin, qsFullyCollapsedToMin;
    private final Method fullyExpanded, expanded, tracking, cancelExpansion, setExpandImmediate;
    private final Method getMinExpansionHeight, setExpansionHeight, isFullyCollapsed;
    private final Method stackAnimating, requestChildrenUpdate;
    private final Field keyguardMediaController, mediaHost;
    private final Method mediaVisible, updateEmptyShade;
    private final Map<View, Boolean> visibleStates = new WeakHashMap<>();
    private final Map<View, Boolean> pendingExpansions = new WeakHashMap<>();

    CombinedEmptyShadeHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier keepOpenEnabled,
                            BooleanSupplier alwaysCollapsedEnabled,
                            BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings;
        this.keepOpenEnabled = keepOpenEnabled;
        this.alwaysCollapsedEnabled = alwaysCollapsedEnabled;
        this.log = log;
        Class<?> dependency = loader.loadClass("com.android.systemui.Dependency");
        centralSurfaceUtil = loader.loadClass("com.flyme.systemui.statusbar.CentralSurfaceUtil");
        centralForUtil = centralSurfaceUtil.getMethod("getCentralSurfacesImpl");
        Class<?> centralImpl = loader.loadClass("com.android.systemui.statusbar.phone.CentralSurfacesImpl");
        Class<?> panel = loader.loadClass(PANEL);
        Class<?> shadeInteractorClass = loader.loadClass("com.android.systemui.shade.domain.interactor.ShadeInteractor");
        Class<?> flowClass = loader.loadClass("kotlinx.coroutines.flow.StateFlow");
        Class<?> qsControllerClass = loader.loadClass(QS);
        dependencyGet = dependency.getMethod("get", Class.class);
        panelForSurfaces = centralImpl.getMethod("getNotificationPanelViewController");
        expandedFraction = panel.getField("mExpandedFraction");
        expandedHeight = panel.getField("mExpandedHeight");
        barState = panel.getField("mBarState");
        panelView = panel.getField("mView");
        shadeInteractor = panel.getField("mShadeInteractor");
        qsController = panel.getField("mQsController");
        isFullyCollapsed = panel.getMethod("isFullyCollapsed");
        stackController = panel.getField("mNotificationStackScrollLayoutController");
        Class<?> stackControllerType = loader.loadClass(STACK + "Controller");
        stackControllerClass = stackControllerType;
        stackClass = loader.loadClass(STACK);
        closeHandler = stackControllerType.getField("mCloseShadeHandler");
        closeRunnable = stackControllerType.getField("mCloseRunnable");
        notifStats = stackControllerType.getField("mNotifStats");
        stackView = stackControllerType.getField("mView");
        keyguardMediaController = stackControllerType.getField("mKeyguardMediaController");
        mediaHost = loader.loadClass("com.android.systemui.media.controls.ui.controller.KeyguardMediaController").getField("mediaHost");
        mediaVisible = loader.loadClass("com.android.systemui.media.controls.ui.view.MediaHost").getMethod("getVisible");
        updateEmptyShade = loader.loadClass(STACK).getMethod("updateEmptyShadeView", boolean.class, boolean.class, boolean.class);
        clearInProgress = loader.loadClass(STACK).getField("mClearAllInProgress");
        mediaDismiss = loader.loadClass(STACK).getField("mMediaDismiss");
        stackAnimating = loader.loadClass(STACK).getMethod("isCurrentlyAnimating");
        requestChildrenUpdate = loader.loadClass(STACK).getMethod("requestChildrenUpdate");
        expansionAnimator = qsControllerClass.getField("mExpansionAnimator");
        animatorExpand = qsControllerClass.getField("mAnimatorExpand");
        qsBarState = qsControllerClass.getField("mBarState");
        qsShadeInteractor = qsControllerClass.getField("mShadeInteractor");
        qsPanelView = qsControllerClass.getField("mPanelView");
        qsExpansionHeight = qsControllerClass.getField("mExpansionHeight");
        qsCollapsedToMin = optionalField(qsControllerClass, "mIsCollapsedToMin");
        qsFullyCollapsedToMin = optionalField(qsControllerClass, "mIsFullyCollapsedToMin");
        fullyExpanded = qsControllerClass.getMethod("getFullyExpanded");
        expanded = qsControllerClass.getMethod("getExpanded");
        tracking = qsControllerClass.getMethod("isTracking");
        cancelExpansion = qsControllerClass.getMethod("cancelExpansionAnimation");
        setExpandImmediate = qsControllerClass.getMethod("setExpandImmediate", boolean.class);
        getMinExpansionHeight = qsControllerClass.getMethod("getMinExpansionHeight");
        setExpansionHeight = qsControllerClass.getMethod("setExpansionHeight", float.class);
        notifStatsType = loader.loadClass("com.android.systemui.statusbar.notification.data.model.NotifStats");
        notifCount = notifStatsType.getMethod("getNumActiveNotifs");
        isCombinedMode = shadeInteractorClass.getMethod("isExpandToQsEnabled");
        modeValue = flowClass.getMethod("getValue");
        flingQs = qsControllerClass.getMethod("flingQs", float.class, int.class, Runnable.class, boolean.class);
        dependencyGet.setAccessible(true);
    }

    void install(SignalHooks.Installer installer) {
        installer.hook(STACK + "Controller$NotifStackControllerImpl", "setNotifStats", chain -> {
            Object panel = activePanel();
            boolean becameEmpty = panel != null && ((Number) notifCount.invoke(chain.getArg(0))).intValue() == 0
                    && ((Number) notifCount.invoke(notifStats.get(stackController.get(panel)))).intValue() > 0;
            Object result = chain.proceed();
            if (panel != null && ((Number) notifCount.invoke(chain.getArg(0))).intValue() == 0) {
                Object controller = stackController.get(panel);
                ((Handler) closeHandler.get(controller)).removeCallbacks((Runnable) closeRunnable.get(controller));
                if (becameEmpty && shouldAutoExpandOnEmpty()) scheduleExpansion(panel);
            }
            return result;
        }, notifStatsType);

        installer.hook(STACK, "updateEmptyShadeView", chain -> {
            Object panel = activePanel();
            if (panel != null && shouldAutoExpandOnEmpty()
                    && stackView.get(stackController.get(panel)) == chain.getThisObject()
                    && isContentEmpty(stackController.get(panel))) {
                Object[] args = chain.getArgs().toArray();
                args[0] = false;
                return chain.proceed(args);
            }
            return chain.proceed();
        }, boolean.class, boolean.class, boolean.class);

        installer.hook("com.android.systemui.media.controls.ui.controller.KeyguardMediaController",
                "onMediaHostVisibilityChanged", chain -> {
            Object result = chain.proceed();
            if (Boolean.TRUE.equals(chain.getArg(0))) return result;
            Object panel = activePanel();
            if (panel != null && shouldAutoExpandOnEmpty()
                    && keyguardMediaController.get(stackController.get(panel)) == chain.getThisObject()
                    && isContentEmpty(stackController.get(panel))) {
                scheduleExpansion(panel);
            }
            return result;
        }, boolean.class);

        installer.hook(STACK, "onChildAnimationFinished", chain -> {
            Object result = chain.proceed();
            Object panel = activePanel();
            if (panel != null && shouldAutoExpandOnEmpty()
                    && stackView.get(stackController.get(panel)) == chain.getThisObject()) {
                View view = (View) panelView.get(panel);
                if (Boolean.FALSE.equals(pendingExpansions.get(view))) postExpansion(panel, view);
            }
            return result;
        });

        if (hasMethod(stackControllerClass, "collapsePanelWhenMediaDismiss")) {
            installer.hook(STACK + "Controller", "collapsePanelWhenMediaDismiss", chain -> {
                Object panel = activePanel();
                if (panel != null && stackController.get(panel) == chain.getThisObject()) return null;
                return chain.proceed();
            });
        }

        String mediaDismissMethod = hasMethod(stackClass, "setMediaDismiss") ? "setMediaDismiss"
                : (hasMethod(stackClass, "setMediaContainerDismiss") ? "setMediaContainerDismiss" : null);
        if (mediaDismissMethod != null) {
            installer.hook(STACK, mediaDismissMethod, chain -> {
                Object result = chain.proceed();
                Object panel = activePanel();
                if (panel != null && stackView.get(stackController.get(panel)) == chain.getThisObject()) {
                    Object controller = stackController.get(panel);
                    if (((Number) notifCount.invoke(notifStats.get(controller))).intValue() == 0) {
                        ((Handler) closeHandler.get(controller)).removeCallbacks((Runnable) closeRunnable.get(controller));
                        requestChildrenUpdate.invoke(chain.getThisObject());
                        if (shouldAutoExpandOnEmpty()) scheduleExpansion(panel);
                    }
                }
                return result;
            });
        }

        // A hidden media container may produce no animation event, hence no completion callback.
        installer.hook(STACK, "startAnimationToState", chain -> {
            Object result = chain.proceed();
            if (pendingExpansions.isEmpty()) return result;
            Object stack = chain.getThisObject();
            if (mediaDismiss.getBoolean(stack) || Boolean.TRUE.equals(stackAnimating.invoke(stack))) return result;
            Object panel = activePanel();
            if (panel != null && shouldAutoExpandOnEmpty()
                    && stackView.get(stackController.get(panel)) == stack) {
                View view = (View) panelView.get(panel);
                if (Boolean.FALSE.equals(pendingExpansions.get(view))) postExpansion(panel, view);
            }
            return result;
        });

        installer.hook(STACK, "clearNotifications", chain -> {
            View stack = (View) chain.getThisObject();
            settings.accept(stack.getContext());
            if (activePanel() == null) return chain.proceed();
            Object[] args = chain.getArgs().toArray();
            args[1] = false;
            return chain.proceed(args);
        }, int.class, boolean.class, boolean.class, boolean.class);

        // Observe the actual notification-presence flow as well as the legacy empty-shade view.
        installer.hook(PANEL, "onVisibleNotificationsChanged", chain -> {
            Object panel = chain.getThisObject();
            View view = (View) panelView.get(panel);
            settings.accept(view.getContext());
            boolean visible = (Boolean) chain.getArg(0);
            if (alwaysCollapsedEnabled.getAsBoolean() && isCombinedShadePanel(panel)) {
                visibleStates.put(view, visible);
                if (Boolean.TRUE.equals(isFullyCollapsed.invoke(panel))) {
                    snapQsToCollapsed(panel);
                }
                return null;
            }
            Object result = chain.proceed();
            Boolean previous = visibleStates.put(view, visible);
            if (!visible && Boolean.TRUE.equals(previous) && activePanel() == panel && shouldAutoExpandOnEmpty()) {
                scheduleExpansion(panel);
            }
            return result;
        }, boolean.class);

        installer.hook(PANEL, "setQsExpansionMax", chain -> {
            Object panel = chain.getThisObject();
            View view = (View) panelView.get(panel);
            settings.accept(view.getContext());
            if (alwaysCollapsedEnabled.getAsBoolean() && isCombinedShadePanel(panel)) {
                if (expandedFraction.getFloat(panel) <= 0f) {
                    snapQsToCollapsed(panel);
                }
                return null;
            }
            return chain.proceed();
        });

        installer.hook(PANEL, "notifyExpandingStarted", chain -> {
            Object panel = chain.getThisObject();
            View view = (View) panelView.get(panel);
            settings.accept(view.getContext());
            if (alwaysCollapsedEnabled.getAsBoolean() && isCombinedShadePanel(panel)
                    && expandedFraction.getFloat(panel) <= 0f) {
                Object qs = qsController.get(panel);
                if (qs != null && !Boolean.TRUE.equals(tracking.invoke(qs))) {
                    snapQsToCollapsed(panel);
                }
            }
            return chain.proceed();
        });

        installer.hook(PANEL, "onExpandingFinished", chain -> {
            Object result = chain.proceed();
            Object panel = chain.getThisObject();
            View view = (View) panelView.get(panel);
            settings.accept(view.getContext());
            if (alwaysCollapsedEnabled.getAsBoolean() && isCombinedShadePanel(panel)
                    && expandedHeight.getFloat(panel) == 0f) {
                snapQsToCollapsed(panel);
            }
            return result;
        });

        // Allow secondary pull-down expansion & collapse gestures when the shade is empty and collapsed.
        installer.hook(QS, "hasVisibleNotifications", chain -> {
            Object qs = chain.getThisObject();
            View host = (View) qsPanelView.get(qs);
            if (host != null) settings.accept(host.getContext());
            if (alwaysCollapsedEnabled.getAsBoolean() && isCombinedQs(qs)) {
                return true;
            }
            return chain.proceed();
        });

        // Ensure first secondary pull-down after SystemUI restart starts from the real collapsed
        // minimum height rather than stale 0f left before the first layout pass. Do NOT touch
        // the full-screen notification list state (mIsCollapsedToMin / mQsMinCollapsedExpansionHeight).
        installer.hook(QS, "handleTouch", chain -> {
            Object qs = chain.getThisObject();
            android.view.MotionEvent ev = (android.view.MotionEvent) chain.getArg(0);
            if (ev != null && ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                    && alwaysCollapsedEnabled.getAsBoolean() && isCombinedQs(qs)
                    && !Boolean.TRUE.equals(expanded.invoke(qs))
                    && !isCollapsedToMin(qs)) {
                float min = ((Number) getMinExpansionHeight.invoke(qs)).floatValue();
                float cur = qsExpansionHeight.getFloat(qs);
                if (min > 0f && cur <= 0.5f) {
                    setExpansionHeight.invoke(qs, min);
                }
            }
            return chain.proceed();
        }, android.view.MotionEvent.class, boolean.class, boolean.class);
    }

    private boolean shouldAutoExpandOnEmpty() {
        return keepOpenEnabled.getAsBoolean() && !alwaysCollapsedEnabled.getAsBoolean();
    }

    private boolean isCombinedShadePanel(Object panel) {
        try {
            if (panel == null || barState.getInt(panel) != 0) return false;
            Object interactor = shadeInteractor.get(panel);
            return interactor != null && Boolean.TRUE.equals(modeValue.invoke(isCombinedMode.invoke(interactor)));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private boolean isCombinedQs(Object qs) {
        try {
            if (qs == null || qsBarState.getInt(qs) != 0) return false;
            Object interactor = qsShadeInteractor.get(qs);
            return interactor != null && Boolean.TRUE.equals(modeValue.invoke(isCombinedMode.invoke(interactor)));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private boolean isCollapsedToMin(Object qs) {
        try {
            if (qsCollapsedToMin != null && qsCollapsedToMin.getBoolean(qs)) return true;
            if (qsFullyCollapsedToMin != null && qsFullyCollapsedToMin.getBoolean(qs)) return true;
        } catch (IllegalAccessException ignored) {}
        return false;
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

    private void snapQsToCollapsed(Object panel) {
        try {
            Object qs = qsController.get(panel);
            if (qs == null) return;
            float min = ((Number) getMinExpansionHeight.invoke(qs)).floatValue();
            if (min > 0f) {
                setExpansionHeight.invoke(qs, min);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.accept("Cannot keep combined control center collapsed", e);
        }
    }

    private Object activePanel() {
        try {
            // Flyme registers CentralSurfaceUtil, not CentralSurfaces, in Dependency.
            Object central = centralForUtil.invoke(dependencyGet.invoke(null, centralSurfaceUtil));
            if (central == null) return null;
            Object panel = panelForSurfaces.invoke(central);
            if (panel == null) return null;
            settings.accept(((View) panelView.get(panel)).getContext());
            if (!keepOpenEnabled.getAsBoolean() && !alwaysCollapsedEnabled.getAsBoolean()) return null;

            if (barState.getInt(panel) != 0 || expandedFraction.getFloat(panel) <= 0f) return null;
            Object interactor = shadeInteractor.get(panel);
            return Boolean.TRUE.equals(modeValue.invoke(isCombinedMode.invoke(interactor))) ? panel : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.accept("Cannot inspect merged notification panel state", e);
            return null;
        }
    }

    private void scheduleExpansion(Object panel) throws IllegalAccessException {
        View view = (View) panelView.get(panel);
        if (Boolean.TRUE.equals(pendingExpansions.get(view))) return;
        postExpansion(panel, view);
    }

    private boolean isContentEmpty(Object controller) throws ReflectiveOperationException {
        if (((Number) notifCount.invoke(notifStats.get(controller))).intValue() != 0) return false;
        Object host = mediaHost.get(keyguardMediaController.get(controller));
        return !Boolean.TRUE.equals(mediaVisible.invoke(host));
    }

    private void postExpansion(Object panel, View view) {
        pendingExpansions.put(view, true);
        view.post(() -> {
            try {
                if (activePanel() != panel || !shouldAutoExpandOnEmpty()) {
                    pendingExpansions.remove(view);
                    return;
                }
                Object controller = stackController.get(panel);
                if (!isContentEmpty(controller)) {
                    pendingExpansions.remove(view);
                    return;
                }
                Object stack = stackView.get(controller);
                if (clearInProgress.getBoolean(stack) || mediaDismiss.getBoolean(stack)
                        || Boolean.TRUE.equals(stackAnimating.invoke(stack))) {
                    pendingExpansions.put(view, false);
                    return;
                }
                pendingExpansions.remove(view);
                updateEmptyShade.invoke(stack, false, false, false);
                Object qs = qsController.get(panel);
                if (Boolean.TRUE.equals(tracking.invoke(qs)) || Boolean.TRUE.equals(fullyExpanded.invoke(qs))) return;
                if (expansionAnimator.get(qs) != null && animatorExpand.getBoolean(qs)) return;
                cancelExpansion.invoke(qs);
                setExpandImmediate.invoke(qs, true);
                // QSC fling target 0 is the native full-tile expansion endpoint.
                flingQs.invoke(qs, 0f, 0, null, true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                pendingExpansions.remove(view);
                log.accept("Cannot expand merged control center tiles", e);
            }
        });
    }

    private static boolean hasMethod(Class<?> type, String name, Class<?>... params) {
        try {
            type.getDeclaredMethod(name, params);
            return true;
        } catch (NoSuchMethodException ignored) {
            try {
                type.getMethod(name, params);
                return true;
            } catch (NoSuchMethodException ignored2) {
                return false;
            }
        }
    }
}
