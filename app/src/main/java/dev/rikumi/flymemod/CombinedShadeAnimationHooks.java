package dev.rikumi.flymemod;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.os.SystemClock;
import android.os.Trace;
import android.view.View;
import android.view.MotionEvent;
import android.view.animation.DecelerateInterpolator;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

final class CombinedShadeAnimationHooks {
    private static final String PANEL = "com.android.systemui.shade.NotificationPanelViewController";
    private static final String QS = "com.android.systemui.shade.QuickSettingsControllerImpl";
    private static final long MIN_TRANSITION_DURATION_MS = 300L;
    private static final float REVEAL_FRACTION = .07f;
    private static final float DISMISSAL_DISTANCE_DP = 24f;
    private static final float CONTAINER_TRANSLATION_FACTOR = .54f;
    private static final float MAX_ALPHA_RATE = 3.5f;
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled, animationFix, collapseFix, originFix;
    private final BiConsumer<String, Throwable> log;
    private Predicate<Object> visibleContent = ignored -> false;
    private Predicate<Object> secondaryOwner = ignored -> false;
    private final Map<Object, Gesture> gestures = new WeakHashMap<>();
    private final Map<Object, RateLimitedSmoother> alphaSmoothers = new WeakHashMap<>();
    private final ThreadLocal<MotionEvent> touchEvent = new ThreadLocal<>();
    private final ThreadLocal<Boolean> writingTranslation = new ThreadLocal<>();
    private final MergedShadeTranslation fastTranslation;
    private final Field view, qs, interactor, fraction, closedOnDown, filter, expand, collapse;
    private final Field initialY, pointer, touchSlop, flinging, legacyImpl, qsConflicting;
    private final Method tracking, closing, maxHeight, alpha, getQs, getContainer, translation, qsSetTracking;
    private final Method expandEnabled, flowValue, damping;
    private final Method instantCollapse, cancelSpring;
    private final Method eventTouchSlop;

    CombinedShadeAnimationHooks(ClassLoader loader, Consumer<Context> settings,
                                BooleanSupplier enabled, BooleanSupplier collapseFix) throws ReflectiveOperationException {
        this(loader, settings, enabled, collapseFix, () -> false, (message, error) -> {});
    }

    CombinedShadeAnimationHooks(ClassLoader loader, Consumer<Context> settings,
                                BooleanSupplier enabled, BooleanSupplier collapseFix,
                                BooleanSupplier originFix, BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings;
        this.enabled = () -> enabled.getAsBoolean() || originFix.getAsBoolean();
        this.animationFix = enabled;
        this.collapseFix = collapseFix;
        this.originFix = originFix;
        this.log = log;
        Class<?> panel = loader.loadClass(PANEL);
        Class<?> quickSettings = loader.loadClass(QS);
        fastTranslation = new MergedShadeTranslation(loader.loadClass("com.flyme.systemui.qs.MzQSImpl"));
        view = field(panel, "mView");
        qs = field(panel, "mQsController");
        interactor = field(panel, "mShadeInteractor");
        fraction = field(panel, "mExpandedFraction");
        closedOnDown = field(panel, "mPanelClosedOnDown");
        filter = field(panel, "mShowingFilterPanel");
        expand = field(panel, "mExpandAnimatorSet");
        collapse = field(panel, "mCollapseAnimatorSet");
        initialY = field(panel, "mInitialExpandY");
        pointer = field(panel, "mTrackingPointer");
        touchSlop = field(panel, "mTouchSlop");
        flinging = optionalField(panel, "mIsFlinging");
        qsConflicting = optionalField(quickSettings, "mConflictingExpansionGesture");
        Method setQsTrackingMethod = null;
        try { setQsTrackingMethod = method(quickSettings, "setTracking", boolean.class); }
        catch (ReflectiveOperationException ignored) {}
        qsSetTracking = setQsTrackingMethod;
        Field legImpl = null;
        try {
            legImpl = field(loader.loadClass("com.flyme.systemui.qs.MzQSFragmentLegacy"), "mQsImpl");
        } catch (ReflectiveOperationException ignored) {}
        legacyImpl = legImpl;
        eventTouchSlop = method(panel, "getTouchSlop", MotionEvent.class);
        tracking = method(panel, "isTracking");
        closing = method(panel, "isClosing");
        maxHeight = method(panel, "getMaxPanelHeight");
        alpha = method(panel, "setAnimationAlpha", float.class);
        instantCollapse = method(panel, "instantCollapsePanel");
        getQs = method(quickSettings, "getQs");
        getContainer = method(quickSettings, "getContainer");
        translation = method(quickSettings, "setQSTranslationY", float.class);
        cancelSpring = loader.loadClass("com.android.systemui.plugins.qs.QS").getMethod("cancelQsHeaderAnimator");
        expandEnabled = loader.loadClass("com.android.systemui.shade.domain.interactor.ShadeInteractor")
                .getMethod("isExpandToQsEnabled");
        flowValue = loader.loadClass("kotlinx.coroutines.flow.StateFlow").getMethod("getValue");
        damping = loader.loadClass("com.flyme.systemui.utils.SystemUICommonUtils")
                .getMethod("getDampingInterpolation", float.class);
    }

    void setSecondaryOwner(Predicate<Object> owner) { secondaryOwner = owner; }

    void setSinkProvider(MergedShadeTranslation.SinkProvider provider) {
        fastTranslation.setSinkProvider(provider);
    }

    void releaseForSecondary(Object quickSettings) {
        Gesture gesture = gestures.remove(quickSettings);
        if (gesture == null) return;
        if (gesture.frame != null) gesture.frame.cancel();
        if (gesture.positionAnimator != null) gesture.positionAnimator.cancel();
        Object panel = gesture.panel.get();
        try {
            snapTranslation(quickSettings, 0f);
            if (panel != null) alpha.invoke(panel, 1f);
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot release first expansion visuals", error);
        }
    }

    void setVisibleContent(Predicate<Object> visible) { visibleContent = visible; }

    void onRevealProgress(Object panel, float progress) {
        if (progress > 0f || !panel.getClass().getName().equals(PANEL)) return;
        try {
            Gesture gesture = gestures.get(qs.get(panel));
            if (gesture != null && gesture.settling && !gesture.expanding) resetIfCollapsed(panel);
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot finish combined shade content transition", error);
        }
    }

    void onVisibilityChanged(Object panel, boolean visible) {
        if (!panel.getClass().getName().equals(PANEL)) return;
        try {
            Gesture gesture = gestures.get(qs.get(panel));
            if (gesture != null) gesture.hidden = !visible;
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot hold combined shade fade position", error);
        }
    }

    private void writeTranslation(Object quickSettings, float value) throws ReflectiveOperationException {
        Boolean previous = writingTranslation.get();
        writingTranslation.set(true);
        try { translation.invoke(quickSettings, value); }
        finally {
            if (previous == null) writingTranslation.remove(); else writingTranslation.set(previous);
        }
    }

    private void snapTranslation(Object quickSettings, float value) throws ReflectiveOperationException {
        writeTranslation(quickSettings, value);
    }

    private void applyTranslation(Object target, float value) throws ReflectiveOperationException {
        fastTranslation.apply(target, value, animationFix.getAsBoolean());
    }

    void install(SignalHooks.Installer installer) {
        installer.hook("com.flyme.systemui.qs.MzQSImpl", "setQSTranslationY", chain -> {
            Object target = chain.getThisObject();
            if (!enabled.getAsBoolean()) {
                fastTranslation.onNativeFallback(target);
                Object result = chain.proceed();
                fastTranslation.applySinkAfterNative(target);
                return result;
            }
            if (Boolean.TRUE.equals(writingTranslation.get())) {
                applyTranslation(target, (Float) chain.getArg(0));
                return null;
            }
            if (!gestures.isEmpty()) {
                for (Object key : gestures.keySet()) {
                    if (unwrapImpl(getQs.invoke(key)) == target) return null;
                }
            }
            // Route native calls (e.g. finishInputFocusTransfer, spring back) through the same
            // container translation so mQSPanelMini/mMzQSPanelController never retain stale offsets.
            applyTranslation(target, (Float) chain.getArg(0));
            return null;
        }, float.class);
        installer.hook(QS, "setQSTranslationY", chain -> {
            if (gestures.isEmpty() || !enabled.getAsBoolean() || Boolean.TRUE.equals(writingTranslation.get()))
                return chain.proceed();
            if (gestures.containsKey(chain.getThisObject())) return null;
            return chain.proceed();
        }, float.class);
        installer.hook(PANEL, "flingExpands", chain -> {
            Object panel = chain.getThisObject();
            settings.accept(((View) view.get(panel)).getContext());
            MotionEvent event = touchEvent.get();
            if (isCombined(panel) && !filter.getBoolean(panel)
                    && secondaryOwner.test(qs.get(panel))) {
                // Keep the shade open when this touch belongs to secondary QS expansion/collapse.
                return true;
            }
            if (!originFix.getAsBoolean() || !(Boolean) tracking.invoke(panel)
                    || !isCombined(panel) || filter.getBoolean(panel)
                    || (event != null && event.getActionMasked() == MotionEvent.ACTION_CANCEL)) {
                return chain.proceed();
            }
            float threshold = event == null ? touchSlop.getInt(panel)
                    : ((Number) eventTouchSlop.invoke(panel, event)).floatValue();
            float distance = ((Number) chain.getArg(3)).floatValue() - initialY.getFloat(panel);
            if (!closedOnDown.getBoolean(panel)) {
                float vel = ((Number) chain.getArg(0)).floatValue();
                // When already open, downward motion (secondary pull) must never collapse the panel;
                // upward dismissal falls through to the original drag/velocity logic.
                if (distance > 0f || vel >= 0f) return true;
                return chain.proceed();
            }
            // This is the physical drag, before the 56dp visual origin compensation.
            return expandsFromDrag(distance, threshold);
        }, float.class, float.class, float.class, float.class);
        installer.hook(PANEL, "onEmptySpaceClick", chain -> {
            Object panel = chain.getThisObject();
            if (isCombined(panel) && !filter.getBoolean(panel)
                    && secondaryOwner.test(qs.get(panel))) {
                return null;
            }
            return chain.proceed();
        }, float.class, float.class);
        installer.hook(PANEL + "$TouchHandler", "handleTouch", chain -> {
            MotionEvent previous = touchEvent.get();
            touchEvent.set((MotionEvent) chain.getArg(0));
            try {
                return chain.proceed();
            } finally {
                if (previous == null) touchEvent.remove();
                else touchEvent.set(previous);
            }
        }, MotionEvent.class);
        installer.hook(QS, "handleTouch", chain -> {
            Object quickSettings = chain.getThisObject();
            if (secondaryOwner.test(quickSettings)) return chain.proceed();
            Gesture gesture = gestures.get(quickSettings);
            Object panel = gesture == null ? null : gesture.panel.get();
            // A reversed panel-dismissal drag belongs to the panel, not the second QS pull.
            if (enabled.getAsBoolean() && gesture != null && gesture.dismissal
                    && !gesture.released && panel != null && (Boolean) tracking.invoke(panel)
                    && isCombined(panel) && !filter.getBoolean(panel)) {
                MotionEvent ev = (MotionEvent) chain.getArg(0);
                int action = ev != null ? ev.getActionMasked() : -1;
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    clearQsTrackingState(quickSettings);
                }
                return false;
            }
            return chain.proceed();
        }, MotionEvent.class, boolean.class, boolean.class);
        installer.hook(PANEL, "onHeightUpdated", chain -> {
            Object result = chain.proceed();
            Object panel = chain.getThisObject();
            resetIfCollapsed(panel);
            settleStaleGestureIfExpanded(panel);
            return result;
        }, float.class);
        installer.hook(PANEL, "onTrackingStopped", chain -> {
            Object result = chain.proceed();
            Object panel = chain.getThisObject();
            Object quickSettings = qs.get(panel);
            Gesture gesture = gestures.get(quickSettings);
            if (gesture != null) {
                if (gesture.frame != null) gesture.frame.cancel();
                if (!gesture.settling) {
                    float f = fraction.getFloat(panel);
                    if (f <= .001f) {
                        gesture.released = true;
                        gesture.settling = true;
                        gesture.expanding = false;
                        resetIfCollapsed(panel);
                    } else if (enabled.getAsBoolean() && isCombined(panel) && !filter.getBoolean(panel)
                            && Math.abs(gesture.translation) > .5f) {
                        gesture.released = true;
                        gesture.settling = true;
                        gesture.expanding = true;
                        gesture.nativeFinished = f >= .999f && !isFlinging(panel);
                        gesture.releaseTranslation = gesture.translation;
                        gesture.releaseAlpha = currentRenderedAlpha(panel, gesture.alpha);
                        stopSpring(quickSettings);
                        startPositionAnimator(panel, quickSettings, gesture);
                    } else {
                        gestures.remove(quickSettings);
                        writeTranslation(quickSettings, 0f);
                    }
                }
            }
            return result;
        }, boolean.class);
        installer.hook(PANEL, "onExpandingFinished", chain -> {
            Object result = chain.proceed();
            Object panel = chain.getThisObject();
            resetIfCollapsed(panel);
            Object quickSettings = qs.get(panel);
            Gesture gesture = gestures.get(quickSettings);
            float f = fraction.getFloat(panel);
            if (gesture != null && (gesture.originFixed || gesture.minimumDuration) && gesture.settling) {
                gesture.nativeFinished = gesture.expanding ? f >= .999f : f <= .001f;
                if (gesture.positionAnimator != null) return result;
            }
            if (enabled.getAsBoolean() && gesture != null
                    && ((gesture.dismissal || gesture.originFixed || gesture.minimumDuration) && gesture.settling && gesture.expanding
                    || gesture.released && gesture.positionAnimator == null)
                    && f >= .999f && !(Boolean) tracking.invoke(panel)) {
                gestures.remove(quickSettings);
                writeTranslation(quickSettings, 0f);
                alpha.invoke(panel, 1f);
            }
            return result;
        });
        installer.hook(PANEL, "fling", chain -> {
            Object panel = chain.getThisObject();
            settings.accept(((View) view.get(panel)).getContext());
            Gesture gesture = gestures.get(qs.get(panel));
            if (gesture != null && gesture.frame != null) gesture.frame.flush();
            if (gesture != null && gesture.releasedByFling && gesture.expanding != (Boolean) chain.getArg(1)) {

                ValueAnimator previousAnimator = gesture.positionAnimator;
                gesture.positionAnimator = null;
                if (previousAnimator != null) previousAnimator.cancel();
                gesture.nativeFinished = false;
                gesture.releasedByFling = false;
            }
            if (enabled.getAsBoolean() && gesture == null && !(Boolean) chain.getArg(1)
                    && isCombined(panel) && !filter.getBoolean(panel)
                    && fraction.getFloat(panel) > 0f
                    && getQs.invoke(qs.get(panel)) != null && getContainer.invoke(qs.get(panel)) != null) {
                gesture = new Gesture();
                gesture.panel = new WeakReference<>(panel);
                gesture.dismissal = true;
                gesture.minimumDuration = true;
                gesture.translation = 0f;
                gesture.alpha = currentRenderedAlpha(panel, 1f);
                gestures.put(qs.get(panel), gesture);
            }

            if (animationFix.getAsBoolean() && gesture == null && (Boolean) chain.getArg(1)
                    && isCombined(panel) && !filter.getBoolean(panel)
                    && fraction.getFloat(panel) <= REVEAL_FRACTION
                    && getQs.invoke(qs.get(panel)) != null && getContainer.invoke(qs.get(panel)) != null) {
                gesture = new Gesture();
                gesture.panel = new WeakReference<>(panel);
                gesture.openingStarted = SystemClock.uptimeMillis();
                gesture.openingRemaining = MIN_TRANSITION_DURATION_MS;
                gesture.minimumDuration = true;
                if (originFix.getAsBoolean()) {
                    gesture.referenceDistance = referenceDistance((View) getContainer.invoke(qs.get(panel)));
                    gesture.originFixed = gesture.referenceDistance > 0f;
                }
                gesture.translation = 0f;
                gesture.alpha = 0f;
                gestures.put(qs.get(panel), gesture);
                writeTranslation(qs.get(panel), 0f);
                alpha.invoke(panel, 0f);
            }
            if (gesture != null && gesture.minimumDuration && gesture.positionAnimator != null) {
                // A native layout correction may fling again; keep the original release timer.
                return chain.proceed();
            }
            MotionEvent releaseEvent = touchEvent.get();
            if (animationFix.getAsBoolean() && gesture != null && !gesture.dismissal
                    && !gesture.releasedByFling && (Boolean) chain.getArg(1)
                    && isCombined(panel) && !filter.getBoolean(panel)
                    && (releaseEvent == null || releaseEvent.getActionMasked() != MotionEvent.ACTION_CANCEL)) {
                gesture.openingRemaining = remainingOpeningDuration(SystemClock.uptimeMillis() - gesture.openingStarted);

                gesture.minimumDuration = true;
            }
            if (animationFix.getAsBoolean() && gesture != null && gesture.dismissal
                    && !gesture.releasedByFling
                    && isCombined(panel) && !filter.getBoolean(panel)) {
                gesture.minimumDuration = true;
            }
            if (enabled.getAsBoolean() && gesture != null && (gesture.dismissal || gesture.originFixed || gesture.minimumDuration)
                    && isCombined(panel) && !filter.getBoolean(panel)) {

                gesture.released = true;
                gesture.releasedByFling = true;
                gesture.settling = true;
                gesture.expanding = (Boolean) chain.getArg(1);

                gesture.releaseFraction = Math.min(REVEAL_FRACTION, fraction.getFloat(panel));
                gesture.releaseTranslation = gesture.translation;
                gesture.releaseAlpha = currentRenderedAlpha(panel, gesture.alpha);
                if (gesture.originFixed || gesture.minimumDuration) {
                    stopSpring(qs.get(panel));
                    startPositionAnimator(panel, qs.get(panel), gesture);
                }
            }

            if (collapseFix.getAsBoolean() && !enabled.getAsBoolean()
                    && (gesture == null || (!gesture.originFixed && !gesture.minimumDuration)) && !(Boolean) chain.getArg(1)
                    && (Float) chain.getArg(0) < 0f && (Boolean) tracking.invoke(panel)
                    && !closedOnDown.getBoolean(panel) && !filter.getBoolean(panel)
                    && Boolean.TRUE.equals(flowValue.invoke(expandEnabled.invoke(interactor.get(panel))))) {

                instantCollapse.invoke(panel);
                Object quickSettings = qs.get(panel);
                Object plugin = getQs.invoke(quickSettings);
                if (plugin != null) cancelSpring.invoke(plugin);
                snapTranslation(quickSettings, 0f);
                gestures.remove(quickSettings);
                return null;
            }
            return chain.proceed();
        }, float.class, boolean.class, float.class, boolean.class);
        installer.hook(PANEL, "onTrackingStarted", chain -> {
            Object panel = chain.getThisObject();
            settings.accept(((View) view.get(panel)).getContext());
            Gesture active = gestures.get(qs.get(panel));

            if (enabled.getAsBoolean() && active != null && !active.released
                    && (Boolean) tracking.invoke(panel) && isCombined(panel)
                    && !filter.getBoolean(panel)) return chain.proceed();
            Gesture previous = gestures.remove(qs.get(panel));
            if (previous != null) {
                if (previous.frame != null) previous.frame.cancel();
                if (previous.positionAnimator != null) previous.positionAnimator.cancel();
            }
            snapAlphaSmoother(panel, fraction.getFloat(panel) <= 0f ? 0f : 1f);
            if (enabled.getAsBoolean() && isCombined(panel)
                    && !filter.getBoolean(panel)) {

                cancel(expand, panel);
                cancel(collapse, panel);
                stopSpring(qs.get(panel));

                if (fraction.getFloat(panel) <= 0f) resetReveal(panel);
            }
            return chain.proceed();
        });
        installer.hook(PANEL, "updateHeightAnimation", chain -> {
            Object panel = chain.getThisObject();
            settings.accept(((View) view.get(panel)).getContext());
            // isExpandToQsEnabled already requires classics mode, SHADE and enabled QS.
            if (!enabled.getAsBoolean() || filter.getBoolean(panel)
                    || !Boolean.TRUE.equals(flowValue.invoke(expandEnabled.invoke(interactor.get(panel))))) {
                return chain.proceed();
            }
            Object quickSettings = qs.get(panel);
            if (secondaryOwner.test(quickSettings)) { releaseForSecondary(quickSettings); return chain.proceed(); }
            if (getQs.invoke(quickSettings) == null || getContainer.invoke(quickSettings) == null) {
                return chain.proceed();
            }
            Gesture gesture = gestures.get(quickSettings);
            boolean isTracking = (Boolean) tracking.invoke(panel);
            if (gesture != null && (gesture.dismissal || gesture.originFixed || gesture.minimumDuration) && gesture.released) {
                if (gesture.settling && !gesture.originFixed && !gesture.minimumDuration) updateDismissal(panel, quickSettings, gesture);
                return null;
            }
            if (!isTracking) return chain.proceed();
            if ((Boolean) closing.invoke(panel) && (gesture == null || !gesture.dismissal)) {
                return null;
            }
            // ACTION_UP starts the spring before handleTouch clears tracking. Do not overwrite it.
            if (gesture != null && gesture.released) return null;
            if (gesture == null) {
                cancel(expand, panel);
                cancel(collapse, panel);
                stopSpring(quickSettings);
                gesture = new Gesture();
                gesture.panel = new WeakReference<>(panel);
                gesture.openingStarted = SystemClock.uptimeMillis();
                gesture.dismissal = !closedOnDown.getBoolean(panel);
                if (originFix.getAsBoolean()) {
                    gesture.referenceDistance = referenceDistance((View) getContainer.invoke(quickSettings));
                    gesture.originFixed = gesture.referenceDistance > 0f;
                }
                gestures.put(quickSettings, gesture);
            }
            // MotionEvent belongs to the dispatch stack and cannot be retained for a frame callback.
            if (gesture.originFixed || gesture.dismissal) captureFingerDistance(panel, gesture);
            requestDragFrame(panel, quickSettings, gesture);
            return null;
        }, float.class);
        installer.hook(QS, "startQsHeaderAnimator", chain -> {
            Object quickSettings = chain.getThisObject();
            if (secondaryOwner.test(quickSettings)) { releaseForSecondary(quickSettings); return chain.proceed(); }
            Gesture gesture = gestures.get(quickSettings);
            if (gesture != null && gesture.frame != null) gesture.frame.flush();
            if (enabled.getAsBoolean() && gesture != null && (gesture.originFixed || gesture.minimumDuration)) {

                writeTranslation(quickSettings, gesture.translation);
                gesture.released = true;
                stopSpring(quickSettings);
                return null;
            }
            if (enabled.getAsBoolean() && gesture != null && !gesture.released) {

                writeTranslation(quickSettings, gesture.translation);
                gesture.released = true;
                if (gesture.dismissal || gesture.originFixed || gesture.minimumDuration) {
                    // An upward dismissal must not spring back to the fully open position.
                    stopSpring(quickSettings);
                    return null;
                }
            }
            return chain.proceed();
        }, float.class);
    }

    private void captureFingerDistance(Object panel, Gesture gesture) throws IllegalAccessException {
        MotionEvent event = touchEvent.get();
        if (event == null) return;
        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_DOWN) return;
        int index = event.findPointerIndex(pointer.getInt(panel));
        float distance = event.getY(Math.max(0, index)) - initialY.getFloat(panel);
        if (action == MotionEvent.ACTION_DOWN && distance <= 0.5f) return;
        gesture.fingerDistance = distance;
    }

    private void requestDragFrame(Object panel, Object quickSettings, Gesture gesture) throws IllegalAccessException {
        if (gesture.frame == null) {
            View host = (View) view.get(panel);
            // The map and queued frame must not keep a discarded QS/controller alive.
            WeakReference<Object> owner = new WeakReference<>(quickSettings);
            gesture.frame = new ShadeFrameCallback(host::postOnAnimation, host::removeCallbacks, () -> {
                Object currentPanel = gesture.panel.get(), currentQs = owner.get();
                if (!host.isAttachedToWindow() || currentPanel == null || currentQs == null
                        || gestures.get(currentQs) != gesture) return;
                Trace.beginSection("FlymeMod#mergedDrag");
                try {
                    if (!enabled.getAsBoolean() || gesture.released
                            || !(Boolean) tracking.invoke(currentPanel)
                            || filter.getBoolean(currentPanel) || !isCombined(currentPanel)) return;
                    if (gesture.originFixed || gesture.dismissal) {
                        updateDismissal(currentPanel, currentQs, gesture);
                    } else {
                        float progress = Math.max(0f, Math.min(1f, fraction.getFloat(currentPanel)));
                        float height = ((Number) maxHeight.invoke(currentPanel)).floatValue();
                        float damped = progress <= REVEAL_FRACTION ? 0f
                                : ((Number) damping.invoke(null, progress - REVEAL_FRACTION)).floatValue();
                        gesture.translation = revealTranslation(progress, height, damped);
                        gesture.alpha = limitOpeningAlpha(gesture, revealAlpha(progress));
                        writeTranslation(currentQs, gesture.translation);
                        alpha.invoke(currentPanel, gesture.alpha);
                    }
                } catch (ReflectiveOperationException error) {
                    log.accept("Cannot render merged shade drag", error);
                } finally { Trace.endSection(); }
            });
        }
        gesture.frame.request();
    }

    private void updateDismissal(Object panel, Object quickSettings, Gesture gesture)
            throws ReflectiveOperationException {
        float progress = fraction.getFloat(panel);
        float height = ((Number) maxHeight.invoke(panel)).floatValue();
        if (!gesture.released) {
            if (gesture.hidden) return;
            captureFingerDistance(panel, gesture);

            float distance = DISMISSAL_DISTANCE_DP * ((View) view.get(panel)).getResources()
                    .getDisplayMetrics().density;
            if (gesture.originFixed && !gesture.dismissal) {
                gesture.translation = openingOriginTranslation(gesture.fingerDistance, gesture.referenceDistance);
                gesture.alpha = limitOpeningAlpha(gesture, Math.max(0f, Math.min(1f,
                        gesture.fingerDistance / gesture.referenceDistance)));
            } else {
                gesture.translation = dragTranslation(gesture.fingerDistance, distance);
                gesture.alpha = dragAlpha(gesture.fingerDistance, distance);
            }
            writeTranslation(quickSettings, gesture.translation);
            writeSmoothedAlpha(panel, gesture, gesture.alpha);
            return;
        }
        if (gesture.settling && gesture.expanding) {

            float remaining = Math.max(.0001f, 1f - gesture.releaseFraction);
            float amount = Math.max(0f, Math.min(1f, (progress - gesture.releaseFraction) / remaining));
            gesture.translation = gesture.releaseTranslation * (1f - amount);
            gesture.alpha = gesture.releaseAlpha + (1f - gesture.releaseAlpha) * amount;
        } else if (gesture.originFixed && gesture.settling) {
            float amount = Math.max(0f, Math.min(1f,
                    (gesture.releaseFraction - progress) / Math.max(.0001f, gesture.releaseFraction)));
            gesture.translation = gesture.releaseTranslation * (1f - amount);
            gesture.alpha = gesture.releaseAlpha * (1f - amount);
        } else {
            float distance = DISMISSAL_DISTANCE_DP * ((View) view.get(panel)).getResources()
                    .getDisplayMetrics().density;
            gesture.alpha = dismissalAlpha(progress, height, distance);
            gesture.translation = dismissalTranslation(progress, height, distance);
            if (gesture.settling && gesture.releaseTranslation > 0f) {
                float amount = Math.max(0f, Math.min(1f,
                        (REVEAL_FRACTION - progress) / REVEAL_FRACTION));
                gesture.translation = gesture.releaseTranslation * (1f - amount)
                        + gesture.translation * amount;
                gesture.alpha = gesture.releaseAlpha * (1f - amount) + gesture.alpha * amount;
            }
        }
        writeTranslation(quickSettings, gesture.translation);
        writeSmoothedAlpha(panel, gesture, gesture.alpha);
    }

    private boolean isCombined(Object panel) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(flowValue.invoke(expandEnabled.invoke(interactor.get(panel))));
    }

    private void clearQsTrackingState(Object quickSettings) {
        if (quickSettings == null) return;
        try {
            if (qsConflicting != null) qsConflicting.setBoolean(quickSettings, false);
            if (qsSetTracking != null) qsSetTracking.invoke(quickSettings, false);
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private void resetIfCollapsed(Object panel) throws ReflectiveOperationException {
        settings.accept(((View) view.get(panel)).getContext());
        if (enabled.getAsBoolean() && fraction.getFloat(panel) <= 0f && isCombined(panel)
                && !filter.getBoolean(panel)) {

            if ((Boolean) tracking.invoke(panel)) return;

            if (visibleContent.test(panel)) return;
            Gesture gesture = gestures.get(qs.get(panel));
            if (gesture != null && (gesture.originFixed || gesture.minimumDuration) && gesture.positionAnimator != null) {
                if (!gesture.expanding) gesture.nativeFinished = true;
                return;
            }
            // This runs synchronously at the zero-height update, not on the next frame/gesture.
            resetReveal(panel);
        }
    }

    private void resetReveal(Object panel) throws ReflectiveOperationException {
        Object quickSettings = qs.get(panel);
        Gesture previous = gestures.remove(quickSettings);
        if (previous != null) {
            if (previous.frame != null) previous.frame.cancel();
            if (previous.positionAnimator != null) previous.positionAnimator.cancel();
        }
        cancel(expand, panel);
        cancel(collapse, panel);
        stopSpring(quickSettings);
        clearQsTrackingState(quickSettings);
        snapTranslation(quickSettings, 0f);
        if (getQs.invoke(quickSettings) != null && getContainer.invoke(quickSettings) != null) {
            snapAlphaSmoother(panel, 0f);
            alpha.invoke(panel, 0f);
        }
    }

    private void stopSpring(Object quickSettings) throws ReflectiveOperationException {
        Object plugin = getQs.invoke(quickSettings);
        if (plugin != null) cancelSpring.invoke(plugin);
    }

    private float currentRenderedAlpha(Object panel, float fallback) {
        RateLimitedSmoother smoother = alphaSmoothers.get(panel);
        if (smoother != null && smoother.isSettling()) return smoother.current();
        return fallback;
    }

    private void snapAlphaSmoother(Object panel, float value) {
        RateLimitedSmoother smoother = alphaSmoothers.get(panel);
        if (smoother == null) return;
        try {
            smoother.snap((View) view.get(panel), value);
        } catch (IllegalAccessException ignored) {
            smoother.cancel(null);
        }
    }

    private void writeSmoothedAlpha(Object panel, Gesture gesture, float targetAlpha) throws ReflectiveOperationException {
        View host = (View) view.get(panel);
        if (!enabled.getAsBoolean() || host == null || !host.isAttachedToWindow()) {
            snapAlphaSmoother(panel, targetAlpha);
            alpha.invoke(panel, targetAlpha);
            return;
        }
        RateLimitedSmoother smoother = alphaSmoothers.computeIfAbsent(panel, ignored -> new RateLimitedSmoother(0.005f));
        WeakReference<Object> panelRef = new WeakReference<>(panel);
        float smoothed = smoother.update(host, targetAlpha, MAX_ALPHA_RATE, () -> {
            Object currentPanel = panelRef.get();
            if (currentPanel == null || !enabled.getAsBoolean()) {
                smoother.cancel(host);
                return;
            }
            try { alpha.invoke(currentPanel, smoother.current()); }
            catch (ReflectiveOperationException ignored) {}
        });
        gesture.alpha = smoothed;
        alpha.invoke(panel, smoothed);
    }

    static float revealTranslation(float progress, float height, float damped) {
        return height * Math.min(progress, REVEAL_FRACTION)
                + height * REVEAL_FRACTION * 4f * damped;
    }

    static float revealAlpha(float progress) {
        return Math.max(0f, Math.min(1f, progress / REVEAL_FRACTION));
    }

    static float dismissalAlpha(float progress, float height, float fadeDistance) {
        return Math.max(0f, 1f - dismissalTravel(progress, height, fadeDistance) / fadeDistance);
    }

    static float dismissalTranslation(float progress, float height, float fadeDistance) {
        if (progress > REVEAL_FRACTION) {

            float fingerDistance = (progress - REVEAL_FRACTION) * height / .7f;
            return fingerDistance * .5f / CONTAINER_TRANSLATION_FACTOR;
        }

        return 0f;
    }

    static float dragTranslation(float fingerDistance, float fadeDistance) {
        return fingerDistance > 0f ? fingerDistance * .5f / CONTAINER_TRANSLATION_FACTOR
                : 0f;
    }

    static float dragAlpha(float fingerDistance, float fadeDistance) {
        return Math.max(0f, Math.min(1f, 1f + fingerDistance / fadeDistance));
    }

    static float originTranslation(float fingerDistance, float referenceDistance) {
        float offset = fingerDistance - referenceDistance;
        return (offset > 0f ? offset * .5f : offset) / CONTAINER_TRANSLATION_FACTOR;
    }

    static float openingOriginTranslation(float fingerDistance, float referenceDistance) {
        return Math.max(0f, originTranslation(fingerDistance, referenceDistance));
    }

    static boolean expandsFromDrag(float distance, float touchSlop) {
        return distance >= Math.max(1f, touchSlop);
    }

    private float limitOpeningAlpha(Gesture gesture, float nativeAlpha) {
        if (!animationFix.getAsBoolean() || gesture.dismissal) return nativeAlpha;
        float elapsed = Math.max(0L, SystemClock.uptimeMillis() - gesture.openingStarted);
        return Math.min(nativeAlpha, Math.min(1f, elapsed / MIN_TRANSITION_DURATION_MS));
    }

    static long remainingOpeningDuration(long elapsed) {
        return Math.max(0L, MIN_TRANSITION_DURATION_MS - Math.max(0L, elapsed));
    }

    private void startPositionAnimator(Object panel, Object quickSettings, Gesture gesture) throws ReflectiveOperationException {

        float target = gesture.expanding ? 0f : Math.min(0f, gesture.releaseTranslation);
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        ValueAnimator previousAnimator = gesture.positionAnimator;
        gesture.positionAnimator = animator;
        if (previousAnimator != null) previousAnimator.cancel();
        long minimum = animationFix.getAsBoolean() ? MIN_TRANSITION_DURATION_MS : 280L;
        animator.setDuration(gesture.expanding
                ? ReboundTimingHooks.duration(Math.max(minimum, gesture.openingRemaining), animationFix.getAsBoolean())
                : Math.max(360L, minimum));
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(frame -> {
            if (gestures.get(quickSettings) != gesture || gesture.positionAnimator != animator) return;
            float amount = (Float) frame.getAnimatedValue();
            gesture.translation = gesture.releaseTranslation + (target - gesture.releaseTranslation) * amount;
            if (gesture.expanding) {
                gesture.alpha = gesture.releaseAlpha + (1f - gesture.releaseAlpha) * amount;
            } else {
                gesture.alpha = gesture.releaseAlpha * (1f - amount);
            }
            try {
                writeTranslation(quickSettings, gesture.translation);
                alpha.invoke(panel, gesture.alpha);
            } catch (ReflectiveOperationException error) {
                log.accept("Cannot animate QS translation origin", error);
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (gesture.positionAnimator != animation) return;
                gesture.positionAnimator = null;
                if (gestures.get(quickSettings) != gesture) return;
                try {
                    if (gesture.expanding) {
                        // Always restore resting pose when the visual rebound finishes so a missed
                        // native onExpandingFinished never leaves QS translated downward.
                        gesture.translation = 0f;
                        writeTranslation(quickSettings, 0f);
                        alpha.invoke(panel, 1f);
                        if (gesture.nativeFinished
                                || (fraction.getFloat(panel) >= .999f && !isFlinging(panel))) {
                            gestures.remove(quickSettings);
                        }
                    } else if (gesture.nativeFinished) {
                        resetIfCollapsed(panel);
                    }
                } catch (ReflectiveOperationException error) {
                    log.accept("Cannot finish QS translation origin animation", error);
                }
            }
        });
        animator.start();
    }

    static float closingAlpha(float releaseAlpha, float releaseTranslation, float translation, float fadeDistance) {
        float travel = Math.max(0f, releaseTranslation - translation) * CONTAINER_TRANSLATION_FACTOR;
        return Math.max(0f, Math.min(1f, releaseAlpha - travel / Math.max(1f, fadeDistance)));
    }

    private static float referenceDistance(View container) {
        return 56f * container.getResources().getDisplayMetrics().density;
    }

    private static float dismissalTravel(float progress, float height, float fadeDistance) {
        return Math.max(0f, Math.min(fadeDistance, (REVEAL_FRACTION - progress) * height / .7f));
    }

    private static void cancel(Field field, Object panel) throws IllegalAccessException {
        Animator animator = (Animator) field.get(panel);
        if (animator != null) animator.cancel();
        field.set(panel, null);
    }

    private void settleStaleGestureIfExpanded(Object panel) throws ReflectiveOperationException {
        if (gestures.isEmpty()) return;
        Object quickSettings = qs.get(panel);
        Gesture gesture = gestures.get(quickSettings);
        if (gesture == null || !gesture.released || gesture.positionAnimator != null) return;
        if (fraction.getFloat(panel) >= .999f && !(Boolean) tracking.invoke(panel) && !isFlinging(panel)) {
            gestures.remove(quickSettings);
            writeTranslation(quickSettings, 0f);
            if (enabled.getAsBoolean() && isCombined(panel) && !filter.getBoolean(panel)) {
                alpha.invoke(panel, 1f);
            }
        }
    }

    private boolean isFlinging(Object panel) throws IllegalAccessException {
        return flinging != null && flinging.getBoolean(panel);
    }

    private Object unwrapImpl(Object candidate) throws IllegalAccessException {
        if (candidate != null && legacyImpl != null && legacyImpl.getDeclaringClass().isInstance(candidate)) {
            Object inner = legacyImpl.get(candidate);
            if (inner != null) return inner;
        }
        return candidate;
    }

    private static Field optionalField(Class<?> type, String name) {
        try {
            return field(type, name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Method method(Class<?> type, String name, Class<?>... parameters)
            throws NoSuchMethodException {
        Method method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private static final class Gesture {
        WeakReference<Object> panel = new WeakReference<>(null);
        ValueAnimator positionAnimator;
        ShadeFrameCallback frame;
        float translation, alpha, releaseFraction, releaseTranslation, releaseAlpha, fingerDistance, referenceDistance;
        long openingStarted, openingRemaining;
        boolean released, releasedByFling, dismissal, settling, expanding, originFixed, nativeFinished, minimumDuration, hidden;
    }
}
