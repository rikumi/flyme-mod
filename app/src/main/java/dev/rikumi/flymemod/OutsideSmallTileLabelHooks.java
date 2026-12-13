package dev.rikumi.flymemod;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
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
 * Displays 1x1 QS tile labels outside (below) the tile row whenever an entire row in the
 * expanded control center contains only 1x1 tiles (and/or empty cells), as well as inside
 * the edit/add tile panel (TileWidgetLayoutContainer).
 *
 * Uses a ViewGroupOverlay Drawable on UnifiedTileLayout and TileWidgetLayoutContainer so that:
 * - No extra child Views are added (preserving all native casts to UnifiedQSTileView / CellLayoutLayoutParams).
 * - Text is drawn inside the parent RenderNode (never clipped by child RenderNode bounds).
 * - 1x1 tiles remain strictly square so circular / custom corner / contour hooks stay intact.
 */
final class OutsideSmallTileLabelHooks {
    private static final String GRID = "com.flyme.systemui.controlcenter.qs.UnifiedTileLayout";
    private static final String EDIT_PANEL = "com.flyme.systemui.controlcenter.qs.customize.TileWidgetLayoutContainer";
    private static final String PARAMS = "com.flyme.systemui.controlcenter.qs.CellLayoutLayoutParams";
    private static final String SQUARE = "com.flyme.systemui.qs.tileimpl.SquareQSTileViewImpl";
    private static final String TILE = "com.android.systemui.qs.tileimpl.QSTileViewImpl";
    private static final String TRANSLATE = "com.flyme.systemui.controlcenter.qs.MultiTranslateDelegate";
    private static final String QS_IMPL = "com.flyme.systemui.qs.MzQSImpl";

    private static final int LIGHT_TEXT_COLOR = Color.WHITE;
    private static final int DARK_TEXT_COLOR = Color.BLACK;
    private static final int MEDIUM_WEIGHT = 500;

    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final BiConsumer<String, Throwable> log;

    private final Class<?> gridClass;
    private final Class<?> editPanelClass;
    private final Class<?> paramsClass;
    private final Class<?> squareClass;
    private final Class<?> stateClass;

    // CellLayoutLayoutParams fields
    private final Field lpCellX, lpCellY, lpTmpCellX, lpTmpCellY, lpUseTmp, lpSpanX, lpSpanY, lpY;
    // UnifiedTileLayout fields
    private final Field gridCellMarginH;
    // TileWidgetLayoutContainer fields
    private final Field panelSysOcc, panelNonSysOcc, panelSysHeight, panelNonSysTop, panelNonSysHeight, panelTotalHeight, panelMarginH;
    private final Field occCells;
    private final Method panelIsSys, panelIsNonSys;
    // SquareQSTileViewImpl / QSTileViewImpl fields & methods
    private final Field squareLabelVisible, tileLabelField, tileLastStateField;
    private final Method squareGetLabelContainer, squareGetLabel, squareApplyConstraints, squareReposition, squareUpdateLabelVisibility;
    private final Method viewSetMeasuredDimension;
    private final Field translateXFactory, factoryTarget;

    private final Map<ViewGroup, GridLayoutState> gridStates = new WeakHashMap<>();
    private final Map<ViewGroup, EditPanelState> panelStates = new WeakHashMap<>();
    private final Map<ViewGroup, OutsideLabelsDrawable> overlays = new WeakHashMap<>();
    private final Map<View, Boolean> suppressedSquares = new WeakHashMap<>();
    private final Map<Typeface, Typeface> mediumTypefaces = new WeakHashMap<>();
    private final Set<View> trackedSquares = Collections.newSetFromMap(new WeakHashMap<>());
    private final ThreadLocal<ViewGroup> animatingGrid = new ThreadLocal<>();

    OutsideSmallTileLabelHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
                               BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        this.settings = settings;
        this.enabled = enabled;
        this.log = log;

        gridClass = loader.loadClass(GRID);
        editPanelClass = loader.loadClass(EDIT_PANEL);
        paramsClass = loader.loadClass(PARAMS);
        squareClass = loader.loadClass(SQUARE);
        stateClass = loader.loadClass("com.android.systemui.plugins.qs.QSTile$State");
        Class<?> tileClass = loader.loadClass(TILE);

        lpCellX = paramsClass.getField("mCellX");
        lpCellY = paramsClass.getField("mCellY");
        lpTmpCellX = paramsClass.getField("mTmpCellX");
        lpTmpCellY = paramsClass.getField("mTmpCellY");
        lpUseTmp = paramsClass.getField("useTmpCoords");
        lpSpanX = paramsClass.getField("cellHSpan");
        lpSpanY = paramsClass.getField("cellVSpan");
        lpY = paramsClass.getField("y");

        gridCellMarginH = gridClass.getField("mCellMarginHorizontal");

        panelSysOcc = editPanelClass.getField("mSystemStandardGridOccupancy");
        panelNonSysOcc = editPanelClass.getField("mNonSystemStandardGridOccupancy");
        panelSysHeight = editPanelClass.getField("systemStandardRegionHeight");
        panelNonSysTop = editPanelClass.getField("nonSystemStandardRegionTop");
        panelNonSysHeight = editPanelClass.getField("nonSystemStandardRegionHeight");
        panelTotalHeight = editPanelClass.getField("totalHeight");
        panelMarginH = editPanelClass.getField("mCellMarginHorizontal");
        panelIsSys = editPanelClass.getMethod("isChildInSystemStandardRegion", View.class);
        panelIsNonSys = editPanelClass.getMethod("isChildInNonSystemStandardRegion", View.class);
        occCells = loader.loadClass("com.flyme.systemui.controlcenter.qs.GridOccupancy").getField("cells");

        squareLabelVisible = squareClass.getField("labelVisible");
        squareGetLabelContainer = squareClass.getMethod("getLabelContainer");
        squareGetLabel = squareClass.getMethod("getLabel");
        squareApplyConstraints = squareClass.getMethod("applyConstraints");
        squareReposition = squareClass.getMethod("repositionIconAndLabel");
        squareUpdateLabelVisibility = squareClass.getMethod("updateLabelVisibility");
        tileLabelField = tileClass.getField("label");
        tileLastStateField = tileClass.getField("lastState");

        viewSetMeasuredDimension = View.class.getDeclaredMethod("setMeasuredDimension", int.class, int.class);
        viewSetMeasuredDimension.setAccessible(true);

        Class<?> translateClass = loader.loadClass(TRANSLATE);
        translateXFactory = translateClass.getField("mTranslationX");
        factoryTarget = loader.loadClass("com.flyme.systemui.controlcenter.qs.MultiPropertyFactory").getDeclaredField("mTarget");
        factoryTarget.setAccessible(true);
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ReflectiveOperationException {
        // 1. Expanded control center grid: UnifiedTileLayout
        installer.hook(GRID, "onMeasure", chain -> {
            ViewGroup layout = (ViewGroup) chain.getThisObject();
            settings.accept(layout.getContext());
            boolean on = enabled.getAsBoolean();
            GridLayoutState prev = gridStates.get(layout);
            if (!on) {
                if (prev != null) clearGridState(layout);
                return chain.proceed();
            }
            GridLayoutState state = analyzeGrid(layout);
            gridStates.put(layout, state);
            Object result = chain.proceed();
            applyGridMeasure(layout, state);
            return result;
        }, int.class, int.class);

        installer.hook(GRID, "onLayout", chain -> {
            Object result = chain.proceed();
            ViewGroup layout = (ViewGroup) chain.getThisObject();
            if (enabled.getAsBoolean()) {
                syncOverlay(layout, true);
            } else {
                syncOverlay(layout, false);
            }
            return result;
        }, boolean.class, int.class, int.class, int.class, int.class);

        installer.hook(GRID, "cellToRect", chain -> {
            Object result = chain.proceed();
            if (!enabled.getAsBoolean()) return result;
            ViewGroup layout = (ViewGroup) chain.getThisObject();
            GridLayoutState state = gridStates.get(layout);
            if (state != null && state.totalExtraHeight > 0) {
                int row = (Integer) chain.getArg(1);
                Rect rect = (Rect) chain.getArg(4);
                int shift = state.offsetBefore(row);
                if (rect != null && shift != 0) rect.offset(0, shift);
            }
            return result;
        }, int.class, int.class, int.class, int.class, Rect.class);

        installer.hook(GRID, "animateChildToPosition", chain -> {
            if (!enabled.getAsBoolean()) return chain.proceed();
            ViewGroup layout = (ViewGroup) chain.getThisObject();
            ViewGroup prev = animatingGrid.get();
            animatingGrid.set(layout);
            try { return chain.proceed(); }
            finally {
                if (prev == null) animatingGrid.remove();
                else animatingGrid.set(prev);
            }
        }, View.class, int.class, int.class, int.class, int.class, boolean.class, boolean.class);

        installer.hook(PARAMS, "setup", chain -> {
            Object result = chain.proceed();
            ViewGroup layout = animatingGrid.get();
            if (layout != null && enabled.getAsBoolean()) {
                GridLayoutState state = gridStates.get(layout);
                if (state != null && state.totalExtraHeight > 0) {
                    Object lp = chain.getThisObject();
                    int row = effectiveRow(lp);
                    int shift = state.offsetBefore(row);
                    if (shift != 0) lpY.setInt(lp, lpY.getInt(lp) + shift);
                }
            }
            return result;
        }, int.class, int.class, boolean.class, int.class, int.class, Point.class);

        // 2. Edit / add panel: TileWidgetLayoutContainer
        installer.hook(EDIT_PANEL, "calculateRegionHeights", chain -> {
            Object result = chain.proceed();
            ViewGroup panel = (ViewGroup) chain.getThisObject();
            settings.accept(panel.getContext());
            if (!enabled.getAsBoolean()) {
                if (panelStates.containsKey(panel)) clearPanelState(panel);
                return result;
            }
            applyPanelRegionHeights(panel);
            return result;
        });

        installer.hook(EDIT_PANEL, "measureChild", chain -> {
            Object result = chain.proceed();
            if (!enabled.getAsBoolean()) return result;
            ViewGroup panel = (ViewGroup) chain.getThisObject();
            View child = (View) chain.getArg(0);
            applyPanelChildMeasure(panel, child);
            return result;
        }, View.class);

        installer.hook(EDIT_PANEL, "onLayout", chain -> {
            Object result = chain.proceed();
            ViewGroup panel = (ViewGroup) chain.getThisObject();
            syncOverlay(panel, enabled.getAsBoolean());
            return result;
        }, boolean.class, int.class, int.class, int.class, int.class);

        // 3. Keep inner labels suppressed on SquareQSTileViewImpl whenever outside labels own it,
        // and invalidate parent overlay when tile text/state changes.
        for (String method : new String[]{"onAttachedToWindow", "updateLabelVisibility", "repositionIconAndLabel"}) {
            installer.hook(SQUARE, method, chain -> {
                View square = (View) chain.getThisObject();
                trackedSquares.add(square);
                settings.accept(square.getContext());
                if (shouldSuppressInnerLabel(square)) {
                    Object result = "repositionIconAndLabel".equals(method) ? null : chain.proceed();
                    enforceInnerLabelHidden(square);
                    invalidateOwnerOverlay(square);
                    return result;
                }
                return chain.proceed();
            });
            deoptimize.accept(squareClass.getDeclaredMethod(method));
        }

        installer.hook(TILE, "handleStateChanged", chain -> {
            Object result = chain.proceed();
            View tile = (View) chain.getThisObject();
            if (squareClass.isInstance(tile)) {
                trackedSquares.add(tile);
                if (shouldSuppressInnerLabel(tile)) {
                    enforceInnerLabelHidden(tile);
                    invalidateOwnerOverlay(tile);
                }
            }
            return result;
        }, stateClass);

        // 4. Keep overlay synced during drag-reorder translations and QS expansion transitions.
        installer.hook(TRANSLATE, "setTranslation", chain -> {
            Object result = chain.proceed();
            if (enabled.getAsBoolean()) {
                Object factory = translateXFactory.get(chain.getThisObject());
                Object target = factory != null ? factoryTarget.get(factory) : null;
                if (target instanceof View view && view.getParent() instanceof ViewGroup parent
                        && overlays.containsKey(parent)) {
                    OutsideLabelsDrawable drawable = overlays.get(parent);
                    if (drawable != null) drawable.invalidateSelf();
                }
            }
            return result;
        }, int.class, float.class, float.class);

        installer.hook(QS_IMPL, "setQsExpansion", chain -> {
            Object result = chain.proceed();
            if (enabled.getAsBoolean() && !overlays.isEmpty()) {
                for (Map.Entry<ViewGroup, OutsideLabelsDrawable> entry : overlays.entrySet()) {
                    ViewGroup host = entry.getKey();
                    OutsideLabelsDrawable drawable = entry.getValue();
                    if (host != null && drawable != null && host.isAttachedToWindow() && host.isShown()) {
                        drawable.invalidateSelf();
                    }
                }
            }
            return result;
        }, float.class, float.class, float.class, float.class);

        deoptimize.accept(editPanelClass.getDeclaredMethod("onMeasure", int.class, int.class));
        deoptimize.accept(gridClass.getDeclaredMethod("onMeasure", int.class, int.class));
        deoptimize.accept(gridClass.getDeclaredMethod("regionToCenterPoint",
                int.class, int.class, int.class, int.class, int[].class));
        deoptimize.accept(gridClass.getDeclaredMethod("animateChildToPosition",
                View.class, int.class, int.class, int.class, int.class, boolean.class, boolean.class));
    }

    void refresh() {
        boolean on = enabled.getAsBoolean();
        for (ViewGroup grid : new ArrayList<>(gridStates.keySet())) {
            if (grid == null) continue;
            if (!on) clearGridState(grid);
            else {
                grid.requestLayout();
                invalidateOverlay(grid);
            }
        }
        for (ViewGroup panel : new ArrayList<>(panelStates.keySet())) {
            if (panel == null) continue;
            if (!on) clearPanelState(panel);
            else {
                panel.requestLayout();
                invalidateOverlay(panel);
            }
        }
        for (View square : new ArrayList<>(trackedSquares)) {
            if (square == null) continue;
            try {
                if (on && shouldSuppressInnerLabel(square)) {
                    enforceInnerLabelHidden(square);
                } else {
                    restoreInnerLabel(square);
                }
                ViewGroup owner = findOwnerContainer(square);
                if (owner != null) owner.requestLayout();
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot refresh outside 1x1 tile label state", error);
            }
        }
    }

    private GridLayoutState analyzeGrid(ViewGroup layout) throws ReflectiveOperationException {
        int maxRow = 0;
        int childCount = layout.getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = layout.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            Object lp = child.getLayoutParams();
            if (!paramsClass.isInstance(lp)) continue;
            int row = effectiveRow(lp);
            int spanY = Math.max(1, lpSpanY.getInt(lp));
            if (row >= 0) maxRow = Math.max(maxRow, row + spanY);
        }
        int rows = Math.max(maxRow, 8);
        boolean[] hasTile = new boolean[rows];
        boolean[] hasNonSmall = new boolean[rows];
        for (int i = 0; i < childCount; i++) {
            View child = layout.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            Object lp = child.getLayoutParams();
            if (!paramsClass.isInstance(lp)) continue;
            int row = effectiveRow(lp);
            if (row < 0) continue;
            int spanX = lpSpanX.getInt(lp);
            int spanY = Math.max(1, lpSpanY.getInt(lp));
            boolean isSmall = spanX == 1 && spanY == 1 && findSquareTile(child) != null;
            for (int r = row; r < Math.min(rows, row + spanY); r++) {
                hasTile[r] = true;
                if (!isSmall) hasNonSmall[r] = true;
            }
        }
        boolean[] outsideRow = new boolean[rows];
        int[] extraBefore = new int[rows + 1];
        Metrics metrics = computeMetrics(layout);
        int acc = 0;
        for (int r = 0; r < rows; r++) {
            extraBefore[r] = acc;
            if (hasTile[r] && !hasNonSmall[r]) {
                outsideRow[r] = true;
                acc += metrics.extraRowHeight;
            }
        }
        extraBefore[rows] = acc;
        return new GridLayoutState(outsideRow, extraBefore, acc, metrics);
    }

    private void applyGridMeasure(ViewGroup layout, GridLayoutState state) throws ReflectiveOperationException {
        Set<View> outsideChildren = state.outsideChildren;
        outsideChildren.clear();
        int maxBottom = 0;
        int childCount = layout.getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = layout.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            Object lp = child.getLayoutParams();
            if (!paramsClass.isInstance(lp)) continue;
            int row = effectiveRow(lp);
            int shift = state.offsetBefore(row);
            if (shift != 0) {
                lpY.setInt(lp, lpY.getInt(lp) + shift);
            }
            View square = findSquareTile(child);
            boolean isOutside = row >= 0 && row < state.outsideRow.length && state.outsideRow[row] && square != null;
            if (square != null) {
                trackedSquares.add(square);
                setSquareSuppressed(square, isOutside);
            }
            if (isOutside) {
                outsideChildren.add(child);
            }
            int childBottom = lpY.getInt(lp) + ((ViewGroup.MarginLayoutParams) lp).height
                    + (isOutside ? state.metrics.extraRowHeight : 0);
            if (childBottom > maxBottom) maxBottom = childBottom;
        }
        int requiredHeight = maxBottom + layout.getPaddingTop() + layout.getPaddingBottom();
        if (requiredHeight > layout.getMeasuredHeight()) {
            viewSetMeasuredDimension.invoke(layout, layout.getMeasuredWidth(), requiredHeight);
        }
        syncOverlay(layout, !outsideChildren.isEmpty());
    }

    private void applyPanelRegionHeights(ViewGroup panel) throws ReflectiveOperationException {
        EditPanelState state = panelStates.get(panel);
        Metrics metrics = computeMetrics(panel);
        if (state == null) {
            state = new EditPanelState(metrics);
            panelStates.put(panel, state);
        } else {
            state.metrics = metrics;
            state.outsideChildren.clear();
        }
        int sysRows = occupiedRows(panelSysOcc.get(panel));
        int nonSysRows = occupiedRows(panelNonSysOcc.get(panel));
        int sysExtra = sysRows * metrics.extraRowHeight;
        int nonSysExtra = nonSysRows * metrics.extraRowHeight;
        if (sysExtra > 0) {
            panelSysHeight.setInt(panel, panelSysHeight.getInt(panel) + sysExtra);
            panelNonSysTop.setInt(panel, panelNonSysTop.getInt(panel) + sysExtra);
        }
        if (nonSysExtra > 0) {
            panelNonSysHeight.setInt(panel, panelNonSysHeight.getInt(panel) + nonSysExtra);
        }
        if (sysExtra + nonSysExtra > 0) {
            panelTotalHeight.setInt(panel, panelTotalHeight.getInt(panel) + sysExtra + nonSysExtra);
        }
    }

    private void applyPanelChildMeasure(ViewGroup panel, View child) throws ReflectiveOperationException {
        EditPanelState state = panelStates.get(panel);
        if (state == null) return;
        Object lp = child.getLayoutParams();
        if (!paramsClass.isInstance(lp)) return;
        boolean inStandard = Boolean.TRUE.equals(panelIsSys.invoke(panel, child))
                || Boolean.TRUE.equals(panelIsNonSys.invoke(panel, child));
        View square = findSquareTile(child);
        if (inStandard && square != null && lpSpanX.getInt(lp) == 1 && lpSpanY.getInt(lp) == 1) {
            int row = lpCellY.getInt(lp);
            if (row > 0) {
                lpY.setInt(lp, lpY.getInt(lp) + row * state.metrics.extraRowHeight);
            }
            trackedSquares.add(square);
            setSquareSuppressed(square, true);
            state.outsideChildren.add(child);
        } else if (square != null) {
            trackedSquares.add(square);
            setSquareSuppressed(square, false);
        }
    }

    private void clearGridState(ViewGroup layout) {
        GridLayoutState removed = gridStates.remove(layout);
        syncOverlay(layout, false);
        if (removed != null) {
            for (int i = 0; i < layout.getChildCount(); i++) {
                View square = findSquareTile(layout.getChildAt(i));
                if (square != null) {
                    try { restoreInnerLabel(square); }
                    catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
        }
        layout.requestLayout();
    }

    private void clearPanelState(ViewGroup panel) {
        panelStates.remove(panel);
        syncOverlay(panel, false);
        for (int i = 0; i < panel.getChildCount(); i++) {
            View square = findSquareTile(panel.getChildAt(i));
            if (square != null) {
                try { restoreInnerLabel(square); }
                catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
        }
        panel.requestLayout();
    }

    private int occupiedRows(Object gridOccupancy) throws IllegalAccessException {
        if (gridOccupancy == null) return 0;
        boolean[][] cells = (boolean[][]) occCells.get(gridOccupancy);
        if (cells == null || cells.length == 0) return 0;
        int maxRow = -1;
        for (boolean[] col : cells) {
            if (col == null) continue;
            for (int r = 0; r < col.length; r++) {
                if (col[r] && r > maxRow) maxRow = r;
            }
        }
        return maxRow + 1;
    }

    private int effectiveRow(Object lp) throws IllegalAccessException {
        return (lpUseTmp.getBoolean(lp) ? lpTmpCellY : lpCellY).getInt(lp);
    }

    private boolean shouldSuppressInnerLabel(View square) {
        if (!enabled.getAsBoolean()) return false;
        if (Boolean.TRUE.equals(suppressedSquares.get(square))) return true;
        return findOwnerPanel(square) != null;
    }

    private void setSquareSuppressed(View square, boolean suppress) throws ReflectiveOperationException {
        Boolean prev = suppressedSquares.get(square);
        if (suppress) {
            suppressedSquares.put(square, Boolean.TRUE);
            enforceInnerLabelHidden(square);
        } else if (Boolean.TRUE.equals(prev)) {
            restoreInnerLabel(square);
        }
    }

    private void enforceInnerLabelHidden(View square) throws ReflectiveOperationException {
        boolean changed = false;
        if (squareLabelVisible.getBoolean(square)) {
            squareLabelVisible.setBoolean(square, false);
            changed = true;
        }
        View container = (View) squareGetLabelContainer.invoke(square);
        View label = (View) squareGetLabel.invoke(square);
        if (container != null) {
            container.animate().cancel();
            if (container.getParent() instanceof ViewGroup parent) {
                parent.removeView(container);
                changed = true;
            }
            if (container.getVisibility() != View.GONE) {
                container.setVisibility(View.GONE);
                changed = true;
            }
        }
        if (label != null) {
            label.animate().cancel();
            if (label.getVisibility() != View.GONE) {
                label.setVisibility(View.GONE);
                changed = true;
            }
        }
        if (changed) {
            squareApplyConstraints.invoke(square);
        }
    }

    private void restoreInnerLabel(View square) throws ReflectiveOperationException {
        suppressedSquares.remove(square);
        squareUpdateLabelVisibility.invoke(square);
        boolean visible = squareLabelVisible.getBoolean(square);
        View container = (View) squareGetLabelContainer.invoke(square);
        View label = (View) squareGetLabel.invoke(square);
        if (visible && container != null && (container.getParent() == null
                || container.getVisibility() != View.VISIBLE
                || (label != null && label.getVisibility() != View.VISIBLE))) {
            squareReposition.invoke(square);
            container.animate().cancel();
            container.setAlpha(1f);
        }
        squareApplyConstraints.invoke(square);
    }

    private View findSquareTile(View view) {
        if (view == null) return null;
        if (squareClass.isInstance(view)) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findSquareTile(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private ViewGroup findOwnerPanel(View view) {
        for (View cur = view; cur != null; cur = cur.getParent() instanceof View p ? p : null) {
            if (editPanelClass.isInstance(cur)) return (ViewGroup) cur;
        }
        return null;
    }

    private ViewGroup findOwnerContainer(View view) {
        for (View cur = view; cur != null; cur = cur.getParent() instanceof View p ? p : null) {
            if (gridClass.isInstance(cur) || editPanelClass.isInstance(cur)) return (ViewGroup) cur;
        }
        return null;
    }

    private void syncOverlay(ViewGroup host, boolean attach) {
        OutsideLabelsDrawable drawable = overlays.get(host);
        if (!attach) {
            if (drawable != null) {
                host.getOverlay().remove(drawable);
                overlays.remove(host);
            }
            return;
        }
        if (drawable == null) {
            drawable = new OutsideLabelsDrawable(host);
            overlays.put(host, drawable);
            host.getOverlay().add(drawable);
        }
        drawable.setBounds(0, 0, host.getWidth(), host.getHeight());
        drawable.invalidateSelf();
    }

    private void invalidateOverlay(ViewGroup host) {
        OutsideLabelsDrawable drawable = overlays.get(host);
        if (drawable != null) drawable.invalidateSelf();
    }

    private void invalidateOwnerOverlay(View square) {
        ViewGroup owner = findOwnerContainer(square);
        if (owner != null) invalidateOverlay(owner);
    }

    private Metrics computeMetrics(View host) {
        Context ctx = host.getContext();
        float density = ctx.getResources().getDisplayMetrics().density;
        float textSizePx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 12f, ctx.getResources().getDisplayMetrics());
        int textResId = ctx.getResources().getIdentifier("qs_tile_text_size", "dimen", ctx.getPackageName());
        if (textResId != 0) {
            textSizePx = ctx.getResources().getDimension(textResId);
        }
        int maxResId = ctx.getResources().getIdentifier("qs_tile_label_max_size", "dimen", ctx.getPackageName());
        if (maxResId != 0) {
            textSizePx = Math.min(textSizePx, ctx.getResources().getDimension(maxResId));
        }
        float oneSp = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 1f, ctx.getResources().getDisplayMetrics());
        textSizePx = Math.max(oneSp * 8f, textSizePx - oneSp * 1.5f);
        TextPaint probe = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        probe.setTextSize(textSizePx);
        probe.setTypeface(resolveMediumTypeface(Typeface.DEFAULT));
        Paint.FontMetrics fm = probe.getFontMetrics();
        int textHeight = (int) Math.ceil(fm.descent - fm.ascent);
        int topGap = Math.round(8f * density);
        int bottomPad = Math.round(2f * density);
        int extraRowHeight = topGap + textHeight + bottomPad;
        return new Metrics(textSizePx, topGap, extraRowHeight);
    }

    private int resolveBaseTextColor(ViewGroup host) {
        boolean night = (host.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        return night ? LIGHT_TEXT_COLOR : DARK_TEXT_COLOR;
    }

    private Typeface resolveMediumTypeface(Typeface base) {
        Typeface key = base != null ? base : Typeface.DEFAULT;
        Typeface cached = mediumTypefaces.get(key);
        if (cached != null) return cached;
        Typeface medium = Typeface.create(key, MEDIUM_WEIGHT, false);
        mediumTypefaces.put(key, medium);
        return medium;
    }

    private int resolveHorizontalGap(ViewGroup host) {
        try {
            if (gridClass.isInstance(host)) return gridCellMarginH.getInt(host);
            if (editPanelClass.isInstance(host)) return panelMarginH.getInt(host);
        } catch (IllegalAccessException ignored) {}
        return Math.round(16f * host.getResources().getDisplayMetrics().density);
    }

    private final class OutsideLabelsDrawable extends Drawable {
        private final ViewGroup host;
        private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

        OutsideLabelsDrawable(ViewGroup host) {
            this.host = host;
            paint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        public void draw(Canvas canvas) {
            if (!enabled.getAsBoolean()) return;
            Set<View> targets;
            Metrics metrics;
            if (gridClass.isInstance(host)) {
                GridLayoutState state = gridStates.get(host);
                if (state == null || state.outsideChildren.isEmpty()) return;
                targets = state.outsideChildren;
                metrics = state.metrics;
            } else {
                EditPanelState state = panelStates.get(host);
                if (state == null || state.outsideChildren.isEmpty()) return;
                targets = state.outsideChildren;
                metrics = state.metrics;
            }

            int baseColor = resolveBaseTextColor(host);
            int baseAlpha = Color.alpha(baseColor);
            int hGap = resolveHorizontalGap(host);

            for (View child : targets) {
                if (child == null || child.getParent() != host || child.getVisibility() != View.VISIBLE) continue;
                float viewAlpha = child.getAlpha();
                if (viewAlpha <= 0.01f) continue;

                View square = findSquareTile(child);
                if (square == null) continue;
                float effectiveAlpha = viewAlpha * square.getAlpha();
                if (effectiveAlpha <= 0.01f) continue;
                CharSequence text = null;
                Typeface typeface = null;
                int tileState = 1;
                try {
                    Object labelObj = tileLabelField.get(square);
                    if (labelObj instanceof TextView tv) {
                        text = tv.getText();
                        typeface = tv.getTypeface();
                    }
                    tileState = tileLastStateField.getInt(square);
                } catch (IllegalAccessException ignored) {}
                if (TextUtils.isEmpty(text)) continue;

                paint.setTextSize(metrics.textSizePx);
                paint.setTypeface(resolveMediumTypeface(typeface));
                float stateFactor = tileState == 0 ? 0.55f : 1f;
                int finalAlpha = Math.max(0, Math.min(255, Math.round(baseAlpha * effectiveAlpha * stateFactor)));
                paint.setColor(Color.argb(finalAlpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor)));

                float maxWidth = child.getWidth() + hGap * 0.6f;
                CharSequence ellipsized = TextUtils.ellipsize(text, paint, maxWidth, TextUtils.TruncateAt.END);
                Paint.FontMetrics fm = paint.getFontMetrics();
                float centerX = child.getLeft() + child.getTranslationX() + child.getWidth() / 2f;
                float baselineY = child.getBottom() + child.getTranslationY() + metrics.topGap - fm.ascent;
                canvas.drawText(ellipsized, 0, ellipsized.length(), centerX, baselineY, paint);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class Metrics {
        final float textSizePx;
        final int topGap;
        final int extraRowHeight;

        Metrics(float textSizePx, int topGap, int extraRowHeight) {
            this.textSizePx = textSizePx;
            this.topGap = topGap;
            this.extraRowHeight = extraRowHeight;
        }
    }

    private static final class GridLayoutState {
        final boolean[] outsideRow;
        final int[] extraBefore;
        final int totalExtraHeight;
        final Metrics metrics;
        final Set<View> outsideChildren = Collections.newSetFromMap(new WeakHashMap<>());

        GridLayoutState(boolean[] outsideRow, int[] extraBefore, int totalExtraHeight, Metrics metrics) {
            this.outsideRow = outsideRow;
            this.extraBefore = extraBefore;
            this.totalExtraHeight = totalExtraHeight;
            this.metrics = metrics;
        }

        int offsetBefore(int row) {
            if (row <= 0 || extraBefore.length == 0) return 0;
            return extraBefore[Math.min(row, extraBefore.length - 1)];
        }
    }

    private static final class EditPanelState {
        Metrics metrics;
        final Set<View> outsideChildren = Collections.newSetFromMap(new WeakHashMap<>());

        EditPanelState(Metrics metrics) {
            this.metrics = metrics;
        }
    }
}
