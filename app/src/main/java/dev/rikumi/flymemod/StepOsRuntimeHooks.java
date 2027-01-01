package dev.rikumi.flymemod;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import io.github.libxposed.api.XposedInterface;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Runtime hooks for StepAOS SystemUI's StepOSBackdropLayer and MotionGlass overlays:
 * 1. Real-time independent toggles for disabling StepAOS contour lighting on control center cards
 *    and lockscreen clock/date text without needing a separate -nolighting module build.
 * 2. Moves QS card CompatBackdropDrawable to ViewOverlay whenever Flyme Mod custom tile
 *    backgrounds are active, keeping native qsTileBackground intact on View.getBackground() so:
 *    - No tile ever turns black when StepAOS contour lighting is disabled.
 *    - QSTileViewImpl.setClickable() never strips contour lighting from collapsed/standalone tiles.
 *    - Contour highlights draw cleanly above light/white-active tile fills and slider progress tracks.
 * 3. Protects QSTileViewImpl.setClickable() and MotionGlass.setAlpha() in all modes so neither
 *    tile backgrounds nor contour overlays can be accidentally overwritten or zeroed out.
 * 4. Extends StepAOS contour lighting onto split connectivity rows (Wi-Fi / Bluetooth) when
 *    split network card mode is active so all control center cards share identical optics.
 * 5. Preserves hardware BackgroundBlurDrawable blur on floating overlay widgets (clear-all button,
 *    swipe-delete button, lockscreen stacked notification capsule, keyguard affordances) when
 *    StepAOS contour lighting is disabled.
 */
final class StepOsRuntimeHooks {
    private final ClassLoader hostLoader;
    private final BooleanSupplier disableCardLighting;
    private final BooleanSupplier disableLockLighting;
    private final BooleanSupplier customCardBackgroundActive;
    private final TileCornerHooks cornerHooks;
    private final MethodHooker methodHooker;
    private final Consumer<Method> deoptimizer;
    private final BiConsumer<String, Throwable> log;

    private Method nativeBackdropSetDisableLighting;
    private Method compatMarkDirtyMethod;
    private Field compatHostViewField;
    private Class<?> compatDrawableClass;
    private Class<?> nativeBackdropDrawableClass;
    private Method nativeBldUpdateMaterialMethod;
    private Method nativeBldUpdateCaptureStateMethod;
    private Class<?> inWindowHostClass;
    private Class<?> unifiedTileViewClass;
    private Field unifiedContentContainerField;
    private Class<?> qsTileViewClass;
    private Class<?> qsMediaViewClass;
    private Class<?> brightnessSliderClass;
    private Class<?> connectivityCardClass;
    private final ThreadLocal<Matrix> animMatrixScratch = ThreadLocal.withInitial(Matrix::new);
    private final ThreadLocal<Matrix> animStepMatrixScratch = ThreadLocal.withInitial(Matrix::new);
    private Field connectivityWifiField;
    private Field connectivityBtField;
    private Object blurUtilsInstance;
    private Method blurUtilsSet5;
    private Method motionGlassRemove;
    private Method motionGlassApplyClear2Scene;
    private Object glassSceneControlCenterTile;
    private Method wakeGateFilterAlpha;
    private Field cwHolderViewRefField;
    private Field cwHolderDrawableField;
    private Field cwHolderPrevBgField;
    private boolean hooked;

    private final Set<Drawable> trackedBackdropDrawables =
            Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Drawable> trackedNativeBackdropDrawables =
            Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Drawable, WeakReference<View>> nativeHostByDrawable =
            new WeakHashMap<>();
    private final Set<View> trackedOverlayBlurViews =
            Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<View> trackedLockIslands =
            Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<View> splitNetworkRows =
            Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Object> trackedCwHolders =
            Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<View, Drawable> overlayGlassByView = new WeakHashMap<>();
    private final Map<View, View.OnLayoutChangeListener> overlayLayoutListeners = new WeakHashMap<>();
    private final Map<View, Object> cwHolderByView = new WeakHashMap<>();
    private final Map<View, View.OnLayoutChangeListener> splitRowPendingApply = new WeakHashMap<>();

    interface MethodHooker {
        void hookMethod(Method method, XposedInterface.Hooker hooker);
    }

    StepOsRuntimeHooks(ClassLoader hostLoader,
                       BooleanSupplier disableCardLighting,
                       BooleanSupplier disableLockLighting,
                       BooleanSupplier customCardBackgroundActive,
                       TileCornerHooks cornerHooks,
                       MethodHooker methodHooker,
                       Consumer<Method> deoptimizer,
                       BiConsumer<String, Throwable> log) {
        this.hostLoader = hostLoader;
        this.disableCardLighting = disableCardLighting;
        this.disableLockLighting = disableLockLighting;
        this.customCardBackgroundActive = customCardBackgroundActive;
        this.cornerHooks = cornerHooks;
        this.methodHooker = methodHooker;
        this.deoptimizer = deoptimizer;
        this.log = log;
    }

    void install() {
        if (hooked) return;
        hooked = true;
        unifiedTileViewClass = StepOsCompat.tryLoadClass(hostLoader,
                "com.stepos.systemui.controlcenter.qs.UnifiedQSTileView");
        if (unifiedTileViewClass != null) {
            try {
                unifiedContentContainerField = StepOsCompat.declaredField(unifiedTileViewClass, "mContentContainer", null);
            } catch (ReflectiveOperationException ignored) {}
        }
        qsTileViewClass = StepOsCompat.tryLoadClass(hostLoader, "com.android.systemui.plugins.qs.QSTileView");
        qsMediaViewClass = StepOsCompat.tryLoadClass(hostLoader, "com.stepos.systemui.qs.media.QsMediaView");
        brightnessSliderClass = StepOsCompat.tryLoadClass(hostLoader, "com.android.systemui.settings.brightness.BrightnessSliderView");
        connectivityCardClass = StepOsCompat.tryLoadClass(hostLoader, "com.stepos.systemui.qs.tileimpl.ConnectivityQSTileViewImpl");
        if (connectivityCardClass != null) {
            try { connectivityWifiField = connectivityCardClass.getField("wifiContainer"); } catch (NoSuchFieldException ignored) {}
            try { connectivityBtField = connectivityCardClass.getField("bluetoothContainer"); } catch (NoSuchFieldException ignored) {}
        }
        compatDrawableClass = StepOsCompat.tryLoadClass(hostLoader,
                "stepos.view.effects.StepOSBackdropLayer$CompatBackdropDrawable");
        nativeBackdropDrawableClass = StepOsCompat.tryLoadClass(hostLoader,
                "com.android.internal.graphics.backdrop.BackdropLayerDrawable");
        inWindowHostClass = StepOsCompat.tryLoadClass(hostLoader,
                "stepos.view.effects.StepOSViewEffects$InWindowGlassHost");

        resolveBlurUtils();
        installInWindowGlassHostFix();
        installCrossWindowHostPreservationHooks();
        installClickableGlassPreservationHook();
        installMotionGlassAlphaHook();
        installOverlayBlurFallbackHooks();
        installStatusBarHaloFix();
        installPowerAndRecordCompatHooks();
        installNativeBackdropLayerDrawableHooks();

        Class<?> layerCls = StepOsCompat.tryLoadClass(hostLoader, "stepos.view.effects.StepOSBackdropLayer");
        if (layerCls == null) return;
        try {
            nativeBackdropSetDisableLighting = layerCls.getMethod("setDisableLighting", boolean.class, boolean.class);
            syncLightingState();
        } catch (NoSuchMethodException ignored) {}

        try {
            Class<?> drawableCls = compatDrawableClass;
            Field glassTextField = drawableCls != null
                    ? StepOsCompat.declaredField(drawableCls, "glassTextEnabled", null) : null;
            Field pathProviderField = drawableCls != null
                    ? StepOsCompat.declaredField(drawableCls, "pathProvider", null) : null;
            if (drawableCls != null) {
                try { compatHostViewField = StepOsCompat.declaredField(drawableCls, "hostView", null); }
                catch (ReflectiveOperationException ignored) {}
                try {
                    compatMarkDirtyMethod = drawableCls.getDeclaredMethod("markDirty");
                    compatMarkDirtyMethod.setAccessible(true);
                } catch (NoSuchMethodException ignored) {}
            }

            if (drawableCls != null) {
                if (deoptimizer != null) {
                    for (Method m : drawableCls.getDeclaredMethods()) {
                        String n = m.getName();
                        if ("drawLiquidGlassCard".equals(n) || "draw".equals(n) || "syncUniforms".equals(n)) {
                            try { deoptimizer.accept(m); } catch (Throwable ignored) {}
                        }
                    }
                    for (Method m : layerCls.getDeclaredMethods()) {
                        String n = m.getName();
                        if ("isNoLightingEnabled".equals(n) || n.contains("isNoLightingEnabled")) {
                            try { deoptimizer.accept(m); } catch (Throwable ignored) {}
                        }
                    }
                }
                try {
                    Method drawM = drawableCls.getDeclaredMethod("draw", Canvas.class);
                    methodHooker.hookMethod(drawM, chain -> {
                        Object d = chain.getThisObject();
                        if (d instanceof Drawable dr) trackedBackdropDrawables.add(dr);
                        boolean isText = isGlassTextDrawable(d, glassTextField, pathProviderField);
                        if (!isText && resolveQsCardHostTarget(d) != null
                                && customCardBackgroundActive != null && customCardBackgroundActive.getAsBoolean()
                                && disableCardLighting.getAsBoolean()) {
                            return null;
                        }
                        if (!isText && d instanceof Drawable dr && chain.getArg(0) instanceof Canvas canvas) {
                            View host = resolveCompatHostView(d);
                            if (host != null && unifiedTileViewClass != null && unifiedTileViewClass.isInstance(host)) {
                                Matrix totalMatrix = animMatrixScratch.get();
                                totalMatrix.reset();
                                float effAlpha = computeInnerTileTransform(host, totalMatrix);
                                if (effAlpha <= 0.001f) {
                                    return null;
                                }
                                boolean hasMatrix = !totalMatrix.isIdentity();
                                boolean hasAlpha = effAlpha < 0.999f;
                                if (hasMatrix || hasAlpha) {
                                    int saved = canvas.save();
                                    try {
                                        if (hasMatrix) canvas.concat(totalMatrix);
                                        if (hasAlpha) {
                                            Rect b = dr.getBounds();
                                            int alphaByte = Math.max(0, Math.min(255, Math.round(effAlpha * 255f)));
                                            if (b != null && !b.isEmpty()) {
                                                canvas.saveLayerAlpha(b.left, b.top, b.right, b.bottom, alphaByte);
                                            } else {
                                                canvas.saveLayerAlpha(0f, 0f, host.getWidth(), host.getHeight(), alphaByte);
                                            }
                                        }
                                        return chain.proceed();
                                    } finally {
                                        canvas.restoreToCount(saved);
                                    }
                                }
                            }
                        }
                        return chain.proceed();
                    });
                } catch (ReflectiveOperationException ignored) {}

                try {
                    Method syncUniforms = drawableCls.getDeclaredMethod("syncUniforms",
                            android.graphics.RuntimeShader.class, int.class, int.class);
                    Field strokeEnabledF = StepOsCompat.declaredField(drawableCls, "strokeEnabled", null);
                    Field innerEnabledF = StepOsCompat.declaredField(drawableCls, "innerEnabled", null);
                    Field refractEnabledF = StepOsCompat.declaredField(drawableCls, "refractEnabled", null);
                    Field blurRadiusF = StepOsCompat.declaredField(drawableCls, "blurRadius", null);
                    Field baseColorF = StepOsCompat.declaredField(drawableCls, "baseColor", null);
                    Field frostF = StepOsCompat.declaredField(drawableCls, "frost", null);
                    Field cgEnabledF = StepOsCompat.declaredField(drawableCls, "cgEnabled", null);
                    Field blendTypesF = StepOsCompat.declaredField(drawableCls, "blendTypes", null);
                    Field rTLF = StepOsCompat.declaredField(drawableCls, "rTL", null);
                    Field rTRF = StepOsCompat.declaredField(drawableCls, "rTR", null);
                    Field rBLF = StepOsCompat.declaredField(drawableCls, "rBL", null);
                    Field rBRF = StepOsCompat.declaredField(drawableCls, "rBR", null);
                    methodHooker.hookMethod(syncUniforms, chain -> {
                        Object d = chain.getThisObject();
                        if (d instanceof Drawable dr) trackedBackdropDrawables.add(dr);
                        boolean isText = isGlassTextDrawable(d, glassTextField, pathProviderField);
                        View qsTarget = !isText ? resolveQsCardHostTarget(d) : null;
                        boolean stripLighting = !isText && disableCardLighting.getAsBoolean();
                        boolean stripFill = qsTarget != null
                                && customCardBackgroundActive != null && customCardBackgroundActive.getAsBoolean();
                        int w = (Integer) chain.getArg(1);
                        int h = (Integer) chain.getArg(2);
                        boolean overrideRadii = qsTarget != null && cornerHooks != null && w > 0 && h > 0
                                && cornerHooks.isActive();
                        if (!stripLighting && !stripFill && !overrideRadii) return chain.proceed();

                        boolean origS = strokeEnabledF.getBoolean(d);
                        boolean origI = innerEnabledF.getBoolean(d);
                        boolean origR = refractEnabledF.getBoolean(d);
                        int origBlur = blurRadiusF.getInt(d);
                        int origBase = baseColorF.getInt(d);
                        float origFrost = frostF.getFloat(d);
                        boolean origCg = cgEnabledF.getBoolean(d);
                        Object origBlends = blendTypesF.get(d);
                        float origTL = rTLF.getFloat(d);
                        float origTR = rTRF.getFloat(d);
                        float origBL = rBLF.getFloat(d);
                        float origBR = rBRF.getFloat(d);

                        if (stripLighting) {
                            strokeEnabledF.setBoolean(d, false);
                            innerEnabledF.setBoolean(d, false);
                            refractEnabledF.setBoolean(d, false);
                        }
                        if (stripFill) {
                            // Strip only the opaque/frosted body fill while preserving StepAOS native
                            // contour lighting (anisotropic rim, ambient dark edge, inner highlight & refraction).
                            blurRadiusF.setInt(d, 0);
                            baseColorF.setInt(d, 0);
                            frostF.setFloat(d, 0f);
                            cgEnabledF.setBoolean(d, false);
                            blendTypesF.set(d, null);
                        }
                        if (overrideRadii) {
                            float r = cornerHooks.radius(qsTarget, w, h);
                            rTLF.setFloat(d, r);
                            rTRF.setFloat(d, r);
                            rBLF.setFloat(d, r);
                            rBRF.setFloat(d, r);
                        }
                        try {
                            return chain.proceed();
                        } finally {
                            strokeEnabledF.setBoolean(d, origS);
                            innerEnabledF.setBoolean(d, origI);
                            refractEnabledF.setBoolean(d, origR);
                            blurRadiusF.setInt(d, origBlur);
                            baseColorF.setInt(d, origBase);
                            frostF.setFloat(d, origFrost);
                            cgEnabledF.setBoolean(d, origCg);
                            blendTypesF.set(d, origBlends);
                            if (overrideRadii) {
                                rTLF.setFloat(d, origTL);
                                rTRF.setFloat(d, origTR);
                                rBLF.setFloat(d, origBL);
                                rBRF.setFloat(d, origBR);
                            }
                        }
                    });
                } catch (ReflectiveOperationException ignored) {}

                if (nativeBackdropSetDisableLighting == null) {
                    try {
                        Method isNoLighting = layerCls.getDeclaredMethod("isNoLightingEnabled");
                        methodHooker.hookMethod(isNoLighting, chain -> {
                            StackTraceElement[] trace = Thread.currentThread().getStackTrace();
                            for (int i = 2; i < Math.min(trace.length, 8); i++) {
                                if ("drawGlassText".equals(trace[i].getMethodName())) {
                                    return disableLockLighting.getAsBoolean();
                                }
                            }
                            return disableCardLighting.getAsBoolean();
                        });
                    } catch (NoSuchMethodException ignored) {}
                }
            }
            log.accept("StepAOS live contour lighting hooks registered", null);
        } catch (Throwable error) {
            log.accept("Cannot install native StepAOS contour lighting hooks", error);
        }
    }

    private void resolveBlurUtils() {
        Class<?> blurUtilsCls = StepOsCompat.tryLoadClass(hostLoader, "com.stepos.systemui.utils.StepOSBlurUtils");
        if (blurUtilsCls != null) {
            try {
                blurUtilsInstance = blurUtilsCls.getField("INSTANCE").get(null);
                blurUtilsSet5 = blurUtilsCls.getMethod("setBackgroundBlurDrawable",
                        View.class, int.class, float.class, float.class, int.class);
            } catch (ReflectiveOperationException ignored) {}
        }
        Class<?> mgCls = StepOsCompat.tryLoadClass(hostLoader, "com.stepos.motionglass.MotionGlass");
        Class<?> sceneCls = StepOsCompat.tryLoadClass(hostLoader, "com.stepos.motionglass.config.GlassScene");
        if (sceneCls != null) {
            try {
                glassSceneControlCenterTile = sceneCls.getField("CONTROL_CENTER_TILE").get(null);
            } catch (ReflectiveOperationException ignored) {}
        }
        if (mgCls != null) {
            try {
                motionGlassRemove = mgCls.getDeclaredMethod("remove", View.class);
                motionGlassRemove.setAccessible(true);
            } catch (NoSuchMethodException ignored) {}
            if (sceneCls != null) {
                try {
                    motionGlassApplyClear2Scene = mgCls.getDeclaredMethod("applyClear2", View.class, sceneCls);
                    motionGlassApplyClear2Scene.setAccessible(true);
                } catch (NoSuchMethodException ignored) {}
            }
        }
        Class<?> gateCls = StepOsCompat.tryLoadClass(hostLoader, "com.stepos.motionglass.GlassWakeBackdropGate");
        if (gateCls != null) {
            try {
                wakeGateFilterAlpha = gateCls.getDeclaredMethod("filterAlpha", View.class, int.class);
                wakeGateFilterAlpha.setAccessible(true);
            } catch (NoSuchMethodException ignored) {}
        }
    }

    private void installCrossWindowHostPreservationHooks() {
        Class<?> holderCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.stepos.motionkit.fx.material.backend.CrossWindowMaterialBackend$Holder");
        if (holderCls == null) return;
        try {
            cwHolderViewRefField = StepOsCompat.declaredField(holderCls, "viewRef", null);
            cwHolderDrawableField = StepOsCompat.declaredField(holderCls, "drawable", null);
            cwHolderPrevBgField = StepOsCompat.declaredField(holderCls, "prevBackground", null);

            Method startM = holderCls.getDeclaredMethod("start");
            startM.setAccessible(true);
            methodHooker.hookMethod(startM, chain -> {
                Object result = chain.proceed();
                syncHolderPlacement(chain.getThisObject());
                return result;
            });

            Method stopM = holderCls.getDeclaredMethod("stop");
            stopM.setAccessible(true);
            methodHooker.hookMethod(stopM, chain -> {
                Object holder = chain.getThisObject();
                try {
                    View view = holderView(holder);
                    Object dr = cwHolderDrawableField.get(holder);
                    if (view != null && dr instanceof Drawable glassDr) {
                        detachOverlayGlass(view, glassDr);
                    }
                    if (view != null && cwHolderByView.get(view) == holder) {
                        cwHolderByView.remove(view);
                    }
                    trackedCwHolders.remove(holder);
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot install StepAOS CrossWindowMaterialBackend host hooks", error);
        }
    }

    private void installClickableGlassPreservationHook() {
        Class<?> tileImplCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.android.systemui.qs.tileimpl.QSTileViewImpl");
        if (tileImplCls == null) return;
        try {
            Method setClickableM = tileImplCls.getDeclaredMethod("setClickable", boolean.class);
            methodHooker.hookMethod(setClickableM, chain -> {
                View tile = (View) chain.getThisObject();
                Drawable beforeBg = tile.getBackground();
                boolean glassOnBg = isGlassDrawable(beforeBg);
                Object result = chain.proceed();
                if (glassOnBg && !useOverlayMode()) {
                    // Pure StepAOS mode: QSTileViewImpl.setClickable() overwrote the glass background
                    // with qsTileBackground/backgroundDrawable. Record the new native bg into the
                    // holder's prevBackground and restore the glass drawable so lighting never disappears.
                    Drawable afterBg = tile.getBackground();
                    if (afterBg != beforeBg) {
                        Object holder = cwHolderByView.get(tile);
                        if (holder != null && cwHolderPrevBgField != null) {
                            try { cwHolderPrevBgField.set(holder, afterBg); } catch (Throwable ignored) {}
                        }
                        tile.setBackground(beforeBg);
                    }
                } else if (useOverlayMode()) {
                    // Ensure any holder attached to this tile stays cleanly in overlay mode.
                    Object holder = cwHolderByView.get(tile);
                    if (holder != null) {
                        Drawable afterBg = tile.getBackground();
                        if (afterBg != null && !isGlassDrawable(afterBg) && cwHolderPrevBgField != null) {
                            try { cwHolderPrevBgField.set(holder, afterBg); } catch (Throwable ignored) {}
                        }
                        syncHolderPlacement(holder);
                    }
                }
                return result;
            });
        } catch (NoSuchMethodException ignored) {}
    }

    private void installMotionGlassAlphaHook() {
        Class<?> mgCls = StepOsCompat.tryLoadClass(hostLoader, "com.stepos.motionglass.MotionGlass");
        if (mgCls == null) return;
        try {
            Method setAlphaM = mgCls.getDeclaredMethod("setAlpha", View.class, int.class);
            methodHooker.hookMethod(setAlphaM, chain -> {
                View view = (View) chain.getArg(0);
                int alpha = (Integer) chain.getArg(1);
                if (view == null) return chain.proceed();
                Drawable overlayDr = overlayGlassByView.get(view);
                if (overlayDr != null) {
                    int filtered = alpha;
                    if (wakeGateFilterAlpha != null) {
                        try { filtered = (Integer) wakeGateFilterAlpha.invoke(null, view, alpha); }
                        catch (Throwable ignored) {}
                    }
                    overlayDr.setAlpha(filtered);
                    return null;
                }
                // Never allow MotionGlass.setAlpha to zero out a tile's native background drawable.
                Drawable bg = view.getBackground();
                if (bg != null && !isGlassDrawable(bg) && isQsCardHostView(view)) {
                    return null;
                }
                return chain.proceed();
            });
        } catch (NoSuchMethodException ignored) {}
    }

    private boolean useOverlayMode() {
        return customCardBackgroundActive != null && customCardBackgroundActive.getAsBoolean();
    }

    private boolean isGlassDrawable(Drawable d) {
        if (d == null) return false;
        if (compatDrawableClass != null && compatDrawableClass.isInstance(d)) return true;
        if (nativeBackdropDrawableClass != null && nativeBackdropDrawableClass.isInstance(d)) return true;
        return inWindowHostClass != null && inWindowHostClass.isInstance(d);
    }

    private View holderView(Object holder) {
        if (holder == null || cwHolderViewRefField == null) return null;
        try {
            Object ref = cwHolderViewRefField.get(holder);
            if (ref instanceof WeakReference<?> w && w.get() instanceof View v) return v;
        } catch (Throwable ignored) {}
        return null;
    }

    private void syncHolderPlacement(Object holder) {
        if (holder == null || cwHolderDrawableField == null || cwHolderPrevBgField == null) return;
        try {
            View view = holderView(holder);
            Object drObj = cwHolderDrawableField.get(holder);
            if (view == null || !(drObj instanceof Drawable glassDr)) return;
            if (!isQsCardHostView(view)) return;
            trackedCwHolders.add(holder);
            cwHolderByView.put(view, holder);
            if (nativeBackdropDrawableClass != null && nativeBackdropDrawableClass.isInstance(glassDr)) {
                trackedNativeBackdropDrawables.add(glassDr);
                nativeHostByDrawable.put(glassDr, new WeakReference<>(view));
            }
            if (useOverlayMode()) {
                if (view.getBackground() == glassDr) {
                    Drawable prevBg = (Drawable) cwHolderPrevBgField.get(holder);
                    view.setBackground(prevBg);
                    if (prevBg != null && view.getWidth() > 0 && view.getHeight() > 0) {
                        prevBg.setBounds(0, 0, view.getWidth(), view.getHeight());
                    }
                }
                attachOverlayGlass(view, glassDr);
                refreshNativeBackdropDrawable(glassDr);
            } else {
                detachOverlayGlass(view, glassDr);
                Drawable curBg = view.getBackground();
                if (curBg != glassDr) {
                    if (!isGlassDrawable(curBg)) {
                        cwHolderPrevBgField.set(holder, curBg);
                    }
                    view.setBackground(glassDr);
                }
                refreshNativeBackdropDrawable(glassDr);
            }
        } catch (Throwable ignored) {}
    }

    private void attachOverlayGlass(View view, Drawable glassDr) {
        if (view == null || glassDr == null) return;
        Drawable existing = overlayGlassByView.get(view);
        if (existing != null && existing != glassDr) {
            try { view.getOverlay().remove(existing); } catch (Throwable ignored) {}
        }
        int w = view.getWidth();
        int h = view.getHeight();
        if (w > 0 && h > 0) {
            glassDr.setBounds(0, 0, w, h);
            markCompatDirty(glassDr);
        }
        // View.setBackground(prevBg) marks the detached glassDr invisible; restore visibility
        // before adding to ViewOverlay so CompatBackdropDrawable.draw() does not short-circuit.
        glassDr.setVisible(true, false);
        if (existing != glassDr) {
            view.getOverlay().add(glassDr);
            overlayGlassByView.put(view, glassDr);
        }
        if (!overlayLayoutListeners.containsKey(view)) {
            View.OnLayoutChangeListener listener = (v, l, t, r, b, ol, ot, or, ob) -> {
                Drawable dr = overlayGlassByView.get(v);
                if (dr == null) return;
                int nw = r - l;
                int nh = b - t;
                if (nw > 0 && nh > 0) {
                    Rect cur = dr.getBounds();
                    if (cur.left != 0 || cur.top != 0 || cur.right != nw || cur.bottom != nh) {
                        dr.setBounds(0, 0, nw, nh);
                        markCompatDirty(dr);
                        dr.invalidateSelf();
                    }
                }
            };
            view.addOnLayoutChangeListener(listener);
            overlayLayoutListeners.put(view, listener);
        }
        view.invalidate();
    }

    private void detachOverlayGlass(View view, Drawable glassDr) {
        if (view == null) return;
        Drawable existing = overlayGlassByView.get(view);
        if (existing != null && (glassDr == null || existing == glassDr)) {
            overlayGlassByView.remove(view);
            try { view.getOverlay().remove(existing); } catch (Throwable ignored) {}
            View.OnLayoutChangeListener listener = overlayLayoutListeners.remove(view);
            if (listener != null) {
                view.removeOnLayoutChangeListener(listener);
            }
            view.invalidate();
        }
    }

    private void markCompatDirty(Drawable dr) {
        if (dr == null || compatMarkDirtyMethod == null) return;
        if (compatDrawableClass != null && !compatDrawableClass.isInstance(dr)) return;
        try { compatMarkDirtyMethod.invoke(dr); } catch (Throwable ignored) {}
    }

    boolean isSplitNetworkRow(View view) {
        return view != null && splitNetworkRows.contains(view);
    }

    void syncSplitNetworkCard(View card, boolean split) {
        if (card == null || connectivityWifiField == null || connectivityBtField == null) return;
        try {
            View wifi = (View) connectivityWifiField.get(card);
            View bt = (View) connectivityBtField.get(card);
            syncSplitNetworkRow(wifi, split);
            syncSplitNetworkRow(bt, split);
        } catch (Throwable ignored) {}
    }

    private void syncSplitNetworkRow(View row, boolean split) {
        if (row == null) return;
        if (!split) {
            splitNetworkRows.remove(row);
            View.OnLayoutChangeListener pending = splitRowPendingApply.remove(row);
            if (pending != null) row.removeOnLayoutChangeListener(pending);
            if (motionGlassRemove != null) {
                try { motionGlassRemove.invoke(null, row); } catch (Throwable ignored) {}
            }
            detachOverlayGlass(row, null);
            return;
        }
        splitNetworkRows.add(row);
        if (overlayGlassByView.containsKey(row) || cwHolderByView.containsKey(row)) {
            Drawable dr = overlayGlassByView.get(row);
            if (dr != null && row.getWidth() > 0 && row.getHeight() > 0) {
                dr.setBounds(0, 0, row.getWidth(), row.getHeight());
                markCompatDirty(dr);
                dr.invalidateSelf();
            }
            return;
        }
        if (motionGlassApplyClear2Scene == null || glassSceneControlCenterTile == null) return;
        if (row.isAttachedToWindow() && row.getWidth() > 0 && row.getHeight() > 0) {
            try {
                motionGlassApplyClear2Scene.invoke(null, row, glassSceneControlCenterTile);
            } catch (Throwable ignored) {}
            return;
        }
        if (!splitRowPendingApply.containsKey(row)) {
            View.OnLayoutChangeListener listener = new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int l, int t, int r, int b,
                                           int ol, int ot, int or, int ob) {
                    if (r - l > 0 && b - t > 0 && v.isAttachedToWindow()) {
                        v.removeOnLayoutChangeListener(this);
                        splitRowPendingApply.remove(v);
                        if (splitNetworkRows.contains(v) && !cwHolderByView.containsKey(v)) {
                            try {
                                motionGlassApplyClear2Scene.invoke(null, v, glassSceneControlCenterTile);
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            };
            splitRowPendingApply.put(row, listener);
            row.addOnLayoutChangeListener(listener);
        }
    }

    private void installInWindowGlassHostFix() {
        Class<?> hostCls = inWindowHostClass;
        if (hostCls == null) return;
        try {
            Field origBgF = StepOsCompat.declaredField(hostCls, "originalBackground", null);
            Field glassDrF = StepOsCompat.declaredField(hostCls, "glassDrawable", null);

            // Prevent MotionGlass.setAlpha(view, 0) from zeroing out the underlying QSTile background.
            Method setAlphaM = hostCls.getDeclaredMethod("setAlpha", int.class);
            methodHooker.hookMethod(setAlphaM, chain -> {
                Drawable host = (Drawable) chain.getThisObject();
                Object gd = glassDrF.get(host);
                if (gd instanceof Drawable gdDr) {
                    gdDr.setAlpha((Integer) chain.getArg(0));
                }
                host.invalidateSelf();
                return null;
            });

            // Always sync bounds & visibility onto originalBackground before drawing, so tiles
            // wrapped after layout (e.g. collapsed flashlight tile) never lose their background.
            Method drawM = hostCls.getDeclaredMethod("draw", Canvas.class);
            methodHooker.hookMethod(drawM, chain -> {
                Drawable host = (Drawable) chain.getThisObject();
                Object origObj = origBgF.get(host);
                if (origObj instanceof Drawable orig) {
                    Rect b = host.getBounds();
                    if (!b.isEmpty() && !b.equals(orig.getBounds())) {
                        orig.setBounds(b);
                    }
                    if (!orig.isVisible()) {
                        orig.setVisible(true, false);
                    }
                    if (orig.getAlpha() == 0) {
                        orig.setAlpha(255);
                    }
                }
                return chain.proceed();
            });
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot install StepOSViewEffects InWindowGlassHost preservation hooks", error);
        }
    }

    private void installOverlayBlurFallbackHooks() {
        // 1. Lockscreen stacked notification capsule (LockScreenMessageIslandView):
        //    When StepAOS lighting is disabled, return false from isGlassEnabled() so StepAOS
        //    natively falls back to StepOSBlurUtils.setBackgroundBlurDrawable (real 60px hardware blur).
        Class<?> islandCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.stepos.systemui.keyguard.notificationisland.LockScreenMessageIslandView");
        if (islandCls != null) {
            try {
                Method isGlassM = islandCls.getDeclaredMethod("isGlassEnabled");
                methodHooker.hookMethod(isGlassM, chain -> {
                    if (chain.getThisObject() instanceof View v) trackedLockIslands.add(v);
                    if (disableLockLighting.getAsBoolean() || disableCardLighting.getAsBoolean()) {
                        return Boolean.FALSE;
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}
        }

        // 2. Keyguard bottom shortcut buttons (MZKeyguardBottomAreaView):
        Class<?> affordanceCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.stepos.systemui.affordance.MZKeyguardBottomAreaView");
        if (affordanceCls != null) {
            try {
                Method isAffGlassM = affordanceCls.getDeclaredMethod("isAffordanceGlassEnabled");
                methodHooker.hookMethod(isAffGlassM, chain -> {
                    if (disableLockLighting.getAsBoolean() || disableCardLighting.getAsBoolean()) {
                        return Boolean.FALSE;
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}
        }

        // 3. Control center Clear-All button & Swipe-Delete button:
        //    Keep circular hardware BackgroundBlurDrawable blur when StepAOS contour lighting is disabled.
        hookOverlayBlurRunnable("com.stepos.motionglass.ClearAllGlassHelper$apply$2");
        hookOverlayBlurRunnable("com.stepos.motionglass.SwipeDeleteGlassHelper$apply$2");

        // 4. Edit-mode footer capsule (QSPageFooter) & header edit chrome capsules:
        Class<?> pageFooterCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.stepos.systemui.controlcenter.qs.QSPageFooter");
        if (pageFooterCls != null) {
            try {
                Method applyCap = pageFooterCls.getDeclaredMethod("applyCapsuleGlass", View.class);
                methodHooker.hookMethod(applyCap, chain -> {
                    View target = (View) chain.getArg(0);
                    if (target != null) trackedOverlayBlurViews.add(target);
                    if (disableCardLighting.getAsBoolean() && target != null && applyHardwareBlur(target)) {
                        return null;
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}
        }
    }

    private void installStatusBarHaloFix() {
        // Remove the fuzzy proximity blur halo above/behind the top status bar icon cluster
        // injected by KeyguardStatusBarViewController / KeyguardStatusBarBlurMotionKit.
        Class<?> npvcCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.android.systemui.shade.NotificationPanelViewController");
        if (npvcCls != null && deoptimizer != null) {
            try {
                Method m = npvcCls.getDeclaredMethod("updateKeyguardStatusBarProximity");
                deoptimizer.accept(m);
            } catch (Throwable ignored) {}
        }
        Class<?> kgSbCtrlCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.android.systemui.statusbar.phone.KeyguardStatusBarViewController");
        if (kgSbCtrlCls != null) {
            Field blurLayerF = null;
            try { blurLayerF = StepOsCompat.declaredField(kgSbCtrlCls, "mProximityBlurLayer", null); }
            catch (ReflectiveOperationException ignored) {}
            final Field fBlurLayer = blurLayerF;
            try {
                Method setBlurM = kgSbCtrlCls.getDeclaredMethod("setStatusBarBlurEnabled", boolean.class);
                methodHooker.hookMethod(setBlurM, chain -> {
                    Object res = chain.proceed(new Object[]{Boolean.FALSE});
                    if (fBlurLayer != null) {
                        try {
                            Object layer = fBlurLayer.get(chain.getThisObject());
                            if (layer instanceof View v && v.getVisibility() != View.GONE) {
                                v.setVisibility(View.GONE);
                            }
                        } catch (Throwable ignored) {}
                    }
                    return res;
                });
            } catch (NoSuchMethodException ignored) {}
        }
        Class<?> motionKitCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.stepos.systemui.keyguard.KeyguardStatusBarBlurMotionKit");
        if (motionKitCls != null) {
            for (Method m : motionKitCls.getDeclaredMethods()) {
                if (!"apply".equals(m.getName())) continue;
                methodHooker.hookMethod(m, chain -> {
                    if (!chain.getArgs().isEmpty() && chain.getArg(0) instanceof View v) {
                        v.setVisibility(View.GONE);
                    }
                    return null;
                });
            }
        }
    }

    private void installPowerAndRecordCompatHooks() {
        // 1. BatterySaverTile & BatteryControllerImpl compatibility when running StepAOS SystemUI
        //    on a Flyme 12 base (where com.meizu.pps / com.meizu.battery provide power saving
        //    instead of com.stepos.battery). Real StepAOS ROMs keep their native receivers untouched.
        Class<?> batteryCtrlCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.android.systemui.statusbar.policy.BatteryControllerImpl");
        if (batteryCtrlCls != null) {
            try {
                Class<?> expandableCls = StepOsCompat.tryLoadClass(hostLoader,
                        "com.android.systemui.animation.Expandable");
                Method setPowerSaveModeM = expandableCls != null
                        ? batteryCtrlCls.getDeclaredMethod("setPowerSaveMode", boolean.class, expandableCls)
                        : null;
                if (setPowerSaveModeM != null) {
                    Field ctxF = StepOsCompat.declaredField(batteryCtrlCls, "mContext", null);
                    Field pmF = null;
                    try { pmF = StepOsCompat.declaredField(batteryCtrlCls, "mPowerManager", null); }
                    catch (ReflectiveOperationException ignored) {}
                    Field expF = null;
                    try { expF = StepOsCompat.declaredField(batteryCtrlCls, "mPowerSaverStartExpandable", null); }
                    catch (ReflectiveOperationException ignored) {}
                    final Field fPm = pmF;
                    final Field fExp = expF;
                    methodHooker.hookMethod(setPowerSaveModeM, chain -> {
                        Object self = chain.getThisObject();
                        Context ctx = ctxF != null ? (Context) ctxF.get(self) : null;
                        if (ctx == null) return chain.proceed();
                        PackageManager pm = ctx.getPackageManager();
                        Intent stepOsProbe = new Intent("com.stepos.power.user.enter.pm");
                        stepOsProbe.setComponent(new ComponentName(
                                "com.stepos.battery",
                                "com.stepos.battery.batterysaver.BatterySaverController$TriggerModeReceiver"));
                        List<?> stepOsReceivers = pm.queryBroadcastReceivers(stepOsProbe, 0);
                        if (stepOsReceivers != null && !stepOsReceivers.isEmpty()) {
                            return chain.proceed();
                        }
                        boolean enable = Boolean.TRUE.equals(chain.getArg(0));
                        Object expandable = chain.getArg(1);
                        if (enable && fExp != null) {
                            try {
                                Object ref = fExp.get(self);
                                if (ref instanceof AtomicReference<?>) {
                                    @SuppressWarnings("unchecked")
                                    AtomicReference<Object> ar = (AtomicReference<Object>) ref;
                                    ar.set(new WeakReference<>(expandable));
                                }
                            } catch (Throwable ignored) {}
                        }
                        Intent meizuIntent = new Intent(enable
                                ? "com.meizu.power.user.enter.pm"
                                : "com.meizu.power.user.out.pm");
                        if (enable) {
                            meizuIntent.putExtra("in_mode", 2);
                            meizuIntent.putExtra("source", ctx.getPackageName());
                        }
                        meizuIntent.setComponent(new ComponentName(
                                "com.meizu.pps",
                                "com.meizu.battery.batterysaver.BatterySaverController$TriggerModeReceiver"));
                        List<?> meizuReceivers = pm.queryBroadcastReceivers(meizuIntent, 0);
                        if (meizuReceivers != null && !meizuReceivers.isEmpty()) {
                            ctx.sendBroadcast(meizuIntent);
                            return null;
                        }
                        if (fPm != null) {
                            try {
                                Object powerMgr = fPm.get(self);
                                if (powerMgr instanceof PowerManager powerManager) {
                                    Method setEnabled = PowerManager.class.getMethod("setPowerSaveModeEnabled", boolean.class);
                                    setEnabled.invoke(powerManager, enable);
                                    return null;
                                }
                            } catch (Throwable ignored) {}
                        }
                        return chain.proceed();
                    });
                }
            } catch (Throwable error) {
                log.accept("Cannot install StepAOS BatteryControllerImpl compatibility hook", error);
            }
        }

        Class<?> batteryTileCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.android.systemui.qs.tiles.BatterySaverTile");
        if (batteryTileCls != null) {
            try {
                Method longClickM = batteryTileCls.getDeclaredMethod("getLongClickIntent");
                Field tileCtxF = null;
                try { tileCtxF = StepOsCompat.declaredField(batteryTileCls, "mContext", null); }
                catch (ReflectiveOperationException ignored) {}
                final Field fTileCtx = tileCtxF;
                methodHooker.hookMethod(longClickM, chain -> {
                    Object res = chain.proceed();
                    if (!(res instanceof Intent intent)) return res;
                    if (!"com.stepos.power.PowerLowNotification".equals(intent.getAction())) return res;
                    Context ctx = fTileCtx != null ? (Context) fTileCtx.get(chain.getThisObject()) : null;
                    if (ctx == null) return res;
                    PackageManager pm = ctx.getPackageManager();
                    if (pm.resolveActivity(intent, 0) != null) return res;
                    Intent fallback = new Intent("com.meizu.power.PowerLowNotification");
                    if (pm.resolveActivity(fallback, 0) != null) return fallback;
                    return res;
                });
            } catch (Throwable error) {
                log.accept("Cannot install StepAOS BatterySaverTile long-click compatibility hook", error);
            }
        }

        // 2. ScreenRecordTile & RecordingController compatibility:
        //    StepAOS SystemUI observes Settings.Secure "stepos_screenrecord_on", whereas ported
        //    ScreenRecordService writes "mz_screenrecord_on". Bridge both so tile state and
        //    tap-to-stop remain synchronized.
        Class<?> recCtrlCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.android.systemui.screenrecord.RecordingController");
        if (recCtrlCls != null) {
            try {
                Method isRecQsM = recCtrlCls.getDeclaredMethod("isRecordingForQS");
                Field userCtxProviderF = StepOsCompat.declaredField(recCtrlCls, "mUserContextProvider", null);
                Field isRecordingF = StepOsCompat.declaredField(recCtrlCls, "mIsRecording", null);
                Method isServiceWorkM = recCtrlCls.getDeclaredMethod("isServiceWork", Context.class, String.class);
                isServiceWorkM.setAccessible(true);
                methodHooker.hookMethod(isRecQsM, chain -> {
                    Object res = chain.proceed();
                    if (Boolean.TRUE.equals(res)) return res;
                    Object self = chain.getThisObject();
                    try {
                        Object provider = userCtxProviderF.get(self);
                        if (provider == null) return res;
                        Context userCtx = (Context) provider.getClass().getMethod("getUserContext").invoke(provider);
                        if (userCtx == null) return res;
                        ContentResolver cr = userCtx.getContentResolver();
                        if (Settings.Secure.getInt(cr, "mz_screenrecord_on", 0) == 1) {
                            boolean running = Boolean.TRUE.equals(isServiceWorkM.invoke(
                                    self, userCtx, "com.stepos.systemuiex.screenrecord.ScreenRecordService"));
                            if (running) {
                                isRecordingF.setBoolean(self, true);
                                return Boolean.TRUE;
                            }
                            try { Settings.Secure.putInt(cr, "mz_screenrecord_on", 0); } catch (Throwable ignored) {}
                        }
                    } catch (Throwable ignored) {}
                    return res;
                });
            } catch (Throwable error) {
                log.accept("Cannot install StepAOS RecordingController state compatibility hook", error);
            }
        }

        Class<?> srTileCls = StepOsCompat.tryLoadClass(hostLoader,
                "com.android.systemui.qs.tiles.ScreenRecordTile");
        if (srTileCls != null) {
            try {
                Method regObsM = srTileCls.getDeclaredMethod("registerContentObserver");
                Field tileCtxF = StepOsCompat.declaredField(srTileCls, "mContext", null);
                Field obsF = StepOsCompat.declaredField(srTileCls, "mContentObserver", null);
                methodHooker.hookMethod(regObsM, chain -> {
                    Object res = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        Context ctx = (Context) tileCtxF.get(self);
                        ContentObserver observer = (ContentObserver) obsF.get(self);
                        if (ctx != null && observer != null) {
                            ctx.getContentResolver().registerContentObserver(
                                    Settings.Secure.getUriFor("mz_screenrecord_on"), false, observer);
                        }
                    } catch (Throwable ignored) {}
                    return res;
                });
            } catch (Throwable error) {
                log.accept("Cannot install StepAOS ScreenRecordTile observer compatibility hook", error);
            }
        }
    }

    private void installNativeBackdropLayerDrawableHooks() {
        Class<?> bldCls = nativeBackdropDrawableClass;
        if (bldCls == null) return;
        Field textShapeF;
        try {
            textShapeF = StepOsCompat.declaredField(bldCls, "mTextShapeMode", null);
        } catch (NoSuchFieldException ignored) {
            return;
        }
        try {
            Field blurRadiusF = StepOsCompat.declaredField(bldCls, "mBlurRadius", null);
            Field colorF = StepOsCompat.declaredField(bldCls, "mColor", null);
            Field frostF = StepOsCompat.declaredField(bldCls, "mFrost", null);
            Field cgModeF = StepOsCompat.declaredField(bldCls, "mCgMode", null);
            Field blendTypesF = StepOsCompat.declaredField(bldCls, "mBlendTypes", null);
            Field blendColorsF = StepOsCompat.declaredField(bldCls, "mBlendColors", null);
            Field strokeEnabledF = StepOsCompat.declaredField(bldCls, "mStrokeEnabled", null);
            Field innerEnabledF = StepOsCompat.declaredField(bldCls, "mInnerShadowEnabled", null);
            Field refractEnabledF = StepOsCompat.declaredField(bldCls, "mRefractEnabled", null);
            Field rTLF = StepOsCompat.declaredField(bldCls, "mCornerRadiusTL", null);
            Field rTRF = StepOsCompat.declaredField(bldCls, "mCornerRadiusTR", null);
            Field rBLF = StepOsCompat.declaredField(bldCls, "mCornerRadiusBL", null);
            Field rBRF = StepOsCompat.declaredField(bldCls, "mCornerRadiusBR", null);

            Method updateMaterialM = bldCls.getDeclaredMethod("updateMaterial");
            updateMaterialM.setAccessible(true);
            nativeBldUpdateMaterialMethod = updateMaterialM;

            Method updateCaptureM = bldCls.getDeclaredMethod("updateCaptureState");
            updateCaptureM.setAccessible(true);
            nativeBldUpdateCaptureStateMethod = updateCaptureM;

            Method needsBackdropM = bldCls.getDeclaredMethod("needsBackdrop");
            needsBackdropM.setAccessible(true);
            Method drawM = bldCls.getDeclaredMethod("draw", Canvas.class);

            if (deoptimizer != null) {
                for (Method m : bldCls.getDeclaredMethods()) {
                    String n = m.getName();
                    if ("draw".equals(n) || "updateMaterial".equals(n)
                            || "needsBackdrop".equals(n) || "updateCaptureState".equals(n)
                            || "setBlurRadius".equals(n) || "setColor".equals(n)
                            || "setGlassStroke".equals(n) || "setCornerRadius".equals(n)) {
                        try { deoptimizer.accept(m); } catch (Throwable ignored) {}
                    }
                }
            }

            methodHooker.hookMethod(needsBackdropM, chain -> {
                Object d = chain.getThisObject();
                if (d instanceof Drawable dr) {
                    trackedNativeBackdropDrawables.add(dr);
                    boolean isText = textShapeF.getInt(d) != 0;
                    if (!isText && resolveNativeQsCardHostTarget(dr) != null && useOverlayMode()) {
                        // In ViewOverlay mode, disable cross-window backdrop texture capture so
                        // draw() takes the transparent drawBackdropMaterial() contour-only path
                        // and never paints an opaque/frosted texture over tile icons & labels.
                        return Boolean.FALSE;
                    }
                }
                return chain.proceed();
            });

            methodHooker.hookMethod(updateMaterialM, chain -> {
                Object d = chain.getThisObject();
                if (!(d instanceof Drawable dr)) return chain.proceed();
                trackedNativeBackdropDrawables.add(dr);
                boolean isText = textShapeF.getInt(d) != 0;
                View qsTarget = !isText ? resolveNativeQsCardHostTarget(dr) : null;
                boolean stripLighting = isText
                        ? disableLockLighting.getAsBoolean()
                        : disableCardLighting.getAsBoolean();
                boolean stripFill = qsTarget != null && useOverlayMode();
                Rect bounds = dr.getBounds();
                int w = bounds != null ? bounds.width() : 0;
                int h = bounds != null ? bounds.height() : 0;
                boolean overrideRadii = qsTarget != null && cornerHooks != null && w > 0 && h > 0
                        && cornerHooks.isActive();
                if (!stripLighting && !stripFill && !overrideRadii) return chain.proceed();

                boolean origS = strokeEnabledF.getBoolean(d);
                boolean origI = innerEnabledF.getBoolean(d);
                boolean origR = refractEnabledF.getBoolean(d);
                int origBlur = blurRadiusF.getInt(d);
                int origColor = colorF.getInt(d);
                float origFrost = frostF.getFloat(d);
                int origCg = cgModeF.getInt(d);
                Object origBlendTypes = blendTypesF.get(d);
                Object origBlendColors = blendColorsF.get(d);
                float origTL = rTLF.getFloat(d);
                float origTR = rTRF.getFloat(d);
                float origBL = rBLF.getFloat(d);
                float origBR = rBRF.getFloat(d);

                if (stripLighting) {
                    strokeEnabledF.setBoolean(d, false);
                    innerEnabledF.setBoolean(d, false);
                    refractEnabledF.setBoolean(d, false);
                }
                if (stripFill) {
                    blurRadiusF.setInt(d, 0);
                    colorF.setInt(d, 0);
                    frostF.setFloat(d, 0f);
                    cgModeF.setInt(d, 0);
                    blendTypesF.set(d, null);
                    blendColorsF.set(d, null);
                }
                if (overrideRadii) {
                    float r = cornerHooks.radius(qsTarget, w, h);
                    rTLF.setFloat(d, r);
                    rTRF.setFloat(d, r);
                    rBLF.setFloat(d, r);
                    rBRF.setFloat(d, r);
                }
                try {
                    return chain.proceed();
                } finally {
                    strokeEnabledF.setBoolean(d, origS);
                    innerEnabledF.setBoolean(d, origI);
                    refractEnabledF.setBoolean(d, origR);
                    blurRadiusF.setInt(d, origBlur);
                    colorF.setInt(d, origColor);
                    frostF.setFloat(d, origFrost);
                    cgModeF.setInt(d, origCg);
                    blendTypesF.set(d, origBlendTypes);
                    blendColorsF.set(d, origBlendColors);
                    if (overrideRadii) {
                        rTLF.setFloat(d, origTL);
                        rTRF.setFloat(d, origTR);
                        rBLF.setFloat(d, origBL);
                        rBRF.setFloat(d, origBR);
                    }
                }
            });

            methodHooker.hookMethod(drawM, chain -> {
                Object d = chain.getThisObject();
                if (!(d instanceof Drawable dr)) return chain.proceed();
                trackedNativeBackdropDrawables.add(dr);
                boolean isText = textShapeF.getInt(d) != 0;
                View qsTarget = !isText ? resolveNativeQsCardHostTarget(dr) : null;
                boolean stripFill = qsTarget != null && useOverlayMode();
                if (stripFill && disableCardLighting.getAsBoolean()) {
                    return null;
                }
                Canvas canvas = chain.getArg(0) instanceof Canvas c ? c : null;
                View host = resolveNativeHostView(dr);
                int saved = -1;
                if (!isText && canvas != null && host != null
                        && unifiedTileViewClass != null && unifiedTileViewClass.isInstance(host)) {
                    Matrix totalMatrix = animMatrixScratch.get();
                    totalMatrix.reset();
                    float effAlpha = computeInnerTileTransform(host, totalMatrix);
                    if (effAlpha <= 0.001f) return null;
                    boolean hasMatrix = !totalMatrix.isIdentity();
                    boolean hasAlpha = effAlpha < 0.999f;
                    if (hasMatrix || hasAlpha) {
                        saved = canvas.save();
                        if (hasMatrix) canvas.concat(totalMatrix);
                        if (hasAlpha) {
                            Rect b = dr.getBounds();
                            int alphaByte = Math.max(0, Math.min(255, Math.round(effAlpha * 255f)));
                            if (b != null && !b.isEmpty()) {
                                canvas.saveLayerAlpha(b.left, b.top, b.right, b.bottom, alphaByte);
                            } else {
                                canvas.saveLayerAlpha(0f, 0f, host.getWidth(), host.getHeight(), alphaByte);
                            }
                        }
                    }
                }
                int origColor = 0;
                if (stripFill) {
                    origColor = colorF.getInt(d);
                    colorF.setInt(d, 0);
                }
                try {
                    return chain.proceed();
                } finally {
                    if (stripFill) colorF.setInt(d, origColor);
                    if (saved >= 0 && canvas != null) canvas.restoreToCount(saved);
                }
            });

            log.accept("StepAOS native BackdropLayerDrawable hooks registered", null);
        } catch (Throwable error) {
            log.accept("Cannot install native StepAOS BackdropLayerDrawable hooks", error);
        }
    }

    private View resolveNativeHostView(Drawable dr) {
        if (dr == null) return null;
        WeakReference<View> ref = nativeHostByDrawable.get(dr);
        if (ref != null) {
            View v = ref.get();
            if (v != null) return v;
        }
        Drawable.Callback cb = dr.getCallback();
        return cb instanceof View v ? v : null;
    }

    private View resolveNativeQsCardHostTarget(Drawable dr) {
        View host = resolveNativeHostView(dr);
        if (host == null) return null;
        if (splitNetworkRows.contains(host)) return host;
        return findQsCardTarget(host, qsTileViewClass, qsMediaViewClass, brightnessSliderClass, connectivityCardClass);
    }

    private void refreshNativeBackdropDrawable(Drawable dr) {
        if (dr == null || nativeBackdropDrawableClass == null || !nativeBackdropDrawableClass.isInstance(dr)) return;
        try {
            if (nativeBldUpdateCaptureStateMethod != null) nativeBldUpdateCaptureStateMethod.invoke(dr);
            if (nativeBldUpdateMaterialMethod != null) nativeBldUpdateMaterialMethod.invoke(dr);
            dr.invalidateSelf();
        } catch (Throwable ignored) {}
    }

    private View resolveCompatHostView(Object compatDrawable) {
        if (compatDrawable == null || compatHostViewField == null) return null;
        try {
            Object ref = compatHostViewField.get(compatDrawable);
            if (ref instanceof WeakReference<?> weak && weak.get() instanceof View v) return v;
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Computes composite alpha and local-space Matrix from inner animated content children
     * of a UnifiedQSTileView (where SecondaryExpansionHooks / RowRevealHooks animate the inner
     * tile while keeping the outer UnifiedQSTileView at alpha=1, scale=1).
     */
    private float computeInnerTileTransform(View unifiedHost, Matrix outMatrix) {
        float effAlpha = 1f;
        View container = null;
        if (unifiedContentContainerField != null) {
            try {
                Object c = unifiedContentContainerField.get(unifiedHost);
                if (c instanceof View v && v != unifiedHost) container = v;
            } catch (Throwable ignored) {}
        }
        float ox = 0f, oy = 0f;
        View searchRoot = unifiedHost;
        if (container != null) {
            if (container.getVisibility() != View.VISIBLE) return 0f;
            effAlpha *= container.getAlpha();
            if (effAlpha <= 0.001f) return 0f;
            ox += container.getLeft();
            oy += container.getTop();
            appendNodeTransform(outMatrix, container, ox, oy);
            searchRoot = container;
        }
        View primary = findPrimaryInnerTile(searchRoot);
        if (primary != null && primary != unifiedHost && primary != container) {
            if (primary.getVisibility() != View.VISIBLE) return 0f;
            effAlpha *= primary.getAlpha();
            if (effAlpha <= 0.001f) return 0f;
            float px = ox + primary.getLeft();
            float py = oy + primary.getTop();
            for (View p = primary.getParent() instanceof View pv ? pv : null;
                 p != null && p != searchRoot && p != unifiedHost;
                 p = p.getParent() instanceof View pv ? pv : null) {
                px += p.getLeft();
                py += p.getTop();
            }
            appendNodeTransform(outMatrix, primary, px, py);
        }
        return effAlpha;
    }

    private void appendNodeTransform(Matrix total, View node, float offsetX, float offsetY) {
        Matrix nodeMatrix = node.getMatrix();
        if (nodeMatrix == null || nodeMatrix.isIdentity()) return;
        Matrix step = animStepMatrixScratch.get();
        step.setTranslate(-offsetX, -offsetY);
        step.postConcat(nodeMatrix);
        step.postTranslate(offsetX, offsetY);
        total.preConcat(step);
    }

    private View findPrimaryInnerTile(View parent) {
        if (!(parent instanceof ViewGroup group)) return null;
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (isQsCardView(child, qsTileViewClass, qsMediaViewClass, brightnessSliderClass, connectivityCardClass)) {
                return child;
            }
        }
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child instanceof ViewGroup nested) {
                View found = findPrimaryInnerTile(nested);
                if (found != null) return found;
            }
        }
        return count > 0 ? group.getChildAt(0) : null;
    }

    void invalidateAnimatedOverlayHosts() {
        for (View v : new ArrayList<>(overlayGlassByView.keySet())) {
            if (v != null && v.isAttachedToWindow() && v.isShown()
                    && (unifiedTileViewClass == null || unifiedTileViewClass.isInstance(v))) {
                v.invalidate();
            }
        }
        for (Drawable d : new ArrayList<>(trackedBackdropDrawables)) {
            View host = resolveCompatHostView(d);
            if (host != null && host.isAttachedToWindow() && host.isShown()
                    && unifiedTileViewClass != null && unifiedTileViewClass.isInstance(host)) {
                host.invalidate();
            }
        }
    }

    private void hookOverlayBlurRunnable(String runnableClassName) {
        Class<?> cls = StepOsCompat.tryLoadClass(hostLoader, runnableClassName);
        if (cls == null) return;
        Field viewField = null;
        for (Field f : cls.getDeclaredFields()) {
            if (View.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                viewField = f;
                break;
            }
        }
        if (viewField == null) return;
        final Field targetField = viewField;
        try {
            Method runM = cls.getDeclaredMethod("run");
            methodHooker.hookMethod(runM, chain -> {
                View target = (View) targetField.get(chain.getThisObject());
                if (target != null) trackedOverlayBlurViews.add(target);
                if (disableCardLighting.getAsBoolean() && target != null && applyHardwareBlur(target)) {
                    return null;
                }
                return chain.proceed();
            });
        } catch (NoSuchMethodException ignored) {}
    }

    private boolean applyHardwareBlur(View view) {
        if (view == null || blurUtilsInstance == null || blurUtilsSet5 == null) return false;
        try {
            if (motionGlassRemove != null) {
                try { motionGlassRemove.invoke(null, view); } catch (Throwable ignored) {}
            }
            int w = view.getWidth();
            int h = view.getHeight();
            if (w <= 0 || h <= 0) {
                ViewGroup.LayoutParams lp = view.getLayoutParams();
                if (lp != null && lp.width > 0 && lp.height > 0) {
                    w = lp.width;
                    h = lp.height;
                }
            }
            float density = view.getResources().getDisplayMetrics().density;
            float radius = (w > 0 && h > 0) ? Math.min(w, h) / 2f : 24f * density;
            boolean night = (view.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            int tintColor = night ? 0x52282828 : 0x66F2F2F2;
            blurUtilsSet5.invoke(blurUtilsInstance, view, 60, radius, radius, tintColor);
            if (w <= 0 || h <= 0) {
                view.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                    @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                         int ol, int ot, int or, int ob) {
                        int nw = r - l, nh = b - t;
                        if (nw > 0 && nh > 0) {
                            v.removeOnLayoutChangeListener(this);
                            if (disableCardLighting.getAsBoolean()) {
                                float nr = Math.min(nw, nh) / 2f;
                                try {
                                    blurUtilsSet5.invoke(blurUtilsInstance, v, 60, nr, nr, tintColor);
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
                });
            }
            return true;
        } catch (Throwable error) {
            log.accept("Cannot apply hardware blur to StepAOS overlay widget", error);
            return false;
        }
    }

    private boolean isQsCardHostView(View host) {
        if (host == null) return false;
        if (splitNetworkRows.contains(host)) return true;
        return findQsCardTarget(host, qsTileViewClass, qsMediaViewClass, brightnessSliderClass, connectivityCardClass) != null;
    }

    private View resolveQsCardHostTarget(Object compatDrawable) {
        if (compatDrawable == null || compatHostViewField == null) return null;
        try {
            Object ref = compatHostViewField.get(compatDrawable);
            if (!(ref instanceof WeakReference<?> weak)) return null;
            Object host = weak.get();
            if (!(host instanceof View v)) return null;
            if (splitNetworkRows.contains(v)) return v;
            return findQsCardTarget(v, qsTileViewClass, qsMediaViewClass, brightnessSliderClass, connectivityCardClass);
        } catch (Throwable ignored) {}
        return null;
    }

    static View findQsCardTarget(View host, Class<?> qsTileCls, Class<?> qsMediaCls) {
        return findQsCardTarget(host, qsTileCls, qsMediaCls, null, null);
    }

    static View findQsCardTarget(View host, Class<?> qsTileCls, Class<?> qsMediaCls,
                                 Class<?> sliderCls, Class<?> connectivityCls) {
        if (host == null) return null;
        if (isQsCardView(host, qsTileCls, qsMediaCls, sliderCls, connectivityCls)) return host;
        View cur = host;
        for (int depth = 0; depth < 3; depth++) {
            android.view.ViewParent p = cur.getParent();
            if (!(p instanceof View pv)) break;
            if (isQsCardView(pv, qsTileCls, qsMediaCls, sliderCls, connectivityCls)) return pv;
            cur = pv;
        }
        return findQsCardDescendant(host, qsTileCls, qsMediaCls, sliderCls, connectivityCls, 3);
    }

    private static View findQsCardDescendant(View view, Class<?> qsTileCls, Class<?> qsMediaCls,
                                             Class<?> sliderCls, Class<?> connectivityCls, int maxDepth) {
        if (maxDepth <= 0 || !(view instanceof ViewGroup group)) return null;
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (isQsCardView(child, qsTileCls, qsMediaCls, sliderCls, connectivityCls)) return child;
        }
        for (int i = 0; i < count; i++) {
            View found = findQsCardDescendant(group.getChildAt(i), qsTileCls, qsMediaCls, sliderCls, connectivityCls, maxDepth - 1);
            if (found != null) return found;
        }
        return null;
    }

    private static boolean isQsCardView(View v, Class<?> qsTileCls, Class<?> qsMediaCls,
                                        Class<?> sliderCls, Class<?> connectivityCls) {
        if (v == null) return false;
        if (qsTileCls != null && qsTileCls.isInstance(v)) return true;
        if (qsMediaCls != null && qsMediaCls.isInstance(v)) return true;
        if (sliderCls != null && sliderCls.isInstance(v)) return true;
        if (connectivityCls != null && connectivityCls.isInstance(v)) return true;
        return false;
    }

    private static boolean isGlassTextDrawable(Object d, Field glassTextF, Field pathProviderF) {
        if (d == null) return false;
        try {
            if (glassTextF != null && glassTextF.getBoolean(d)) return true;
            if (pathProviderF != null && pathProviderF.get(d) != null) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    void syncLightingState() {
        boolean cardOff = disableCardLighting.getAsBoolean();
        boolean lockOff = disableLockLighting.getAsBoolean();
        if (nativeBackdropSetDisableLighting != null) {
            try {
                nativeBackdropSetDisableLighting.invoke(null, cardOff, lockOff);
            } catch (Throwable ignored) {}
        }
        for (Object holder : new ArrayList<>(trackedCwHolders)) {
            syncHolderPlacement(holder);
        }
        for (Map.Entry<View, Drawable> e : new ArrayList<>(overlayGlassByView.entrySet())) {
            View v = e.getKey();
            Drawable dr = e.getValue();
            if (v != null && dr != null) {
                int w = v.getWidth(), h = v.getHeight();
                if (w > 0 && h > 0) {
                    dr.setBounds(0, 0, w, h);
                }
                dr.setVisible(true, false);
                markCompatDirty(dr);
                dr.invalidateSelf();
                v.invalidate();
            }
        }
        for (Drawable d : new ArrayList<>(trackedBackdropDrawables)) {
            if (d == null) continue;
            try {
                if (compatMarkDirtyMethod != null) compatMarkDirtyMethod.invoke(d);
                d.invalidateSelf();
                if (compatHostViewField != null) {
                    Object ref = compatHostViewField.get(d);
                    if (ref instanceof WeakReference<?> w && w.get() instanceof View v) {
                        v.invalidate();
                    }
                }
            } catch (Throwable ignored) {}
        }
        for (Drawable d : new ArrayList<>(trackedNativeBackdropDrawables)) {
            if (d == null) continue;
            refreshNativeBackdropDrawable(d);
            View host = resolveNativeHostView(d);
            if (host != null) host.invalidate();
        }
        if (cardOff) {
            for (View v : new ArrayList<>(trackedOverlayBlurViews)) {
                if (v != null && v.isAttachedToWindow()) applyHardwareBlur(v);
            }
        }
        for (View island : new ArrayList<>(trackedLockIslands)) {
            if (island == null) continue;
            try {
                Method mBg = island.getClass().getDeclaredMethod("applyBlurBackground");
                mBg.setAccessible(true);
                mBg.invoke(island);
                Method mStack = island.getClass().getDeclaredMethod("applyBlurToStackLayer");
                mStack.setAccessible(true);
                mStack.invoke(island);
            } catch (Throwable ignored) {}
        }
    }

    void refresh() {
        syncLightingState();
    }
}
