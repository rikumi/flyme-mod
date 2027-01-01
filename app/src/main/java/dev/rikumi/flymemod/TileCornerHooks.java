package dev.rikumi.flymemod;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.*;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

final class TileCornerHooks {
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled, circleSmallTiles;
    private final IntSupplier percentage, networkStyle;
    private final BiConsumer<String, Throwable> log;
    private final Class<?> tileClass, squareClass, customClass, smoothClass, connectivityClass, brightnessSliderClass,
            deviceClass, mediaClass;
    private final Field tileBackground, customBackground, customBackgroundColor, smoothRadius, smoothness, smoothPath, press, cellWidth, albumArt, sliderSeekBar;
    private final Method updateSmooth, updateBitmap, generatePath, smoothSetRadius, smoothOutline;
    private final java.lang.reflect.Constructor<?> smoothCtor;
    private final int qsIconSize;
    private int cachedBackgroundId = -1, cachedCornerRadiusId = -1;
    private Resources systemUiResources;
    private final Map<View, WeakReference<State>> states = new WeakHashMap<>();
    private final LayoutScopedViewLookup grids;
    private final Map<Drawable, Shape> originals = new WeakHashMap<>();

    TileCornerHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
                    IntSupplier percentage, IntSupplier networkStyle, BooleanSupplier circleSmallTiles,
                    BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings; this.enabled = enabled; this.percentage = percentage; this.networkStyle = networkStyle; this.log = log;
        this.circleSmallTiles = circleSmallTiles;
        qsIconSize = loader.loadClass("com.android.systemui.res.R$dimen").getField("qs_icon_size").getInt(null);
        tileClass = loader.loadClass("com.android.systemui.qs.tileimpl.QSTileViewImpl");
        squareClass = loader.loadClass("com.flyme.systemui.qs.tileimpl.SquareQSTileViewImpl");
        customClass = loader.loadClass("com.flyme.systemui.qs.tileimpl.FlymeCustomQSTileView");
        connectivityClass = loader.loadClass("com.flyme.systemui.qs.tileimpl.ConnectivityQSTileViewImpl");
        deviceClass = StepOsCompat.tryLoadClass(loader, "com.flyme.systemui.qs.tileimpl.DeviceCenterQSTileViewImpl");
        mediaClass = loader.loadClass("com.flyme.systemui.qs.media.QsMediaView");
        brightnessSliderClass = loader.loadClass("com.android.systemui.settings.brightness.BrightnessSliderView");
        Field seekBarF = null;
        try { seekBarF = brightnessSliderClass.getField("mSlider"); } catch (NoSuchFieldException ignored) {}
        sliderSeekBar = seekBarF;
        press = tileClass.getField("drawableForDisplayPressState");
        cellWidth = loader.loadClass("com.flyme.systemui.controlcenter.qs.UnifiedTileLayout").getField("mCellWidth");
        grids = new LayoutScopedViewLookup(cellWidth.getDeclaringClass());
        albumArt = mediaClass.getField("mAlbumArt");
        tileBackground = tileClass.getField("backgroundDrawable");
        customBackground = customClass.getField("backgroundDrawable");
        customBackgroundColor = customClass.getField("backgroundColor");
        smoothClass = StepOsCompat.tryLoadClass(loader, "com.android.systemui.qs.CustomSmoothCornerDrawable");
        if (smoothClass != null) {
            smoothCtor = smoothClass.getConstructor();
            smoothSetRadius = smoothClass.getMethod("setRadius", float.class);
            smoothRadius = smoothClass.getField("radius");
            smoothness = smoothClass.getField("smoothness");
            smoothPath = smoothClass.getField("path");
            updateSmooth = smoothClass.getMethod("updatePathAndBitmap");
            updateBitmap = smoothClass.getMethod("updateCachedBitmap");
        } else {
            smoothCtor = null;
            smoothSetRadius = null;
            smoothRadius = null;
            smoothness = null;
            smoothPath = null;
            updateSmooth = null;
            updateBitmap = null;
        }
        smoothOutline = loader.loadClass("com.flyme.systemui.utils.SystemUICommonUtils")
                .getMethod("setViewSmoothCorner", View.class, float.class);
        generatePath = loader.loadClass("com.meizu.common.util.SmoothCornerPathGenerator")
                .getMethod("genSmoothCornerPath", float.class, float.class, float.class, float.class,
                        float.class, float.class, boolean.class);
    }

    boolean isEnabled() { return enabled.getAsBoolean(); }

    boolean isStepOs() { return smoothClass == null; }

    boolean isActive() { return isEnabled() || isStepOs(); }

    private int effectivePercent() {
        int value = !isEnabled() && isStepOs() ? 50 : percentage.getAsInt();
        return Math.max(ModuleSettings.TILE_CORNER_PERCENT_MIN,
                Math.min(ModuleSettings.TILE_CORNER_PERCENT_MAX, value));
    }

    void installSmoothCustomCards(ClassLoader loader, SignalHooks.Installer installer) throws ReflectiveOperationException {
        Class<?> tileApi = loader.loadClass("com.android.systemui.plugins.qs.QSTile");
        installer.hook(customClass.getName(), "init", chain -> {
            Object result = chain.proceed();
            applySmoothCustomCard((View) chain.getThisObject());
            return result;
        }, tileApi);
        installer.hook(customClass.getName(), "onAttachedToWindow", chain -> {
            Object result = chain.proceed();
            applySmoothCustomCard((View) chain.getThisObject());
            return result;
        });
        installer.hook(mediaClass.getName(), "onFinishInflate", chain -> {
            Object result = chain.proceed();
            applySmoothCustomCard((View) chain.getThisObject());
            return result;
        });
    }

    private boolean isSmoothCustomCard(View view) {
        return (deviceClass != null && deviceClass.isInstance(view)) || mediaClass.isInstance(view);
    }

    private float defaultCornerRadius(View view) {
        int id = cachedCornerRadiusId;
        if (id < 0) {
            id = view.getResources().getIdentifier("qs_corner_radius", "dimen", "com.android.systemui");
            cachedCornerRadiusId = id;
        }
        return id == 0 ? 22f * view.getResources().getDisplayMetrics().density
                : view.getResources().getDimensionPixelSize(id);
    }

    private int backgroundLayerId(View view) {
        int id = cachedBackgroundId;
        if (id < 0) {
            id = view.getResources().getIdentifier("background", "id", "com.android.systemui");
            cachedBackgroundId = id;
        }
        return id;
    }

    private void applySmoothCustomCard(View view) {
        if (view == null || !isSmoothCustomCard(view)) return;
        try {
            float defaultRadius = defaultCornerRadius(view);
            Drawable currentBg = (Drawable) customBackground.get(view);
            if (smoothClass != null && !smoothClass.isInstance(currentBg)) {
                Drawable viewBg = view.getBackground();
                if (viewBg instanceof LayerDrawable layers) {
                    int bgId = backgroundLayerId(view);
                    Drawable surface = (Drawable) smoothCtor.newInstance();
                    smoothSetRadius.invoke(surface, defaultRadius);
                    int bgColor = customBackgroundColor.getInt(view);
                    if (bgColor != 0) surface.mutate().setTint(bgColor);
                    layers.mutate();
                    if (bgId != 0) layers.setDrawableByLayerId(bgId, surface);
                    Drawable mask = (Drawable) smoothCtor.newInstance();
                    smoothSetRadius.invoke(mask, defaultRadius);
                    layers.setDrawableByLayerId(android.R.id.mask, mask);
                    customBackground.set(view, surface);
                }
            }
            if (!isActive()) {
                smoothOutline.invoke(null, view, defaultRadius);
            }
            observe(view);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot apply smooth corner background to custom QS card", error);
        }
    }
    float radius(View view, float width, float height) {
        if (circleSmallTiles.getAsBoolean() && squareClass.isInstance(view)) return Math.min(width, height)/2f;
        return Math.min(Math.min(width,height)/2f, cellSide(view) * effectivePercent()/100f);
    }
    float cellSide(View view) {
        float side = 0;
        View grid=grids.find(view);
        if (grid != null) {
            try { side = cellWidth.getInt(grid); }
            catch (ReflectiveOperationException error) { log.accept("Cannot read QS grid cell size", error); }
        }
        if (side <= 0) {

            if (systemUiResources == null) {
                try {
                    systemUiResources = view.getContext().getPackageManager()
                            .getResourcesForApplication("com.android.systemui");
                } catch (PackageManager.NameNotFoundException error) {
                    throw new IllegalStateException("SystemUI resources unavailable", error);
                }
            }
            // Native SquareQSTileViewImpl's initial 1x1 size, before the grid is measured.
            side = systemUiResources.getDimensionPixelSize(qsIconSize) * 3f;
        }
        return side;
    }
    float smoothing(float radius, float width, float height) {
        int percent = effectivePercent();
        return radius <= 0f || percent == 0 ? 0f : Math.max(0f, Math.min(.2f,
                Math.min(50f / percent - 1f, Math.min(width, height) / (2f*radius) - 1f)));
    }
    void observe(View view) { observe(view, 0); }
    void observe(View view, int networkRole) { observe(view, null, networkRole); }
    private void observe(View view, View media, int networkRole) {
        if (view == null) return;
        if (networkRole == 0 && connectivityClass.isInstance(view)) networkRole = 1;
        WeakReference<State> existing = states.get(view);
        if (existing != null && existing.get() != null) {
            if (networkRole != 0) existing.get().networkRole = networkRole;
            return;
        }
        settings.accept(view.getContext());
        State state = new State(view, media, networkRole);
        states.put(view, new WeakReference<>(state));
        view.addOnAttachStateChangeListener(state);
        if (view.isAttachedToWindow()) state.onViewAttachedToWindow(view);
    }
    void observePanel(View panel) throws ReflectiveOperationException {
        observe((View) panel.getClass().getField("mConnectivityTilesWrapper").get(panel), 1);
        for (String field : new String[]{"mBrightnessSlider", "mVolumeSlider"})
            observe((View) panel.getClass().getField(field).get(panel));
    }
    void observeNetwork(View card) {
        observe(card, 1);
        try {
            for (String name : new String[]{"wifiContainer", "bluetoothContainer"})
                observe((View) card.getClass().getField(name).get(card), 2);
        } catch (ReflectiveOperationException error) { log.accept("Cannot bind network tile corners", error); }
    }
    void refresh() {
        for (WeakReference<State> reference : new ArrayList<>(states.values())) {
            State state = reference.get(); if (state != null) state.update();
        }
    }
    private void shape(Drawable drawable, float radius, float smoothing, boolean active) throws ReflectiveOperationException {
        if (drawable == null) return;
        if (drawable instanceof LayerDrawable layers) {
            for (int i=0; i<layers.getNumberOfLayers(); i++) shape(layers.getDrawable(i), radius, smoothing, active);
        } else if (drawable instanceof StateListDrawable list) {
            for (int i=0; i<list.getStateCount(); i++) shape(list.getStateDrawable(i), radius, smoothing, active);
        } else if (drawable instanceof DrawableWrapper wrapper) shape(wrapper.getDrawable(), radius, smoothing, active);
        else if (drawable.getClass().getName().equals("stepos.view.effects.StepOSViewEffects$InWindowGlassHost")) {
            try {
                Field origF = StepOsCompat.declaredField(drawable.getClass(), "originalBackground", null);
                Object orig = origF.get(drawable);
                if (orig instanceof Drawable origDrawable) {
                    shape(origDrawable, radius, smoothing, active);
                }
                Field gdF = StepOsCompat.declaredField(drawable.getClass(), "glassDrawable", null);
                Object gd = gdF.get(drawable);
                if (gd != null && active) {
                    Class<?> gdCls = gd.getClass();
                    for (String rf : new String[]{"rTL", "rTR", "rBL", "rBR"}) {
                        Field f = StepOsCompat.declaredField(gdCls, rf, null);
                        f.setFloat(gd, radius);
                    }
                    try {
                        Method md = gdCls.getDeclaredMethod("markDirty");
                        md.setAccessible(true);
                        md.invoke(gd);
                    } catch (NoSuchMethodException ignored) {}
                    if (gd instanceof Drawable gdDrawable) gdDrawable.invalidateSelf();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        } else if (drawable instanceof GradientDrawable gradient && gradient.getShape() == GradientDrawable.RECTANGLE) {
            if (active) {
                if (!originals.containsKey(drawable)) originals.put(drawable, new Shape(gradient.getCornerRadius(), 0, gradient.getCornerRadii()));
                // When the view clips to a smooth-corner convex path, keep the fill rectangular so
                // circular corners never cut inside the G2 smooth curve near tangent transitions.
                float targetR = smoothing > 0f ? 0f : radius;
                if (gradient.getCornerRadii() != null || gradient.getCornerRadius() != targetR) {
                    gradient.mutate(); gradient.setCornerRadius(targetR);
                }
            } else {
                Shape saved = originals.remove(drawable);
                if (saved != null) {
                    if (saved.corners == null) gradient.setCornerRadius(saved.radius);
                    else gradient.setCornerRadii(saved.corners);
                }
            }
        } else if (smoothClass != null && smoothClass.isInstance(drawable)) {
            Shape saved = originals.get(drawable);
            if (active && saved == null) {
                saved = new Shape(smoothRadius.getFloat(drawable), smoothness.getFloat(drawable), null);
                originals.put(drawable, saved);
            }
            if (saved == null) return;
            float r = active ? radius : saved.radius, s = active ? smoothing : saved.smoothing;
            if (smoothRadius.getFloat(drawable) != r || smoothness.getFloat(drawable) != s) {
                smoothRadius.setFloat(drawable, r); smoothness.setFloat(drawable, s);
                updateSmooth.invoke(drawable);
                drawable.invalidateSelf();
            }
            // Bounds changes can regenerate the native cubic path without changing radius.
            if (active && s == 0f && r > 0f && !drawable.getBounds().isEmpty()
                    && smoothPath.get(drawable) != saved.appliedPath) {
                Rect b=drawable.getBounds(); Path path=new Path();
                path.addRoundRect(0,0,b.width(),b.height(),r,r,Path.Direction.CW);
                smoothPath.set(drawable,path); saved.appliedPath=path;
                updateBitmap.invoke(drawable); drawable.invalidateSelf();
            }
            if (!active) originals.remove(drawable);
        }
    }
    private final class State implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        final WeakReference<View> owner, mediaOwner;
        int networkRole;
        final int backgroundId;
        final Path path = new Path();
        final ViewOutlineProvider provider = new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                if (smooth && smoothing > 0f) outline.setConvexPath(path);
                else outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        };
        ViewOutlineProvider originalProvider;
        boolean originalClip, applied, smooth, failed;
        float radius = -1, smoothing = -1;
        int width, height;
        Drawable lastBg, lastFill, lastPress;
        ViewTreeObserver observer;
        State(View view, View media, int networkRole) {
            owner = new WeakReference<>(view); mediaOwner = new WeakReference<>(media); this.networkRole = networkRole;
            int id = cachedBackgroundId;
            if (id < 0) {
                id = view.getResources().getIdentifier("background", "id", "com.android.systemui");
                cachedBackgroundId = id;
            }
            backgroundId = id;
        }
        @Override public void onViewAttachedToWindow(View view) {
            if(observer==view.getViewTreeObserver() && observer.isAlive())return;
            observer = view.getViewTreeObserver(); observer.addOnPreDrawListener(this); update();
        }
        @Override public void onViewDetachedFromWindow(View view) {
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer = null; failed = false;
        }
        @Override public boolean onPreDraw() {
            View view = owner.get();
            if (view == null || !view.isShown()) return true;
            if (!isActive() && !applied) return true;
            update();
            return true;
        }
        void update() {
            View view = owner.get(); if (view == null || failed) return;
            boolean split = networkStyle.getAsInt() != 0;
            boolean active = isActive() && !(circleSmallTiles.getAsBoolean() && squareClass.isInstance(view))
                    && !(networkRole == 1 && split) && !(networkRole == 2 && !split);
            if (!active && !applied) return;
            int w = view.getWidth(), h = view.getHeight();
            if (w == 0 || h == 0) return;
            try {
                boolean isTile = tileClass.isInstance(view);
                Drawable background = view.getBackground();
                Drawable fill = isTile ? (Drawable) tileBackground.get(view)
                        : customClass.isInstance(view) ? (Drawable) customBackground.get(view) : background;
                Drawable pressDrawable = isTile ? (Drawable) press.get(view) : null;
                boolean stepOsNatural = smoothClass == null
                        && !(circleSmallTiles.getAsBoolean() && squareClass.isInstance(view))
                        && (isTile || customClass.isInstance(view) || connectivityClass.isInstance(view)
                        || networkRole == 2 || brightnessSliderClass.isInstance(view));
                boolean natural = (smoothClass != null && smoothClass.isInstance(fill)) || brightnessSliderClass.isInstance(view)
                        || isSmoothCustomCard(view) || stepOsNatural;
                if (!natural && smoothClass != null && fill instanceof LayerDrawable layers) {
                    natural = smoothClass.isInstance(layers.findDrawableByLayerId(backgroundId));
                }
                View media = mediaOwner.get();
                float r = radius(view, w, h);
                if (media != null) {
                    float left=0, top=0;
                    for (View child=view; child!=media; child=child.getParent() instanceof View parent ? parent : media) {
                        left+=child.getLeft(); top+=child.getTop();
                    }
                    r=Math.min(Math.min(w,h)/2f,
                            Math.max(0f,radius(media,media.getWidth(),media.getHeight())-Math.max(0f,Math.min(left,top))));
                    natural = true;
                }
                float s = natural ? smoothing(r, w, h) : 0f;
                if (active && applied && radius == r && smoothing == s && width == w && height == h && smooth == natural
                        && lastBg == background && lastFill == fill && lastPress == pressDrawable
                        && view.getOutlineProvider() == provider && view.getClipToOutline()) {
                    return;
                }
                shape(background, r, s, active);
                if (fill != background) shape(fill, r, s, active);
                // QS press-state drawables are separate from the normal fill.
                if (isTile) shape(pressDrawable, r, s, active);
                if (brightnessSliderClass.isInstance(view) && sliderSeekBar != null) {
                    Object innerSlider = sliderSeekBar.get(view);
                    if (innerSlider instanceof View sv) {
                        try {
                            Drawable pd = (Drawable) sv.getClass().getMethod("getProgressDrawable").invoke(sv);
                            if (pd != null) shape(pd, r, s, active);
                        } catch (ReflectiveOperationException ignored) {}
                        if (active) {
                            sv.setOutlineProvider(provider);
                            sv.setClipToOutline(true);
                            sv.invalidateOutline();
                            if (sv.getParent() instanceof View wrapper && wrapper != view) {
                                wrapper.setOutlineProvider(provider);
                                wrapper.setClipToOutline(true);
                                wrapper.invalidateOutline();
                            }
                        }
                    }
                }
                lastBg = background; lastFill = fill; lastPress = pressDrawable;
                if (active) {
                    if (!applied || view.getOutlineProvider() != provider) {
                        originalProvider = view.getOutlineProvider(); originalClip = view.getClipToOutline();
                    }
                    if (radius != r || smoothing != s || width != w || height != h || smooth != natural) {
                        radius=r; smoothing=s; width=w; height=h; smooth=natural;
                        path.reset();
                        if (natural && s > 0f) path.set((Path) generatePath.invoke(null, 0f, 0f,
                                (float)width, (float)height, s, r, false));
                        view.invalidateOutline();
                    }
                    if (view.getOutlineProvider() != provider) view.setOutlineProvider(provider);
                    if (!view.getClipToOutline()) view.setClipToOutline(true);
                    applied = true;
                    if (albumArt.getDeclaringClass().isInstance(view)) observe((View) albumArt.get(view), view, 0);
                } else {
                    if (view.getOutlineProvider() == provider) {
                        if (isSmoothCustomCard(view)) {
                            smoothOutline.invoke(null, view, defaultCornerRadius(view));
                        } else {
                            view.setOutlineProvider(originalProvider); view.setClipToOutline(originalClip);
                        }
                    }
                    applied = false; radius = smoothing = -1; lastBg = lastFill = lastPress = null;
                    view.invalidateOutline();
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                failed = true; log.accept("Cannot apply control center tile corners", error);
            }
        }
    }
    private static final class Shape {
        final float radius, smoothing; final float[] corners;
        Path appliedPath;
        Shape(float radius, float smoothing, float[] corners) {
            this.radius=radius; this.smoothing=smoothing; this.corners=corners == null ? null : corners.clone();
        }
    }
}
