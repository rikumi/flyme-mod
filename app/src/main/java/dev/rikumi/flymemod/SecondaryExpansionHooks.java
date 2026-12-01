package dev.rikumi.flymemod;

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
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final Field root, tileLayout, implShade, spec, cellWidth, cellHeight, gap, verticalGap, alignOffset;
    private final Field shade, shadeFraction, expansionAnimator, panelQs;
    private final Field[] miniCards;
    private final Method mode, flow, plugin, expansionFraction, tracking, customizing, notifications;
    private final Method pageAt, pageCount;
    private Consumer<Object> claimVisuals = ignored -> {};
    private final Map<Object, WeakReference<Object>> owners = new WeakHashMap<>();
    private final Map<Object, Boolean> transitions = new WeakHashMap<>();
    private final Map<View, Pivot> pivots = new WeakHashMap<>();
    private final Map<Object, Panels> panels = new WeakHashMap<>();
    private final Map<View, Panels> miniPanels = new WeakHashMap<>();

    SecondaryExpansionHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
                            BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings; this.enabled = enabled;
        Class<?> qs = loader.loadClass(QS), impl = loader.loadClass(IMPL);
        shade = qs.getField("mShadeInteractor"); shadeFraction = qs.getField("mShadeExpandedFraction");
        expansionAnimator = qs.getField("mExpansionAnimator");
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
                    || !(Boolean) notifications.invoke(qs) || shadeFraction.getFloat(qs) <= .07f) {
                transitions.remove(qs); return false;
            }
            float f = ((Number) expansionFraction.invoke(qs)).floatValue();
            // A DOWN can set native tracking while QS is still collapsed. Only a real
            // intermediate expansion or native QS animator can own the secondary visuals.
            boolean nativeTracking = (Boolean) tracking.invoke(qs);
            boolean active = nativeTracking && (f > 0f && f < 1f || transitions.containsKey(qs))
                    || expansionAnimator.get(qs) != null;
            if (active) transitions.put(qs, true); else transitions.remove(qs);
            return active;
        } catch (ReflectiveOperationException error) { return false; }
    }

    void install(SignalHooks.Installer installer) {
        installer.hook(QS, "setExpansionHeight", chain -> {
            Object qs = chain.getThisObject(), impl = plugin.invoke(qs);
            if (impl != null) owners.put(impl, new WeakReference<>(qs));
            return chain.proceed();
        }, float.class);
        installer.hook(IMPL, "setQsExpansion", chain -> {
            Object owner = chain.getThisObject(); View view = (View) root.get(owner);
            if (view == null) return chain.proceed();
            settings.accept(view.getContext());
            Panels state = panels.get(owner);
            View full = find(view, "mz_quick_settings_panel"), mini = find(view, "mz_quick_settings_panel_mini");
            if (full == null || mini == null) return chain.proceed();
            boolean active = enabled.getAsBoolean() && Boolean.TRUE.equals(flow.invoke(mode.invoke(implShade.get(owner))));
            if (state != null && (state.full != full || state.mini != mini)) {
                restoreClips(state); restoreGeometry(state); miniPanels.remove(state.mini); state = null;
            }
            if (state == null && active) {
                state = new Panels(full, mini, miniCards); panels.put(owner, state); miniPanels.put(mini, state);
            }
            WeakReference<Object> ref = owners.get(owner); Object qs = ref == null ? null : ref.get();
            if (ownsGesture(qs)) claimVisuals.accept(qs);
            Object result = chain.proceed();
            float f = ((Number) chain.getArg(0)).floatValue();
            if (state == null || !Float.isFinite(f)) return result;
            refreshCollapsed(state);
            if (active) alignMini(state);
            state.fraction = clamp(f);
            // No notifications means there is no second expansion. Leave that native
            // fully expanded panel alone, including native touch springs and visibility.
            boolean visual = active && qs != null && (Boolean) notifications.invoke(qs) && !(Boolean) customizing.invoke(qs);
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
            for (Pivot pivot : pivots.values()) pivot.calculated = false;
            for (Panels state : panels.values()) {
                if (geometryEnabled(state)) alignMini(state);
                if (state.active) render(state);
            }
            return result;
        }, boolean.class, int.class, int.class, int.class, int.class);
        installer.hook("android.widget.LinearLayout", "onMeasure", chain -> {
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
            Object result = chain.proceed(); Panels state = miniPanels.get(chain.getThisObject());
            if (state != null) {
                refreshCollapsed(state);
                if (geometryEnabled(state)) alignMini(state);
                for (Pivot pivot : pivots.values()) pivot.calculated = false;
                if (state.active) render(state);
            }
            return result;
        }, boolean.class, int.class, int.class, int.class, int.class);
    }

    private boolean geometryEnabled(Panels state) throws ReflectiveOperationException {
        return enabled.getAsBoolean() && Boolean.TRUE.equals(flow.invoke(mode.invoke(implShade.get(ownerOf(state)))));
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
        alignSpacers(state, find(mini, "connectivity_slider_wrapper"), geometry[2]);
        alignSpacers(state, find(mini, "slider_wrapper"), geometry[2]);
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
        state.collapsed[miniCards.length] = state.mini.findViewWithTag(CollapsedTileRowHooks.ROW_TAG);
    }

    private Object ownerOf(Panels state) {
        for (Map.Entry<Object, Panels> entry : panels.entrySet()) if (entry.getValue() == state) return entry.getKey();
        return null;
    }
    private void render(Panels state) throws ReflectiveOperationException {
        Object layout = tileLayout.get(state.full);
        if (layout == null) return;
        float fullFade = clamp((state.fraction - .43f) / .57f);
        float miniFade = clamp(1f - state.fraction / .43f);
        boolean transitioning = state.active && state.fraction > 0f && state.fraction < 1f;
        if (!transitioning) restoreClips(state);
        boolean[] matched = state.matched;
        java.util.Arrays.fill(matched, false);
        View[] collapsed = state.collapsed;
        collapsed[miniCards.length] = state.mini.findViewWithTag(CollapsedTileRowHooks.ROW_TAG);

        int count = state.active && state.fraction <= 0f ? 0 : ((Number) pageCount.invoke(layout)).intValue();
        for (int page = 0; page < count; page++) {
            ViewGroup group = (ViewGroup) pageAt.invoke(layout, page);
            if (group == null) continue;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                Object params = child.getLayoutParams();
                int card = spec.getDeclaringClass().isInstance(params) ? cardIndex((String) spec.get(params)) : -1;
                boolean fixed = state.active && page == 0 && card >= 0
                        && sameBounds(child, collapsed[card], state.full.getRootView());
                if (fixed) matched[card] = true;
                float tileAlpha = state.active ? (fixed ? 1f : fullFade) : 1f;
                // Native scaling affects the content tile, not the decorated grid cell.
                if (child instanceof ViewGroup cell && cell.getChildCount() > 0) {
                    View tile = cell.getChildAt(0);

                    child.setAlpha(1f);
                    tile.setAlpha(tileAlpha);
                    applyRowPivot(tile, child, group, transitioning && !fixed && fullFade < 1f, state);
                } else child.setAlpha(tileAlpha);
                setTileScale(child, state.active && fixed ? 1f : .85f + .15f * fullFade);
            }
        }
        if (state.active) {
            state.full.setAlpha(1f);
            state.full.setVisibility(state.fraction > 0f ? View.VISIBLE : View.INVISIBLE);
            state.mini.setAlpha(1f);
            state.mini.setVisibility(state.fraction < .43f ? View.VISIBLE : View.INVISIBLE);
            for (int i = 0; i < collapsed.length; i++) if (collapsed[i] != null) {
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
            for (View child : collapsed) if (child != null) {
                restorePivot(child);
                child.setAlpha(1f); child.setVisibility(View.VISIBLE);
                child.setScaleX(.85f + .15f * miniFade); child.setScaleY(.85f + .15f * miniFade);
            }
        }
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
            if (current.getClass().getName().equals("com.android.systemui.shade.NotificationPanelView")) break;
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

    private static int cardIndex(String spec) {
        return "connectivity".equals(spec) ? 0 : "brightness".equals(spec) ? 1 : "volume".equals(spec) ? 2 : -1;
    }

    static boolean sameBounds(View full, View mini, View root) {
        return mini != null && full.getWidth() > 0 && full.getHeight() > 0
                && mini.getWidth() > 0 && mini.getHeight() > 0
                && Math.abs(coordinate(full, root, false) - coordinate(mini, root, false)) <= 1
                && Math.abs(coordinate(full, root, true) - coordinate(mini, root, true)) <= 1
                && Math.abs(full.getWidth() - mini.getWidth()) <= 1
                && Math.abs(full.getHeight() - mini.getHeight()) <= 1;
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
        final View full, mini;
        final View[] collapsed;
        final boolean[] matched;

        int left, top, right, bottom;
        final Map<View, Integer> spacers = new WeakHashMap<>();
        final Map<ViewGroup, Clip> clips = new WeakHashMap<>();
        ViewTreeObserver clipObserver;
        ViewTreeObserver.OnPreDrawListener clipListener;
        boolean active;
        float fraction;
        Panels(View full, View mini, Field[] cards) throws IllegalAccessException {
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
            View tile = group.getChildAt(0); tile.setScaleX(scale); tile.setScaleY(scale);
        }
    }
    private static View find(View root, String name) {
        int id = root.getResources().getIdentifier(name, "id", "com.android.systemui");
        return id == 0 ? null : root.findViewById(id);
    }
}
