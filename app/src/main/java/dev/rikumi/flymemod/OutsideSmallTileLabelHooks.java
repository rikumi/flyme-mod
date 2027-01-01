package dev.rikumi.flymemod;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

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
    private static final String QS_TILE_IMPL = "com.android.systemui.qs.tileimpl.QSTileImpl";
    private static final String CONNECTIVITY_TILE = "com.flyme.systemui.qs.tiles.ConnectivityTile";
    private static final String DND_TILE = "com.android.systemui.qs.tiles.DndTile";
    private static final String FOCUS_PLUGIN_PKG = "com.android.settings";
    private static final String FOCUS_PLUGIN_CLASS = "com.meizu.settings.focusmode.plugin.FocusModePlugin";
    private static final String MOBILE_SPEC = "custom(dev.rikumi.flymemod/.NetworkTileService$Mobile)";
    private static final String MOBILE_FULL_SPEC = "custom(dev.rikumi.flymemod/dev.rikumi.flymemod.NetworkTileService$Mobile)";
    private static final String DATA_SIM_SPEC = "custom(dev.rikumi.flymemod/.NetworkTileService$DataSim)";
    private static final String DATA_SIM_FULL_SPEC = "custom(dev.rikumi.flymemod/dev.rikumi.flymemod.NetworkTileService$DataSim)";

    private static final int LIGHT_TEXT_COLOR = Color.WHITE;
    private static final int DARK_TEXT_COLOR = Color.BLACK;
    private static final int MEDIUM_WEIGHT = 500;
    private static final float CARET_ALPHA_FACTOR = 0.54f;

    private static final int ACTION_NONE = 0;
    private static final int ACTION_DATA_SIM = 1;
    private static final int ACTION_DND_MODE = 2;

    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final BiConsumer<String, Throwable> log;
    private volatile Supplier<String> dataSimLabelSupplier = () -> null;

    private final Class<?> gridClass;
    private final Class<?> editPanelClass;
    private final Class<?> paramsClass;
    private final Class<?> squareClass;
    private final Class<?> stateClass;
    private final Class<?> tileInterfaceClass;
    private final Class<?> connectivityTileClass;
    private final Class<?> dndTileClass;

    // CellLayoutLayoutParams fields
    private final Field lpCellX, lpCellY, lpTmpCellX, lpTmpCellY, lpUseTmp, lpSpanX, lpSpanY, lpY;
    // UnifiedTileLayout fields
    private final Field gridCellMarginH, gridShakeAnimators;
    // TileWidgetLayoutContainer fields
    private final Field panelSysOcc, panelNonSysOcc, panelSysHeight, panelNonSysTop, panelNonSysHeight, panelTotalHeight, panelMarginH;
    private final Field occCells;
    private final Method panelIsSys, panelIsNonSys;
    private final boolean legacyEditPanel;
    // SquareQSTileViewImpl / QSTileViewImpl fields & methods
    private final Field squareLabelVisible, tileLabelField, tileLastStateField, tileSpecField;
    private final Method squareGetLabelContainer, squareGetLabel, squareApplyConstraints, squareReposition, squareUpdateLabelVisibility;
    private final Method viewSetMeasuredDimension;
    private final Field translateXFactory, factoryTarget, qsImplRootField;
    private final Field qsTileHostField, qsTileOpeningField;
    private final Method qsTileGetPlugin, qsTileGetSpec, qsTileSetSpec, qsTileSetPlugin, qsTileSetReflectPlugin;
    private final Method qsTileShowCustomDialog, connSetPlugin;
    private final Object expandableCompanion;
    private final Method expandableFromView, expandableSetView;

    private final Map<ViewGroup, GridLayoutState> gridStates = new WeakHashMap<>();
    private final Map<ViewGroup, EditPanelState> panelStates = new WeakHashMap<>();
    private final Map<ViewGroup, OutsideLabelsDrawable> overlays = new WeakHashMap<>();
    private final Map<ViewGroup, OverlaySync> overlaySyncs = new WeakHashMap<>();
    private final Map<ViewGroup, OutsideLabelTouchListener> touchListeners = new WeakHashMap<>();
    private final Map<ViewGroup, Float> expansionFades = new WeakHashMap<>();
    private final Map<View, Boolean> suppressedSquares = new WeakHashMap<>();
    private final Map<View, Object> squareTiles = new WeakHashMap<>();
    private final Map<Typeface, Typeface> mediumTypefaces = new WeakHashMap<>();
    private final Set<View> trackedSquares = Collections.newSetFromMap(new WeakHashMap<>());
    private final ThreadLocal<ViewGroup> animatingGrid = new ThreadLocal<>();
    private volatile WeakReference<Object> activeConnectivityTile = new WeakReference<>(null);
    private volatile WeakReference<Object> activeDndTile = new WeakReference<>(null);
    private volatile WeakReference<Object> activeHost = new WeakReference<>(null);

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
        tileInterfaceClass = loader.loadClass("com.android.systemui.plugins.qs.QSTile");
        connectivityTileClass = optionalClass(loader, CONNECTIVITY_TILE);
        dndTileClass = optionalClass(loader, DND_TILE);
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
        gridShakeAnimators = optionalField(gridClass, "mShakeAnimators");

        panelSysOcc = optionalField(editPanelClass, "mSystemStandardGridOccupancy");
        panelNonSysOcc = optionalField(editPanelClass, "mNonSystemStandardGridOccupancy");
        panelSysHeight = optionalField(editPanelClass, "systemStandardRegionHeight");
        panelNonSysTop = optionalField(editPanelClass, "nonSystemStandardRegionTop");
        panelNonSysHeight = optionalField(editPanelClass, "nonSystemStandardRegionHeight");
        panelTotalHeight = optionalField(editPanelClass, "totalHeight");
        panelMarginH = optionalField(editPanelClass, "mCellMarginHorizontal");
        panelIsSys = optionalMethod(editPanelClass, "isChildInSystemStandardRegion", View.class);
        panelIsNonSys = optionalMethod(editPanelClass, "isChildInNonSystemStandardRegion", View.class);
        legacyEditPanel = panelSysOcc != null && panelNonSysOcc != null && panelSysHeight != null
                && panelNonSysTop != null && panelNonSysHeight != null && panelTotalHeight != null
                && panelMarginH != null && panelIsSys != null && panelIsNonSys != null
                && optionalMethod(editPanelClass, "calculateRegionHeights") != null;
        occCells = loader.loadClass("com.flyme.systemui.controlcenter.qs.GridOccupancy").getField("cells");

        squareLabelVisible = squareClass.getField("labelVisible");
        squareGetLabelContainer = squareClass.getMethod("getLabelContainer");
        squareGetLabel = squareClass.getMethod("getLabel");
        squareApplyConstraints = squareClass.getMethod("applyConstraints");
        squareReposition = squareClass.getMethod("repositionIconAndLabel");
        squareUpdateLabelVisibility = squareClass.getMethod("updateLabelVisibility");
        tileLabelField = tileClass.getField("label");
        tileLastStateField = tileClass.getField("lastState");
        tileSpecField = tileClass.getField("tileSpec");

        viewSetMeasuredDimension = View.class.getDeclaredMethod("setMeasuredDimension", int.class, int.class);
        viewSetMeasuredDimension.setAccessible(true);

        Class<?> translateClass = loader.loadClass(TRANSLATE);
        translateXFactory = translateClass.getField("mTranslationX");
        factoryTarget = loader.loadClass("com.flyme.systemui.controlcenter.qs.MultiPropertyFactory").getDeclaredField("mTarget");
        factoryTarget.setAccessible(true);
        Field rootField = null;
        try { rootField = loader.loadClass(QS_IMPL).getField("mRootView"); }
        catch (ReflectiveOperationException ignored) {}
        qsImplRootField = rootField;

        Class<?> qsTileImplClass = loader.loadClass(QS_TILE_IMPL);
        Class<?> expandableClass = loader.loadClass("com.android.systemui.animation.Expandable");
        Class<?> customPluginClass = optionalClass(loader, "com.android.systemui.plugins.CustomTilePlugin");
        qsTileHostField = optionalField(qsTileImplClass, "mHost");
        qsTileOpeningField = optionalField(qsTileImplClass, "OPENING");
        qsTileGetPlugin = optionalMethod(qsTileImplClass, "getPlugin", String.class);
        qsTileGetSpec = optionalMethod(qsTileImplClass, "getTileSpec");
        qsTileSetSpec = optionalMethod(qsTileImplClass, "setTileSpec", String.class);
        qsTileSetPlugin = customPluginClass == null ? null
                : optionalMethod(qsTileImplClass, "setCustomTilePlugin", customPluginClass);
        qsTileSetReflectPlugin = optionalMethod(qsTileImplClass, "setCustomTileReflectPlugin", String.class, String.class);
        qsTileShowCustomDialog = optionalMethod(qsTileImplClass, "showCustomDialog", expandableClass);
        connSetPlugin = (connectivityTileClass == null || customPluginClass == null) ? null
                : optionalMethod(connectivityTileClass, "setPlugin", String.class, customPluginClass);
        Object companion = null;
        Method fromView = null;
        Method setView = null;
        try {
            companion = expandableClass.getField("Companion").get(null);
            fromView = companion.getClass().getMethod("fromView", View.class);
            setView = optionalMethod(expandableClass, "setView", View.class);
        } catch (ReflectiveOperationException ignored) {}
        expandableCompanion = companion;
        expandableFromView = fromView;
        expandableSetView = setView;
    }

    void setDataSimLabelSupplier(Supplier<String> supplier) {
        dataSimLabelSupplier = supplier == null ? () -> null : supplier;
    }

    void invalidateVisibleOverlays() {
        if (!enabled.getAsBoolean() || overlays.isEmpty()) return;
        for (Map.Entry<ViewGroup, OutsideLabelsDrawable> entry : overlays.entrySet()) {
            ViewGroup host = entry.getKey();
            OutsideLabelsDrawable drawable = entry.getValue();
            if (host != null && drawable != null && host.isAttachedToWindow() && host.isShown()) {
                drawable.invalidateSelf();
            }
        }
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

        Method animateChildMethod = optionalMethod(gridClass, "animateChildToPosition",
                View.class, int.class, int.class, int.class, int.class, boolean.class, boolean.class);
        if (animateChildMethod == null) {
            animateChildMethod = optionalMethod(gridClass, "animateChildToPosition",
                    View.class, int.class, int.class, int.class, int.class, boolean.class, boolean.class, boolean.class);
        }
        if (animateChildMethod != null) {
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
            }, animateChildMethod.getParameterTypes());
        }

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

        // 2. Edit / add panel: TileWidgetLayoutContainer (legacy grid-based layout on stock Flyme)
        if (legacyEditPanel) {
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
        }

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

        installer.hook(TILE, "init", chain -> {
            Object result = chain.proceed();
            View tileView = (View) chain.getThisObject();
            Object qsTile = chain.getArg(0);
            if (squareClass.isInstance(tileView) && qsTile != null) {
                squareTiles.put(tileView, qsTile);
                captureTileReference(qsTile);
            } else if (qsTile != null) {
                captureTileReference(qsTile);
            }
            return result;
        }, tileInterfaceClass);

        if (connectivityTileClass != null) {
            Class<?> connStateClass = optionalClass(connectivityTileClass.getClassLoader(),
                    "com.android.systemui.plugins.qs.QSTile$ConnectivityState");
            if (connStateClass != null && optionalMethod(connectivityTileClass, "handleUpdateState", connStateClass, Object.class) != null) {
                installer.hook(CONNECTIVITY_TILE, "handleUpdateState", chain -> {
                    captureTileReference(chain.getThisObject());
                    return chain.proceed();
                }, connStateClass, Object.class);
            }
        }
        if (dndTileClass != null) {
            Class<?> boolStateClass = optionalClass(dndTileClass.getClassLoader(),
                    "com.android.systemui.plugins.qs.QSTile$BooleanState");
            if (boolStateClass != null && optionalMethod(dndTileClass, "handleUpdateState", boolStateClass, Object.class) != null) {
                installer.hook(DND_TILE, "handleUpdateState", chain -> {
                    captureTileReference(chain.getThisObject());
                    return chain.proceed();
                }, boolStateClass, Object.class);
            }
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
                float f = ((Number) chain.getArg(0)).floatValue();
                float fade = Float.isFinite(f) ? Math.max(0f, Math.min(1f, (f - 0.43f) / 0.57f)) : 1f;
                View implRoot = null;
                if (qsImplRootField != null) {
                    try { implRoot = (View) qsImplRootField.get(chain.getThisObject()); }
                    catch (IllegalAccessException ignored) {}
                }
                for (Map.Entry<ViewGroup, OutsideLabelsDrawable> entry : overlays.entrySet()) {
                    ViewGroup host = entry.getKey();
                    OutsideLabelsDrawable drawable = entry.getValue();
                    if (host == null || drawable == null) continue;
                    if (gridClass.isInstance(host) && (implRoot == null || isDescendantOf(host, implRoot))) {
                        expansionFades.put(host, fade);
                    }
                    if (host.isAttachedToWindow() && host.isShown()) {
                        drawable.invalidateSelf();
                    }
                }
            }
            return result;
        }, float.class, float.class, float.class, float.class);

        if (legacyEditPanel) {
            try { deoptimize.accept(editPanelClass.getDeclaredMethod("onMeasure", int.class, int.class)); }
            catch (NoSuchMethodException ignored) {}
        }
        deoptimize.accept(gridClass.getDeclaredMethod("onMeasure", int.class, int.class));
        deoptimize.accept(gridClass.getDeclaredMethod("regionToCenterPoint",
                int.class, int.class, int.class, int.class, int[].class));
        if (animateChildMethod != null) {
            deoptimize.accept(animateChildMethod);
        }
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
        if (!legacyEditPanel) return null;
        for (View cur = view; cur != null; cur = cur.getParent() instanceof View p ? p : null) {
            if (editPanelClass.isInstance(cur)) return (ViewGroup) cur;
        }
        return null;
    }

    private ViewGroup findOwnerContainer(View view) {
        for (View cur = view; cur != null; cur = cur.getParent() instanceof View p ? p : null) {
            if (gridClass.isInstance(cur) || (legacyEditPanel && editPanelClass.isInstance(cur))) return (ViewGroup) cur;
        }
        return null;
    }

    private static boolean isDescendantOf(View view, View ancestor) {
        for (View cur = view; cur != null; cur = cur.getParent() instanceof View p ? p : null) {
            if (cur == ancestor) return true;
        }
        return false;
    }

    private void syncOverlay(ViewGroup host, boolean attach) {
        OutsideLabelsDrawable drawable = overlays.get(host);
        if (!attach) {
            if (drawable != null) {
                host.getOverlay().remove(drawable);
                overlays.remove(host);
            }
            OverlaySync sync = overlaySyncs.remove(host);
            if (sync != null) {
                sync.detach();
            }
            OutsideLabelTouchListener listener = touchListeners.remove(host);
            if (listener != null) {
                host.setOnTouchListener(null);
            }
            return;
        }
        if (drawable == null) {
            drawable = new OutsideLabelsDrawable(host);
            overlays.put(host, drawable);
            host.getOverlay().add(drawable);
        }
        if (gridClass.isInstance(host)) {
            OverlaySync sync = overlaySyncs.get(host);
            if (sync == null) {
                sync = new OverlaySync(host);
                overlaySyncs.put(host, sync);
                sync.attach();
            } else {
                sync.reset();
            }
        }
        if (gridClass.isInstance(host) && !touchListeners.containsKey(host)) {
            OutsideLabelTouchListener listener = new OutsideLabelTouchListener(host);
            touchListeners.put(host, listener);
            host.setOnTouchListener(listener);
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

    private final class OverlaySync implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        private final WeakReference<ViewGroup> hostRef;
        private ViewTreeObserver observer;
        private long lastHash;
        private int lastCount = -1;

        OverlaySync(ViewGroup host) {
            this.hostRef = new WeakReference<>(host);
        }

        void attach() {
            ViewGroup host = hostRef.get();
            if (host == null) return;
            host.addOnAttachStateChangeListener(this);
            if (host.isAttachedToWindow()) bindObserver(host);
        }

        void detach() {
            unbindObserver();
            ViewGroup host = hostRef.get();
            if (host != null) host.removeOnAttachStateChangeListener(this);
            lastCount = -1;
        }

        void reset() {
            lastCount = -1;
        }

        private void bindObserver(View view) {
            ViewTreeObserver vto = view.getViewTreeObserver();
            if (observer == vto && observer != null && observer.isAlive()) return;
            unbindObserver();
            if (vto != null && vto.isAlive()) {
                observer = vto;
                vto.addOnPreDrawListener(this);
            }
        }

        private void unbindObserver() {
            if (observer != null && observer.isAlive()) {
                observer.removeOnPreDrawListener(this);
            }
            observer = null;
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            lastCount = -1;
            bindObserver(v);
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            unbindObserver();
            lastCount = -1;
        }

        @Override
        public boolean onPreDraw() {
            ViewGroup host = hostRef.get();
            if (host == null || !enabled.getAsBoolean() || !host.isShown()) return true;
            GridLayoutState state = gridStates.get(host);
            OutsideLabelsDrawable drawable = overlays.get(host);
            if (state == null || drawable == null || state.outsideChildren.isEmpty()) return true;
            long hash = 0xcbf29ce484222325L;
            int count = 0;
            Set<View> outside = state.outsideChildren;
            int childCount = host.getChildCount();
            for (int i = 0; i < childCount; i++) {
                View child = host.getChildAt(i);
                if (child == null || !outside.contains(child)) continue;
                count++;
                hash = mix(hash, child.getVisibility());
                if (child.getVisibility() != View.VISIBLE) continue;
                hash = mix(hash, child.getLeft());
                hash = mix(hash, child.getTop());
                hash = mix(hash, child.getWidth());
                hash = mix(hash, child.getHeight());
                hash = mixFloat(hash, child.getTranslationX());
                hash = mixFloat(hash, child.getTranslationY());
                hash = mixFloat(hash, child.getScaleX());
                hash = mixFloat(hash, child.getScaleY());
                hash = mixFloat(hash, child.getPivotX());
                hash = mixFloat(hash, child.getPivotY());
                hash = mixFloat(hash, child.getAlpha());
                View square = findSquareTile(child);
                if (square != null && square != child) {
                    for (View cur = square; cur != null && cur != child;
                         cur = cur.getParent() instanceof View p ? p : null) {
                        hash = mix(hash, cur.getLeft());
                        hash = mix(hash, cur.getTop());
                        hash = mixFloat(hash, cur.getTranslationX());
                        hash = mixFloat(hash, cur.getTranslationY());
                    }
                    hash = mixFloat(hash, square.getScaleX());
                    hash = mixFloat(hash, square.getScaleY());
                    hash = mixFloat(hash, square.getPivotX());
                    hash = mixFloat(hash, square.getPivotY());
                    hash = mixFloat(hash, square.getAlpha());
                }
            }
            if (count != lastCount || hash != lastHash) {
                lastCount = count;
                lastHash = hash;
                drawable.invalidateSelf();
            }
            return true;
        }

        private long mix(long hash, int value) {
            return (hash ^ (value & 0xffffffffL)) * 0x100000001b3L;
        }

        private long mixFloat(long hash, float value) {
            return mix(hash, Float.floatToIntBits(value == 0f ? 0f : value));
        }
    }

    private final class OutsideLabelsDrawable extends Drawable {
        private final ViewGroup host;
        private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint caretPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path caretPath = new Path();

        OutsideLabelsDrawable(ViewGroup host) {
            this.host = host;
            paint.setTextAlign(Paint.Align.LEFT);
            caretPaint.setStyle(Paint.Style.STROKE);
            caretPaint.setStrokeCap(Paint.Cap.ROUND);
            caretPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            if (!enabled.getAsBoolean()) return;
            Set<View> targets;
            Metrics metrics;
            boolean isGrid = gridClass.isInstance(host);
            if (isGrid) {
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
            Float expansionFade = isGrid ? expansionFades.get(host) : null;
            float density = host.getResources().getDisplayMetrics().density;
            // ColorOS SystemUI status_bar_qs_dual_tile_caret (6x12 viewport, 5dp width, 2dp start margin).
            float arrowWidth = 5f * density;
            float arrowHeight = 10f * density;
            float arrowGap = 2f * density;
            float caretStroke = arrowWidth / 6f;

            for (View child : targets) {
                if (child == null || child.getParent() != host || child.getVisibility() != View.VISIBLE) continue;
                float viewAlpha = child.getAlpha();
                if (viewAlpha <= 0.01f) continue;

                View square = findSquareTile(child);
                if (square == null) continue;
                float effectiveAlpha = viewAlpha * square.getAlpha();
                if (expansionFade != null) effectiveAlpha = Math.min(effectiveAlpha, expansionFade);
                if (effectiveAlpha <= 0.01f) continue;

                String spec = tileSpecOf(square);
                int actionKind = actionKindForSpec(spec);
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
                if (actionKind == ACTION_DATA_SIM) {
                    String simLabel = dataSimLabelSupplier.get();
                    if (!TextUtils.isEmpty(simLabel)) {
                        text = simLabel;
                    } else if (TextUtils.isEmpty(text)) {
                        text = "移动数据";
                    }
                }
                if (TextUtils.isEmpty(text)) continue;

                paint.setTextSize(metrics.textSizePx);
                paint.setTypeface(resolveMediumTypeface(typeface));
                float stateFactor = tileState == 0 ? 0.55f : 1f;
                int finalAlpha = Math.max(0, Math.min(255, Math.round(baseAlpha * effectiveAlpha * stateFactor)));
                paint.setColor(Color.argb(finalAlpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor)));

                boolean showCaret = actionKind != ACTION_NONE;
                float caretExtra = showCaret ? (arrowGap + arrowWidth) : 0f;
                float maxWidth = Math.max(1f, child.getWidth() + hGap * 0.6f - caretExtra);
                CharSequence ellipsized = TextUtils.ellipsize(text, paint, maxWidth, TextUtils.TruncateAt.END);
                float textWidth = paint.measureText(ellipsized, 0, ellipsized.length());
                float groupWidth = textWidth + caretExtra;
                Paint.FontMetrics fm = paint.getFontMetrics();

                canvas.save();
                canvas.translate(child.getLeft() + child.getTranslationX(), child.getTop() + child.getTranslationY());
                float csx = child.getScaleX();
                float csy = child.getScaleY();
                if (csx != 1f || csy != 1f) {
                    canvas.scale(csx, csy, child.getPivotX(), child.getPivotY());
                }
                float relX = 0f;
                float relY = 0f;
                if (square != child) {
                    for (View cur = square; cur != null && cur != child;
                         cur = cur.getParent() instanceof View p ? p : null) {
                        relX += cur.getLeft() + cur.getTranslationX();
                        relY += cur.getTop() + cur.getTranslationY();
                    }
                    canvas.translate(relX, relY);
                    float ssx = square.getScaleX();
                    float ssy = square.getScaleY();
                    if (ssx != 1f || ssy != 1f) {
                        canvas.scale(ssx, ssy, square.getPivotX(), square.getPivotY());
                    }
                }

                float centerX = child.getWidth() / 2f - relX;
                float baselineY = (child.getHeight() - relY) + metrics.topGap - fm.ascent;
                float textStartX = centerX - groupWidth / 2f;
                canvas.drawText(ellipsized, 0, ellipsized.length(), textStartX, baselineY, paint);

                if (showCaret) {
                    int caretAlpha = Math.max(0, Math.min(255, Math.round(finalAlpha * CARET_ALPHA_FACTOR)));
                    caretPaint.setColor(Color.argb(caretAlpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor)));
                    caretPaint.setStrokeWidth(caretStroke);
                    float arrowLeft = textStartX + textWidth + arrowGap;
                    float textCenterY = baselineY + (fm.ascent + fm.descent) / 2f;
                    float arrowTop = textCenterY - arrowHeight / 2f;
                    drawColorOsDualCaret(canvas, arrowLeft, arrowTop, arrowWidth, arrowHeight);
                }
                canvas.restore();
            }
        }

        private void drawColorOsDualCaret(Canvas canvas, float left, float top, float width, float height) {
            float sx = width / 6f;
            float sy = height / 12f;
            caretPath.reset();
            // Upper chevron: M0.5,4.5 L2.764,2.236 C2.894,2.106 3.106,2.106 3.236,2.236 L5.5,4.5
            caretPath.moveTo(left + 0.5f * sx, top + 4.5f * sy);
            caretPath.lineTo(left + 2.764f * sx, top + 2.236f * sy);
            caretPath.cubicTo(
                    left + 2.894f * sx, top + 2.106f * sy,
                    left + 3.106f * sx, top + 2.106f * sy,
                    left + 3.236f * sx, top + 2.236f * sy);
            caretPath.lineTo(left + 5.5f * sx, top + 4.5f * sy);
            // Lower chevron: M0.5,7.5 L2.764,9.764 C2.894,9.894 3.106,9.894 3.236,9.764 L5.5,7.5
            caretPath.moveTo(left + 0.5f * sx, top + 7.5f * sy);
            caretPath.lineTo(left + 2.764f * sx, top + 9.764f * sy);
            caretPath.cubicTo(
                    left + 2.894f * sx, top + 9.894f * sy,
                    left + 3.106f * sx, top + 9.894f * sy,
                    left + 3.236f * sx, top + 9.764f * sy);
            caretPath.lineTo(left + 5.5f * sx, top + 7.5f * sy);
            canvas.drawPath(caretPath, caretPaint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private final class OutsideLabelTouchListener implements View.OnTouchListener {
        private final ViewGroup host;
        private final int touchSlop;
        private View pressedChild;
        private View pressedSquare;
        private int pressedAction = ACTION_NONE;
        private float downX, downY;

        OutsideLabelTouchListener(ViewGroup host) {
            this.host = host;
            this.touchSlop = ViewConfiguration.get(host.getContext()).getScaledTouchSlop();
        }

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            if (!enabled.getAsBoolean() || isGridEditing(host)) {
                reset();
                return false;
            }
            int action = event.getActionMasked();
            float x = event.getX();
            float y = event.getY();
            if (action == MotionEvent.ACTION_DOWN) {
                reset();
                HitTarget hit = findHitTarget(host, x, y);
                if (hit == null) return false;
                pressedChild = hit.child;
                pressedSquare = hit.square;
                pressedAction = hit.actionKind;
                downX = x;
                downY = y;
                return true;
            }
            if (pressedChild == null) return false;
            if (action == MotionEvent.ACTION_MOVE) {
                if (Math.hypot(x - downX, y - downY) > touchSlop) {
                    reset();
                }
                return pressedChild != null;
            }
            if (action == MotionEvent.ACTION_UP) {
                View targetChild = pressedChild;
                View targetSquare = pressedSquare;
                int targetAction = pressedAction;
                reset();
                HitTarget upHit = findHitTarget(host, x, y);
                if (upHit != null && upHit.child == targetChild && upHit.actionKind == targetAction) {
                    host.playSoundEffect(SoundEffectConstants.CLICK);
                    host.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    dispatchOutsideLabelAction(targetChild, targetSquare, targetAction);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                reset();
                return true;
            }
            return false;
        }

        private void reset() {
            pressedChild = null;
            pressedSquare = null;
            pressedAction = ACTION_NONE;
        }
    }

    private static final class HitTarget {
        final View child;
        final View square;
        final int actionKind;

        HitTarget(View child, View square, int actionKind) {
            this.child = child;
            this.square = square;
            this.actionKind = actionKind;
        }
    }

    private HitTarget findHitTarget(ViewGroup host, float x, float y) {
        GridLayoutState state = gridStates.get(host);
        if (state == null || state.outsideChildren.isEmpty()) return null;
        int hGap = resolveHorizontalGap(host);
        float extraPad = 4f * host.getResources().getDisplayMetrics().density;
        for (View child : state.outsideChildren) {
            if (child == null || child.getParent() != host || child.getVisibility() != View.VISIBLE
                    || child.getAlpha() <= 0.5f) continue;
            View square = findSquareTile(child);
            if (square == null || square.getAlpha() <= 0.5f) continue;
            int actionKind = actionKindForSpec(tileSpecOf(square));
            if (actionKind == ACTION_NONE) continue;
            float left = child.getLeft() + child.getTranslationX() - hGap * 0.35f;
            float right = child.getRight() + child.getTranslationX() + hGap * 0.35f;
            float top = child.getBottom() + child.getTranslationY();
            float bottom = top + state.metrics.extraRowHeight + extraPad;
            if (x >= left && x <= right && y >= top && y <= bottom) {
                return new HitTarget(child, square, actionKind);
            }
        }
        return null;
    }

    private boolean isGridEditing(ViewGroup host) {
        if (gridShakeAnimators != null) {
            try {
                Object map = gridShakeAnimators.get(host);
                if (map instanceof Map<?, ?> m && !m.isEmpty()) return true;
            } catch (IllegalAccessException ignored) {}
        }
        return false;
    }

    private void dispatchOutsideLabelAction(View child, View square, int actionKind) {
        View anchor = square != null ? square : child;
        if (actionKind == ACTION_DATA_SIM) {
            openDataSimPicker(anchor);
        } else if (actionKind == ACTION_DND_MODE) {
            openDndModePicker(anchor, square);
        }
    }

    private void openDataSimPicker(View anchor) {
        Object connTile = resolveTile(activeConnectivityTile, connectivityTileClass, "connectivity");
        if (connTile == null) {
            log.accept("ConnectivityTile unavailable for data SIM picker", null);
            return;
        }
        ensureTileSpec(connTile, "connectivity");
        ensureConnectivityMobilePlugin(connTile);
        openTileDialog(connTile, anchor, "mobile_container");
    }

    private void openDndModePicker(View anchor, View square) {
        Object ownTile = squareTiles.get(square);
        Object dndTile = (ownTile != null && dndTileClass != null && dndTileClass.isInstance(ownTile))
                ? ownTile : resolveTile(activeDndTile, dndTileClass, "dnd");
        if (dndTile == null) {
            log.accept("DndTile unavailable for focus mode picker", null);
            return;
        }
        ensureTileSpec(dndTile, "dnd");
        ensureDndPlugin(dndTile);
        openTileDialog(dndTile, anchor, null);
    }

    private void openTileDialog(Object tile, View anchor, String tag) {
        if (expandableCompanion == null || expandableFromView == null || qsTileShowCustomDialog == null) return;
        Object oldTag = anchor.getTag();
        boolean tagModified = false;
        try {
            Object plugin = qsTileGetPlugin == null ? null : qsTileGetPlugin.invoke(tile, tag);
            if (plugin == null) {
                log.accept("CustomTilePlugin unavailable for tag=" + tag + ", tile=" + tile.getClass().getSimpleName(), null);
                return;
            }
            Object expandable = expandableFromView.invoke(expandableCompanion, anchor);
            if (expandableSetView != null) expandableSetView.invoke(expandable, anchor);
            if (tag != null) {
                anchor.setTag(tag);
                tagModified = true;
            }
            if (qsTileOpeningField != null && qsTileOpeningField.getBoolean(null)) {
                return;
            }
            if (qsTileOpeningField != null) qsTileOpeningField.setBoolean(null, true);
            try {
                qsTileShowCustomDialog.invoke(tile, expandable);
            } catch (Throwable error) {
                if (qsTileOpeningField != null) {
                    try { qsTileOpeningField.setBoolean(null, false); } catch (IllegalAccessException ignored) {}
                }
                throw error;
            }
        } catch (Throwable error) {
            log.accept("Cannot open native tile dialog from outside label", error);
        } finally {
            if (tagModified) anchor.setTag(oldTag);
        }
    }

    private void ensureTileSpec(Object tile, String spec) {
        if (qsTileGetSpec == null || qsTileSetSpec == null) return;
        try {
            Object current = qsTileGetSpec.invoke(tile);
            if (!(current instanceof String s) || s.isEmpty()) {
                qsTileSetSpec.invoke(tile, spec);
            }
        } catch (ReflectiveOperationException ignored) {}
    }

    private void ensureConnectivityMobilePlugin(Object connTile) {
        try {
            if (qsTileGetPlugin != null && qsTileGetPlugin.invoke(connTile, "mobile_container") != null) return;
            Object host = hostOfTile(connTile);
            if (host == null || connSetPlugin == null) return;
            Field pluginsField = optionalField(host.getClass(), "mTilesPlugin");
            if (pluginsField != null && pluginsField.get(host) instanceof Map<?, ?> map) {
                Object plugin = map.get("mobile");
                if (plugin != null) connSetPlugin.invoke(connTile, "mobile", plugin);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot bind mobile dialog plugin", error);
        }
    }

    private void ensureDndPlugin(Object dndTile) {
        try {
            if (qsTileGetPlugin != null && qsTileGetPlugin.invoke(dndTile, (Object) null) != null) return;
            Object host = hostOfTile(dndTile);
            if (host != null) {
                Field reflectField = optionalField(host.getClass(), "mTilesReflectPlugin");
                if (reflectField != null && reflectField.get(host) instanceof Map<?, ?> reflectMap) {
                    Object entry = reflectMap.get("dnd");
                    if (entry instanceof android.util.Pair<?, ?> pair
                            && pair.first instanceof String pkg && pair.second instanceof String cls
                            && qsTileSetReflectPlugin != null) {
                        qsTileSetReflectPlugin.invoke(dndTile, pkg, cls);
                        return;
                    }
                }
                Field pluginsField = optionalField(host.getClass(), "mTilesPlugin");
                if (pluginsField != null && pluginsField.get(host) instanceof Map<?, ?> pluginMap) {
                    Object plugin = pluginMap.get("dnd");
                    if (plugin != null && qsTileSetPlugin != null) {
                        qsTileSetPlugin.invoke(dndTile, plugin);
                        return;
                    }
                }
            }
            if (qsTileSetReflectPlugin != null) {
                qsTileSetReflectPlugin.invoke(dndTile, FOCUS_PLUGIN_PKG, FOCUS_PLUGIN_CLASS);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot bind DND focus dialog plugin", error);
        }
    }

    private Object hostOfTile(Object tile) {
        if (tile != null && qsTileHostField != null) {
            try {
                Object h = qsTileHostField.get(tile);
                if (h != null) return h;
            } catch (IllegalAccessException ignored) {}
        }
        return activeHost.get();
    }

    private void captureTileReference(Object tile) {
        if (tile == null) return;
        if (connectivityTileClass != null && connectivityTileClass.isInstance(tile)) {
            activeConnectivityTile = new WeakReference<>(tile);
        }
        if (dndTileClass != null && dndTileClass.isInstance(tile)) {
            activeDndTile = new WeakReference<>(tile);
        }
        if (qsTileHostField != null && activeHost.get() == null) {
            try {
                Object host = qsTileHostField.get(tile);
                if (host != null) activeHost = new WeakReference<>(host);
            } catch (IllegalAccessException ignored) {}
        }
    }

    private Object resolveTile(WeakReference<Object> cachedRef, Class<?> expectedType, String fallbackSpec) {
        Object cached = cachedRef == null ? null : cachedRef.get();
        if (cached != null) return cached;
        Object host = activeHost.get();
        if (host == null || expectedType == null) return null;
        try {
            Method getTiles = optionalMethod(host.getClass(), "getTiles");
            if (getTiles != null) {
                Object tiles = getTiles.invoke(host);
                if (tiles instanceof Collection<?> collection) {
                    for (Object item : collection) {
                        if (expectedType.isInstance(item)) {
                            captureTileReference(item);
                            return item;
                        }
                    }
                }
            }
            Method createTile = optionalMethod(host.getClass(), "createTile", String.class);
            if (createTile != null && fallbackSpec != null) {
                Object created = createTile.invoke(host, fallbackSpec);
                if (expectedType.isInstance(created)) {
                    captureTileReference(created);
                    return created;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot resolve native QS tile " + fallbackSpec, error);
        }
        return null;
    }

    private String tileSpecOf(View square) {
        try {
            Object raw = tileSpecField.get(square);
            return raw instanceof String s ? s : null;
        } catch (IllegalAccessException ignored) {
            return null;
        }
    }

    private static int actionKindForSpec(String spec) {
        if (spec == null) return ACTION_NONE;
        if (MOBILE_SPEC.equals(spec) || MOBILE_FULL_SPEC.equals(spec)
                || DATA_SIM_SPEC.equals(spec) || DATA_SIM_FULL_SPEC.equals(spec)
                || "cell".equals(spec) || "mobile".equals(spec)) {
            return ACTION_DATA_SIM;
        }
        if ("dnd".equals(spec) || DndTileService.SPEC.equals(spec) || DndTileService.FULL_SPEC.equals(spec)
                || FocusDndTileService.SPEC.equals(spec) || FocusDndTileService.FULL_SPEC.equals(spec)) {
            return ACTION_DND_MODE;
        }
        return ACTION_NONE;
    }

    private static Class<?> optionalClass(ClassLoader loader, String name) {
        try { return loader.loadClass(name); }
        catch (ClassNotFoundException ignored) { return null; }
    }

    private static Field optionalField(Class<?> type, String name) {
        for (Class<?> cur = type; cur != null; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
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
