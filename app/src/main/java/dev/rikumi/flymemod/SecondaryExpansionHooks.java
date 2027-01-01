package dev.rikumi.flymemod;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Secondary QS visuals. Native code retains the complete touch and fling lifecycle. */
final class SecondaryExpansionHooks {
    private static final String QS = "com.android.systemui.shade.QuickSettingsControllerImpl";
    private static final String IMPL = "com.flyme.systemui.qs.MzQSImpl";
    private static final String GRID = "com.flyme.systemui.controlcenter.qs.UnifiedTileLayout";
    private static final float MAX_FRACTION_RATE = 6.0f;
    private static final float SMOOTHER_EASE_TIME_SEC = 0.030f;
    private static final long MIN_FLING_DURATION_MS = 140L;
    private static final long MAX_FLING_DURATION_MS = 300L;
    private static final int SAME_BOUNDS_TOLERANCE_PX = 4;
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final Field root, tileLayout, implShade, spec, cellWidth, cellHeight, gap, verticalGap, alignOffset;
    private final Field shade, shadeFraction, expansionAnimator, panelQs;
    private final Field qsPanelView, qsMinHeight, qsMaxHeight, tileViewSpec, legacyImpl;
    private final Field[] miniCards;
    private final Method mode, flow, plugin, expansionFraction, tracking, customizing, notifications, setExpansionHeight;
    private final Method pageAt, pageCount;
    private final Class<?> notificationPanelClass, connectivityViewClass;
    private int idFullPanel = -1, idMiniPanel = -1, idConnectivitySlider = -1, idSliderWrapper = -1;
    private int idWifiContainer = -1, idBluetoothContainer = -1;
    private Consumer<Object> claimVisuals = ignored -> {};
    private Runnable onRenderListener;
    void setOnRenderListener(Runnable listener) { onRenderListener = listener; }
    private final Map<Object, WeakReference<Object>> owners = new WeakHashMap<>();
    private final Map<Object, Boolean> transitions = new WeakHashMap<>();
    private final Map<Object, RateLimitedSmoother> heightSmoothers = new WeakHashMap<>();
    private final ThreadLocal<Boolean> dispatchingSmoothedHeight = new ThreadLocal<>();
    private final ThreadLocal<Boolean> snappingHeight = new ThreadLocal<>();
    private final ThreadLocal<Boolean> inFlingQs = new ThreadLocal<>();
    private final Map<View, Pivot> pivots = new WeakHashMap<>();
    private final Map<Object, Panels> panels = new WeakHashMap<>();
    private final Map<View, Panels> miniPanels = new WeakHashMap<>();

    SecondaryExpansionHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
                            BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings; this.enabled = enabled;
        Class<?> qs = loader.loadClass(QS), impl = loader.loadClass(IMPL);
        shade = qs.getField("mShadeInteractor"); shadeFraction = qs.getField("mShadeExpandedFraction");
        expansionAnimator = qs.getField("mExpansionAnimator");
        qsPanelView = qs.getField("mPanelView");
        qsMinHeight = qs.getField("mMinExpansionHeight");
        qsMaxHeight = qs.getField("mMaxExpansionHeight");
        Field tvSpec = null;
        try { tvSpec = loader.loadClass("com.android.systemui.qs.tileimpl.QSTileViewImpl").getField("tileSpec"); }
        catch (ReflectiveOperationException ignored) {}
        tileViewSpec = tvSpec;
        Field legImpl = null;
        try { legImpl = loader.loadClass("com.flyme.systemui.qs.MzQSFragmentLegacy").getField("mQsImpl"); }
        catch (ReflectiveOperationException ignored) {}
        legacyImpl = legImpl;
        setExpansionHeight = qs.getMethod("setExpansionHeight", float.class);
        panelQs = loader.loadClass("com.android.systemui.shade.NotificationPanelViewController").getField("mQsController");
        root = impl.getField("mRootView"); implShade = impl.getField("mShadeInteractor");
        plugin = qs.getMethod("getQs"); tracking = qs.getMethod("isTracking");
        expansionFraction = qs.getMethod("computeExpansionFraction"); customizing = qs.getMethod("isCustomizing");
        notifications = qs.getDeclaredMethod("hasVisibleNotifications"); notifications.setAccessible(true);
        mode = loader.loadClass("com.android.systemui.shade.domain.interactor.ShadeInteractor").getMethod("isExpandToQsEnabled");
        flow = loader.loadClass("kotlinx.coroutines.flow.StateFlow").getMethod("getValue");
        tileLayout = loader.loadClass("com.flyme.systemui.controlcenter.phone.MzQSPanel").getField("mTileLayout");
        Class<?> pages = loader.loadClass("com.flyme.systemui.controlcenter.qs.PagedUnifiedTileLayout");
        pageAt = pages.getMethod("getPageAt", int.class); pageCount = pages.getMethod("getNumPages");
        spec = loader.loadClass("com.flyme.systemui.controlcenter.qs.CellLayoutLayoutParams").getField("spec");
        Class<?> grid = loader.loadClass(GRID);
        cellWidth = grid.getField("mCellWidth"); cellHeight = grid.getField("mCellHeight");
        gap = grid.getField("mCellMarginHorizontal"); verticalGap = grid.getField("mCellMarginVertical");
        alignOffset = grid.getField("mAlignOffsetX");
        Class<?> mini = loader.loadClass("com.flyme.systemui.controlcenter.phone.MzQQSPanel");
        miniCards = new Field[]{mini.getField("mConnectivityTilesWrapper"), mini.getField("mBrightnessView"), mini.getField("mVolumeView")};
        Class<?> npv = null;
        try { npv = loader.loadClass("com.android.systemui.shade.NotificationPanelView"); }
        catch (ClassNotFoundException ignored) {}
        notificationPanelClass = npv;
        Class<?> connView = null;
        try { connView = loader.loadClass("com.flyme.systemui.qs.tileimpl.ConnectivityQSTileViewImpl"); }
        catch (ClassNotFoundException ignored) {}
        connectivityViewClass = connView;
    }

    void setVisualOwner(Consumer<Object> claimVisuals) { this.claimVisuals = claimVisuals; }

    boolean ownsPanel(Object panel) {
        try { return ownsGesture(panelQs.get(panel)); }
        catch (ReflectiveOperationException error) { return false; }
    }

    boolean ownsGesture(Object qs) {
        try {
            if (!enabled.getAsBoolean() || qs == null || (Boolean) customizing.invoke(qs)
                    || !Boolean.TRUE.equals(flow.invoke(mode.invoke(shade.get(qs))))
                    || shadeFraction.getFloat(qs) <= .07f) {
                transitions.remove(qs); return false;
            }
            float f = ((Number) expansionFraction.invoke(qs)).floatValue();
            boolean hasNotif = (Boolean) notifications.invoke(qs);
            boolean settling = isSettlingForQs(qs);
            boolean hasAnimator = expansionAnimator.get(qs) != null;
            if (!hasNotif && f >= .999f && !hasAnimator && !settling) {
                transitions.remove(qs); return false;
            }
            // A DOWN can set native tracking while QS is still collapsed. Only a real
            // intermediate expansion or native QS animator can own the secondary visuals.
            boolean nativeTracking = (Boolean) tracking.invoke(qs);
            boolean active = nativeTracking && (f > 0f && f < 1f || transitions.containsKey(qs))
                    || hasAnimator || settling;
            if (active) transitions.put(qs, true); else transitions.remove(qs);
            return active;
        } catch (ReflectiveOperationException error) { return false; }
    }

    void install(SignalHooks.Installer installer) {
        installer.hook(QS, "closeQs", chain -> {
            Object qs = chain.getThisObject();
            RateLimitedSmoother smoother = heightSmoothers.get(qs);
            if (smoother != null) {
                View host = (View) qsPanelView.get(qs);
                smoother.cancel(host);
            }
            Boolean prevSnap = snappingHeight.get();
            snappingHeight.set(Boolean.TRUE);
            try { return chain.proceed(); }
            finally {
                if (prevSnap == null) snappingHeight.remove(); else snappingHeight.set(prevSnap);
            }
        });
        installer.hook(QS, "flingQs", chain -> {
            Object qs = chain.getThisObject();
            int type = (Integer) chain.getArg(1);
            Boolean prevFling = inFlingQs.get();
            inFlingQs.set(Boolean.TRUE);
            Object result;
            try {
                result = chain.proceed();
            } finally {
                if (prevFling == null) inFlingQs.remove(); else inFlingQs.set(prevFling);
            }
            try {
                if ((type == 0 || type == 1 || type == 99) && enabled.getAsBoolean()
                        && expansionAnimator.get(qs) instanceof ValueAnimator anim
                        && anim.isRunning()
                        && !(Boolean) customizing.invoke(qs)
                        && Boolean.TRUE.equals(flow.invoke(mode.invoke(shade.get(qs))))
                        && ((Boolean) notifications.invoke(qs)
                            || ((Number) expansionFraction.invoke(qs)).floatValue() < .999f)
                        && shadeFraction.getFloat(qs) > .07f) {
                    int minH = qsMinHeight.getInt(qs);
                    int maxH = qsMaxHeight.getInt(qs);
                    float range = maxH - minH;
                    if (range > 1f) {
                        Object animatedObj = anim.getAnimatedValue();
                        float start = animatedObj instanceof Float f ? f : minH;
                        float target = type == 0 ? maxH : minH;
                        float dist = Math.abs(target - start);
                        if (dist > 4f) {
                            long rateFloor = Math.round((dist / (range * MAX_FRACTION_RATE)) * 1050f);
                            long minDuration = Math.min(MAX_FLING_DURATION_MS, Math.max(MIN_FLING_DURATION_MS, rateFloor));
                            if (anim.getDuration() < minDuration) {
                                anim.setDuration(minDuration);
                            }
                        }
                    }
                    WeakReference<Object> qsRef = new WeakReference<>(qs);
                    anim.addListener(new AnimatorListenerAdapter() {
                        @Override public void onAnimationEnd(Animator animation) {
                            finishEmptyExpansionIfSettled(qsRef.get(), animation);
                        }
                    });
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
            return result;
        }, float.class, int.class, Runnable.class, boolean.class);
        installer.hook(QS, "updateExpansion", chain -> {
            bindOwner(chain.getThisObject());
            return chain.proceed();
        });
        installer.hook(QS, "setExpansionHeight", chain -> {
            Object qs = chain.getThisObject();
            bindOwner(qs);
            float requested = ((Number) chain.getArg(0)).floatValue();
            if (Boolean.TRUE.equals(dispatchingSmoothedHeight.get())) {
                return chain.proceed();
            }
            View host = (View) qsPanelView.get(qs);
            if (host != null) settings.accept(host.getContext());
            boolean hasNotif = (Boolean) notifications.invoke(qs);
            RateLimitedSmoother smoother = heightSmoothers.get(qs);
            boolean emptyExpandTransition = !hasNotif && (Boolean.TRUE.equals(inFlingQs.get())
                    || expansionAnimator.get(qs) != null
                    || (smoother != null && smoother.isSettling()));
            boolean canRateLimit = enabled.getAsBoolean()
                    && !Boolean.TRUE.equals(snappingHeight.get())
                    && host != null && host.isAttachedToWindow()
                    && !(Boolean) customizing.invoke(qs)
                    && Boolean.TRUE.equals(flow.invoke(mode.invoke(shade.get(qs))))
                    && (hasNotif || emptyExpandTransition)
                    && shadeFraction.getFloat(qs) > .07f;
            int minH = qsMinHeight.getInt(qs);
            int maxH = qsMaxHeight.getInt(qs);
            float range = maxH - minH;
            boolean interactive = canRateLimit && range > 1f
                    && ((Boolean) tracking.invoke(qs)
                    || Boolean.TRUE.equals(inFlingQs.get())
                    || expansionAnimator.get(qs) != null
                    || (smoother != null && smoother.isSettling()));
            if (!interactive) {
                if (smoother != null) smoother.snap(host, requested);
                return chain.proceed();
            }
            if (smoother == null) {
                smoother = new RateLimitedSmoother(0.5f, SMOOTHER_EASE_TIME_SEC);
                heightSmoothers.put(qs, smoother);
            }
            // ValueAnimator.start() synchronously emits the initial frame at current height before
            // advancing toward target; keep the smoother aligned without canceling mid-flight motion.
            if (Boolean.TRUE.equals(inFlingQs.get()) && smoother.isSettling()
                    && Math.abs(requested - smoother.current()) <= 1f) {
                return chain.proceed(new Object[]{smoother.current()});
            }
            float maxRatePx = range * MAX_FRACTION_RATE;
            RateLimitedSmoother currentSmoother = smoother;
            WeakReference<Object> qsRef = new WeakReference<>(qs);
            float smoothed = currentSmoother.update(host, requested, maxRatePx, () -> {
                Object currentQs = qsRef.get();
                if (currentQs == null || !enabled.getAsBoolean()) {
                    currentSmoother.cancel(host);
                    return;
                }
                try {
                    if (shadeFraction.getFloat(currentQs) <= .07f
                            || (Boolean) customizing.invoke(currentQs)
                            || !Boolean.TRUE.equals(flow.invoke(mode.invoke(shade.get(currentQs))))) {
                        currentSmoother.cancel(host);
                        return;
                    }
                    dispatchSmoothedHeight(currentQs, currentSmoother.current());
                    if (!currentSmoother.isSettling()) {
                        finishEmptyExpansionIfSettled(currentQs, null);
                    }
                } catch (ReflectiveOperationException ignored) {
                    currentSmoother.cancel(host);
                }
            });
            return chain.proceed(new Object[]{smoothed});
        }, float.class);
        installer.hook(IMPL, "setQsExpansion", chain -> {
            Object owner = chain.getThisObject(); View view = (View) root.get(owner);
            if (view == null) return chain.proceed();
            settings.accept(view.getContext());
            Panels state = panels.get(owner);
            boolean active = enabled.getAsBoolean() && Boolean.TRUE.equals(flow.invoke(mode.invoke(implShade.get(owner))));
            if (!active && state == null) return chain.proceed();
            View full, mini;
            if (state != null && state.rootView == view && state.full.getParent() != null && state.mini.getParent() != null) {
                full = state.full; mini = state.mini;
            } else {
                ensureIds(view);
                full = idFullPanel == 0 ? null : view.findViewById(idFullPanel);
                mini = idMiniPanel == 0 ? null : view.findViewById(idMiniPanel);
                if (full == null || mini == null) return chain.proceed();
                if (state != null && (state.full != full || state.mini != mini)) {
                    restoreClips(state); restoreGeometry(state); miniPanels.remove(state.mini); state = null;
                }
            }
            if (state == null && active) {
                state = new Panels(owner, view, full, mini, miniCards); panels.put(owner, state); miniPanels.put(mini, state);
            }
            WeakReference<Object> ref = owners.get(owner); Object qs = ref == null ? null : ref.get();
            if (ownsGesture(qs)) claimVisuals.accept(qs);
            Object result = chain.proceed();
            float f = ((Number) chain.getArg(0)).floatValue();
            if (state == null || !Float.isFinite(f)) return result;
            refreshCollapsed(state);
            if (active) alignMini(state);
            state.fraction = clamp(f);
            // Leave the native fully expanded panel alone when there are no notifications AND
            // we are already resting at full expansion; keep owning the collapsed -> expanded
            // transition after the last notification is dismissed until expansion finishes at 1.0.
            boolean hasNotif = qs != null && (Boolean) notifications.invoke(qs);
            boolean animating = qs != null && (expansionAnimator.get(qs) != null || isSettlingForQs(qs));
            boolean keepTransition = hasNotif
                    || (state.active && (state.fraction < .999f || animating))
                    || (state.fraction > 0f && state.fraction < .999f);
            boolean visual = active && qs != null && !(Boolean) customizing.invoke(qs) && keepTransition;
            boolean wasActive = state.active; state.active = visual;
            if (visual || wasActive) render(state);
            if (!active) {
                restoreClips(state);
                restoreGeometry(state);
                panels.remove(owner); miniPanels.remove(mini);
            }
            return result;
        }, float.class, float.class, float.class, float.class);
        installer.hook(GRID, "onLayout", chain -> {
            Object result = chain.proceed();
            if (panels.isEmpty()) return result;
            for (Pivot pivot : pivots.values()) pivot.calculated = false;
            for (Panels state : panels.values()) {
                if (geometryEnabled(state)) alignMini(state);
                if (state.active) render(state);
            }
            return result;
        }, boolean.class, int.class, int.class, int.class, int.class);
        installer.hook("android.widget.LinearLayout", "onMeasure", chain -> {
            if (miniPanels.isEmpty()) return chain.proceed();
            Panels state = miniPanels.get(chain.getThisObject());
            if (state != null && geometryEnabled(state)) alignMini(state);
            return chain.proceed();
        }, int.class, int.class);
        installer.hook("com.flyme.systemui.controlcenter.phone.MzQQSPanel", "onDensityOrFontScaleChanged", chain -> {
            Panels state = miniPanels.get(chain.getThisObject());
            if (state != null) restoreGeometry(state);
            Object result = chain.proceed();
            if (state != null) { state.capturePadding(); state.spacers.clear(); }
            return result;
        });
        installer.hook("android.widget.LinearLayout", "onLayout", chain -> {
            Object result = chain.proceed();
            if (miniPanels.isEmpty()) return result;
            Panels state = miniPanels.get(chain.getThisObject());
            if (state != null) {
                refreshCollapsed(state);
                if (geometryEnabled(state)) alignMini(state);
                for (Pivot pivot : pivots.values()) pivot.calculated = false;
                if (state.active) render(state);
            }
            return result;
        }, boolean.class, int.class, int.class, int.class, int.class);
    }

    private void bindOwner(Object qs) throws ReflectiveOperationException {
        if (qs == null) return;
        Object raw = plugin.invoke(qs);
        if (raw == null) return;
        Object impl = unwrapImpl(raw);
        if (impl != null) {
            WeakReference<Object> existing = owners.get(impl);
            if (existing == null || existing.get() != qs) owners.put(impl, new WeakReference<>(qs));
        }
        if (raw != impl) {
            WeakReference<Object> existingRaw = owners.get(raw);
            if (existingRaw == null || existingRaw.get() != qs) owners.put(raw, new WeakReference<>(qs));
        }
    }

    private Object unwrapImpl(Object candidate) throws IllegalAccessException {
        if (candidate != null && legacyImpl != null && legacyImpl.getDeclaringClass().isInstance(candidate)) {
            Object inner = legacyImpl.get(candidate);
            if (inner != null) return inner;
        }
        return candidate;
    }

    private boolean isConnectivityContent(View child) {
        if (connectivityViewClass == null) return true;
        return hasVisibleDescendant(child, connectivityViewClass, 3);
    }

    private static boolean hasVisibleDescendant(View view, Class<?> target, int maxDepth) {
        if (view == null || view.getVisibility() != View.VISIBLE) return false;
        if (target.isInstance(view)) return true;
        if (maxDepth <= 0 || !(view instanceof ViewGroup group)) return false;
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            if (hasVisibleDescendant(group.getChildAt(i), target, maxDepth - 1)) return true;
        }
        return false;
    }

    private static View primaryTileView(ViewGroup cell) {
        int count = cell.getChildCount();
        if (count <= 0) return null;
        for (int i = 0; i < count; i++) {
            View v = cell.getChildAt(i);
            if (v.getVisibility() == View.VISIBLE) return v;
        }
        return cell.getChildAt(0);
    }

    private void finishEmptyExpansionIfSettled(Object qs, Animator ended) {
        if (qs == null || !enabled.getAsBoolean()) return;
        try {
            Object currentAnim = expansionAnimator.get(qs);
            if ((Boolean) notifications.invoke(qs)
                    || (currentAnim != null && currentAnim != ended)
                    || isSettlingForQs(qs)) {
                return;
            }
            Object impl = unwrapImpl(plugin.invoke(qs));
            Panels state = impl == null ? null : panels.get(impl);
            if (state == null || !state.active) return;
            float f = clamp(((Number) expansionFraction.invoke(qs)).floatValue());
            if (f >= .999f) {
                state.fraction = 1f;
                state.active = false;
                render(state);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private boolean isSettlingForQs(Object qs) {
        if (qs == null) return false;
        RateLimitedSmoother smoother = heightSmoothers.get(qs);
        return smoother != null && smoother.isSettling();
    }

    private void dispatchSmoothedHeight(Object qs, float height) throws ReflectiveOperationException {
        Boolean prev = dispatchingSmoothedHeight.get();
        dispatchingSmoothedHeight.set(Boolean.TRUE);
        try { setExpansionHeight.invoke(qs, height); }
        finally {
            if (prev == null) dispatchingSmoothedHeight.remove();
            else dispatchingSmoothedHeight.set(prev);
        }
    }

    private void ensureIds(View view) {
        if (idFullPanel >= 0) return;
        android.content.res.Resources res = view.getResources();
        idFullPanel = StepOsCompat.resolveId(res, "mz_quick_settings_panel", "id", "com.android.systemui");
        idMiniPanel = StepOsCompat.resolveId(res, "mz_quick_settings_panel_mini", "id", "com.android.systemui");
        idConnectivitySlider = res.getIdentifier("connectivity_slider_wrapper", "id", "com.android.systemui");
        idSliderWrapper = res.getIdentifier("slider_wrapper", "id", "com.android.systemui");
        idWifiContainer = res.getIdentifier("wifi_container", "id", "com.android.systemui");
        idBluetoothContainer = res.getIdentifier("bluetooth_container", "id", "com.android.systemui");
    }

    private boolean geometryEnabled(Panels state) throws ReflectiveOperationException {
        Object owner = state.ownerRef.get();
        return owner != null && enabled.getAsBoolean() && Boolean.TRUE.equals(flow.invoke(mode.invoke(implShade.get(owner))));
    }

    int[] expandedGeometry(View mini) {
        Panels state = miniPanels.get(mini);
        try {
            if (state == null || !geometryEnabled(state)) return null;
            Object layout = tileLayout.get(state.full);
            Object first = layout == null ? null : pageAt.invoke(layout, 0);
            if (first == null || cellWidth.getInt(first) <= 0) return null;
            return new int[]{cellWidth.getInt(first), cellHeight.getInt(first), gap.getInt(first), verticalGap.getInt(first)};
        } catch (ReflectiveOperationException error) { return null; }
    }

    private void alignMini(Panels state) throws ReflectiveOperationException {
        int[] geometry = expandedGeometry(state.mini);
        if (geometry == null || state.mini.getWidth() <= 0) return;
        Object layout = tileLayout.get(state.full);
        View first = (View) pageAt.invoke(layout, 0), common = state.full.getRootView(), mini = state.mini;
        if (first.getWidth() <= 0) return;
        int left = coordinate(first, common, false) + first.getPaddingLeft() + alignOffset.getInt(first)
                - coordinate(mini, common, false);
        int top = coordinate(first, common, true) + first.getPaddingTop() - coordinate(mini, common, true);
        int right = mini.getWidth() - left - (4 * geometry[0] + 3 * geometry[2]);
        if (left < 0 || top < 0 || right < 0) return;
        if (mini.getPaddingLeft() != left || mini.getPaddingTop() != top || mini.getPaddingRight() != right) {
            mini.setPadding(left, top, right, state.bottom);
            mini.requestLayout();
        }
        ensureIds(mini);
        View connWrapper = state.connectivityWrapper;
        if (connWrapper == null || connWrapper.getParent() == null) {
            connWrapper = idConnectivitySlider == 0 ? null : mini.findViewById(idConnectivitySlider);
            state.connectivityWrapper = connWrapper;
        }
        View sWrapper = state.sliderWrapper;
        if (sWrapper == null || sWrapper.getParent() == null) {
            sWrapper = idSliderWrapper == 0 ? null : mini.findViewById(idSliderWrapper);
            state.sliderWrapper = sWrapper;
        }
        alignSpacers(state, connWrapper, geometry[2]);
        alignSpacers(state, sWrapper, geometry[2]);
    }

    private static void restoreGeometry(Panels state) {
        state.mini.setPadding(state.left, state.top, state.right, state.bottom);
        for (Map.Entry<View, Integer> entry : state.spacers.entrySet()) setWidth(entry.getKey(), entry.getValue());
        state.spacers.clear();
    }

    private static void alignSpacers(Panels state, View parent, int width) {
        if (!(parent instanceof ViewGroup group)) return;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getClass() == View.class) {
                state.spacers.putIfAbsent(child, child.getLayoutParams().width);
                setWidth(child, width);
            }
        }
    }

    private static void setWidth(View view, int width) {
        if (view.getLayoutParams().width != width) {
            view.getLayoutParams().width = width;
            view.requestLayout();
        }
    }

    private void refreshCollapsed(Panels state) throws IllegalAccessException {
        for (int i = 0; i < miniCards.length; i++) state.collapsed[i] = (View) miniCards[i].get(state.mini);
        View row = state.collapsed[miniCards.length];
        if (row == null || row.getParent() != state.mini) {
            state.collapsed[miniCards.length] = state.mini.findViewWithTag(CollapsedTileRowHooks.ROW_TAG);
        }
    }

    private void render(Panels state) throws ReflectiveOperationException {
        Object layout = tileLayout.get(state.full);
        if (layout == null) return;
        if (state.full.getScaleX() != 1f) state.full.setScaleX(1f);
        if (state.full.getScaleY() != 1f) state.full.setScaleY(1f);
        if (layout instanceof View layoutView) {
            if (layoutView.getScaleX() != 1f) layoutView.setScaleX(1f);
            if (layoutView.getScaleY() != 1f) layoutView.setScaleY(1f);
        }
        float fullFade = clamp((state.fraction - .43f) / .57f);
        float miniFade = clamp(1f - state.fraction / .43f);
        boolean transitioning = state.active && state.fraction > 0f && state.fraction < 1f;
        if (!transitioning) restoreClips(state);
        boolean[] matched = state.matched;
        java.util.Arrays.fill(matched, false);
        View[] collapsed = state.collapsed;
        if (collapsed[miniCards.length] == null || collapsed[miniCards.length].getParent() != state.mini) {
            collapsed[miniCards.length] = state.mini.findViewWithTag(CollapsedTileRowHooks.ROW_TAG);
        }
        ViewGroup collapsedRow = collapsed[miniCards.length] instanceof ViewGroup vg && vg.getVisibility() == View.VISIBLE ? vg : null;
        state.matchedRowTiles.clear();
        View screenRoot = state.full.getRootView();
        View miniWifi = findVisibleSubCard(collapsed[0], idWifiContainer);
        View miniBt = findVisibleSubCard(collapsed[0], idBluetoothContainer);
        boolean matchedWifi = false, matchedBt = false;

        int count = state.active && state.fraction <= 0f ? 0 : ((Number) pageCount.invoke(layout)).intValue();
        for (int page = 0; page < count; page++) {
            ViewGroup group = (ViewGroup) pageAt.invoke(layout, page);
            if (group == null) continue;
            if (group.getScaleX() != 1f) group.setScaleX(1f);
            if (group.getScaleY() != 1f) group.setScaleY(1f);
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                Object params = child.getLayoutParams();
                String itemSpec = spec.getDeclaringClass().isInstance(params) ? (String) spec.get(params) : null;
                int card = itemSpec != null ? cardIndex(itemSpec) : -1;
                boolean fixed = false;
                if (state.active && page == 0) {
                    if (card >= 0 && (card != 0 || isConnectivityContent(child))
                            && sameBounds(child, collapsed[card], screenRoot)) {
                        fixed = true;
                        matched[card] = true;
                    } else if (isWifiSpec(itemSpec) && miniWifi != null
                            && sameBounds(child, miniWifi, screenRoot)) {
                        fixed = true;
                        matchedWifi = true;
                    } else if (isBluetoothSpec(itemSpec) && miniBt != null
                            && sameBounds(child, miniBt, screenRoot)) {
                        fixed = true;
                        matchedBt = true;
                    } else if (collapsedRow != null && itemSpec != null) {
                        View miniTile = findMatchingRowTile(collapsedRow, child, itemSpec, screenRoot);
                        if (miniTile != null) {
                            fixed = true;
                            state.matchedRowTiles.add(miniTile);
                        }
                    }
                }
                float tileAlpha = state.active ? (fixed ? 1f : fullFade) : 1f;
                // Native scaling affects the content tile, not the decorated grid cell.
                if (child instanceof ViewGroup cell && cell.getChildCount() > 0) {
                    View tile = primaryTileView(cell);
                    if (tile != null) {
                        child.setAlpha(1f);
                        tile.setAlpha(tileAlpha);
                        applyRowPivot(tile, child, group, transitioning && !fixed && fullFade < 1f, state);
                    } else {
                        child.setAlpha(tileAlpha);
                    }
                } else child.setAlpha(tileAlpha);
                float tileScale = state.active ? (fixed ? 1f : .85f + .15f * fullFade) : 1f;
                setTileScale(child, tileScale);
            }
        }
        if (state.active) {
            state.full.setAlpha(1f);
            state.full.setVisibility(state.fraction > 0f ? View.VISIBLE : View.INVISIBLE);
            state.mini.setAlpha(1f);
            state.mini.setVisibility(state.fraction < .43f ? View.VISIBLE : View.INVISIBLE);
            for (int i = 0; i < collapsed.length; i++) if (collapsed[i] != null) {
                if (i == 0 && !matched[0] && (matchedWifi || matchedBt)) {
                    boolean bothMatched = (miniWifi == null || matchedWifi) && (miniBt == null || matchedBt);
                    restorePivot(collapsed[0]);
                    collapsed[0].setScaleX(1f);
                    collapsed[0].setScaleY(1f);
                    if (bothMatched) {
                        restoreSplitSubCard(miniWifi);
                        restoreSplitSubCard(miniBt);
                        float alpha = state.fraction > 0f ? 0f : 1f;
                        collapsed[0].setAlpha(alpha);
                        collapsed[0].setVisibility(alpha > 0f ? View.VISIBLE : View.INVISIBLE);
                    } else {
                        collapsed[0].setAlpha(1f);
                        collapsed[0].setVisibility(View.VISIBLE);
                        applySplitSubCard(miniWifi, matchedWifi, state, miniFade, transitioning);
                        applySplitSubCard(miniBt, matchedBt, state, miniFade, transitioning);
                    }
                    continue;
                }
                if (i == 0) {
                    restoreSplitSubCard(miniWifi);
                    restoreSplitSubCard(miniBt);
                }
                if (i == miniCards.length && collapsed[i] instanceof ViewGroup rowGroup && !state.matchedRowTiles.isEmpty()) {
                    restorePivot(rowGroup);
                    rowGroup.setScaleX(1f);
                    rowGroup.setScaleY(1f);
                    rowGroup.setAlpha(1f);
                    rowGroup.setVisibility(View.VISIBLE);
                    for (int c = 0; c < rowGroup.getChildCount(); c++) {
                        View tile = rowGroup.getChildAt(c);
                        boolean tileMatched = state.matchedRowTiles.contains(tile);
                        float alpha = tileMatched ? (state.fraction > 0f ? 0f : 1f) : miniFade;
                        tile.setAlpha(alpha);
                        tile.setVisibility(alpha > 0f ? View.VISIBLE : View.INVISIBLE);
                        float scale = tileMatched ? 1f : .85f + .15f * miniFade;
                        applyRowPivot(tile, tile, state.mini, transitioning && !tileMatched && miniFade < 1f, state);
                        tile.setScaleX(scale);
                        tile.setScaleY(scale);
                    }
                    continue;
                }
                if (i == miniCards.length && collapsed[i] instanceof ViewGroup rowGroup) {
                    restoreRowChildren(rowGroup);
                }
                float alpha = matched[i] ? (state.fraction > 0f ? 0f : 1f) : miniFade;
                collapsed[i].setAlpha(alpha);
                collapsed[i].setVisibility(alpha > 0f ? View.VISIBLE : View.INVISIBLE);
                float scale = matched[i] ? 1f : .85f + .15f * miniFade;
                applyRowPivot(collapsed[i], collapsed[i], state.mini, transitioning && !matched[i] && miniFade < 1f, state);
                collapsed[i].setScaleX(scale); collapsed[i].setScaleY(scale);
            }
        } else {
            state.full.setAlpha(fullFade); state.full.setVisibility(fullFade > 0f ? View.VISIBLE : View.INVISIBLE);
            state.mini.setAlpha(miniFade); state.mini.setVisibility(miniFade > 0f ? View.VISIBLE : View.INVISIBLE);
            for (int i = 0; i < collapsed.length; i++) if (collapsed[i] != null) {
                if (i == 0) {
                    restoreSplitSubCard(miniWifi);
                    restoreSplitSubCard(miniBt);
                }
                if (i == miniCards.length && collapsed[i] instanceof ViewGroup rowGroup) {
                    restoreRowChildren(rowGroup);
                }
                restorePivot(collapsed[i]);
                collapsed[i].setAlpha(1f); collapsed[i].setVisibility(View.VISIBLE);
                collapsed[i].setScaleX(.85f + .15f * miniFade); collapsed[i].setScaleY(.85f + .15f * miniFade);
            }
        }
        Runnable listener = onRenderListener;
        if (listener != null) listener.run();
    }

    private void applyRowPivot(View tile, View cell, View rowRoot, boolean active, Panels state) {
        if (!active) { restorePivot(tile); return; }
        for (View current = tile.getParent() instanceof View parent ? parent : null;
             current != null; current = current.getParent() instanceof View parent ? parent : null) {
            if (current instanceof ViewGroup group) {
                state.clips.computeIfAbsent(group, Clip::new);
                releaseClip(group);
            }
            // The outer notification/QS container also sets its own clip bounds on layout.
            if (notificationPanelClass != null ? notificationPanelClass.isInstance(current)
                    : current.getClass().getName().equals("com.android.systemui.shade.NotificationPanelView")) break;
        }
        if (state.clipListener == null) {
            state.clipObserver = state.full.getViewTreeObserver();
            state.clipListener = () -> {

                for (ViewGroup group : state.clips.keySet()) releaseClip(group);
                return true;
            };
            state.clipObserver.addOnPreDrawListener(state.clipListener);
        }
        Pivot original = pivots.computeIfAbsent(tile, Pivot::new);
        if (original.calculated) {
            tile.setPivotX(original.targetX); tile.setPivotY(original.targetY);
            return;
        }

        View screenRoot = state.full.getRootView();
        original.targetX = screenRoot.getWidth() / 2f - coordinate(tile, screenRoot, false);
        original.targetY = coordinate(cell, rowRoot, true) - coordinate(tile, rowRoot, true);
        original.calculated = true;
        tile.setPivotX(original.targetX); tile.setPivotY(original.targetY);
    }

    private static void restoreClips(Panels state) {
        if (state.clipListener != null) {
            ViewTreeObserver observer = state.clipObserver != null && state.clipObserver.isAlive()
                    ? state.clipObserver : state.full.getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnPreDrawListener(state.clipListener);
            state.clipListener = null;
            state.clipObserver = null;
        }
        for (Map.Entry<ViewGroup, Clip> entry : state.clips.entrySet()) {
            ViewGroup view = entry.getKey(); Clip clip = entry.getValue();
            view.setClipChildren(clip.children); view.setClipToPadding(clip.padding);
            view.setClipToOutline(clip.outline); view.setClipBounds(clip.bounds);
        }
        state.clips.clear();
    }

    private static void releaseClip(ViewGroup group) {
        if (group.getClipChildren()) group.setClipChildren(false);
        if (group.getClipToPadding()) group.setClipToPadding(false);
        if (group.getClipToOutline()) group.setClipToOutline(false);
        if (group.getClipBounds() != null) group.setClipBounds(null);
    }

    private static final class Clip {
        final boolean children, padding, outline;
        final Rect bounds;
        Clip(ViewGroup view) {
            children = view.getClipChildren(); padding = view.getClipToPadding();
            outline = view.getClipToOutline(); bounds = view.getClipBounds();
        }
    }

    private void restorePivot(View view) {
        Pivot original = pivots.remove(view);
        if (original == null) return;
        if (original.explicit) { view.setPivotX(original.x); view.setPivotY(original.y); }
        else view.resetPivot();
    }

    private static final class Pivot {
        final float x, y;
        final boolean explicit;
        boolean calculated;
        float targetX, targetY;
        Pivot(View view) { x = view.getPivotX(); y = view.getPivotY(); explicit = view.isPivotSet(); }
    }

    private View findMatchingRowTile(ViewGroup rowGroup, View fullChild, String fullSpec, View screenRoot) {
        for (int i = 0; i < rowGroup.getChildCount(); i++) {
            View miniTile = rowGroup.getChildAt(i);
            if (!sameBounds(fullChild, miniTile, screenRoot)) continue;
            String miniSpec = CollapsedTileRowHooks.specOf(miniTile);
            if (miniSpec == null && tileViewSpec != null && tileViewSpec.getDeclaringClass().isInstance(miniTile)) {
                try {
                    Object raw = tileViewSpec.get(miniTile);
                    if (raw instanceof String s) miniSpec = s;
                } catch (IllegalAccessException ignored) {}
            }
            if (fullSpec.equals(miniSpec)) return miniTile;
        }
        return null;
    }

    private void restoreRowChildren(ViewGroup rowGroup) {
        for (int c = 0; c < rowGroup.getChildCount(); c++) {
            View tile = rowGroup.getChildAt(c);
            restorePivot(tile);
            tile.setAlpha(1f);
            tile.setVisibility(View.VISIBLE);
            tile.setScaleX(1f);
            tile.setScaleY(1f);
        }
    }

    private static View findVisibleSubCard(View root, int id) {
        if (root == null || id <= 0) return null;
        View v = root.findViewById(id);
        return v != null && v.getVisibility() == View.VISIBLE && v.getWidth() > 0 && v.getHeight() > 0 ? v : null;
    }

    private void applySplitSubCard(View sub, boolean matched, Panels state, float miniFade, boolean transitioning) {
        if (sub == null) return;
        float alpha = matched ? (state.fraction > 0f ? 0f : 1f) : miniFade;
        sub.setAlpha(alpha);
        sub.setVisibility(alpha > 0f ? View.VISIBLE : View.INVISIBLE);
        float scale = matched ? 1f : .85f + .15f * miniFade;
        applyRowPivot(sub, sub, state.mini, transitioning && !matched && miniFade < 1f, state);
        sub.setScaleX(scale);
        sub.setScaleY(scale);
    }

    private void restoreSplitSubCard(View sub) {
        if (sub == null) return;
        restorePivot(sub);
        if (sub.getAlpha() != 1f) sub.setAlpha(1f);
        if (sub.getVisibility() == View.INVISIBLE) sub.setVisibility(View.VISIBLE);
        if (sub.getScaleX() != 1f) sub.setScaleX(1f);
        if (sub.getScaleY() != 1f) sub.setScaleY(1f);
    }

    private static boolean isWifiSpec(String spec) {
        return "wifi".equals(spec) || "internet".equals(spec);
    }

    private static boolean isBluetoothSpec(String spec) {
        return "bt".equals(spec);
    }

    private static int cardIndex(String spec) {
        return "connectivity".equals(spec) ? 0 : "brightness".equals(spec) ? 1 : "volume".equals(spec) ? 2 : -1;
    }

    static boolean sameBounds(View full, View mini, View root) {
        return mini != null && full.getWidth() > 0 && full.getHeight() > 0
                && mini.getWidth() > 0 && mini.getHeight() > 0
                && Math.abs(coordinate(full, root, false) - coordinate(mini, root, false)) <= SAME_BOUNDS_TOLERANCE_PX
                && Math.abs(coordinate(full, root, true) - coordinate(mini, root, true)) <= SAME_BOUNDS_TOLERANCE_PX
                && Math.abs(full.getWidth() - mini.getWidth()) <= SAME_BOUNDS_TOLERANCE_PX
                && Math.abs(full.getHeight() - mini.getHeight()) <= SAME_BOUNDS_TOLERANCE_PX;
    }

    private static int coordinate(View child, View root, boolean vertical) {
        int position = 0;
        for (View node = child; node != root; ) {
            position += vertical ? node.getTop() : node.getLeft();
            if (!(node.getParent() instanceof View parent)) break;
            position -= vertical ? parent.getScrollY() : parent.getScrollX();
            node = parent;
        }
        // Both panels share the ancestor transform. Ignore gesture translations and tile scaling.
        return position;
    }

    private static float clamp(float value) { return Math.max(0f, Math.min(1f, value)); }

    private static final class Panels {
        final WeakReference<Object> ownerRef;
        final View rootView;
        final View full, mini;
        View connectivityWrapper, sliderWrapper;
        final View[] collapsed;
        final boolean[] matched;
        final java.util.Set<View> matchedRowTiles = java.util.Collections.newSetFromMap(new WeakHashMap<>());

        int left, top, right, bottom;
        final Map<View, Integer> spacers = new WeakHashMap<>();
        final Map<ViewGroup, Clip> clips = new WeakHashMap<>();
        ViewTreeObserver clipObserver;
        ViewTreeObserver.OnPreDrawListener clipListener;
        boolean active;
        float fraction;
        Panels(Object owner, View rootView, View full, View mini, Field[] cards) throws IllegalAccessException {
            this.ownerRef = new WeakReference<>(owner);
            this.rootView = rootView;
            this.full = full; this.mini = mini;
            capturePadding();
            View row = mini.findViewWithTag(CollapsedTileRowHooks.ROW_TAG);
            collapsed = new View[cards.length + 1];
            matched = new boolean[collapsed.length];
            for (int i = 0; i < cards.length; i++) collapsed[i] = (View) cards[i].get(mini);
            if (row != null) collapsed[cards.length] = row;
        }

        void capturePadding() {
            left = mini.getPaddingLeft(); top = mini.getPaddingTop();
            right = mini.getPaddingRight(); bottom = mini.getPaddingBottom();
        }

    }

    private static void setTileScale(View child, float scale) {
        if (child instanceof ViewGroup group && group.getChildCount() > 0) {
            if (group.getScaleX() != 1f) group.setScaleX(1f);
            if (group.getScaleY() != 1f) group.setScaleY(1f);
            if (scale == 1f) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    View tile = group.getChildAt(i);
                    if (tile.getScaleX() != 1f) tile.setScaleX(1f);
                    if (tile.getScaleY() != 1f) tile.setScaleY(1f);
                }
            } else {
                View tile = primaryTileView(group);
                if (tile != null) { tile.setScaleX(scale); tile.setScaleY(scale); }
            }
        }
    }
    private static View find(View root, String name) {
        int id = root.getResources().getIdentifier(name, "id", "com.android.systemui");
        return id == 0 ? null : root.findViewById(id);
    }
}
