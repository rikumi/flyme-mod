package dev.rikumi.flymemod;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;
import android.widget.ImageView;
import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

final class SplitNetworkCardHooks {
    private static final String NETWORK = "com.flyme.systemui.qs.tileimpl.ConnectivityQSTileViewImpl";
    private final Consumer<Context> settings;
    private final BooleanSupplier optimizeText;
    private final IntSupplier style;
    interface IconTint { void apply(ImageView icon, int color) throws ReflectiveOperationException; }
    private final IconTint iconTint;
    private final BiConsumer<String, Throwable> log;
    private final Class<?> networkClass, stateClass, tileClass, expandableClass;
    private final Method fromView, backgroundColor, circleColor, circleTint, iconColor;
    private final Method labelColor, secondaryLabelColor, updateAllColorsMethod, updateResourcesMethod;
    private final Field wifiContainerField, mobileContainerField, bluetoothContainerField;
    private final Field wifiTextContainerField, bluetoothTextContainerField;
    private final Field wifiIconField, bluetoothIconField, wifiChevronField, bluetoothChevronField;
    private final Field lastWifiSnapshotField, lastBluetoothSnapshotField;
    private final Field iconGlyphField, iconCircleBgField, cardGlassField;
    private final Method glassSuspendMethod, glassReleaseMethod, glassResumeMethod;
    private volatile Field snapshotStateField, snapshotShowSideViewField;
    private int verticalGapDimenId = -1, horizontalGapDimenId = -1;
    private int tileBgDrawableId = -1, bgLayerId = -1, cornerRadiusDimenId = -1;
    private final Object companion;
    private final java.lang.reflect.Constructor<?> smoothDrawable;
    private final Method smoothRadius, smoothOutline;
    private final Class<?> gridClass;
    private final Field horizontalGap;
    private Consumer<View> contourListener;
    void setContourListener(Consumer<View> listener) { contourListener = listener; }
    private void updateContours(View card) { if (contourListener != null) contourListener.accept(card); }

    private final Map<View, Saved> originals = new WeakHashMap<>();
    private final Map<View, Boolean> cards = new WeakHashMap<>();
    private final Map<View, Integer> horizontalCards = new WeakHashMap<>();

    void setHorizontal(View card, boolean horizontal) throws ReflectiveOperationException {
        Integer previous = horizontalCards.get(card);
        if (horizontal) {
            int gap = horizontalGap(card);
            horizontalCards.put(card, gap);
            if (previous == null || previous != gap) apply(card);
        } else if (horizontalCards.remove(card) != null) apply(card);
    }

    SplitNetworkCardHooks(ClassLoader loader, Consumer<Context> settings, IntSupplier style,
                         BooleanSupplier optimizeText, IconTint iconTint, BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings; this.style = style; this.optimizeText = optimizeText; this.log = log;
        this.iconTint = iconTint;
        gridClass = loader.loadClass("com.flyme.systemui.controlcenter.qs.UnifiedTileLayout");
        horizontalGap = gridClass.getField("mCellMarginHorizontal");
        Class<?> network = loader.loadClass(NETWORK);
        networkClass = network;
        wifiContainerField = network.getField("wifiContainer");
        mobileContainerField = network.getField("mobileContainer");
        bluetoothContainerField = network.getField("bluetoothContainer");
        wifiTextContainerField = network.getField("wifiTextContainer");
        bluetoothTextContainerField = network.getField("bluetoothTextContainer");
        wifiIconField = network.getField("wifiIcon");
        bluetoothIconField = network.getField("bluetoothIcon");
        wifiChevronField = network.getField("wifiChevron");
        bluetoothChevronField = network.getField("bluetoothChevron");
        lastWifiSnapshotField = network.getField("lastWifiSnapshot");
        lastBluetoothSnapshotField = network.getField("lastBluetoothSnapshot");
        labelColor = network.getMethod("getLabelColorForState", int.class);
        secondaryLabelColor = network.getMethod("getSecondaryLabelColorForState", int.class);
        updateAllColorsMethod = network.getMethod("updateAllColors", String.class, int.class, int.class);
        updateResourcesMethod = network.getMethod("updateResources");
        stateClass = loader.loadClass("com.android.systemui.plugins.qs.QSTile$State");
        tileClass = loader.loadClass("com.android.systemui.plugins.qs.QSTile");
        expandableClass = loader.loadClass("com.android.systemui.animation.Expandable");
        companion = expandableClass.getField("Companion").get(null);
        fromView = companion.getClass().getMethod("fromView", View.class);
        backgroundColor = network.getMethod("getBackgroundColorForState", int.class);
        Class<?> icon = loader.loadClass("com.android.systemui.qs.tileimpl.QSIconViewImpl");
        iconGlyphField = icon.getField("mIcon");
        iconCircleBgField = icon.getField("mCircleIconBg");
        circleColor = icon.getMethod("getCircleIconBgColor", String.class, int.class);
        circleTint = icon.getMethod("setCircleIconBg", int.class);
        iconColor = icon.getMethod("getIconColorForState", int.class);
        Class<?> smooth = StepOsCompat.tryLoadClass(loader, "com.android.systemui.qs.CustomSmoothCornerDrawable");
        if (smooth != null) {
            smoothDrawable = smooth.getConstructor();
            smoothRadius = smooth.getMethod("setRadius", float.class);
        } else {
            smoothDrawable = null;
            smoothRadius = null;
        }
        smoothOutline = loader.loadClass("com.flyme.systemui.utils.SystemUICommonUtils")
                .getMethod("setViewSmoothCorner", View.class, float.class);
        Field gf = null;
        Method gSuspend = null, gRelease = null, gResume = null;
        try {
            gf = StepOsCompat.declaredField(network, "glass", null);
            Class<?> gCls = gf.getType();
            gSuspend = gCls.getMethod("suspendEffect");
            gRelease = gCls.getMethod("releaseNow");
            gResume = gCls.getMethod("resumeEffect");
        } catch (ReflectiveOperationException ignored) {}
        cardGlassField = gf;
        glassSuspendMethod = gSuspend;
        glassReleaseMethod = gRelease;
        glassResumeMethod = gResume;
    }

    void install(SignalHooks.Installer installer) {
        for (String method : new String[]{"setupLayout", "updateResources"}) {
            installer.hook(NETWORK, method, chain -> {
                Object result = chain.proceed(); apply((View) chain.getThisObject()); return result;
            });
        }
        installer.hook(NETWORK, "handleStateChanged", chain -> {
            Object result = chain.proceed(); apply((View) chain.getThisObject()); return result;
        }, stateClass);
        installer.hook(NETWORK, "init", chain -> {
            Object result = chain.proceed(); apply((View) chain.getThisObject()); return result;
        }, tileClass);
        for (String method : new String[]{"onAttachedToWindow", "setIconForUiModelChange"}) {
            installer.hook("com.android.systemui.qs.tileimpl.QSIconViewImpl", method, chain -> {
                Object result = chain.proceed();
                View icon = (View) chain.getThisObject();
                View card = cardAncestor(icon);
                if (card != null) {
                    settings.accept(card.getContext());
                    if (style.getAsInt() != 0) enlargeIcon(icon);
                }
                return result;
            });
        }
        installer.hook(NETWORK, "updateAllColors", chain -> {
            View card = (View) chain.getThisObject();
            settings.accept(card.getContext());
            String spec = (String) chain.getArg(0);
            String prefix = "wifi".equals(spec) ? "wifi" : "bt".equals(spec) ? "bluetooth" : null;
            if (style.getAsInt() == 0 || prefix == null) return chain.proceed();
            Object[] args = chain.getArgs().toArray();
            int currentState = state(card, prefix);
            args[1] = labelColor.invoke(card, currentState);
            args[2] = secondaryLabelColor.invoke(card, currentState);
            Object result = chain.proceed(args);
            tintRow(card, prefix);
            return result;
        }, String.class, int.class, int.class);

        for (String method : new String[]{"getTileClickListener", "getTileIconClickListener", "getTileLongClickListener"}) {
            installer.hook(NETWORK, method, chain -> {
                View card = (View) chain.getThisObject();
                String tag = (String) chain.getArg(2);
                String prefix = tag.startsWith("wifi_") ? "wifi" : tag.startsWith("bluetooth_") ? "bluetooth" : null;
                if (prefix == null) return chain.proceed();
                Object original = chain.getArg(1);
                Object proxy = Proxy.newProxyInstance(expandableClass.getClassLoader(), new Class<?>[]{expandableClass},
                        (instance, invoked, args) -> {
                            settings.accept(card.getContext());
                            Object delegate = style.getAsInt() != 0
                                    ? fromView.invoke(companion, ("wifi".equals(prefix) ? wifiContainerField : bluetoothContainerField).get(card)) : original;
                            try { return invoked.invoke(delegate, args); }
                            catch (java.lang.reflect.InvocationTargetException error) { throw error.getCause(); }
                        });
                Object[] args = chain.getArgs().toArray(); args[1] = proxy;
                return chain.proceed(args);
            }, tileClass, expandableClass, String.class);
        }
    }

    void refresh() {
        for (View card : new ArrayList<>(cards.keySet())) {
            if (card == null) continue;
            try {
                // Native resource refresh also restores the foreground after disabling.
                updateResourcesMethod.invoke(card);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot refresh split network card", error);
            }
        }
    }

    private void apply(View card) throws ReflectiveOperationException {
        cards.put(card, true);
        settings.accept(card.getContext());
        LinearLayout wifi = (LinearLayout) wifiContainerField.get(card);
        LinearLayout mobile = (LinearLayout) mobileContainerField.get(card);
        LinearLayout bt = (LinearLayout) bluetoothContainerField.get(card);
        if (wifi == null || mobile == null || bt == null || !(wifi.getParent() instanceof View wrapper)) return;
        if (style.getAsInt() == 0) {
            restore(card); restore(wrapper); restore(wifi); restore(bt); restore(mobile);
            toggleCardGlass(card, true);
            horizontalCards.remove(card);
            for (int idx = 0; idx < 2; idx++) {
                boolean isWifi = idx == 0;
                String prefix = isWifi ? "wifi" : "bluetooth";
                Object icon = (isWifi ? wifiIconField : bluetoothIconField).get(card);
                restore((View) (isWifi ? wifiTextContainerField : bluetoothTextContainerField).get(card));
                View chevron = (View) (isWifi ? wifiChevronField : bluetoothChevronField).get(card);
                restore(chevron);
                Object snapshot = (isWifi ? lastWifiSnapshotField : lastBluetoothSnapshotField).get(card);
                if (snapshot != null) chevron.setVisibility(snapshotShowSideView(snapshot) ? View.VISIBLE : View.GONE);
                restoreIcon((View) icon);
                int currentState = state(card, prefix);
                circleTint.invoke(icon, circleColor.invoke(icon, isWifi ? "wifi" : "bt", currentState));
                restoreIconColor((View) icon, currentState);
            }
            updateContours(card);
            return;
        }
        remember(card); remember(wrapper); remember(wifi); remember(bt); remember(mobile);
        toggleCardGlass(card, false);
        if (!(card.getBackground() instanceof ColorDrawable drawable) || drawable.getColor() != Color.TRANSPARENT) {
            card.setBackground(new ColorDrawable(Color.TRANSPARENT));
        }
        if (card.getClipToOutline()) {
            card.setClipToOutline(false);
            card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        }
        if (wrapper.getPaddingTop() != 0 || wrapper.getPaddingBottom() != 0) {
            wrapper.setPadding(wrapper.getPaddingLeft(), 0, wrapper.getPaddingRight(), 0);
        }
        if (mobile.getVisibility() != View.GONE) mobile.setVisibility(View.GONE);
        boolean horizontal = horizontalCards.containsKey(card);
        if (wrapper instanceof LinearLayout linear) {
            int orientation = horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
            if (linear.getOrientation() != orientation) linear.setOrientation(orientation);
        }
        int gap = horizontal ? horizontalGap(card) : verticalGap(card);
        if (horizontal) horizontalCards.put(card, gap);
        for (int idx = 0; idx < 2; idx++) {
            boolean isWifi = idx == 0;
            String prefix = isWifi ? "wifi" : "bluetooth";
            LinearLayout row = isWifi ? wifi : bt;
            View chevron = (View) (isWifi ? wifiChevronField : bluetoothChevronField).get(card);
            remember(chevron);
            Object snapshot = (isWifi ? lastWifiSnapshotField : lastBluetoothSnapshotField).get(card);
            boolean showChevron = !optimizeText.getAsBoolean() && snapshot != null && snapshotShowSideView(snapshot);
            chevron.setVisibility(showChevron ? View.VISIBLE : View.GONE);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) row.getLayoutParams();
            int top = !horizontal && !isWifi ? gap : 0;
            int start = horizontal && !isWifi ? gap : 0;
            int width = horizontal ? 0 : ViewGroup.LayoutParams.MATCH_PARENT;
            int height = horizontal ? ViewGroup.LayoutParams.MATCH_PARENT : 0;
            if (params.width != width || params.height != height || params.weight != 1f
                    || params.topMargin != top || params.bottomMargin != 0 || params.getMarginStart() != start) {
                params.width = width; params.height = height; params.weight = 1f;
                params.topMargin = top; params.bottomMargin = 0; params.setMarginStart(start);
                row.setLayoutParams(params);
            }
            tintRow(card, prefix);
            Saved rowOriginal = originals.get(row);
            boolean rtl = row.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            int startPadding = (rtl ? rowOriginal.right : rowOriginal.left);
            if (row.getPaddingStart() != startPadding) {
                row.setPaddingRelative(startPadding, rowOriginal.top,
                        rtl ? rowOriginal.left : rowOriginal.right, rowOriginal.bottom);
            }
            View textGroup = (View) (isWifi ? wifiTextContainerField : bluetoothTextContainerField).get(card);
            remember(textGroup);
            LinearLayout.LayoutParams textParams = (LinearLayout.LayoutParams) textGroup.getLayoutParams();
            int textMargin = originals.get(textGroup).params.getMarginStart();
            if (textParams.getMarginStart() != textMargin) {
                textParams.setMarginStart(textMargin);
                textGroup.setLayoutParams(textParams);
            }
            View icon = (View) (isWifi ? wifiIconField : bluetoothIconField).get(card);
            restoreIcon(icon);
            int currentState = state(card, prefix);
            circleTint.invoke(icon, circleColor.invoke(icon, isWifi ? "wifi" : "bt", currentState));
            restoreIconColor(icon, currentState);
            if (optimizeText.getAsBoolean()) enlargeIcon(icon);
            int label = (Integer) labelColor.invoke(card, currentState);
            int secondary = (Integer) secondaryLabelColor.invoke(card, currentState);
            updateAllColorsMethod.invoke(card, isWifi ? "wifi" : "bt", label, secondary);
        }
        updateContours(card);
    }

    private final CardIconOverflow overflow = new CardIconOverflow();

    private int horizontalGap(View card) throws IllegalAccessException {
        // Keep-icon density and model/orientation overrides belong to the grid, not
        // the tile Context's default resources. Two 2-column cards must use its gap.
        for (View current = card; current != null;
             current = current.getParent() instanceof View parent ? parent : null) {
            if (gridClass.isInstance(current)) return Math.max(0, horizontalGap.getInt(current));
        }
        int id = horizontalGapDimenId;
        if (id < 0) {
            id = card.getResources().getIdentifier("qs_tile_margin_horizontal", "dimen", "com.android.systemui");
            horizontalGapDimenId = id;
        }
        return id == 0 ? Math.round(16f * card.getResources().getDisplayMetrics().density)
                : card.getResources().getDimensionPixelSize(id);
    }

    private int verticalGap(View card) {
        int id = verticalGapDimenId;
        if (id < 0) {
            id = card.getResources().getIdentifier("qs_tile_margin_vertical", "dimen", "com.android.systemui");
            verticalGapDimenId = id;
        }
        return id == 0 ? Math.round(16f * card.getResources().getDisplayMetrics().density)
                : card.getResources().getDimensionPixelSize(id);
    }

    private void enlargeIcon(View icon) throws ReflectiveOperationException {
        View glyph = (View) iconGlyphField.get(icon);
        if (glyph == null) return;
        remember(glyph);
        Saved saved = originals.get(glyph);
        overflow.apply(icon, cardAncestor(icon), optimizeText.getAsBoolean());
        float scale = optimizeText.getAsBoolean() ? 1.2f : 1f;
        glyph.setScaleX(saved.scaleX * scale);
        glyph.setScaleY(saved.scaleY * scale);
        View circle = (View) iconCircleBgField.get(icon);
        if (circle != null) {
            remember(circle);
            Saved background = originals.get(circle);
            float circleScale = optimizeText.getAsBoolean() ? 1.1f : 1f;
            circle.setScaleX(background.scaleX * circleScale);
            circle.setScaleY(background.scaleY * circleScale);
        }
        glyph.setTranslationX(saved.translationX);
        for (View current = glyph.getParent() instanceof View parent ? parent : null;
             current != null; current = current.getParent() instanceof View parent ? parent : null) {
            if (current instanceof ViewGroup group) {
                remember(group);
                if (group.getClipChildren()) group.setClipChildren(false);
                if (group.getClipToPadding()) group.setClipToPadding(false);
            }
            if (current == icon) break;
        }
    }

    private void restoreIcon(View icon) throws ReflectiveOperationException {
        overflow.apply(icon, cardAncestor(icon), false);
        View glyph = (View) iconGlyphField.get(icon);
        if (glyph == null) return;
        restore(glyph);
        View circle = (View) iconCircleBgField.get(icon);
        if (circle != null) restore(circle);
        for (View current = glyph.getParent() instanceof View parent ? parent : null;
             current != null; current = current.getParent() instanceof View parent ? parent : null) {
            restore(current);
            if (current == icon) break;
        }
    }

    private void restoreIconColor(View icon, int state) throws ReflectiveOperationException {
        ImageView glyph = (ImageView) iconGlyphField.get(icon);
        if (glyph != null) iconTint.apply(glyph, (Integer) iconColor.invoke(icon, state));
    }

    private void tintRow(View card, String prefix) throws ReflectiveOperationException {
        View row = (View) ("wifi".equals(prefix) ? wifiContainerField : bluetoothContainerField).get(card);
        if (!originals.containsKey(row)) return;
        int color = (Integer) backgroundColor.invoke(card, 1);
        int bgId = bgLayerId;
        if (bgId < 0) {
            bgId = card.getResources().getIdentifier("background", "id", "com.android.systemui");
            bgLayerId = bgId;
        }
        if (!(row.getBackground() instanceof LayerDrawable)
                && !(row.getBackground() instanceof android.graphics.drawable.GradientDrawable)) {
            int id = tileBgDrawableId;
            if (id < 0) {
                id = card.getResources().getIdentifier("qs_tile_background", "drawable", "com.android.systemui");
                tileBgDrawableId = id;
            }
            if (id != 0) {
                int radiusId = cornerRadiusDimenId;
                if (radiusId < 0) {
                    radiusId = card.getResources().getIdentifier("qs_corner_radius", "dimen", "com.android.systemui");
                    cornerRadiusDimenId = radiusId;
                }
                float radius = card.getResources().getDimensionPixelSize(radiusId);
                if (smoothDrawable != null) {
                    LayerDrawable layers = (LayerDrawable) card.getContext().getDrawable(id).mutate();
                    Drawable surface = (Drawable) smoothDrawable.newInstance();
                    smoothRadius.invoke(surface, radius);
                    layers.setDrawableByLayerId(bgId, surface);
                    row.setBackground(layers);
                    smoothOutline.invoke(null, row, radius);
                } else {
                    // On StepAOS, qs_tile_background contains nested layers with fixed radii that
                    // cause double-corner artifacts when combined with TileCornerHooks; use a single
                    // clean GradientDrawable clipped with smoothOutline so natural corners match StepAOS 50%.
                    float stepOsRadius = (row.getWidth() > 0 && row.getHeight() > 0)
                            ? Math.min(row.getWidth(), row.getHeight()) / 2f : radius;
                    android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
                    gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
                    gd.setCornerRadius(0f);
                    gd.setColor(color);
                    row.setBackground(gd);
                    smoothOutline.invoke(null, row, stepOsRadius);
                    row.setClipToOutline(true);
                }
            }
        }
        if (row.getBackground() instanceof LayerDrawable layers) {
            Drawable surface = layers.findDrawableByLayerId(bgId);
            if (surface != null) surface.setTint(color);
        } else if (row.getBackground() instanceof android.graphics.drawable.GradientDrawable gd) {
            gd.mutate();
            gd.setColor(color);
        }
    }

    private void toggleCardGlass(View card, boolean enable) {
        if (cardGlassField == null) return;
        try {
            Object glass = cardGlassField.get(card);
            if (glass == null) return;
            if (enable) {
                if (glassResumeMethod != null) glassResumeMethod.invoke(glass);
            } else {
                // releaseNow() clears suspended=false, so call releaseNow() first and suspendEffect() second.
                if (glassReleaseMethod != null) glassReleaseMethod.invoke(glass);
                if (glassSuspendMethod != null) glassSuspendMethod.invoke(glass);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private boolean snapshotShowSideView(Object snapshot) throws ReflectiveOperationException {
        Field f = snapshotShowSideViewField;
        if (f == null) {
            f = snapshot.getClass().getField("showSideView");
            snapshotShowSideViewField = f;
        }
        return f.getBoolean(snapshot);
    }

    private int state(View card, String prefix) throws ReflectiveOperationException {
        Object state = ("wifi".equals(prefix) ? lastWifiSnapshotField : lastBluetoothSnapshotField).get(card);
        if (state == null) return 1;
        Field f = snapshotStateField;
        if (f == null) {
            f = state.getClass().getField("state");
            snapshotStateField = f;
        }
        return f.getInt(state);
    }
    private View cardAncestor(View view) {
        for (View current = view; current != null; current = current.getParent() instanceof View parent ? parent : null) {
            if (networkClass.isInstance(current)) return current;
        }
        return null;
    }
    private void remember(View view) { originals.computeIfAbsent(view, Saved::new); }
    private void restore(View view) {
        Saved saved = originals.remove(view);
        if (saved == null) return;
        view.setBackground(saved.background);
        view.setPadding(saved.left, saved.top, saved.right, saved.bottom);
        view.setVisibility(saved.visibility);
        view.setScaleX(saved.scaleX);
        view.setScaleY(saved.scaleY);
        view.setTranslationX(saved.translationX);
        if (view instanceof LinearLayout linear) linear.setOrientation(saved.orientation);
        if (view instanceof ViewGroup group) {
            group.setClipChildren(saved.clipChildren);
            group.setClipToPadding(saved.clipPadding);
        }
        view.setOutlineProvider(saved.outline);
        view.setClipToOutline(saved.clipOutline);
        if (saved.params != null) view.setLayoutParams(new LinearLayout.LayoutParams(saved.params));
    }
    private static final class Saved {
        final Drawable background;
        final int left, top, right, bottom, visibility, orientation;
        final LinearLayout.LayoutParams params;
        final float scaleX, scaleY, translationX;
        final boolean clipChildren, clipPadding;
        final boolean clipOutline;
        final ViewOutlineProvider outline;
        Saved(View view) {
            background = view.getBackground(); visibility = view.getVisibility();
            orientation = view instanceof LinearLayout linear ? linear.getOrientation() : 0;
            left = view.getPaddingLeft(); top = view.getPaddingTop(); right = view.getPaddingRight(); bottom = view.getPaddingBottom();
            params = view.getLayoutParams() instanceof LinearLayout.LayoutParams p ? new LinearLayout.LayoutParams(p) : null;
            scaleX = view.getScaleX(); scaleY = view.getScaleY();
            translationX = view.getTranslationX();
            clipChildren = view instanceof ViewGroup group && group.getClipChildren();
            clipPadding = view instanceof ViewGroup group && group.getClipToPadding();
            clipOutline = view.getClipToOutline(); outline = view.getOutlineProvider();
        }
    }
}
