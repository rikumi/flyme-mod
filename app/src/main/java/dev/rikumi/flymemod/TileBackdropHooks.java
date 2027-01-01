package dev.rikumi.flymemod;

import android.content.res.Configuration;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Matrix;
import android.graphics.Path;
import android.graphics.RenderNode;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Array;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.DoubleSupplier;

final class TileBackdropHooks {
    private static final String NETWORK = "com.flyme.systemui.qs.tileimpl.ConnectivityQSTileViewImpl";
    private static final String SLIDER_OWNER = "com.android.systemui.settings.brightness.BrightnessSliderView";
    static final String SHADER = """
            uniform shader sksl_layer;
            uniform shader sksl_background;
            uniform float sksl_left, sksl_top, sksl_right, sksl_bottom, sksl_alpha;
            uniform float smoothCorner;
            uniform float saturationAmount;
            uniform float brightnessBoost;
            uniform float cornerRadius;
            uniform float2 shapeSize;
            uniform float4 shapeClip;
            uniform float4 clipHole, clipHoleRadii;
            uniform float notificationShape;
            uniform float4 notificationCorners;
            uniform float4 corner0, corner1, corner2, corner3;
            float2 cubic(float2 a, float2 b, float2 c, float2 d, float t) {
                float s = 1.0 - t;
                return s*s*s*a + 3.0*s*s*t*b + 3.0*s*t*t*c + t*t*t*d;
            }
            float mask(float2 p) {
                float2 size = float2(sksl_right-sksl_left,sksl_bottom-sksl_top);
                float2 local = (p-float2(sksl_left,sksl_top))*shapeSize/size;
                if (local.x < shapeClip.x || local.y < shapeClip.y
                        || local.x >= shapeClip.z || local.y >= shapeClip.w) return 0.0;
                // QSContainerImpl clips OUT the notification area. Its two top
                // corners are rounded; the bottom corners remain square.
                if (local.x >= clipHole.x && local.x < clipHole.z
                        && local.y >= clipHole.y && local.y < clipHole.w) {
                    float2 r = min(clipHoleRadii.xy,(clipHole.zw-clipHole.xy)*0.5);
                    if (r.x <= 0.0 || r.y <= 0.0 || local.y >= clipHole.y+r.y
                            || (local.x >= clipHole.x+r.x && local.x <= clipHole.z-r.x)) return 0.0;
                    float2 center = float2(local.x < (clipHole.x+clipHole.z)*0.5
                            ? clipHole.x+r.x : clipHole.z-r.x,clipHole.y+r.y);
                    if (length((local-center)/r) <= 1.0) return 0.0;
                }
                float scale = min(size.x/shapeSize.x,size.y/shapeSize.y);
                float2 q = min(p-float2(sksl_left,sksl_top),float2(sksl_right,sksl_bottom)-p)*shapeSize/size;
                if (q.x < -0.5 || q.y < -0.5) return 0.0;
                if (smoothCorner < 0.5) {
                    float radius = notificationShape > 0.5
                            ? (local.x < shapeSize.x*0.5
                                ? (local.y < shapeSize.y*0.5 ? notificationCorners.x : notificationCorners.w)
                                : (local.y < shapeSize.y*0.5 ? notificationCorners.y : notificationCorners.z))
                            : cornerRadius;
                    radius = min(radius,min(shapeSize.x,shapeSize.y)*0.5);
                    float distance = radius > 0.0
                            ? radius - length(max(float2(radius)-q,float2(0.0))) : min(q.x,q.y);
                    return smoothstep(-0.5,0.5,distance*scale);
                }
                if (q.x >= corner3.x || q.y >= corner0.y)
                    return smoothstep(-0.5,0.5,min(q.x,q.y)*scale);
                if (q.x <= 0.0 || q.y <= 0.0) return 0.0;
                float2 a = corner0.xy, b = corner0.zw, c = corner1.xy, d = corner1.zw;
                if (q.x > d.x) { a = d; b = corner2.xy; c = corner2.zw; d = corner3.xy; }
                // The native curves are monotonic. The vertical-tangent segment starts
                // quadratically; seed it with sqrt(x), then use four bounded Newton steps.
                float x3 = -a.x + 3.0*b.x - 3.0*c.x + d.x;
                float x2 = 3.0*a.x - 6.0*b.x + 3.0*c.x;
                float x1 = 3.0*(b.x-a.x);
                float ratio = clamp((q.x-a.x)/(d.x-a.x),0.0,1.0);
                float t = x1 == 0.0 ? sqrt(ratio) : ratio;
                for (int i = 0; i < 4; i++) {
                    float error = ((x3*t+x2)*t+x1)*t+a.x-q.x;
                    float derivative = (3.0*x3*t+2.0*x2)*t+x1;
                    t = clamp(t-error/max(derivative,0.0001),0.0,1.0);
                }
                float s = 1.0-t;
                float2 tangent = 3.0*s*s*(b-a) + 6.0*s*t*(c-b) + 3.0*t*t*(d-c);
                float distance = (q.y-cubic(a,b,c,d,t).y) * tangent.x / max(length(tangent), 0.0001);
                return smoothstep(-0.5,0.5,distance*scale)
                        * smoothstep(-0.5,0.5,min(q.x,q.y)*scale);
            }
            half4 main(float2 p) {
                half4 layer = sksl_layer.eval(p);
                // Regions are composed recursively across the whole window. Avoid sampling
                // the backdrop or solving the corner curve where this tile cannot contribute.
                if (sksl_alpha <= 0.0 || layer.a >= 1.0) return layer;
                float coverage = mask(p)*sksl_alpha;
                if (coverage <= 0.0) return layer;
                half4 background = sksl_background.eval(p);
                half luminance = dot(background.rgb, half3(0.2126,0.7152,0.0722));
                half3 saturated = clamp(half3(luminance) + (background.rgb-half3(luminance))*(1.0+saturationAmount), 0.0, background.a);
                // Only dark mode boosts brightness; preserve premultiplied alpha.
                half3 brightened = min(saturated*(1.0+brightnessBoost), half3(background.a));
                half4 composed = layer + half4(brightened,background.a)*(1.0-layer.a);
                return mix(layer,composed,coverage);
            }
            """;
    // Media retains its rounded ancestor clips both standalone and in the shared batch.
    static final String MEDIA_SHADER = SHADER
            .replace("float mask(float2 p)", """
                    uniform float4 mediaClip0, mediaClip1, mediaClip2, mediaClip3;
                    uniform float4 mediaRadius0, mediaRadius1, mediaRadius2, mediaRadius3;
                    float mediaCoverage(float2 p, float4 box, float4 radius) {
                        if (box.z <= box.x || box.w <= box.y) return 1.0;
                        if (p.x < box.x || p.y < box.y || p.x >= box.z || p.y >= box.w) return 0.0;
                        float2 r = min(p.y < (box.y+box.w)*0.5 ? radius.xy : radius.zw, (box.zw-box.xy)*0.5);
                        if (r.x <= 0.0 || r.y <= 0.0) return 1.0;
                        float2 q = min(p-box.xy,box.zw-p);
                        return 1.0-smoothstep(0.99,1.01,length(max(r-q,float2(0.0))/r));
                    }
                    float mask(float2 p)
                    """)
            .replace("float coverage = mask(p)", """
                    float2 mediaLocal = (p-float2(sksl_left,sksl_top))*shapeSize/
                            float2(sksl_right-sksl_left,sksl_bottom-sksl_top);
                    float coverage = mask(p)*mediaCoverage(mediaLocal,mediaClip0,mediaRadius0)
                            *mediaCoverage(mediaLocal,mediaClip1,mediaRadius1)
                            *mediaCoverage(mediaLocal,mediaClip2,mediaRadius2)
                            *mediaCoverage(mediaLocal,mediaClip3,mediaRadius3)
                    """);
    private final Class<?> mediaClass, transitionClass, mediaContainerClass;
    private final Field mediaRadius, transitionBounds, mediaClipHeight, mediaContainerRadius, stackMediaPath, stackMediaRadii;
    private final Map<Object,Long> mediaEffects = new WeakHashMap<>();
    private final TileCornerHooks corners;
    private final BooleanSupplier tileColorEnabled, tileLiquidEnabled, enabled;
    private final BooleanSupplier notificationColorEnabled, notificationLiquidEnabled, notificationsEnabled;
    private final DoubleSupplier notificationSaturation;
    private final Class<?> notificationBackground;
    private final Field notificationDrawable, notificationRadii, notificationRadius, notificationAlpha,
            notificationClipTop, notificationClipBottom, notificationExpanding,
            notificationBottomRounded, notificationBottomClips;
    private final Method notificationActualWidth, notificationActualHeight, notificationAlignedRight;
    private final IntSupplier networkStyle;
    private final DoubleSupplier saturationAmount;
    private final BiConsumer<String, Throwable> log;
    private final Consumer<String> trace;
    private final Method createDrawable, setFloat, setFloat2, setFloat4;
    private final Field trackerNode;
    private final Class<?> regionArray;
    private final Field regionId, regionRect, regionAlpha;
    private volatile long shaderId;
    private final Set<Long> liveShaderIds = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean reportedRegions = new AtomicBoolean();
    private final Map<Object,Long> effects = new WeakHashMap<>();
    private final Method getRoot;
    private final Set<String> reportedTypes = new HashSet<>();
    private final Method createCurve, curvePoints;
    private final Object curveCompanion;
    private final Field tileBackground, customTileBackground, smoothRadius, smoothness;
    private final Class<?> smoothDrawable;
    private final Field smoothCornersEnabled, wifiContainer, bluetoothContainer;
    private final Class<?> qsContainer, mzQsContainer;
    private final Field fancyClipPath, fancyClipRadii;
    private final Class<?> notificationStack;
    private final Field stackClipping, stackClipLeft, stackClipTop, stackClipRight, stackClipBottom;
    private final Class<?> notificationOutline;
    private final Method rowNeedsClip, rowCustomClip, rowClip;
    private static final Map<Long, float[]> CURVE_CACHE = new ConcurrentHashMap<>();
    private final Map<View, WeakReference<State>> states = new WeakHashMap<>();
    private boolean prewarmAttachScheduled;
    private boolean detailShowing;
    private final TileBackdropBatch batchCompositor;
    private volatile boolean batchFailed;

    TileBackdropHooks(ClassLoader loader, BooleanSupplier tileColorEnabled, BooleanSupplier tileLiquidEnabled,
                      DoubleSupplier saturationAmount, BooleanSupplier notificationColorEnabled,
                      BooleanSupplier notificationLiquidEnabled, DoubleSupplier notificationSaturation,
                      IntSupplier networkStyle, TileCornerHooks corners, BiConsumer<String, Throwable> log,
                      Consumer<String> trace)
            throws ReflectiveOperationException {
        this.tileColorEnabled = tileColorEnabled; this.tileLiquidEnabled = tileLiquidEnabled;
        this.enabled = () -> tileColorEnabled.getAsBoolean() || tileLiquidEnabled.getAsBoolean();
        this.log = log; this.trace = trace;
        this.networkStyle = networkStyle; this.corners = corners;
        this.saturationAmount = saturationAmount;
        this.notificationColorEnabled = notificationColorEnabled; this.notificationLiquidEnabled = notificationLiquidEnabled;
        this.notificationsEnabled = () -> notificationColorEnabled.getAsBoolean() || notificationLiquidEnabled.getAsBoolean();
        this.notificationSaturation = notificationSaturation;
        mediaClass=loader.loadClass("com.flyme.systemui.media.controls.ui.view.MediaCarouseTransitionLayout");
        mediaRadius=mediaClass.getField("mClipCornerRadius");
        transitionClass=loader.loadClass("com.android.systemui.util.animation.TransitionLayout");
        transitionBounds=transitionClass.getField("boundsRect");
        mediaContainerClass=loader.loadClass("com.android.systemui.statusbar.notification.stack.MediaContainerView");
        mediaClipHeight=mediaContainerClass.getField("clipHeight");
        mediaContainerRadius=mediaContainerClass.getField("cornerRadius");
        notificationBackground=loader.loadClass("com.android.systemui.statusbar.notification.row.NotificationBackgroundView");
        notificationDrawable=notificationBackground.getField("mBackground");
        notificationRadii=notificationBackground.getField("mCornerRadii");
        notificationRadius=notificationBackground.getField("mClipCornerRadius");
        notificationAlpha=notificationBackground.getField("mDrawableAlpha");
        notificationClipTop=notificationBackground.getField("mClipTopAmount");
        notificationClipBottom=notificationBackground.getField("mClipBottomAmount");
        notificationExpanding=notificationBackground.getField("mExpandAnimationRunning");
        notificationBottomRounded=notificationBackground.getField("mBottomIsRounded");
        notificationBottomClips=notificationBackground.getField("mBottomAmountClips");
        notificationAlignedRight=notificationBackground.getMethod("isAlignedToRight");
        notificationActualWidth=notificationBackground.getDeclaredMethod("getActualWidth");
        notificationActualWidth.setAccessible(true);
        notificationActualHeight=notificationBackground.getDeclaredMethod("getActualHeight");
        notificationActualHeight.setAccessible(true);
        qsContainer = loader.loadClass("com.android.systemui.qs.QSContainerImpl");
        mzQsContainer = loader.loadClass("com.flyme.systemui.controlcenter.phone.MzQSContainerImpl");
        fancyClipPath = qsContainer.getField("mFancyClippingPath");
        fancyClipRadii = qsContainer.getField("mFancyClippingRadii");
        notificationStack=loader.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
        stackMediaPath=notificationStack.getField("mRoundedClipPath");
        stackMediaRadii=notificationStack.getField("mRoundedClipCornerRadii");
        stackClipping=notificationStack.getField("mShouldUseRoundedRectClipping");
        stackClipLeft=notificationStack.getField("mRoundedRectClippingLeft");
        stackClipTop=notificationStack.getField("mRoundedRectClippingTop");
        stackClipRight=notificationStack.getField("mRoundedRectClippingRight");
        stackClipBottom=notificationStack.getField("mRoundedRectClippingBottom");
        notificationOutline=loader.loadClass("com.android.systemui.statusbar.notification.row.ExpandableOutlineView");
        rowNeedsClip=notificationOutline.getMethod("childNeedsClipping",View.class);
        rowCustomClip=notificationOutline.getMethod("getCustomClipPath",View.class);
        rowClip=notificationOutline.getMethod("getClipPath",boolean.class);
        // Shader validation/registration is deferred to the idle warmup worker.
        getRoot = View.class.getDeclaredMethod("getViewRootImpl"); getRoot.setAccessible(true);
        Class<?> rootType = loader.loadClass("android.view.ViewRootImpl");
        createDrawable = rootType.getMethod("createFlymeEffectDrawable", long.class);
        Class<?> drawableType = loader.loadClass("com.android.internal.graphics.drawable.FlymeEffectDrawable");
        setFloat = drawableType.getMethod("setFloatUniform", String.class, float.class);
        setFloat2 = drawableType.getMethod("setFloat2Uniform", String.class, float.class, float.class);
        setFloat4 = drawableType.getMethod("setFloat4Uniform", String.class, float.class, float.class, float.class, float.class);
        trackerNode = drawableType.getDeclaredField("mRenderNode"); trackerNode.setAccessible(true);
        Class<?> region = loader.loadClass("com.android.internal.graphics.drawable.FlymeEffectDrawable$FlymeEffectRegion");
        regionArray = Array.newInstance(region,0).getClass();
        regionId = region.getField("flymeEffectId"); regionRect = region.getField("rect"); regionAlpha = region.getField("alpha");
        Class<?> smooth = StepOsCompat.tryLoadClass(loader, "com.android.systemui.qs.CustomSmoothCornerDrawable");
        smoothDrawable = smooth;
        if (smooth != null) {
            smoothRadius = smooth.getField("radius");
            smoothness = smooth.getField("smoothness");
        } else {
            smoothRadius = null;
            smoothness = null;
        }
        tileBackground = loader.loadClass("com.android.systemui.qs.tileimpl.QSTileViewImpl").getField("backgroundDrawable");
        customTileBackground = loader.loadClass("com.flyme.systemui.qs.tileimpl.FlymeCustomQSTileView").getField("backgroundDrawable");
        Class<?> curve = loader.loadClass("com.meizu.common.util.SmoothCornerPathGenerator$BezierCurve");
        curveCompanion = curve.getField("Companion").get(null);
        createCurve = curveCompanion.getClass().getMethod("create", float.class, float.class);
        curvePoints = curve.getMethod("getPoints");
        smoothCornersEnabled = loader.loadClass("com.flyme.systemui.utils.SystemUICommonUtils")
                .getField("isEnableSmoothRoundCorner");
        Class<?> network = loader.loadClass(NETWORK);
        wifiContainer = network.getField("wifiContainer");
        bluetoothContainer = network.getField("bluetoothContainer");
        TileBackdropBatch batch = null;
        try { batch = new TileBackdropBatch(loader,liveShaderIds,trace,log); }
        catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot resolve batched live tile backdrop",error);
        }
        batchCompositor = batch;
        if (batch != null) {
            batch.setRefresh(this::refresh);
            batch.setRequested(() -> enabled.getAsBoolean() || notificationsEnabled.getAsBoolean());
        }
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ReflectiveOperationException {
        if (batchCompositor != null) batchCompositor.install(installer);
        ShadeMotionBudget.addSettledListener(this::refresh);
        for(String host:new String[]{"com.android.systemui.qs.QSTileHost","com.android.systemui.qs.QSHostAdapter"}) {
            notificationBackground.getClassLoader().loadClass(host).getDeclaredMethod("setShowingDetail",boolean.class);
            installer.hook(host,"setShowingDetail",chain->{
                detailShowing=(Boolean)chain.getArg(0);
                refresh();
                return chain.proceed();
            },boolean.class);
        }
        installPositionUpdateOptimization(installer);
        try {
            new BackdropSnapshotCache().install(trackerNode.getDeclaringClass().getClassLoader(),
                    liveShaderIds, batchCompositor != null ? batchCompositor::bindRegion : null,
                    installer, deoptimize, log);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot install backdrop snapshot cache", error);
        }
        for(String method:new String[]{"setBackground","onAttachedToWindow"}) {
            mediaClass.getDeclaredMethod(method);
            installer.hook(mediaClass.getName(),method,chain->{
                Object result=chain.proceed();observe((View)chain.getThisObject());return result;
            });
        }
        transitionClass.getDeclaredMethod("applyCurrentState");
        installer.hook(transitionClass.getName(),"applyCurrentState",chain->{
            Object result=chain.proceed();
            if(mediaClass.isInstance(chain.getThisObject()))observe((View)chain.getThisObject());
            return result;
        });
        notificationBackground.getDeclaredMethod("onAttachedToWindow");
        notificationBackground.getDeclaredMethod("setCustomBackground",Drawable.class);
        notificationBackground.getDeclaredMethod("setActualHeight",int.class);
        installer.hook(notificationBackground.getName(), "onAttachedToWindow", chain -> {
            Object result=chain.proceed(); observe((View)chain.getThisObject()); return result;
        });
        installer.hook(notificationBackground.getName(), "setCustomBackground", chain -> {
            Object result=chain.proceed(); observe((View)chain.getThisObject()); return result;
        },Drawable.class);
        installer.hook(notificationBackground.getName(), "setActualHeight", chain -> {
            Object result=chain.proceed(); observe((View)chain.getThisObject()); return result;
        },int.class);
        installer.hook(SLIDER_OWNER, "initBrightnessViewComponents", chain -> {
            Object result = chain.proceed();
            observe((View) chain.getThisObject());
            return result;
        });
        for (String method : new String[]{"setupLayout", "updateResources"})
            installer.hook(NETWORK, method, chain -> {
                Object result = chain.proceed();
                observeNetworkRows((View) chain.getThisObject());
                return result;
            });
        installer.hook("android.view.ViewRootImpl", "dispatchFlymeEffectRegions", chain -> {
            Object[] original = (Object[])chain.getArg(0);
            Object[] composed = original;
            if (batchCompositor != null && !batchFailed) {
                try { composed = batchCompositor.compose(chain.getThisObject(), original); }
                catch (ReflectiveOperationException | RuntimeException error) {
                    batchFailed = true;
                    log.accept("Cannot batch live tile backdrop regions",error);
                }
            }
            if (batchFailed && batchCompositor != null) composed = batchCompositor.withoutOwned(original);
            Object result = composed == original ? chain.proceed()
                    : chain.proceed(new Object[]{composed,chain.getArg(1)});
            if (reportedRegions.get() || shaderId == 0) return result;
            Object[] regions = (Object[]) chain.getArg(0);
            int count = 0; Object sample = null;
            for (Object region : regions) {
                if (regionId.getLong(region) == shaderId) { count++; sample = region; }
            }
            if (sample != null && reportedRegions.compareAndSet(false,true))
                trace.accept("Live tile backdrop compositor regions: count=" + count + ", bounds="
                        + regionRect.get(sample) + ", alpha=" + regionAlpha.getFloat(sample));
            return result;
        }, regionArray, long.class);
    }

    private void installPositionUpdateOptimization(SignalHooks.Installer installer) {
        try {
            Class<?> drawable = trackerNode.getDeclaringClass();
            ClassLoader loader = drawable.getClassLoader();
            Class<?> listener = Class.forName(drawable.getName()+"$1", false, loader);
            Field owner = null;
            for (Field field : listener.getDeclaredFields()) {
                if (field.getType() == drawable) { owner = field; break; }
            }
            if (owner == null) throw new NoSuchFieldException("Flyme effect position listener owner");
            owner.setAccessible(true);
            Field effectId = drawable.getDeclaredField("mFlymeEffectId"); effectId.setAccessible(true);
            Field rectangle = drawable.getDeclaredField("mRect"); rectangle.setAccessible(true);
            Field aggregator = drawable.getDeclaredField("mAggregator"); aggregator.setAccessible(true);
            Method queue = aggregator.getType().getDeclaredMethod("onRenderNodePositionChanged", long.class, Runnable.class);
            queue.setAccessible(true);
            listener.getDeclaredMethod("positionChanged", long.class, int.class, int.class, int.class, int.class);
            listener.getDeclaredMethod("positionLost", long.class);
            final Field listenerOwner = owner;
            installer.hook(listener.getName(), "positionChanged", chain -> {
                Object target = listenerOwner.get(chain.getThisObject());
                if (!liveShaderIds.contains(effectId.getLong(target))) return chain.proceed();
                Rect rect = (Rect) rectangle.get(target);
                int left=(Integer)chain.getArg(1), top=(Integer)chain.getArg(2);
                int right=(Integer)chain.getArg(3), bottom=(Integer)chain.getArg(4);

                queue.invoke(aggregator.get(target), (Long)chain.getArg(0), (Runnable)()->rect.set(left,top,right,bottom));
                return null;
            }, long.class, int.class, int.class, int.class, int.class);
            installer.hook(listener.getName(), "positionLost", chain -> {
                Object target = listenerOwner.get(chain.getThisObject());
                if (!liveShaderIds.contains(effectId.getLong(target))) return chain.proceed();
                Rect rect = (Rect) rectangle.get(target);
                queue.invoke(aggregator.get(target), (Long)chain.getArg(0), (Runnable)rect::setEmpty);
                return null;
            }, long.class);
            trace.accept("Live tile backdrop position optimization installed: RT-only, no UI redraw or uniform snapshot rebuild");
        } catch (ReflectiveOperationException | RuntimeException error) {
            // Other framework revisions keep the native pipeline and the live color effect.
            log.accept("Cannot optimize live backdrop position updates", error);
        }
    }

    void observe(View view) {
        if (view == null) return;
        if (view.getClass().getName().equals("com.android.systemui.settings.brightness.ToggleSeekBar")) {
            for (android.view.ViewParent parent = view.getParent(); parent instanceof View ancestor;
                 parent = ancestor.getParent()) {
                if (ancestor.getClass().getName().equals(SLIDER_OWNER)) { observe(ancestor); return; }
            }
            return; // The owner is bound after inflation; its outline clips the complete slider.
        }
        int role = StepOsCompat.matchesClass(view, NETWORK) ? 1 : 0;
        observe(view, role);
        if (role == 1) observeNetworkRows(view);
    }

    private void observeNetworkRows(View card) {
        try {
            observe((View) wifiContainer.get(card), 2);
            observe((View) bluetoothContainer.get(card), 2);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot bind separate network backdrop shapes", error);
        }
    }

    void observeDialog(View view) { observe(view, 3); }

    private void observe(View view, int networkRole) {
        if (view != null && corners != null && networkRole != 3 && !mediaClass.isInstance(view) && !notificationBackground.isInstance(view)) corners.observe(view, networkRole);
        if (view == null) return;
        WeakReference<State> reference=states.get(view);
        State existing=reference==null?null:reference.get();
        if (existing!=null) {
            if (notificationBackground.isInstance(view) || mediaClass.isInstance(view)) existing.update();
            return;
        }
        State state = new State(view, networkRole);
        states.put(view, new WeakReference<>(state));
        view.addOnAttachStateChangeListener(state);
        if (notificationBackground.isInstance(view) || mediaClass.isInstance(view)) view.addOnLayoutChangeListener(state);
        if (view.isAttachedToWindow()) state.onViewAttachedToWindow(view);
    }

    void observePanel(View panel) {
        try {
            for (String name : new String[]{"mConnectivityTilesWrapper", "mBrightnessSlider", "mVolumeSlider"})
                if (name.equals("mConnectivityTilesWrapper"))
                    observe((View) panel.getClass().getField(name).get(panel), 1);
                else observe((View) panel.getClass().getField(name).get(panel));
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot find live tile backdrop surfaces", error);
        }
    }

    private void observeWarmup(View view) {
        if (batchCompositor == null || !(enabled.getAsBoolean() || notificationsEnabled.getAsBoolean())) return;
        try {
            Object root = getRoot.invoke(view);
            if (root != null) batchCompositor.observe(root, view.getRootView());
        } catch (ReflectiveOperationException error) { log.accept("Cannot schedule idle backdrop warmup", error); }
    }

    void refresh() {
        if (batchCompositor != null) {
            batchCompositor.settingsChanged(java.util.Arrays.asList(tileColorEnabled.getAsBoolean(),
                    tileLiquidEnabled.getAsBoolean(), notificationColorEnabled.getAsBoolean(),
                    notificationLiquidEnabled.getAsBoolean(), saturationAmount.getAsDouble(),
                    notificationSaturation.getAsDouble(), networkStyle.getAsInt(),
                    corners != null && corners.isEnabled()));
            batchCompositor.refreshWarmups();
        }
        for (WeakReference<State> reference : states.values()) {
            State state = reference.get();
            if (state != null) state.update();
        }
        schedulePrewarmAttach();
    }

    private void schedulePrewarmAttach() {
        if (prewarmAttachScheduled || batchCompositor == null || batchFailed) return;
        if (!(enabled.getAsBoolean() || notificationsEnabled.getAsBoolean())) return;
        prewarmAttachScheduled = true;
        android.os.Looper.getMainLooper().getQueue().addIdleHandler(() -> {
            prewarmAttachScheduled = false;
            if (batchCompositor == null || batchFailed) return false;
            if (!(enabled.getAsBoolean() || notificationsEnabled.getAsBoolean())) return false;
            int budget = 4;
            boolean remaining = false;
            for (WeakReference<State> ref : states.values()) {
                State state = ref.get();
                if (state == null || !state.needsPrewarmAttach()) continue;
                if (budget > 0) {
                    state.prewarmAttach();
                    budget--;
                } else {
                    remaining = true;
                    break;
                }
            }
            if (remaining) {
                prewarmAttachScheduled = true;
                return true;
            }
            return false;
        });
    }

    private float[] cachedCurvePoints(float radius, float smoothing) throws ReflectiveOperationException {
        long key = ((long) Float.floatToIntBits(radius) << 32) | (Float.floatToIntBits(smoothing) & 0xFFFFFFFFL);
        float[] cached = CURVE_CACHE.get(key);
        if (cached != null) return cached;
        float[] points = (float[]) curvePoints.invoke(createCurve.invoke(curveCompanion, radius, smoothing));
        if (CURVE_CACHE.size() < 64) CURVE_CACHE.put(key, points);
        return points;
    }

    private final class State implements View.OnAttachStateChangeListener, View.OnLayoutChangeListener,
            ViewTreeObserver.OnPreDrawListener {
        final WeakReference<View> owner;
        final Outline outline = new Outline();
        final Rect bounds = new Rect();
        final Rect clipRect = new Rect();
        final RectF visibleBounds = new RectF(), ancestorBounds = new RectF();
        final Matrix toAncestor = new Matrix(), fromAncestor = new Matrix();
        final RectF appliedClip = new RectF();
        final RectF clipHole = new RectF(), appliedHole = new RectF();
        final float[] holeRadii = new float[4], appliedHoleRadii = new float[4];
        Drawable effect;
        TileBackdropBatch.Batch batch;
        WeakReference<Object> effectRoot = new WeakReference<>(null);
        final Rect appliedBounds = new Rect();
        ViewTreeObserver observer;
        float previousRadius = -1, previousSmoothness = -1;
        float previousSaturation = -1;
        float previousBrightnessBoost = -1;
        float previousLiquid = -1;
        float previousDensity = -1;
        boolean failed;
        boolean drawableRenderable;
        final int networkRole;
        final boolean slider;
        final boolean notification, media;
        final RectF[] mediaClips={new RectF(),new RectF(),new RectF(),new RectF()};
        final float[][] mediaClipRadii=new float[4][4];
        final float[][] appliedMediaClips=new float[4][8];
        final float[] mappedMediaRadius=new float[2];
        int mediaClipCount;
        final float[] appliedNotificationCorners={-1,-1,-1,-1};
        final TileBackdropBatch.Tile tileData = new TileBackdropBatch.Tile();
        long lastClipFrame = -1L;
        final int backgroundId, radiusId;
        State(View view, int networkRole) {
            owner = new WeakReference<>(view); this.networkRole = networkRole;
            slider = view.getClass().getName().equals(SLIDER_OWNER);
            notification = notificationBackground.isInstance(view);
            media = mediaClass.isInstance(view);
            backgroundId = view.getResources().getIdentifier("background", "id", "com.android.systemui");
            radiusId = slider ? view.getResources().getIdentifier("qs_corner_radius", "dimen", "com.android.systemui") : 0;
        }
        WeakReference<Object> cachedRoot = new WeakReference<>(null);
        boolean warmupObserved;
        @Override public void onViewAttachedToWindow(View view) {

            if (observer==view.getViewTreeObserver() && observer.isAlive()) return;
            observer = view.getViewTreeObserver(); observer.addOnPreDrawListener(this);
            cachedRoot.clear();
            warmupObserved = false;
            observeWarmup(view);
            update();
            if (effect == null) schedulePrewarmAttach();
        }
        @Override public void onLayoutChange(View view,int left,int top,int right,int bottom,
                int oldLeft,int oldTop,int oldRight,int oldBottom) {
            if (left == oldLeft && top == oldTop && right == oldRight && bottom == oldBottom && effect != null) return;
            update();
        }
        @Override public void onViewDetachedFromWindow(View view) {
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer = null; cachedRoot.clear(); warmupObserved = false; remove(view); failed = false;
        }
        @Override public boolean onPreDraw() {
            View view = owner.get();
            if (view == null) return true;
            if (!(notification || media ? notificationsEnabled : enabled).getAsBoolean()) {
                if (effect != null) remove(view);
                return true;
            }
            if (!view.isShown()) {
                if (effect != null && drawableRenderable) setEffectVisibility(false, 0);
                return true;
            }
            ShadeMotionBudget.beginFrameIfNeeded();
            if (ShadeMotionBudget.isAnimating() && effect != null && !appliedBounds.isEmpty()
                    && !ShadeMotionBudget.hasBudget(ShadeMotionBudget.BACKDROP_BUDGET_NANOS)) {
                ShadeMotionBudget.markDeferred();
                return true;
            }
            update();
            return true;
        }
        void remove(View view) {
            if (effect != null) {
                effect.setVisible(false,false); view.getOverlay().remove(effect);
            }
            effect = null; effectRoot.clear(); appliedBounds.setEmpty();
            appliedClip.setEmpty();
            appliedHole.setEmpty();
            java.util.Arrays.fill(appliedHoleRadii,0f);
            batch = null;
            previousRadius = previousSmoothness = -1;
            previousSaturation = -1;
            previousBrightnessBoost = -1;
            previousLiquid = -1;
            previousDensity = -1;
            drawableRenderable = false;
            for(float[] clip:appliedMediaClips)java.util.Arrays.fill(clip,Float.NaN);
        }
        boolean needsPrewarmAttach() {
            if (effect != null || failed) return false;
            View view = owner.get();
            if (view == null || !view.isAttachedToWindow()) return false;
            if (!(notification || media ? notificationsEnabled : enabled).getAsBoolean()) return false;
            boolean split = networkStyle.getAsInt() != 0;
            if ((networkRole == 1 && split) || (networkRole == 2 && !split)) return false;
            return true;
        }
        void prewarmAttach() {
            View view = owner.get();
            if (view == null || effect != null || failed || !view.isAttachedToWindow()) return;
            if (batchCompositor == null || batchFailed) return;
            Object root = cachedRoot.get();
            if (root == null) {
                try { root = getRoot.invoke(view); }
                catch (ReflectiveOperationException error) { return; }
                if (root != null) cachedRoot = new WeakReference<>(root);
            }
            if (root == null) return;
            TileBackdropBatch.Batch ready = batchCompositor.prepare(root);
            if (ready == null) return;
            try {
                Map<Object, Long> registry = media ? mediaEffects : effects;
                Long id = registry.get(root);
                if (id == null) {
                    id = batchCompositor.sourceId(root, media);
                    if (id == 0) return;
                    registry.put(root, id);
                    if (!media) shaderId = id;
                    liveShaderIds.add(id);
                }
                effect = (Drawable) createDrawable.invoke(root, id);
                batch = ready;
                batchCompositor.bindTile(effect, tileData);
                effectRoot = new WeakReference<>(root);
                synchronized (tileData) { tileData.notification = notification ? 1f : 0f; }
                effect.setAlpha(0);
                effect.setVisible(false, false);
                drawableRenderable = false;
                view.getOverlay().add(effect);
                java.util.Arrays.fill(appliedNotificationCorners, -1f);
            } catch (ReflectiveOperationException | RuntimeException error) {
                remove(view); failed = true;
                log.accept("Cannot pre-attach live tile backdrop", error);
            }
        }
        void update() {
            View view = owner.get();
            if (view == null) return;
            if (!(notification || media ? notificationsEnabled : enabled).getAsBoolean() || !view.isAttachedToWindow()) {
                if (effect != null) remove(view);
                return;
            }
            if (batchCompositor == null || batchFailed) {
                if (effect != null) remove(view);
                return;
            }
            Object root = cachedRoot.get();
            if (root == null) {
                try { root = getRoot.invoke(view); }
                catch (ReflectiveOperationException error) { log.accept("Cannot find backdrop window", error); return; }
                if (root != null) cachedRoot = new WeakReference<>(root);
            }
            batch = root == null ? null : batchCompositor.prepare(root);
            if (batch == null) {
                if (!warmupObserved) { warmupObserved = true; observeWarmup(view); }
                return; // Native backgrounds stay in use until GPU presentation confirms warmup.
            }
            if(!notification&&!media&&networkRole != 3&&detailShowing) {
                if(effect!=null)setEffectVisibility(false,0);
                return;
            }
            boolean split = networkStyle.getAsInt() != 0;
            if ((networkRole == 1 && split) || (networkRole == 2 && !split)) { remove(view); return; }
            if (failed || view.getWidth() == 0 || view.getHeight() == 0) return;
            try {
                float alpha = view.getAlpha();
                if (alpha <= 0f || view.getVisibility() != View.VISIBLE) {
                    if (effect != null) setEffectVisibility(false, 0);
                    return;
                }
                if (notification) {
                    alpha *= notificationAlpha.getInt(view) / 255f;
                    if (alpha <= 0f) {
                        if (effect != null) setEffectVisibility(false, 0);
                        return;
                    }
                }
                boolean visible = true;
                for (android.view.ViewParent parent = view.getParent(); parent instanceof View ancestor;
                     parent = ancestor.getParent()) {
                    if (ancestor.getVisibility() != View.VISIBLE) { visible = false; break; }
                    float a = ancestor.getAlpha();
                    if (a <= 0f) { alpha = 0f; break; }
                    alpha *= a;
                }

                if (!visible || alpha <= 0f) {
                    if (effect != null) setEffectVisibility(false, 0);
                    return;
                }
                Drawable background = view.getBackground();
                if (notification) background = (Drawable)notificationDrawable.get(view);
                else if (tileBackground.getDeclaringClass().isInstance(view)) background = (Drawable) tileBackground.get(view);
                else if (customTileBackground.getDeclaringClass().isInstance(view))
                    background = (Drawable) customTileBackground.get(view);
                outline.setEmpty();
                if (background instanceof LayerDrawable layers) {
                    Drawable surface = layers.findDrawableByLayerId(backgroundId);
                    if (surface != null) background = surface;
                }
                boolean smooth = smoothDrawable != null && smoothDrawable.isInstance(background);
                if (!smooth && smoothDrawable == null && !notification && !media && networkRole != 3
                        && !StepOsCompat.matchesClass(view, "com.flyme.systemui.qs.tileimpl.SquareQSTileViewImpl")) {
                    try {
                        smooth = smoothCornersEnabled.getBoolean(null);
                    } catch (IllegalAccessException | RuntimeException ignored) {}
                }
                float radius = 0, smoothing = 0;
                int cachedNotificationActualHeight = -1;
                if (notification) {
                    if (background == null) { remove(view); return; }
                    cachedNotificationActualHeight = ((Number)notificationActualHeight.invoke(view)).intValue();
                    NotificationBackdropGeometry.setBounds(bounds, view.getWidth(),
                            ((Number)notificationActualWidth.invoke(view)).intValue(),
                            cachedNotificationActualHeight,
                            notificationClipBottom.getInt(view), notificationBottomRounded.getBoolean(view),
                            notificationBottomClips.getBoolean(view), notificationExpanding.getBoolean(view),
                            (Boolean)notificationAlignedRight.invoke(view));
                    radius=notificationRadius.getInt(view);
                } else if (media) {
                    bounds.set(0,0,view.getWidth(),view.getHeight());
                    radius=Math.max(0,mediaRadius.getFloat(view));
                    smooth=false;
                } else if (slider) {
                    // The rectangular progress drawable is clipped by the owner's natural curve.
                    bounds.set(0, 0, view.getWidth(), view.getHeight());
                    if (smoothDrawable == null && corners != null && corners.isActive()) {
                        radius = corners.radius(view, bounds.width(), bounds.height());
                        smoothing = corners.smoothing(radius, bounds.width(), bounds.height());
                        smooth = smoothing > 0f;
                    } else {
                        radius = view.getResources().getDimension(radiusId);
                        smooth = smoothCornersEnabled.getBoolean(null);
                        if (smooth) {
                            smoothing = 0.2f;
                            // Same limit as SmoothCornerPathGenerator.getSmoothnessRadiusLimit.
                            radius = Math.min(radius, Math.min(bounds.width(), bounds.height()) / (2f*(1f+smoothing)));
                        }
                    }
                } else if (smooth && smoothDrawable != null && smoothDrawable.isInstance(background)) {
                    bounds.set(background.getBounds());
                    radius = smoothRadius.getFloat(background); smoothing = smoothness.getFloat(background);
                } else if (smoothDrawable == null && corners != null && corners.isActive()
                        && view.getWidth() > 0 && view.getHeight() > 0 && networkRole != 3) {
                    bounds.set(0, 0, view.getWidth(), view.getHeight());
                    radius = corners.radius(view, bounds.width(), bounds.height());
                    smoothing = corners.smoothing(radius, bounds.width(), bounds.height());
                    smooth = smoothing > 0f;
                } else {
                    if (background != null) background.getOutline(outline);
                    if (!outline.getRect(bounds) && view.getOutlineProvider() != null)
                        view.getOutlineProvider().getOutline(view, outline);
                    if (!outline.getRect(bounds)) {
                        if (view.getWidth() > 0 && view.getHeight() > 0 && smoothDrawable == null) {
                            bounds.set(0, 0, view.getWidth(), view.getHeight());
                            if (StepOsCompat.matchesClass(view, "com.flyme.systemui.qs.tileimpl.SquareQSTileViewImpl")) {
                                radius = Math.min(bounds.width(), bounds.height()) / 2f;
                            } else if (corners != null && corners.isEnabled()) {
                                radius = corners.radius(view, bounds.width(), bounds.height());
                            } else {
                                int rid = view.getResources().getIdentifier("qs_corner_radius", "dimen", "com.android.systemui");
                                radius = rid != 0 ? view.getResources().getDimension(rid) : 22f * view.getResources().getDisplayMetrics().density;
                            }
                        } else {
                            remove(view); return;
                        }
                    } else {
                        radius = Math.max(0, outline.getRadius());
                        if (radius <= 0f && smooth && smoothDrawable == null) {
                            int rid = view.getResources().getIdentifier("qs_corner_radius", "dimen", "com.android.systemui");
                            radius = rid != 0 ? view.getResources().getDimension(rid) : 22f * view.getResources().getDisplayMetrics().density;
                        }
                    }
                    if (smooth) {
                        smoothing = 0.2f;
                        radius = Math.min(radius, Math.min(bounds.width(), bounds.height()) / (2f * (1f + smoothing)));
                    }
                }
                if (bounds.isEmpty()) { remove(view); return; }
                boolean motion = ShadeMotionBudget.isAnimating();
                long frame = ShadeMotionBudget.currentFrameSeq();
                boolean throttleClip = motion && !notification && !media && effect != null
                        && !appliedClip.isEmpty() && lastClipFrame >= 0 && (frame - lastClipFrame) < 2;
                if (throttleClip) {
                    visibleBounds.set(appliedClip);
                    ShadeMotionBudget.markDeferred();
                } else {
                    updateVisibleBounds(view);
                    lastClipFrame = frame;
                }
                if (bounds.isEmpty() || visibleBounds.isEmpty()) {
                    if (effect != null) setEffectVisibility(false,0);
                    return;
                }
                if (notification && !notificationExpanding.getBoolean(view))
                    intersectClip(bounds.left,notificationClipTop.getInt(view),bounds.right,
                            cachedNotificationActualHeight-notificationClipBottom.getInt(view));
                if (!notification && !media && networkRole != 3 && corners != null && corners.isEnabled()) {
                    radius = corners.radius(view, bounds.width(), bounds.height());
                    smoothing = smooth ? corners.smoothing(radius, bounds.width(), bounds.height()) : 0f;
                    smooth &= smoothing > 0f;
                }
                // A different ViewRoot requires a detach, which already clears effectRoot.
                if (effectRoot.get() != root) remove(view);
                boolean dataChanged = false;
                if (effect == null) {
                    Map<Object,Long> registry=media?mediaEffects:effects;
                    Long id = registry.get(root);
                    if (id == null) {
                        id = batchCompositor.sourceId(root, media);
                        if (id == 0) return;
                        registry.put(root,id); if(!media)shaderId = id;
                        liveShaderIds.add(id);
                    }
                    effect = (Drawable) createDrawable.invoke(root,id);
                    if (batchCompositor != null) {
                        batch = batchCompositor.prepare(root);
                        batchCompositor.bindTile(effect, tileData);
                    }
                    effectRoot = new WeakReference<>(root); view.getOverlay().add(effect);
                    synchronized (tileData) { tileData.notification = notification ? 1f : 0f; }
                    dataChanged = true;
                    java.util.Arrays.fill(appliedNotificationCorners,-1f);
                }
                if (media) dataChanged |= updateMediaUniforms();
                if (notification) {
                    float[] radii=(float[])notificationRadii.get(view);

                    boolean uniform=!(notificationDrawable.get(view) instanceof LayerDrawable);
                    float a=uniform?radius:radii[0], b=uniform?radius:radii[2];
                    float c=uniform?radius:radii[4], d=uniform?radius:radii[6];
                    if (appliedNotificationCorners[0]!=a || appliedNotificationCorners[1]!=b
                            || appliedNotificationCorners[2]!=c || appliedNotificationCorners[3]!=d) {
                        synchronized (tileData) {
                            tileData.notificationCorners[0] = a; tileData.notificationCorners[1] = b;
                            tileData.notificationCorners[2] = c; tileData.notificationCorners[3] = d;
                        }
                        appliedNotificationCorners[0]=a; appliedNotificationCorners[1]=b;
                        appliedNotificationCorners[2]=c; appliedNotificationCorners[3]=d;
                        dataChanged = true;
                    }
                }
                if (!appliedBounds.equals(bounds)) {
                    effect.setBounds(bounds);
                    synchronized (tileData) {
                        tileData.width = bounds.width();
                        tileData.height = bounds.height();
                    }
                    RenderNode tracker = (RenderNode) trackerNode.get(effect);
                    tracker.beginRecording(bounds.width(),bounds.height()); tracker.endRecording();
                    appliedBounds.set(bounds);
                    appliedClip.setEmpty();
                    appliedHole.setEmpty();
                    java.util.Arrays.fill(appliedHoleRadii,Float.NaN);
                    dataChanged = true;
                }
                if (!appliedClip.equals(visibleBounds)) {
                    synchronized (tileData) {
                        tileData.clip[0] = visibleBounds.left - bounds.left;
                        tileData.clip[1] = visibleBounds.top - bounds.top;
                        tileData.clip[2] = visibleBounds.right - bounds.left;
                        tileData.clip[3] = visibleBounds.bottom - bounds.top;
                    }
                    appliedClip.set(visibleBounds);
                    dataChanged = true;
                }
                if (!appliedHole.equals(clipHole) || !java.util.Arrays.equals(appliedHoleRadii,holeRadii)) {
                    synchronized (tileData) {
                        tileData.hole[0] = clipHole.left - bounds.left;
                        tileData.hole[1] = clipHole.top - bounds.top;
                        tileData.hole[2] = clipHole.right - bounds.left;
                        tileData.hole[3] = clipHole.bottom - bounds.top;
                        tileData.holeRadii[0] = holeRadii[0];
                        tileData.holeRadii[1] = holeRadii[3];
                        tileData.holeRadii[2] = 0f;
                        tileData.holeRadii[3] = 0f;
                    }
                    appliedHole.set(clipHole);
                    System.arraycopy(holeRadii,0,appliedHoleRadii,0,4);
                    dataChanged = true;
                }
                if (radius != previousRadius || smoothing != previousSmoothness) {
                    float[] points = smooth ? cachedCurvePoints(radius, smoothing) : null;
                    synchronized (tileData) {
                        tileData.smooth = smooth ? 1f : 0f;
                        tileData.radius = radius;
                        if (points != null) {
                            for (int i = 0; i < 4; i++) {
                                int j = i * 4;
                                float[] dst = tileData.corners[i];
                                dst[0] = points[j];
                                dst[1] = points[j + 1];
                                dst[2] = j + 2 < points.length ? points[j + 2] : 0f;
                                dst[3] = j + 3 < points.length ? points[j + 3] : 0f;
                            }
                        }
                    }
                    previousRadius = radius; previousSmoothness = smoothing;
                    dataChanged = true;
                }
                visible = !visibleBounds.isEmpty();
                boolean colorOn = (notification || media ? notificationColorEnabled : tileColorEnabled).getAsBoolean();
                boolean liquidOn = (notification || media ? notificationLiquidEnabled : tileLiquidEnabled).getAsBoolean();
                float saturation = colorOn ? (float) Math.max(0.0, Math.min(1.0,
                        (notification || media ? notificationSaturation : saturationAmount).getAsDouble())) : 0f;
                if (saturation != previousSaturation) {
                    synchronized (tileData) { tileData.saturation = saturation; }
                    previousSaturation = saturation;
                    dataChanged = true;
                }
                float brightnessBoost = (colorOn && (view.getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) ? .1f : 0f;
                if (brightnessBoost != previousBrightnessBoost) {
                    synchronized (tileData) { tileData.brightnessBoost = brightnessBoost; }
                    previousBrightnessBoost = brightnessBoost;
                    dataChanged = true;
                }
                float liquid = liquidOn ? 1f : 0f;
                if (liquid != previousLiquid) {
                    synchronized (tileData) { tileData.liquidGlass = liquid; }
                    previousLiquid = liquid;
                    dataChanged = true;
                }
                float density = view.getResources().getDisplayMetrics().density;
                if (density != previousDensity) {
                    synchronized (tileData) { tileData.density = density; }
                    previousDensity = density;
                    dataChanged = true;
                }
                if (dataChanged && batchCompositor != null) {
                    batchCompositor.markDirty();
                }
                setEffectVisibility(visible,Math.round(Math.max(0f,Math.min(1f,alpha))*255));
                if (dataChanged && drawableRenderable) {
                    if (!motion) effect.invalidateSelf();
                    else ShadeMotionBudget.markDeferred();
                }
                if (visible && alpha > 0.99f && reportedTypes.add(view.getClass().getName()))
                    trace.accept("Live tile backdrop compositor attached: view=" + view.getClass().getSimpleName()
                            + ", bounds=" + bounds + ", saturation=" + (1f+saturation)
                            + ", brightness=" + (1f+brightnessBoost) + ", contrast=1.0");
            } catch (ReflectiveOperationException | RuntimeException error) {
                remove(view); failed = true;
                log.accept("Cannot render live saturated tile backdrop", error);
            }
        }
        private void setEffectVisibility(boolean visible,int alpha) {
            effect.setAlpha(alpha);
            effect.setVisible(visible,false);
            boolean renderable=visible && alpha>0;
            if (renderable && !drawableRenderable) {

                effect.setBounds(bounds.left,bounds.top,bounds.right,bounds.bottom);
                effect.invalidateSelf();
            }
            drawableRenderable=renderable;
        }
        private void updateVisibleBounds(View view) throws ReflectiveOperationException {
            visibleBounds.set(bounds);
            clipHole.setEmpty(); java.util.Arrays.fill(holeRadii,0f);
            if (view.getClipBounds(clipRect)) intersectClip(clipRect.left,clipRect.top,clipRect.right,clipRect.bottom);
            mediaClipCount=0;
            boolean hasTransform = false;
            float offsetX = 0f, offsetY = 0f;
            if(media) {
                Rect transitionClip=(Rect)transitionBounds.get(view);
                intersectClip(transitionClip.left,transitionClip.top,transitionClip.right,transitionClip.bottom);
            }
            for (View child=view; child.getParent() instanceof View ancestor; child=ancestor) {
                Matrix childMatrix = child.getMatrix();
                int dx = child.getLeft() - ancestor.getScrollX();
                int dy = child.getTop() - ancestor.getScrollY();
                if (!hasTransform && childMatrix.isIdentity()) {
                    offsetX += dx;
                    offsetY += dy;
                } else {
                    if (!hasTransform) {
                        toAncestor.setTranslate(offsetX, offsetY);
                        hasTransform = true;
                    }
                    toAncestor.postConcat(childMatrix);
                    toAncestor.postTranslate(dx, dy);
                    if (!toAncestor.invert(fromAncestor)) { visibleBounds.setEmpty(); return; }
                }
                if ((notification || media) && notificationOutline.isInstance(ancestor)
                        && (Boolean)rowNeedsClip.invoke(ancestor,child)) {

                    Path path=(Path)rowCustomClip.invoke(ancestor,child);
                    if (path==null) path=(Path)rowClip.invoke(ancestor,false);
                    if (path.isEmpty()) {visibleBounds.setEmpty();return;}
                    path.computeBounds(ancestorBounds,true);
                    if (hasTransform) fromAncestor.mapRect(ancestorBounds);
                    else ancestorBounds.offset(-offsetX, -offsetY);
                    if(notification)NotificationBackdropGeometry.clipSides(bounds,ancestorBounds.left,ancestorBounds.right);
                    intersectClip(ancestorBounds.left,ancestorBounds.top,ancestorBounds.right,ancestorBounds.bottom);
                    if (bounds.isEmpty()) {visibleBounds.setEmpty();return;}
                }
                if (notification && notificationStack.isInstance(ancestor) && stackClipping.getBoolean(ancestor))
                    mapClip(stackClipLeft.getInt(ancestor),stackClipTop.getInt(ancestor),
                            stackClipRight.getInt(ancestor),stackClipBottom.getInt(ancestor),hasTransform,offsetX,offsetY);
                if(media){
                    if(notificationStack.isInstance(ancestor)&&stackClipping.getBoolean(ancestor)){
                        Path path=(Path)stackMediaPath.get(ancestor);
                        if(path.isEmpty()){visibleBounds.setEmpty();return;}
                        path.computeBounds(ancestorBounds,true);
                        float[] radii=(float[])stackMediaRadii.get(ancestor);
                        addMediaClip(ancestorBounds.left,ancestorBounds.top,ancestorBounds.right,ancestorBounds.bottom,radii[0],radii[4],hasTransform,offsetX,offsetY);
                    }
                    if(transitionClass.isInstance(ancestor)){
                        Rect clip=(Rect)transitionBounds.get(ancestor);mapClip(clip.left,clip.top,clip.right,clip.bottom,hasTransform,offsetX,offsetY);
                    }
                    if(mediaContainerClass.isInstance(ancestor)){
                        addMediaClip(0,0,ancestor.getWidth(),mediaClipHeight.getInt(ancestor),mediaContainerRadius.getFloat(ancestor),hasTransform,offsetX,offsetY);
                    }
                    if(ancestor.getClipToOutline()&&ancestor.getOutlineProvider()!=null){
                        outline.setEmpty();ancestor.getOutlineProvider().getOutline(ancestor,outline);
                        if(outline.getRect(clipRect))addMediaClip(clipRect.left,clipRect.top,clipRect.right,clipRect.bottom,Math.max(0,outline.getRadius()),hasTransform,offsetX,offsetY);
                    }
                }

                if (mzQsContainer.isInstance(ancestor)) mapClip(0,0,ancestor.getWidth(),ancestor.getHeight(),hasTransform,offsetX,offsetY);
                if (qsContainer.isInstance(ancestor)) {
                    Path path = (Path)fancyClipPath.get(ancestor);
                    if (!path.isEmpty()) {
                        path.computeBounds(clipHole,true);

                        clipHole.offset(0,-ancestor.getTranslationY());
                        float radius = ((float[])fancyClipRadii.get(ancestor))[0];
                        if (hasTransform) {
                            fromAncestor.mapRect(clipHole);
                            holeRadii[0]=radius; holeRadii[1]=0f;
                            holeRadii[2]=0f; holeRadii[3]=radius;
                            fromAncestor.mapVectors(holeRadii);
                            holeRadii[0]=Math.abs(holeRadii[0]); holeRadii[3]=Math.abs(holeRadii[3]);
                        } else {
                            clipHole.offset(-offsetX, -offsetY);
                            holeRadii[0]=radius; holeRadii[1]=0f;
                            holeRadii[2]=0f; holeRadii[3]=radius;
                        }
                    }
                }
                if (ancestor instanceof ViewGroup group) {
                    if (group.getClipChildren()) mapClip(0,0,ancestor.getWidth(),ancestor.getHeight(),hasTransform,offsetX,offsetY);
                    if (group.getClipToPadding()) mapClip(ancestor.getPaddingLeft(),ancestor.getPaddingTop(),
                            ancestor.getWidth()-ancestor.getPaddingRight(),ancestor.getHeight()-ancestor.getPaddingBottom(),hasTransform,offsetX,offsetY);
                }
                if (ancestor.getClipBounds(clipRect)) mapClip(clipRect.left,clipRect.top,clipRect.right,clipRect.bottom,hasTransform,offsetX,offsetY);
                if (visibleBounds.isEmpty()) return;
            }
            intersectClip(bounds.left,bounds.top,bounds.right,bounds.bottom);
        }
        private void addMediaClip(float left,float top,float right,float bottom,float radius,boolean hasTransform,float offsetX,float offsetY) {
            addMediaClip(left,top,right,bottom,radius,radius,hasTransform,offsetX,offsetY);
        }
        private void addMediaClip(float left,float top,float right,float bottom,float topRadius,float bottomRadius,boolean hasTransform,float offsetX,float offsetY) {
            mapClip(left,top,right,bottom,hasTransform,offsetX,offsetY);
            if(topRadius<=0&&bottomRadius<=0)return;
            // Refuse an incomplete mask rather than leaking a filter outside native clipping.
            if(mediaClipCount>=mediaClips.length){visibleBounds.setEmpty();return;}
            RectF clip=mediaClips[mediaClipCount];clip.set(left,top,right,bottom);
            if (hasTransform) fromAncestor.mapRect(clip);
            else clip.offset(-offsetX, -offsetY);
            float[] radii=mediaClipRadii[mediaClipCount++];
            for(int i=0;i<2;i++){
                float radius=Math.max(0,i==0?topRadius:bottomRadius);
                if (hasTransform) {
                    mappedMediaRadius[0]=radius;mappedMediaRadius[1]=radius;
                    fromAncestor.mapVectors(mappedMediaRadius);
                    radii[i*2]=Math.abs(mappedMediaRadius[0]);radii[i*2+1]=Math.abs(mappedMediaRadius[1]);
                } else {
                    radii[i*2]=radius;radii[i*2+1]=radius;
                }
            }
        }
        private boolean updateMediaUniforms() {
            boolean changed = false;
            boolean hasClips = false;
            for(int i=0;i<mediaClips.length;i++){
                RectF clip=mediaClips[i];float[] r=mediaClipRadii[i],applied=appliedMediaClips[i];
                float left=i<mediaClipCount?clip.left-bounds.left:0,top=i<mediaClipCount?clip.top-bounds.top:0;
                float right=i<mediaClipCount?clip.right-bounds.left:0,bottom=i<mediaClipCount?clip.bottom-bounds.top:0;
                float rx=i<mediaClipCount?r[0]:0,ry=i<mediaClipCount?r[1]:0;
                float bx=i<mediaClipCount?r[2]:0,by=i<mediaClipCount?r[3]:0;
                if (right > left && bottom > top) hasClips = true;
                if(applied[0]!=left||applied[1]!=top||applied[2]!=right||applied[3]!=bottom
                        ||applied[4]!=rx||applied[5]!=ry||applied[6]!=bx||applied[7]!=by){
                    synchronized (tileData) {
                        float[] mc = tileData.mediaClips[i];
                        mc[0]=left; mc[1]=top; mc[2]=right; mc[3]=bottom;
                        float[] mr = tileData.mediaRadii[i];
                        mr[0]=rx; mr[1]=ry; mr[2]=bx; mr[3]=by;
                    }
                    applied[0]=left;applied[1]=top;applied[2]=right;applied[3]=bottom;
                    applied[4]=rx;applied[5]=ry;applied[6]=bx;applied[7]=by;
                    changed = true;
                }
            }
            if (changed) {
                synchronized (tileData) { tileData.hasMediaClips = hasClips; }
            }
            return changed;
        }
        private void mapClip(float left,float top,float right,float bottom,boolean hasTransform,float offsetX,float offsetY) {
            if (hasTransform) {
                ancestorBounds.set(left,top,right,bottom);
                fromAncestor.mapRect(ancestorBounds);
                intersectClip(ancestorBounds.left,ancestorBounds.top,ancestorBounds.right,ancestorBounds.bottom);
            } else {
                intersectClip(left - offsetX, top - offsetY, right - offsetX, bottom - offsetY);
            }
        }
        private void intersectClip(float left,float top,float right,float bottom) {
            if (left>=right || top>=bottom || !visibleBounds.intersect(left,top,right,bottom))
                visibleBounds.setEmpty();
        }
    }

}
