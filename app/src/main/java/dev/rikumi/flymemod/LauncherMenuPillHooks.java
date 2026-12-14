package dev.rikumi.flymemod;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.Space;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Enhances launcher long-press menus when menu contour light is enabled:
 * - Concentric outer popup corner radius matching pill-shaped item highlight + equal edge inset.
 * - Capsule highlight with contour light rendered behind menu icons and labels.
 * - Smooth animated highlight tracking when dragging across items, linear short haptic feedback,
 *   and firing the last hovered item on release.
 */
final class LauncherMenuPillHooks {
    private static final String POPUP_CONTAINER = "com.android.launcher3.popup.PopupContainerWithArrow";
    private static final String FLOATING_VIEW = "com.android.launcher3.AbstractFloatingView";
    private static final String SYSTEM_SHORTCUT_VIEW = "com.meizu.flyme.view.SystemShortcutView";
    private static final String SYSTEM_SHORTCUT_CONTAINER = "com.meizu.flyme.view.SystemShortcutContainer";
    private static final String DEEP_SHORTCUT_VIEW = "com.android.launcher3.shortcuts.DeepShortcutView";

    private static final long MOVE_DURATION_MS = 175L;
    private static final long FADE_IN_DURATION_MS = 100L;
    private static final long FADE_OUT_DURATION_MS = 140L;
    private static final PathInterpolator MOVE_INTERPOLATOR = new PathInterpolator(0.2f, 0.9f, 0.25f, 1f);

    private final BooleanSupplier enabled;
    private final Field outlineRadiusField;
    private final BiConsumer<String, Throwable> log;
    private final Class<?> popupContainerClass;
    private final Class<?> systemShortcutClass;
    private final Class<?> deepShortcutClass;
    private final Method deepBubbleTextMethod;
    private final Method deepIconViewMethod;
    private final int linearHapticConstant;

    private final Map<View, MenuState> states = new WeakHashMap<>();
    private final Map<View, Drawable> savedItemBackgrounds = new WeakHashMap<>();

    LauncherMenuPillHooks(ClassLoader loader, BooleanSupplier enabled, Field outlineRadiusField,
                          BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.enabled = enabled;
        this.outlineRadiusField = outlineRadiusField;
        this.log = log;
        this.popupContainerClass = loader.loadClass(POPUP_CONTAINER);
        this.systemShortcutClass = optionalClass(loader, SYSTEM_SHORTCUT_VIEW);
        this.deepShortcutClass = optionalClass(loader, DEEP_SHORTCUT_VIEW);
        this.deepBubbleTextMethod = deepShortcutClass == null ? null : optionalMethod(deepShortcutClass, "getBubbleText");
        this.deepIconViewMethod = deepShortcutClass == null ? null : optionalMethod(deepShortcutClass, "getIconView");
        this.linearHapticConstant = resolveLinearHapticConstant(loader);
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        installer.hook(POPUP_CONTAINER, "onInterceptTouchEvent", chain -> {
            ViewGroup popup = (ViewGroup) chain.getThisObject();
            if (!enabled.getAsBoolean()) return chain.proceed();
            MotionEvent event = (MotionEvent) chain.getArg(0);
            MenuState state = ensureState(popup);
            if (state == null) return chain.proceed();
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                state.beginPress(popup, event);
                // Keep native intercept bookkeeping in sync, do not intercept DOWN so normal clicks
                // and DeepShortcutView long-press drag-to-workspace continue to work.
                chain.proceed();
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE && state.pressActive) {
                boolean shouldIntercept = state.shouldInterceptMove(popup, event);
                if (shouldIntercept) {
                    state.enterDrag(popup, event);
                    return true;
                }
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                state.endWithoutTrigger();
            }
            return chain.proceed();
        }, MotionEvent.class);

        installer.hook(FLOATING_VIEW, "onTouchEvent", chain -> {
            Object target = chain.getThisObject();
            if (!enabled.getAsBoolean() || !popupContainerClass.isInstance(target)) {
                return chain.proceed();
            }
            ViewGroup popup = (ViewGroup) target;
            MenuState state = states.get(popup);
            if (state == null || (!state.dragging && !state.pressActive)) {
                return chain.proceed();
            }
            MotionEvent event = (MotionEvent) chain.getArg(0);
            if (state.handleTouchEvent(popup, event)) {
                return true;
            }
            return chain.proceed();
        }, MotionEvent.class);

        installer.hook(POPUP_CONTAINER, "handleClose", chain -> {
            MenuState state = states.get(chain.getThisObject());
            if (state != null) state.endWithoutTrigger();
            return chain.proceed();
        }, boolean.class);

        Class<?> dragObjectClass = optionalClass(loader, "com.android.launcher3.DropTarget$DragObject");
        Class<?> dragOptionsClass = optionalClass(loader, "com.android.launcher3.dragndrop.DragOptions");
        if (dragObjectClass != null && dragOptionsClass != null
                && optionalMethod(popupContainerClass, "onDragStart", dragObjectClass, dragOptionsClass) != null) {
            installer.hook(POPUP_CONTAINER, "onDragStart", chain -> {
                MenuState state = states.get(chain.getThisObject());
                if (state != null) state.endWithoutTrigger();
                return chain.proceed();
            }, dragObjectClass, dragOptionsClass);
        }

        Class<?> shortcutContainerClass = optionalClass(loader, SYSTEM_SHORTCUT_CONTAINER);
        if (shortcutContainerClass != null
                && optionalMethod(shortcutContainerClass, "updateUiWithUiModeChange", Context.class) != null) {
            installer.hook(SYSTEM_SHORTCUT_CONTAINER, "updateUiWithUiModeChange", chain -> {
                Object result = chain.proceed();
                if (enabled.getAsBoolean() && chain.getThisObject() instanceof View container) {
                    ViewGroup popup = findOwnerPopup(container);
                    if (popup != null) syncPopup(popup);
                }
                return result;
            }, Context.class);
        }

        if (deepShortcutClass != null) {
            for (String m : new String[]{"setBackground", "setBackgroundResource"}) {
                Class<?> param = m.equals("setBackground") ? Drawable.class : int.class;
                if (optionalMethod(deepShortcutClass, m, param) != null) {
                    installer.hook(DEEP_SHORTCUT_VIEW, m, chain -> {
                        Object result = chain.proceed();
                        if (enabled.getAsBoolean() && chain.getThisObject() instanceof View item) {
                            stripNativeItemRipple(item);
                        }
                        return result;
                    }, param);
                }
            }
        }

        deoptimizeIfPresent(popupContainerClass, deoptimize, "onInterceptTouchEvent", "handleClose", "onDragStart");
        deoptimizeIfPresent(loader.loadClass(FLOATING_VIEW), deoptimize, "onTouchEvent");
    }

    /**
     * Called from LauncherContourHooks during ArrowPopup.onLayout and settings updates.
     */
    void syncPopup(View host) {
        if (!(host instanceof ViewGroup popup) || !popupContainerClass.isInstance(popup)) return;
        try {
            if (!enabled.getAsBoolean()) {
                restorePopup(popup);
                return;
            }
            MenuState state = ensureState(popup);
            if (state == null) return;
            state.refreshMetrics(popup);
            applyConcentricMenuRadius(popup, state);
            wrapPopupBackground(popup, state);
            stripAllNativeItemRipples(popup);
            state.refreshCurrentPillBounds(popup);
        } catch (Throwable error) {
            log.accept("Cannot apply launcher menu pill styling", error);
        }
    }

    private MenuState ensureState(ViewGroup popup) {
        MenuState state = states.get(popup);
        if (state != null) return state;
        try {
            float originalRadius = outlineRadiusField.getFloat(popup);
            MenuState created = new MenuState(popup, originalRadius);
            states.put(popup, created);
            popup.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {}
                @Override public void onViewDetachedFromWindow(View v) { created.cancelAnimations(); }
            });
            return created;
        } catch (IllegalAccessException error) {
            log.accept("Cannot initialize launcher menu pill state", error);
            return null;
        }
    }

    private void restorePopup(ViewGroup popup) {
        MenuState state = states.remove(popup);
        if (state == null) return;
        state.cancelAnimations();
        try {
            outlineRadiusField.setFloat(popup, state.originalOutlineRadius);
            popup.invalidateOutline();
        } catch (IllegalAccessException ignored) {}
        if (popup.getBackground() instanceof MenuPillBackgroundDrawable wrapper) {
            popup.setBackground(wrapper.wrapped);
        }
        restoreAllNativeItemRipples(popup);
    }

    private void applyConcentricMenuRadius(ViewGroup popup, MenuState state) throws IllegalAccessException {
        float concentric = state.pillRadius + state.edgeInset;
        int w = popup.getWidth();
        int h = popup.getHeight();
        if (w > 0 && h > 0) {
            concentric = Math.min(concentric, Math.min(w, h) / 2f);
        }
        if (Math.abs(outlineRadiusField.getFloat(popup) - concentric) > 0.25f) {
            outlineRadiusField.setFloat(popup, concentric);
            popup.invalidateOutline();
            popup.invalidate();
        }
    }

    private void wrapPopupBackground(ViewGroup popup, MenuState state) {
        Drawable current = popup.getBackground();
        if (current instanceof MenuPillBackgroundDrawable wrapper && wrapper.state == state) {
            wrapper.setBounds(0, 0, popup.getWidth(), popup.getHeight());
            return;
        }
        Drawable base = current instanceof MenuPillBackgroundDrawable oldWrapper ? oldWrapper.wrapped : current;
        MenuPillBackgroundDrawable drawable = new MenuPillBackgroundDrawable(popup, base, state);
        state.backgroundDrawable = drawable;
        popup.setBackground(drawable);
    }

    private void stripAllNativeItemRipples(ViewGroup popup) {
        MenuState state = states.get(popup);
        List<View> items = collectMenuItems(popup);
        for (View item : items) {
            stripNativeItemRipple(item);
            if (state != null && systemShortcutClass != null && systemShortcutClass.isInstance(item)) {
                item.setOnTouchListener((v, event) -> {
                    int action = event.getActionMasked();
                    if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                            && !state.dragging) {
                        state.endWithoutTrigger();
                    }
                    return false;
                });
            }
        }
    }

    private void stripNativeItemRipple(View item) {
        View target = rippleTargetOf(item);
        if (target == null) return;
        Drawable bg = target.getBackground();
        if (bg != null) {
            if (!savedItemBackgrounds.containsKey(target)) {
                savedItemBackgrounds.put(target, bg);
            }
            target.setBackground(null);
        }
    }

    private void restoreAllNativeItemRipples(ViewGroup popup) {
        List<View> items = collectMenuItems(popup);
        for (View item : items) {
            if (systemShortcutClass != null && systemShortcutClass.isInstance(item)) {
                item.setOnTouchListener(null);
            }
            View target = rippleTargetOf(item);
            if (target == null) continue;
            Drawable saved = savedItemBackgrounds.remove(target);
            if (saved != null && target.getBackground() == null) {
                target.setBackground(saved);
            }
        }
    }

    private View rippleTargetOf(View item) {
        if (deepShortcutClass != null && deepShortcutClass.isInstance(item)) {
            return deepBubbleText(item);
        }
        return item;
    }

    private View deepBubbleText(View item) {
        if (deepBubbleTextMethod == null) return null;
        try {
            Object result = deepBubbleTextMethod.invoke(item);
            return result instanceof View v ? v : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private View deepIconView(View item) {
        if (deepIconViewMethod == null) return null;
        try {
            Object result = deepIconViewMethod.invoke(item);
            return result instanceof View v ? v : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private List<View> collectMenuItems(ViewGroup popup) {
        List<View> out = new ArrayList<>();
        collectMenuItemsRecursive(popup, out);
        return out;
    }

    private void collectMenuItemsRecursive(ViewGroup group, List<View> out) {
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            if (isMenuItem(child)) {
                out.add(child);
                continue;
            }
            if (child instanceof ViewGroup nested) {
                collectMenuItemsRecursive(nested, out);
            }
        }
    }

    private boolean isMenuItem(View view) {
        if (systemShortcutClass != null && systemShortcutClass.isInstance(view)) return true;
        if (deepShortcutClass != null && deepShortcutClass.isInstance(view)) return true;
        return false;
    }

    private View findItemAt(ViewGroup popup, float x, float y, View currentActive, boolean allowDividerHold) {
        float density = popup.getResources().getDisplayMetrics().density;
        float horizontalSlop = 8f * density;
        if (x < -horizontalSlop || x > popup.getWidth() + horizontalSlop || y < 0f || y > popup.getHeight()) {
            return null;
        }
        List<View> items = collectMenuItems(popup);
        for (View item : items) {
            if (item.getHeight() <= 0 || item.getWidth() <= 0) continue;
            float top = topInAncestor(item, popup);
            float bottom = top + item.getHeight();
            if (y >= top && y <= bottom) {
                return item;
            }
        }
        // When dragging across the thin divider between DeepShortcutContainer and SystemShortcutContainer,
        // keep the previous highlight instead of flickering out.
        if (allowDividerHold && currentActive != null && items.contains(currentActive)) {
            return currentActive;
        }
        return null;
    }

    private boolean computePillBounds(ViewGroup popup, View item, MenuState state, RectF out) {
        int popupW = popup.getWidth();
        int popupH = popup.getHeight();
        if (popupW <= 0 || popupH <= 0 || item == null) return false;

        View content = contentAnchorView(item);
        float centerY;
        if (content != null && content.getHeight() > 0) {
            centerY = topInAncestor(content, popup) + content.getHeight() / 2f;
        } else {
            centerY = topInAncestor(item, popup) + item.getHeight() / 2f;
        }

        float inset = state.edgeInset;
        float pillH = state.pillHeight;
        float left = inset;
        float right = Math.max(left + 1f, popupW - inset);
        float top = centerY - pillH / 2f;
        float bottom = top + pillH;

        if (popupH >= pillH + inset * 2f) {
            if (top < inset) {
                top = inset;
                bottom = top + pillH;
            } else if (bottom > popupH - inset) {
                bottom = popupH - inset;
                top = bottom - pillH;
            }
        } else if (popupH >= pillH) {
            top = Math.max(0f, Math.min(top, popupH - pillH));
            bottom = top + pillH;
        } else {
            top = 0f;
            bottom = popupH;
        }

        out.set(left, top, right, bottom);
        return !out.isEmpty();
    }

    private View contentAnchorView(View item) {
        if (systemShortcutClass != null && systemShortcutClass.isInstance(item) && item instanceof ViewGroup group) {
            // SystemShortcutView contains optional top/bottom Spaces and one FrameLayout holding icon + title.
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child != null && child.getVisibility() == View.VISIBLE && !(child instanceof Space)) {
                    return child;
                }
            }
        }
        if (deepShortcutClass != null && deepShortcutClass.isInstance(item)) {
            // DeepShortcutView's icon is always centered inside the 46dp content region even when
            // top/bottom padding is added to the first/last item.
            View icon = deepIconView(item);
            if (icon != null && icon.getVisibility() != View.GONE && icon.getHeight() > 0) {
                return icon;
            }
        }
        return item;
    }

    private void triggerMenuItem(View item) {
        if (item == null || !item.isAttachedToWindow()) return;
        View clickTarget = item;
        if (deepShortcutClass != null && deepShortcutClass.isInstance(item)) {
            View bubble = deepBubbleText(item);
            if (bubble != null) clickTarget = bubble;
        }
        clickTarget.performClick();
    }

    private void performSelectionHaptic(View host) {
        if (host == null) return;
        try {
            if (!host.performHapticFeedback(linearHapticConstant)) {
                host.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        } catch (RuntimeException ignored) {
            host.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    private ViewGroup findOwnerPopup(View view) {
        for (Object cur = view; cur instanceof View v; cur = v.getParent()) {
            if (popupContainerClass.isInstance(v) && v instanceof ViewGroup vg) {
                return vg;
            }
        }
        return null;
    }

    private static float topInAncestor(View child, View ancestor) {
        float y = 0f;
        View cur = child;
        while (cur != null && cur != ancestor) {
            y += cur.getTop() + cur.getTranslationY();
            cur = cur.getParent() instanceof View p ? p : null;
        }
        return y;
    }

    private final class MenuState {
        final float originalOutlineRadius;
        final int touchSlop;
        final RectF currentRect = new RectF();
        final RectF startRect = new RectF();
        final RectF targetRect = new RectF();
        final RectF scratchRect = new RectF();

        float pillHeight;
        float edgeInset;
        float pillRadius;

        MenuPillBackgroundDrawable backgroundDrawable;
        LauncherContourRenderer pillRenderer;
        boolean rendererFailed;

        boolean pressActive;
        boolean dragging;
        float downX, downY;
        View pressStartItem;
        View activeItem;

        float pillAlpha;
        boolean pillVisible;
        ValueAnimator moveAnimator;
        ValueAnimator alphaAnimator;

        MenuState(ViewGroup popup, float originalOutlineRadius) {
            this.originalOutlineRadius = originalOutlineRadius;
            this.touchSlop = ViewConfiguration.get(popup.getContext()).getScaledTouchSlop();
            refreshMetrics(popup);
        }

        void refreshMetrics(ViewGroup popup) {
            Resources res = popup.getResources();
            String pkg = popup.getContext().getPackageName();
            float density = res.getDisplayMetrics().density;

            int itemSizeId = res.getIdentifier("shortcut_item_size", "dimen", pkg);
            float h = itemSizeId != 0 ? res.getDimension(itemSizeId) : 46f * density;
            if (h <= 0f) h = 46f * density;

            int padId = res.getIdentifier("shortcut_padding_top_bottom", "dimen", pkg);
            float pad = padId != 0 ? res.getDimension(padId) : 8f * density;
            if (pad <= 0f) pad = 8f * density;

            pillHeight = h;
            edgeInset = pad;
            pillRadius = h / 2f;
        }

        void beginPress(ViewGroup popup, MotionEvent event) {
            refreshMetrics(popup);
            downX = event.getX();
            downY = event.getY();
            dragging = false;
            View hit = findItemAt(popup, downX, downY, null, false);
            pressStartItem = hit;
            pressActive = true;
            if (hit != null) {
                activeItem = hit;
                if (computePillBounds(popup, hit, this, scratchRect)) {
                    stopMoveAnimator();
                    currentRect.set(scratchRect);
                    targetRect.set(scratchRect);
                    animateAlpha(1f, FADE_IN_DURATION_MS);
                }
            } else {
                activeItem = null;
                animateAlpha(0f, FADE_OUT_DURATION_MS);
            }
        }

        boolean shouldInterceptMove(ViewGroup popup, MotionEvent event) {
            float x = event.getX();
            float y = event.getY();
            if (Math.hypot(x - downX, y - downY) > touchSlop) {
                return true;
            }
            View hit = findItemAt(popup, x, y, activeItem, true);
            return hit != pressStartItem;
        }

        void enterDrag(ViewGroup popup, MotionEvent event) {
            dragging = true;
            updateHover(popup, event.getX(), event.getY());
        }

        boolean handleTouchEvent(ViewGroup popup, MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_MOVE) {
                if (!dragging) {
                    if (shouldInterceptMove(popup, event)) {
                        dragging = true;
                    } else {
                        return true;
                    }
                }
                updateHover(popup, event.getX(), event.getY());
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                if (dragging) {
                    updateHover(popup, event.getX(), event.getY());
                    View finalItem = activeItem;
                    endWithoutTrigger();
                    if (finalItem != null) {
                        triggerMenuItem(finalItem);
                    }
                    return true;
                }
                endWithoutTrigger();
                return false;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                endWithoutTrigger();
                return true;
            }
            return false;
        }

        private void updateHover(ViewGroup popup, float x, float y) {
            View next = findItemAt(popup, x, y, activeItem, true);
            if (next == activeItem) return;
            boolean wasVisible = activeItem != null && pillVisible && pillAlpha > 0.05f;
            activeItem = next;
            if (next == null) {
                animateAlpha(0f, FADE_OUT_DURATION_MS);
                return;
            }
            if (!computePillBounds(popup, next, this, scratchRect)) {
                animateAlpha(0f, FADE_OUT_DURATION_MS);
                return;
            }
            performSelectionHaptic(popup);
            if (wasVisible && !currentRect.isEmpty()) {
                animateMoveTo(scratchRect);
                animateAlpha(1f, FADE_IN_DURATION_MS);
            } else {
                stopMoveAnimator();
                currentRect.set(scratchRect);
                targetRect.set(scratchRect);
                animateAlpha(1f, FADE_IN_DURATION_MS);
            }
        }

        void refreshCurrentPillBounds(ViewGroup popup) {
            if (activeItem != null && computePillBounds(popup, activeItem, this, scratchRect)) {
                if (moveAnimator != null && moveAnimator.isRunning()) {
                    targetRect.set(scratchRect);
                } else {
                    currentRect.set(scratchRect);
                    targetRect.set(scratchRect);
                }
                invalidate();
            }
        }

        void endWithoutTrigger() {
            pressActive = false;
            dragging = false;
            pressStartItem = null;
            activeItem = null;
            animateAlpha(0f, FADE_OUT_DURATION_MS);
        }

        private void animateMoveTo(RectF nextTarget) {
            stopMoveAnimator();
            startRect.set(currentRect);
            targetRect.set(nextTarget);
            moveAnimator = ValueAnimator.ofFloat(0f, 1f);
            moveAnimator.setDuration(MOVE_DURATION_MS);
            moveAnimator.setInterpolator(MOVE_INTERPOLATOR);
            moveAnimator.addUpdateListener(anim -> {
                float t = (Float) anim.getAnimatedValue();
                currentRect.set(
                        lerp(startRect.left, targetRect.left, t),
                        lerp(startRect.top, targetRect.top, t),
                        lerp(startRect.right, targetRect.right, t),
                        lerp(startRect.bottom, targetRect.bottom, t));
                invalidate();
            });
            moveAnimator.start();
        }

        private void animateAlpha(float targetAlpha, long durationMs) {
            pillVisible = targetAlpha > 0f;
            if (alphaAnimator != null) {
                alphaAnimator.cancel();
                alphaAnimator = null;
            }
            if (Math.abs(pillAlpha - targetAlpha) < 0.005f) {
                pillAlpha = targetAlpha;
                invalidate();
                return;
            }
            alphaAnimator = ValueAnimator.ofFloat(pillAlpha, targetAlpha);
            alphaAnimator.setDuration(durationMs);
            alphaAnimator.setInterpolator(MOVE_INTERPOLATOR);
            alphaAnimator.addUpdateListener(anim -> {
                pillAlpha = (Float) anim.getAnimatedValue();
                invalidate();
            });
            alphaAnimator.start();
        }

        private void stopMoveAnimator() {
            if (moveAnimator != null) {
                moveAnimator.cancel();
                moveAnimator = null;
            }
        }

        void cancelAnimations() {
            stopMoveAnimator();
            if (alphaAnimator != null) {
                alphaAnimator.cancel();
                alphaAnimator = null;
            }
            pressActive = false;
            dragging = false;
            pressStartItem = null;
            activeItem = null;
            pillAlpha = 0f;
            pillVisible = false;
        }

        void invalidate() {
            if (backgroundDrawable != null) {
                backgroundDrawable.invalidateSelf();
            }
        }

        LauncherContourRenderer renderer(View host) {
            if (pillRenderer == null && !rendererFailed) {
                try {
                    pillRenderer = new LauncherContourRenderer(host);
                } catch (Exception | LinkageError error) {
                    rendererFailed = true;
                    log.accept("Cannot initialize launcher menu pill contour renderer", error);
                }
            }
            return pillRenderer;
        }
    }

    private final class MenuPillBackgroundDrawable extends Drawable {
        private final WeakReference<ViewGroup> owner;
        final Drawable wrapped;
        final MenuState state;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        MenuPillBackgroundDrawable(ViewGroup popup, Drawable wrapped, MenuState state) {
            this.owner = new WeakReference<>(popup);
            this.wrapped = wrapped;
            this.state = state;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            if (wrapped != null) {
                wrapped.setBounds(bounds);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            if (wrapped != null) {
                wrapped.draw(canvas);
            }
            ViewGroup host = owner.get();
            if (host == null || !enabled.getAsBoolean()) return;
            float alpha = state.pillAlpha;
            if (alpha <= 0.005f || state.currentRect.isEmpty()) return;

            boolean night = (host.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            int baseColor = night ? 0x20FFFFFF : 0x16000000;
            int fillAlpha = Math.max(0, Math.min(255, Math.round(Color.alpha(baseColor) * alpha)));
            fillPaint.setColor(Color.argb(fillAlpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor)));

            float radius = Math.min(state.pillRadius, Math.min(state.currentRect.width(), state.currentRect.height()) / 2f);
            canvas.drawRoundRect(state.currentRect, radius, radius, fillPaint);

            LauncherContourRenderer renderer = state.renderer(host);
            if (renderer != null) {
                try {
                    renderer.draw(host, canvas, state.currentRect, radius, alpha, null);
                } catch (RuntimeException | LinkageError error) {
                    log.accept("Cannot draw launcher menu pill contour", error);
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {
            if (wrapped != null) wrapped.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            if (wrapped != null) wrapped.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return wrapped != null ? wrapped.getOpacity() : PixelFormat.TRANSLUCENT;
        }
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static int resolveLinearHapticConstant(ClassLoader loader) {
        try {
            return loader.loadClass("android.view.HapticFeedbackConstants")
                    .getField("FLYME_SLIDE_HORIZONTAL").getInt(null);
        } catch (ReflectiveOperationException ignored) {
            return HapticFeedbackConstants.CLOCK_TICK;
        }
    }

    private static Class<?> optionalClass(ClassLoader loader, String name) {
        try { return loader.loadClass(name); }
        catch (ClassNotFoundException ignored) { return null; }
    }

    private static Method optionalMethod(Class<?> type, String name, Class<?>... params) {
        for (Class<?> cur = type; cur != null; cur = cur.getSuperclass()) {
            try {
                Method m = cur.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    private static void deoptimizeIfPresent(Class<?> type, Consumer<Method> deoptimize, String... names) {
        for (Method m : type.getDeclaredMethods()) {
            String mn = m.getName();
            for (String target : names) {
                if (mn.equals(target)) {
                    deoptimize.accept(m);
                    break;
                }
            }
        }
    }
}
