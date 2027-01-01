package dev.rikumi.flymemod;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.ImageView;
import android.graphics.ColorFilter;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.util.SparseBooleanArray;
import android.view.ViewOutlineProvider;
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

final class NotificationAppearanceHooks {
    // Flyme's native night-mode blur tint and opaque heads-up fallback.
    private static final int DARK_BLUR_COLOR = 0xB21A1A1A;
    private static final int DARK_SOLID_COLOR = 0xFF1A1A1A;
    private final ClassLoader loader;
    private final Consumer<Context> settings;
    private final BooleanSupplier light, dark, corners, dismissBackground, blurEnabled, shadeBackdropShrunk;
    private final IntSupplier lightOpacity, darkOpacity, percent, blurRadius;
    private final TileCornerHooks tileCorners;
    private final BiConsumer<String, Throwable> log;
    private final Class<?> rowClass, backgroundClass, mediaClass, landscapeClass, stackClass;
    private final Method wallpaperBlurRadiusMethod;
    private final Field wallpaperContextField;
    private WeakReference<Object> wallpaperManagerRef = new WeakReference<>(null);
    private int lastWallpaperNativeRadius = -1;
    private boolean applyingWallpaperBlur;
    private final Field stackExpanded;
    private final Method pinned, animatingAway;
    private final Field clipRadius, roundable, maxRadius, mediaRadius, pushBackground, flymeBackground, nativeBackground;
    private final Method rowBackground, mediaBackground, landscapeBackground, applyRoundness, tintNoBlur;
    private final ColorFilter dismissFilter = new PorterDuffColorFilter(0xFF808080, PorterDuff.Mode.SRC_ATOP);
    private final Map<Resources, SparseBooleanArray> dismissIds = new WeakHashMap<>();
    private final Map<ImageView, ColorFilter> dismissOriginals = new WeakHashMap<>();
    private final Map<Object, Float> headerRadii = new WeakHashMap<>();
    private final Map<View, Float> imageRadii = new WeakHashMap<>();
    private final Map<View, Float> maskRadii = new WeakHashMap<>();
    private final Map<View, WeakReference<State>> states = new WeakHashMap<>();
    private final Map<View, BackgroundCorners> backgroundCorners = new WeakHashMap<>();
    private final Map<View, NotificationCornerPath> clipPaths = new WeakHashMap<>();
    private final Method backgroundBounds;
    private final Field backgroundRadii, backgroundRadius;
    private Field headerRoundableState, headerViewField;
    private Method setMaxRadiusMethod, setRoundMethod;

    NotificationAppearanceHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier light, BooleanSupplier dark,
            IntSupplier lightOpacity, IntSupplier darkOpacity, BooleanSupplier dismissBackground, BooleanSupplier corners, IntSupplier percent,
            BooleanSupplier blurEnabled, IntSupplier blurRadius, BooleanSupplier shadeBackdropShrunk, TileCornerHooks tileCorners,
            BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.loader=loader;
        this.settings=settings; this.light=light; this.dark=dark; this.lightOpacity=lightOpacity; this.darkOpacity=darkOpacity; this.corners=corners;
        this.dismissBackground=dismissBackground;
        this.percent=percent; this.blurEnabled=blurEnabled; this.blurRadius=blurRadius; this.shadeBackdropShrunk=shadeBackdropShrunk; this.tileCorners=tileCorners; this.log=log;
        rowClass=loader.loadClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow");
        landscapeClass=loader.loadClass("com.flyme.notification.view.LandscapeHeadsUpNotificationView");
        stackClass=loader.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
        stackExpanded=stackClass.getField("mIsExpanded");
        pinned=rowClass.getMethod("isPinned"); animatingAway=rowClass.getMethod("isHeadsUpAnimatingAway");
        backgroundClass=loader.loadClass("com.android.systemui.statusbar.notification.row.NotificationBackgroundView");
        mediaClass=loader.loadClass("com.flyme.systemui.media.controls.ui.view.MediaCarouseTransitionLayout");
        clipRadius=rowClass.getField("mClipCornerRadius"); roundable=rowClass.getField("mRoundableState");
        maxRadius=loader.loadClass("com.android.systemui.statusbar.notification.RoundableState").getField("maxRadius");
        mediaRadius=mediaClass.getField("mClipCornerRadius");
        pushBackground=rowClass.getField("mPushNotificationBg"); flymeBackground=StepOsCompat.field(rowClass,"mBackgroundFlyme","mBackgroundStepOS");
        nativeBackground=backgroundClass.getField("mBackground");
        rowBackground=rowClass.getMethod("setBackground"); mediaBackground=mediaClass.getMethod("setBackground");
        landscapeBackground=landscapeClass.getMethod("setBackground");
        applyRoundness=rowClass.getMethod("applyRoundnessAndInvalidate");
        tintNoBlur=backgroundClass.getMethod("setTintForNoBlur",int.class);
        backgroundBounds=backgroundClass.getMethod("calculateBackgroundBounds");
        backgroundRadii=backgroundClass.getField("mCornerRadii");
        backgroundRadius=backgroundClass.getField("mClipCornerRadius");
        Method wpBlurMethod = null;
        Field wpContextField = null;
        try {
            Class<?> wpClass = loader.loadClass("com.flyme.systemui.wallpaper.LockscreenWallpaperManager");
            wpBlurMethod = wpClass.getDeclaredMethod("setWallpaperBlurBgRadius", int.class);
            wpBlurMethod.setAccessible(true);
            wpContextField = wpClass.getDeclaredField("context");
            wpContextField.setAccessible(true);
        } catch (ReflectiveOperationException ignored) {}
        wallpaperBlurRadiusMethod = wpBlurMethod;
        wallpaperContextField = wpContextField;
    }
    private boolean enabled(View view) { return (night(view) ? dark : light).getAsBoolean(); }
    private int color(View view, boolean blur) {
        int value = NotificationBackgroundOpacity.effective(lightOpacity.getAsInt(), darkOpacity.getAsInt(), night(view));
        return NotificationBackgroundOpacity.color(value, blur);
    }
    float radius(View view) {
        float side=tileCorners.cellSide(view);
        return side*Math.max(ModuleSettings.TILE_CORNER_PERCENT_MIN,Math.min(ModuleSettings.TILE_CORNER_PERCENT_MAX,percent.getAsInt()))/100f;
    }
    private boolean target(View view) {
        return backgroundClass.isInstance(view) || mediaClass.isInstance(view) || landscapeClass.isInstance(view);
    }
    private boolean floating(View view) throws ReflectiveOperationException {
        if(landscapeClass.isInstance(view))return true;
        for(View current=view;current!=null;current=current.getParent() instanceof View parent?parent:null) {
            if(!rowClass.isInstance(current))continue;
            if(!((Boolean)pinned.invoke(current) || (Boolean)animatingAway.invoke(current)))return false;
            for(View ancestor=current.getParent() instanceof View parent?parent:null;ancestor!=null;
                    ancestor=ancestor.getParent() instanceof View parent?parent:null)
                if(stackClass.isInstance(ancestor))return !stackExpanded.getBoolean(ancestor);
            return true;
        }
        return false;
    }
    private boolean shouldSuppressCardBlur(View view) throws ReflectiveOperationException {
        return shadeBackdropShrunk.getAsBoolean() && !floating(view);
    }
    private boolean night(View view) {
        return (view.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }
    private int backgroundColor(View view,int nativeColor,boolean blur) throws ReflectiveOperationException {
        // With the switch off, preserve the exact native tint, including live notifications.
        if (!enabled(view)) return nativeColor;
        // Keep dark floating notifications readable; light-mode surfaces all use the slider.
        if (night(view) && floating(view)) return blur ? DARK_BLUR_COLOR : DARK_SOLID_COLOR;
        return color(view, blur);
    }
    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        installer.hook("com.android.systemui.statusbar.notification.row.ExpandableOutlineView", "getRoundedRectPath", chain -> {
            View view=(View)chain.getThisObject();
            if (!rowClass.isInstance(view)) return chain.proceed();
            settings.accept(view.getContext());
            if (!corners.getAsBoolean()) return chain.proceed();
            NotificationCornerPath shape=clipPaths.computeIfAbsent(view, ignored -> new NotificationCornerPath());
            ((Path)chain.getArg(6)).set(shape.update((Integer)chain.getArg(0), (Integer)chain.getArg(1),
                    (Integer)chain.getArg(2), (Integer)chain.getArg(3), (Float)chain.getArg(4), (Float)chain.getArg(5)));
            return null;
        },int.class,int.class,int.class,int.class,float.class,float.class,Path.class);
        installer.hook(backgroundClass.getName(), "setCustomBackground", chain -> {
            Object result=chain.proceed();
            View view=(View)chain.getThisObject();
            settings.accept(view.getContext());
            updateBackgroundCorners(view);
            return result;
        },Drawable.class);
        installer.hook(backgroundClass.getName(), "onDraw", chain -> {
            if (!corners.getAsBoolean() && backgroundCorners.isEmpty()) return chain.proceed();
            View view=(View)chain.getThisObject();
            settings.accept(view.getContext());
            BackgroundCorners state=updateBackgroundCorners(view);
            if (state==null) return chain.proceed();
            Canvas canvas=(Canvas)chain.getArg(0);
            int saved=canvas.save();
            try { canvas.clipPath(state.shape.path); return chain.proceed(); }
            finally { canvas.restoreToCount(saved); }
        },Canvas.class);
        installer.hook("android.widget.ImageView", "onDraw", chain -> {
            if (!dismissBackground.getAsBoolean() && dismissOriginals.isEmpty()) return chain.proceed();
            ImageView icon=(ImageView)chain.getThisObject();
            if (icon.getId() == View.NO_ID) return chain.proceed();
            boolean dismiss = isDismissIcon(icon);
            if (dismiss) settings.accept(icon.getContext());
            if(dismiss && !night(icon) && dismissBackground.getAsBoolean()) {
                if(icon.getColorFilter()!=dismissFilter) {
                    dismissOriginals.put(icon,icon.getColorFilter());
                    icon.setColorFilter(dismissFilter);
                }
            } else if(!dismissOriginals.isEmpty() && dismissOriginals.containsKey(icon)) {
                ColorFilter original=dismissOriginals.remove(icon);
                if(icon.getColorFilter()==dismissFilter)icon.setColorFilter(original);
            }
            return chain.proceed();
        },Canvas.class);
        installer.hook("com.android.systemui.statusbar.notification.row.ActivatableNotificationView", "setBackground", chain -> {
            View view=(View)chain.getThisObject();
            if (!rowClass.isInstance(view)) return chain.proceed();
            settings.accept(view.getContext()); State state=observe(view); state.prepare();
            Object result=chain.proceed(); state.finish(); return result;
        });
        installer.hook(backgroundClass.getName(), "setBlurBackground", chain -> {
            View view=(View)chain.getThisObject(); settings.accept(view.getContext());
            Object[] args=chain.getArgs().toArray();
            args[1]=backgroundColor(view,(Integer)args[1],true);
            if (corners.getAsBoolean()) args[2]=Math.round(radius(view));
            return chain.proceed(args);
        },boolean.class,int.class,int.class);
        installer.hook(backgroundClass.getName(), "setTintForNoBlur", chain -> {
            View view=(View)chain.getThisObject(); settings.accept(view.getContext());
            return chain.proceed(new Object[]{backgroundColor(view,(Integer)chain.getArg(0),false)});
        },int.class);
        installer.hook(landscapeClass.getName(), "setBackground", chain -> {
            View view=(View)chain.getThisObject(); settings.accept(view.getContext());
            State state=observe(view);
            state.restoreLandscapeTint();
            state.prepare();
            Object result=chain.proceed(); state.finish(); return result;
        });
        installer.hook(mediaClass.getName(), "setBackground", chain -> {
            View view=(View)chain.getThisObject(); settings.accept(view.getContext());
            State state=observe(view); state.prepare(); Object result=chain.proceed(); state.finish(); return result;
        });
        // Both blur implementations already own their alpha/fade; change the foreground tint only.
        installer.hook("com.flyme.systemui.utils.MzBlurUtils", "setBackgroundBlurDrawable", chain -> {
            View view=(View)chain.getArg(0);
            if (!target(view)) return chain.proceed();
            settings.accept(view.getContext()); Object[] args=chain.getArgs().toArray();
            args[4]=backgroundColor(view,(Integer)args[4],true);
            if (corners.getAsBoolean() && !landscapeClass.isInstance(view)) args[3]=radius(view);
            return chain.proceed(args);
        },View.class,int.class,float.class,float.class,int.class,boolean.class,int.class);
        try {
            Class<?> mzBlurClass = loader.loadClass("com.flyme.systemui.utils.MzBlurUtils");
            for (Method method : mzBlurClass.getDeclaredMethods()) {
                if (!method.getName().equals("setBackgroundBlurDrawable") || method.getParameterCount() != 10) continue;
                installer.hook("com.flyme.systemui.utils.MzBlurUtils", "setBackgroundBlurDrawable", chain -> {
                    View view=(View)chain.getArg(0);
                    if (!target(view)) return chain.proceed();
                    settings.accept(view.getContext());
                    if (shouldSuppressCardBlur(view)) {
                        Object[] args=chain.getArgs().toArray();
                        args[1]=0;
                        return chain.proceed(args);
                    }
                    if (!blurEnabled.getAsBoolean()) return chain.proceed();
                    Object[] args=chain.getArgs().toArray();
                    args[1]=Math.max(0, blurRadius.getAsInt()) * ModuleSettings.BLUR_SCALE;
                    return chain.proceed(args);
                }, method.getParameterTypes());
                break;
            }
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot hook MzBlurUtils full setBackgroundBlurDrawable", error);
        }
        if (wallpaperBlurRadiusMethod != null) {
            installer.hook("com.flyme.systemui.wallpaper.LockscreenWallpaperManager", "setWallpaperBlurBgRadius", chain -> {
                Object owner = chain.getThisObject();
                wallpaperManagerRef = new WeakReference<>(owner);
                int nativeRadius = (Integer) chain.getArg(0);
                if (!applyingWallpaperBlur) lastWallpaperNativeRadius = nativeRadius;
                if (wallpaperContextField != null) {
                    try {
                        Context ctx = (Context) wallpaperContextField.get(owner);
                        if (ctx != null) settings.accept(ctx);
                    } catch (IllegalAccessException ignored) {}
                }
                if (!blurEnabled.getAsBoolean() || nativeRadius <= 0) return chain.proceed();
                float ratio = Math.max(0f, Math.min(1f, nativeRadius / 80f));
                int custom = Math.round(ratio * Math.max(0, blurRadius.getAsInt()) * ModuleSettings.BLUR_SCALE);
                return chain.proceed(new Object[]{custom});
            }, int.class);
            try {
                Class<?> collector = loader.loadClass(
                        "com.flyme.systemui.wallpaper.LockscreenWallpaperManager$setNotificationShadeWindowView$9$2");
                for (Method m : collector.getDeclaredMethods()) deoptimize.accept(m);
            } catch (ClassNotFoundException ignored) {}
        }
        installer.hook("com.flyme.systemui.wallpaper.WallpaperBlurDrawableManager", "addBlurDrawableTo", chain -> {
            View view=(View)chain.getArg(0);
            if (!target(view)) return chain.proceed();
            settings.accept(view.getContext()); Object[] args=chain.getArgs().toArray();
            args[1]=backgroundColor(view,(Integer)args[1],true);
            if (corners.getAsBoolean() && !landscapeClass.isInstance(view)) args[2]=radius(view);
            return chain.proceed(args);
        },View.class,int.class,float.class);
        installer.hook("com.flyme.systemui.wallpaper.WallpaperBlurDrawableManager", "setAllForegroundColor", chain -> {
            View view=(View)chain.getArg(0);
            if (!target(view)) return chain.proceed();
            settings.accept(view.getContext());
            return chain.proceed(new Object[]{view,backgroundColor(view,(Integer)chain.getArg(1),true)});
        },View.class,int.class);
    }

    private BackgroundCorners updateBackgroundCorners(View view) throws ReflectiveOperationException {
        BackgroundCorners state=backgroundCorners.get(view);
        if (!corners.getAsBoolean()) {
            if (state!=null) { state.restore(view); backgroundCorners.remove(view); }
            return null;
        }
        if (state==null) {
            state=new BackgroundCorners();
            backgroundCorners.put(view,state);
        }
        state.update(view);
        return state;
    }

    private final class BackgroundCorners {
        final NotificationCornerPath shape=new NotificationCornerPath();
        ViewOutlineProvider original;
        boolean clip;
        final ViewOutlineProvider outline=new ViewOutlineProvider() {
            @Override public void getOutline(View view,Outline result) { result.setPath(shape.path); }
        };
        void update(View view) throws ReflectiveOperationException {
            Rect bounds=(Rect)backgroundBounds.invoke(view);
            float rt,rb;
            if (nativeBackground.get(view) instanceof android.graphics.drawable.LayerDrawable) {
                float[] radii=(float[])backgroundRadii.get(view);
                rt=radii[0]; rb=radii[4];
            } else rt=rb=((Number)backgroundRadius.get(view)).floatValue();
            int generation=shape.path.getGenerationId();
            shape.update(bounds.left,bounds.top,bounds.right,bounds.bottom,rt,rb);
            if (view.getOutlineProvider()!=outline) {
                original=view.getOutlineProvider(); clip=view.getClipToOutline();
                view.setOutlineProvider(outline); view.setClipToOutline(true);
            } else if (generation!=shape.path.getGenerationId()) view.invalidateOutline();
        }
        void restore(View view) {
            if (view.getOutlineProvider()==outline) {
                view.setOutlineProvider(original); view.setClipToOutline(clip); view.invalidateOutline();
            }
        }
    }

    private boolean isDismissIcon(ImageView icon) {
        int id=icon.getId();
        if(id==View.NO_ID || id==0)return false;
        Resources resources=icon.getResources();
        SparseBooleanArray ids=dismissIds.get(resources);
        if(ids==null) { ids=new SparseBooleanArray(); dismissIds.put(resources,ids); }
        int index=ids.indexOfKey(id);
        if(index>=0)return ids.valueAt(index);
        boolean dismiss=false;
        try {
            String name=resources.getResourceEntryName(id);
            dismiss=name.equals("dismiss_view") || name.equals("filter_dismiss_view");
        } catch(Resources.NotFoundException ignored) { }
        ids.put(id,dismiss);
        return dismiss;
    }
    private State observe(View view) {
        WeakReference<State> reference=states.get(view); State state=reference==null?null:reference.get();
        if (state==null) {
            state=new State(view); states.put(view,new WeakReference<>(state));
            view.addOnAttachStateChangeListener(state);
            if(view.isAttachedToWindow()) state.onViewAttachedToWindow(view);
        }
        return state;
    }
    void configureHeader(Object wrapper, View content) throws ReflectiveOperationException {
        if (headerRoundableState == null) headerRoundableState = wrapper.getClass().getField("mRoundableState");
        Object state=headerRoundableState.get(wrapper);
        if(state==null)return;
        if (setMaxRadiusMethod == null) setMaxRadiusMethod = state.getClass().getMethod("setMaxRadius", float.class);
        if(corners.getAsBoolean()) {
            headerRadii.putIfAbsent(wrapper,maxRadius.getFloat(state));
            setMaxRadiusMethod.invoke(state,radius(content));
        } else {
            Float original=headerRadii.remove(wrapper);
            if(original!=null)setMaxRadiusMethod.invoke(state,original);
        }
    }
    float imageRadius(View view,float nativeRadius) {
        if(corners.getAsBoolean()) { imageRadii.put(view,nativeRadius); return radius(view); }
        imageRadii.remove(view); return nativeRadius;
    }
    void configureMediaMask(View view) {
        if(view.getBackground() instanceof GradientDrawable gradient) {
            if(corners.getAsBoolean()) {
                maskRadii.putIfAbsent(view,gradient.getCornerRadius());
                gradient.mutate(); gradient.setCornerRadius(radius(view));
            } else {
                Float original=maskRadii.remove(view); if(original!=null)gradient.setCornerRadius(original);
            }
        }
    }
    void refresh() {
        for (View view:new ArrayList<>(backgroundCorners.keySet())) {
            try { updateBackgroundCorners(view); view.invalidate(); }
            catch (ReflectiveOperationException error) { log.accept("Cannot refresh natural notification corners",error); }
        }
        try {
            for(Object wrapper:new ArrayList<>(headerRadii.keySet()))
                configureHeader(wrapper,(View)wrapper.getClass().getField("mView").get(wrapper));
            for(View view:new ArrayList<>(maskRadii.keySet())) configureMediaMask(view);
            for(View view:new ArrayList<>(imageRadii.keySet())) {
                float target=corners.getAsBoolean()?radius(view):imageRadii.remove(view);
                // Calling the public setter passes through our hook; preserve its native input.
                float original=imageRadii.getOrDefault(view,target);
                view.getClass().getMethod("setRound",float.class).invoke(view,original);
            }
        } catch(ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot refresh notification header or media mask corners",error);
        }
        for (WeakReference<State> reference:new ArrayList<>(states.values())) {
            State state=reference.get(); if(state!=null) state.update();
        }
        Object wpManager = wallpaperManagerRef.get();
        if (wpManager != null && wallpaperBlurRadiusMethod != null && lastWallpaperNativeRadius > 0) {
            applyingWallpaperBlur = true;
            try { wallpaperBlurRadiusMethod.invoke(wpManager, lastWallpaperNativeRadius); }
            catch (ReflectiveOperationException | RuntimeException ignored) {}
            finally { applyingWallpaperBlur = false; }
        }
    }
    private final class State implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        final WeakReference<View> owner;
        final boolean media, landscape;
        boolean saved, running, failed;
        float originalRadius, originalMax;
        int lastColor=Integer.MIN_VALUE;
        float lastRadius=-1;
        boolean lastLight, lastCorners, lastFloating, lastBlurEnabled, lastSuppressCardBlur;
        int lastBlurRadius=-1;
        Drawable tintedLandscape;
        ColorFilter originalLandscapeFilter;
        ViewTreeObserver observer;
        ViewOutlineProvider originalOutline;
        boolean originalClip;
        final ViewOutlineProvider outline=new ViewOutlineProvider() {
            final NotificationCornerPath shape=new NotificationCornerPath();
            @Override public void getOutline(View view,Outline result) {
                result.setPath(shape.update(0,0,view.getWidth(),view.getHeight(),radius(view),radius(view)));
            }
        };
        State(View view) {
            owner=new WeakReference<>(view); media=mediaClass.isInstance(view);
            landscape=landscapeClass.isInstance(view);
        }
        @Override public void onViewAttachedToWindow(View view) {
            if(observer==view.getViewTreeObserver() && observer.isAlive())return;
            observer=view.getViewTreeObserver(); observer.addOnPreDrawListener(this);
        }
        @Override public void onViewDetachedFromWindow(View view) {
            if(observer!=null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer=null; failed=false;
        }
        @Override public boolean onPreDraw() {
            View view = owner.get();
            if (view == null || !view.isShown()) return true;
            update();
            return true;
        }
        void prepare() throws ReflectiveOperationException {
            View view=owner.get(); if(view==null)return;
            if(corners.getAsBoolean()) {
                float targetRadius=radius(view);
                if(!saved) {
                    originalRadius=landscape?0:media?mediaRadius.getFloat(view):clipRadius.getInt(view);
                    if(!media && !landscape && roundable.get(view)!=null) originalMax=maxRadius.getFloat(roundable.get(view));
                    originalOutline=view.getOutlineProvider(); originalClip=view.getClipToOutline(); saved=true;
                }
                if(media || landscape) {
                    if(media) mediaRadius.setFloat(view,targetRadius);
                    view.setOutlineProvider(outline); view.setClipToOutline(true);
                } else {
                    clipRadius.setInt(view,Math.round(targetRadius));
                    Object state=roundable.get(view); if(state!=null)maxRadius.setFloat(state,targetRadius);
                }
            } else if(saved) {
                if(media || landscape) {
                    if(media) mediaRadius.setFloat(view,originalRadius);
                    if(view.getOutlineProvider()==outline) { view.setOutlineProvider(originalOutline); view.setClipToOutline(originalClip); }
                } else {
                    clipRadius.setInt(view,Math.round(originalRadius));
                    Object state=roundable.get(view); if(state!=null)maxRadius.setFloat(state,originalMax);
                }
                saved=false;
            }
        }
        boolean lastNight;
        void restoreLandscapeTint() {

            if (tintedLandscape != null) {
                tintedLandscape.setColorFilter(originalLandscapeFilter);
                tintedLandscape = null;
                originalLandscapeFilter = null;
            }
        }
        void finish() throws ReflectiveOperationException {
            View view=owner.get(); if(view==null)return;
            if(!landscape && (corners.getAsBoolean() || lastCorners)) {
                if(media) view.invalidateOutline();
                else if(flymeBackground.get(view)!=null)applyRoundness.invoke(view);
            }
            boolean isFloating=floating(view);
            if(enabled(view)) {
                if(media || landscape) {
                    Drawable drawable=view.getBackground();
                    if(drawable!=null && !drawable.getClass().getName().endsWith("BackgroundBlurDrawable")
                            && !drawable.getClass().getName().endsWith("WallpaperBlurDrawable")) {
                        int tint=backgroundColor(view,color(view,false),false);
                        if(landscape) {
                            tintedLandscape=drawable.mutate();
                            originalLandscapeFilter=tintedLandscape.getColorFilter();
                            tintedLandscape.setColorFilter(new PorterDuffColorFilter(tint,PorterDuff.Mode.SRC_IN));
                        } else drawable.mutate().setTint(tint);
                    }
                } else if(isFloating || pushBackground.get(view)==null) {
                    Object background=flymeBackground.get(view);
                    if(background!=null && nativeBackground.get(background) instanceof Drawable drawable
                            && !drawable.getClass().getName().endsWith("BackgroundBlurDrawable")
                            && !drawable.getClass().getName().endsWith("WallpaperBlurDrawable"))
                        tintNoBlur.invoke(background,backgroundColor(view,color(view,false),false));
                }
            }
            lastColor=color(view,true); lastLight=enabled(view); lastCorners=corners.getAsBoolean();
            lastFloating=isFloating; lastNight=night(view);
            lastRadius=lastCorners?radius(view):-1f;
            lastBlurEnabled=blurEnabled.getAsBoolean();
            lastBlurRadius=lastBlurEnabled?blurRadius.getAsInt():-1;
            lastSuppressCardBlur=shadeBackdropShrunk.getAsBoolean() && !isFloating;
        }
        void update() {
            View view=owner.get(); if(view==null || running || failed || !view.isAttachedToWindow())return;
            boolean currentCorners=corners.getAsBoolean(), currentLight=enabled(view);
            boolean currentBlurEnabled=blurEnabled.getAsBoolean();
            int currentBlurRadius=currentBlurEnabled?blurRadius.getAsInt():-1;
            boolean currentFloating;
            try { currentFloating=floating(view); }
            catch(ReflectiveOperationException error) {
                failed=true; log.accept("Cannot resolve floating notification state",error); return;
            }
            boolean currentSuppressCardBlur=shadeBackdropShrunk.getAsBoolean() && !currentFloating;
            boolean changed=night(view)!=lastNight || currentFloating!=lastFloating || currentCorners!=lastCorners || currentLight!=lastLight
                    || currentBlurEnabled!=lastBlurEnabled || currentBlurRadius!=lastBlurRadius
                    || currentSuppressCardBlur!=lastSuppressCardBlur
                    || (currentLight && color(view,true)!=lastColor) || (currentCorners && radius(view)!=lastRadius);
            if(!changed)return;
            running=true;
            try {
                if(media)mediaBackground.invoke(view);
                else if(landscape)landscapeBackground.invoke(view);
                else rowBackground.invoke(view);
                view.requestLayout();
            }
            catch(ReflectiveOperationException | RuntimeException error) {
                failed=true; log.accept("Cannot update notification appearance",error);
            } finally { running=false; }
        }
    }
}
