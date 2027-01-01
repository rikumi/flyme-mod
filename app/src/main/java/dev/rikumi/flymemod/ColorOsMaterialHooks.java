package dev.rikumi.flymemod;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.SeekBar;
import android.widget.ImageView;
import android.view.ViewTreeObserver;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.*;

final class ColorOsMaterialHooks {

    private static final int TILE_CONTOUR_TAG = 0x7e464d01;
    private static final Map<Class<?>, Map<String, Optional<Field>>> FIELD_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<android.content.res.Resources, Map<String, Integer>> resourceIds = new WeakHashMap<>();
    private final TileCornerHooks corners;
    private final Consumer<Context> settings;
    private final BooleanSupplier contourEnabled, splitNetworkEnabled, notificationEnabled;
    private final IntSupplier notificationLightOpacity, notificationDarkOpacity;
    private final ToDoubleFunction<View> notificationRadius;
    private final Map<ImageView, ButtonStyle> notificationButtons = new WeakHashMap<>();
    private final Map<ImageView, DeleteBadgeDrawable> deleteBadges = new WeakHashMap<>();
    private final Map<View, Contour> notificationContours = new WeakHashMap<>();
    private final Set<View> notificationErrors = Collections.newSetFromMap(new WeakHashMap<>());
    private final BiConsumer<String, Throwable> log;
    private final Map<View, Host> hosts = new WeakHashMap<>();
    private final Set<View> mediaViews = Collections.newSetFromMap(new WeakHashMap<>());
    private final ClassLoader loader;
    private final MediaSwipeCornerHooks mediaSwipeCorners;
    private final Map<String, String> sources = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, BitmapShader> sharedTileMasks = new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, BitmapShader> eldest) { return size() > 16; }
    };
    private final java.util.concurrent.atomic.AtomicBoolean assetsPrewarmed = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile Context assets;
    private final Class<?> notificationOutline, notificationBackgroundClass, mediaClass, brightnessSliderClass, smoothDrawableClass, notificationStackClass;
    private final Method childNeedsClipping, customChildClipPath, notificationClipPath, generatePath, dismissCutoutPath;
    private final Field outlinePath;

    ColorOsMaterialHooks(ClassLoader loader, Consumer<Context> settings,
            BooleanSupplier contour, BooleanSupplier splitNetwork, BooleanSupplier notification, IntSupplier notificationLightOpacity, IntSupplier notificationDarkOpacity,
            TileCornerHooks corners, ToDoubleFunction<View> notificationRadius, BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        this.corners = corners; this.loader = loader; this.settings = settings; contourEnabled = contour; splitNetworkEnabled = splitNetwork; notificationEnabled = notification; this.log = log;
        this.notificationLightOpacity = notificationLightOpacity; this.notificationDarkOpacity = notificationDarkOpacity;
        this.notificationRadius = notificationRadius;
        // Carousel clipping follows the card's corner setting, independently of contour lighting.
        mediaSwipeCorners = new MediaSwipeCornerHooks(loader, settings, notificationRadius);
        notificationOutline = loader.loadClass("com.android.systemui.statusbar.notification.row.ExpandableOutlineView");
        notificationBackgroundClass = loader.loadClass("com.android.systemui.statusbar.notification.row.NotificationBackgroundView");
        mediaClass = loader.loadClass("com.flyme.systemui.media.controls.ui.view.MediaCarouseTransitionLayout");
        brightnessSliderClass = loader.loadClass("com.android.systemui.settings.brightness.BrightnessSliderView");
        smoothDrawableClass = StepOsCompat.tryLoadClass(loader, "com.android.systemui.qs.CustomSmoothCornerDrawable");
        notificationStackClass = loader.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
        childNeedsClipping = notificationOutline.getMethod("childNeedsClipping",View.class);
        customChildClipPath = notificationOutline.getMethod("getCustomClipPath",View.class);
        notificationClipPath = notificationOutline.getMethod("getClipPath",boolean.class);
        Class<?> generator = loader.loadClass("com.meizu.common.util.SmoothCornerPathGenerator");
        generatePath = generator.getMethod("genSmoothCornerPath", float.class, float.class,
                float.class, float.class, float.class, float.class, boolean.class);
        outlinePath = Outline.class.getField("mPath");
        Method cutout = null;
        try { cutout = notificationBackgroundClass.getMethod("calculateDismissButtonCutoutPath", Rect.class); }
        catch (NoSuchMethodException ignored) {}
        dismissCutoutPath = cutout;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer) throws ReflectiveOperationException {
        if (Build.VERSION.SDK_INT < 33) return;
        ShadeMotionBudget.addSettledListener(this::refresh);
        mediaSwipeCorners.install(installer);
        String tile = "com.flyme.systemui.controlcenter.qs.UnifiedQSTileView";
        loader.loadClass(tile).getDeclaredMethod("getMDeleteBadge");
        installer.hook(tile, "getMDeleteBadge", chain -> {
            Object result = chain.proceed();
            if (result instanceof ImageView badge && !deleteBadges.containsKey(badge)) {
                settings.accept(badge.getContext());
                DeleteBadgeDrawable styled = new DeleteBadgeDrawable(badge, badge.getDrawable());
                deleteBadges.put(badge, styled);
                badge.setImageDrawable(styled);
            }
            return result;
        });
        String header = "com.flyme.systemui.statusbar.phone.StatusBarHeaderView";
        for (String method : new String[]{"onFinishInflate", "updateResources", "updateEditButtonPosition"}) {
            installer.hook(header, method, chain -> {
                Object result = chain.proceed();
                observeHeaderButtons((View) chain.getThisObject());
                return result;
            });
        }
        String stack = "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout";
        for (String method : new String[]{"setDismissView", "setFilterDismissView"}) {
            loader.loadClass(stack).getDeclaredMethod(method, ImageView.class);
            installer.hook(stack, method, chain -> {
                Object result = chain.proceed();
                if (chain.getArg(0) instanceof ImageView button) observeButton(button);
                return result;
            }, ImageView.class);
        }
        String menu = "com.android.systemui.statusbar.notification.row.NotificationMenuRow$NotificationMenuItem";
        loader.loadClass(menu).getDeclaredMethod("getMenuView");
        installer.hook(menu, "getMenuView", chain -> {
            Object result = chain.proceed();
            if (result instanceof ImageView button && "deletenotification".equals(button.getTag())) observeButton(button);
            return result;
        });
        View.class.getDeclaredMethod("invalidateOutline");
        installer.hook("android.view.View", "invalidateOutline", chain -> {
            Object result = chain.proceed();
            if (hosts.isEmpty()) return result;
            View view = (View) chain.getThisObject();
            Host host = hosts.get(view);
            if (host != null && host.outline != null) {
                host.outline.maskWidth = 0;
                host.outline.invalidateSelf();
            }
            return result;
        });

        installer.hook("com.android.systemui.statusbar.notification.row.NotificationBackgroundView", "onDraw", chain -> {
            Object result = chain.proceed();
            View view = (View) chain.getThisObject();
            settings.accept(view.getContext());
            if (!notificationEnabled.getAsBoolean()) {
                if (!notificationContours.isEmpty()) {
                    Contour previous = notificationContours.get(view);
                    if (previous != null) previous.renderCache.clear();
                }
                return result;
            }
            ShadeMotionBudget.beginFrameIfNeeded();
            try {
                Drawable background = (Drawable) field(view, "mBackground");
                if (background == null || background.getBounds().isEmpty()) return result;
                Rect bounds = background.getBounds();
                Canvas canvas = (Canvas) chain.getArg(0);
                int saved = canvas.save();
                try {
                    if (!(Boolean) field(view, "mExpandAnimationRunning")) {
                        int height = ((Number) field(view, "mActualHeight")).intValue();
                        if (height < 0) height = view.getHeight();
                        canvas.clipRect(0, ((Number) field(view, "mClipTopAmount")).intValue(), view.getWidth(),
                                height - ((Number) field(view, "mClipBottomAmount")).intValue());
                    }
                    if ((Boolean) field(view, "mDrawDismissButtonCutout") && dismissCutoutPath != null) {
                        canvas.clipPath((Path) dismissCutoutPath.invoke(view, bounds));
                    }
                    Contour contour = notificationContours.get(view);
                    if (contour == null) {
                        contour = new Contour(view);
                        notificationContours.put(view, contour);
                    }
                    Rect visible = contour.notificationBounds(view,canvas,bounds);
                    if (visible.isEmpty()) return result;
                    contour.setBounds(0, 0, visible.width(), visible.height());
                    contour.setAlpha(((Number) field(view, "mDrawableAlpha")).intValue());
                    canvas.translate(visible.left, visible.top);
                    contour.draw(canvas);
                } finally { canvas.restoreToCount(saved); }
            } catch (Exception | LinkageError error) {
                // Use the same once-per-host logging policy as control-center contours.
                if (notificationErrors.add(view)) log.accept("Cannot render ColorOS notification contour", error);
            }
            return result;
        }, Canvas.class);
        String notificationRow = "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow";
        Class<?> notificationRowClass = loader.loadClass(notificationRow);
        Method swipeTranslation = notificationRowClass.getDeclaredMethod("getTranslation");
        notificationRowClass.getDeclaredMethod("setTranslation",float.class);
        notificationRowClass.getDeclaredMethod("resetTranslation");
        for (String method : new String[]{"setTranslation", "setTranslationX", "resetTranslation"}) {
            installer.hook(notificationRow, method, chain -> {
                View row = (View)chain.getThisObject();
                if (!notificationEnabled.getAsBoolean()) return chain.proceed();
                float previous = ((Number)swipeTranslation.invoke(row)).floatValue();
                float previousRow = row.getTranslationX();
                Object result = chain.proceed();
                if (((Number)swipeTranslation.invoke(row)).floatValue()!=previous || row.getTranslationX()!=previousRow)
                    invalidateNotificationContours(row);
                return result;
            }, method.equals("resetTranslation") ? new Class<?>[0] : new Class<?>[]{float.class});
        }
        Class<?> state = loader.loadClass("com.android.systemui.plugins.qs.QSTile$State");
        for (String name : new String[]{"com.android.systemui.qs.tileimpl.QSTileViewImpl",
                "com.flyme.systemui.qs.tileimpl.FlymeCustomQSTileView"}) {
            installer.hook(name, "updateResources", chain -> {
                Object result = chain.proceed(); track((View) chain.getThisObject()); return result;
            });
            installer.hook(name, "handleStateChanged", chain -> {
                Object result = chain.proceed();
                View view = (View) chain.getThisObject();
                if (hosts.containsKey(view)) apply(view, false);
                else track(view);
                return result;
            }, state);
        }
        // Controllers supply the two card roots after XML inflation; initialize() binds the sliders later.
        for (String panel : new String[]{"com.flyme.systemui.controlcenter.phone.MzQSPanel",
                "com.flyme.systemui.controlcenter.phone.MzQQSPanel"}) {
            Class<?> panelClass = loader.loadClass(panel);
            panelClass.getDeclaredMethod("initialize");
            panelClass.getField("mBrightnessView"); panelClass.getField("mVolumeView");
            installer.hook(panel, "initialize", chain -> {
                Object result = chain.proceed(); Object owner = chain.getThisObject();
                if (field(owner, "mConnectivityTilesWrapper") instanceof View wrapper) track(wrapper, 1);
                for (String name : new String[]{"mBrightnessView", "mVolumeView"})
                    if (field(owner, name) instanceof View card) track(card);
                return result;
            });
            for (String setter : new String[]{"setBrightnessView", "setVolumeView"}) {
                panelClass.getDeclaredMethod(setter, View.class);
                installer.hook(panel, setter, chain -> {
                    Object result = chain.proceed();
                    if (chain.getArg(0) instanceof View card) track(card);
                    return result;
                }, View.class);
            }
        }
        installer.hook("com.flyme.systemui.media.controls.ui.view.MediaCarouseTransitionLayout", "setBackground", chain -> {
            Object result = chain.proceed(); track((View) chain.getThisObject()); return result;
        });
        installer.hook("com.android.systemui.util.animation.TransitionLayout", "applyCurrentState", chain -> {
            Object result = chain.proceed();
            View view = (View) chain.getThisObject();
            if (isMedia(view)) apply(view, false); // updateBounds bypasses ordinary layout listeners.
            return result;
        });
        String mediaHandler = "com.android.systemui.media.controls.ui.view.MediaCarouselScrollHandler";
        for (String method : new String[]{"setContentTranslation", "onMediaScrollingChanged",
                "setCarouselBounds", "updateClipToOutline"}) {
            for (Method target : loader.loadClass(mediaHandler).getDeclaredMethods()) {
                if (!target.getName().equals(method)) continue;
                installer.hook(mediaHandler, method, chain -> {
                    Object result = chain.proceed();
                    invalidateMediaWithin((View) field(chain.getThisObject(), "scrollView"));
                    return result;
                }, target.getParameterTypes());
            }
        }
        String mediaContainer = "com.android.systemui.statusbar.notification.stack.MediaContainerView";
        installer.hook(mediaContainer, "updateClipping", chain -> {
            View view = (View) chain.getThisObject();
            int previous = ((Number) field(view, "clipHeight")).intValue();
            Object result = chain.proceed();
            if (previous != ((Number) field(view, "clipHeight")).intValue()) invalidateMediaWithin(view);
            return result;
        });
        for (String method : new String[]{"setCustomScaleX", "setCustomScaleY", "setCustomTranslationY", "setTranslationY"}) {
            installer.hook(mediaContainer, method, chain -> {
                View view = (View) chain.getThisObject();
                float oldX = view.getScaleX(), oldY = view.getScaleY(), oldTranslation = view.getTranslationY();
                Object result = chain.proceed();
                if (oldX != view.getScaleX() || oldY != view.getScaleY() || oldTranslation != view.getTranslationY())
                    invalidateMediaWithin(view);
                return result;
            }, float.class);
        }
        installer.hook("com.android.systemui.statusbar.notification.row.ExpandableView", "onLayout", chain -> {
            Object result = chain.proceed();
            View view = (View) chain.getThisObject();
            if (view.getClass().getName().equals(mediaContainer)) invalidateMediaWithin(view);
            return result;
        }, boolean.class, int.class, int.class, int.class, int.class);
        for (String method : new String[]{"updateRoundedClipPath", "updateUseRoundedRectClipping"}) {
            installer.hook(stack, method, chain -> {
                Object result = chain.proceed(); invalidateMediaWithin((View) chain.getThisObject()); return result;
            });
        }
    }

    void refresh() {
        mediaSwipeCorners.refresh();
        for (View view : new ArrayList<>(hosts.keySet())) if (view != null) apply(view);
        for (View view : new ArrayList<>(notificationContours.keySet())) if (view != null) view.invalidate();
        for (ButtonStyle button : new ArrayList<>(notificationButtons.values())) button.update();
        for (DeleteBadgeDrawable badge : new ArrayList<>(deleteBadges.values())) badge.invalidateSelf();
    }

    private void observeButton(ImageView view) {
        ButtonStyle style = notificationButtons.get(view);
        if (style == null) {
            style = new ButtonStyle(view);
            notificationButtons.put(view, style);
            view.addOnAttachStateChangeListener(style);
            if (view.isAttachedToWindow()) style.onViewAttachedToWindow(view);
        }
        style.update();
    }

    private boolean isMedia(View view) {
        return mediaClass.isInstance(view);
    }
    private void invalidateMediaWithin(View ancestor) {
        if (!notificationEnabled.getAsBoolean()) return;
        for (View media : new ArrayList<>(mediaViews)) {
            for (android.view.ViewParent parent = media.getParent(); parent instanceof View view; parent = view.getParent()) {
                if (view == ancestor) {
                    Host host = hosts.get(media);
                    if (host != null && host.outline != null) host.outline.invalidateSelf();
                    media.invalidate(); break;
                }
            }
        }
    }

    private void invalidateNotificationContours(View row) throws ReflectiveOperationException {
        invalidateMediaWithin(row);

        for (String name : new String[]{"mBackgroundNormal", "mBackgroundFlyme", "mBackgroundStepOS"})
            if (optionalField(row, name) instanceof View background) background.invalidate();
        Object collapsed = optionalField(row, "mGroupCollapse");
        if (collapsed != null) {
            for (String name : new String[]{"mBackgroundFlyme", "mBackgroundStepOS"})
                if (optionalField(collapsed, name) instanceof View background) background.invalidate();
        }
    }

    private final class ButtonStyle implements View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
        final WeakReference<ImageView> owner;
        Drawable original;
        NotificationButtonDrawable styled;
        int previousOpacity = -1;
        boolean failed;
        ButtonStyle(ImageView view) { owner = new WeakReference<>(view); }
        public void onViewAttachedToWindow(View view) {
            view.removeOnLayoutChangeListener(this);
            view.addOnLayoutChangeListener(this);
            update();
        }
        public void onViewDetachedFromWindow(View view) {
            view.removeOnLayoutChangeListener(this);
        }
        public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            if (v.isShown()) update();
        }
        void update() {
            ImageView view = owner.get(); if (view == null || failed) return;
            settings.accept(view.getContext());
            if (!notificationEnabled.getAsBoolean()) {
                if (styled != null && view.getDrawable() == styled) view.setImageDrawable(original);
                styled = null; original = null; previousOpacity = -1;
                return;
            }
            try {
                if (view.getDrawable() != styled || styled == null) {
                    original = view.getDrawable();
                    styled = new NotificationButtonDrawable(view, original);
                    view.setImageDrawable(styled);
                    previousOpacity = -1;
                }
                boolean night = (view.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
                int value = NotificationBackgroundOpacity.effective(notificationLightOpacity.getAsInt(), notificationDarkOpacity.getAsInt(), night);
                if (value != previousOpacity) {
                    styled.backgroundColor = NotificationBackgroundOpacity.color(value, true);
                    styled.invalidateSelf(); previousOpacity = value;
                }
            } catch (Exception | LinkageError error) {
                failed = true;
                log.accept("Cannot style notification dismiss button", error);
            }
        }
    }

    private final class DeleteBadgeDrawable extends Drawable {
        final WeakReference<View> owner;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final int width, height;
        Contour contour;
        int alpha = 255;
        boolean failed;
        DeleteBadgeDrawable(View view, Drawable original) {
            owner = new WeakReference<>(view);
            int size = Math.round(24f * view.getResources().getDisplayMetrics().density);
            width = original != null && original.getIntrinsicWidth() > 0 ? original.getIntrinsicWidth() : size;
            height = original != null && original.getIntrinsicHeight() > 0 ? original.getIntrinsicHeight() : size;
        }
        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            View view = owner.get();
            if (view == null || bounds.isEmpty()) return;
            int saved = canvas.save();
            if (alpha < 255) canvas.saveLayerAlpha(bounds.left, bounds.top, bounds.right, bounds.bottom, alpha);
            canvas.translate(bounds.left, bounds.top);
            float sx = bounds.width() / 24f, sy = bounds.height() / 24f;
            paint.setColor(0xff808080);
            canvas.drawOval(3f * sx, 3f * sy, 21f * sx, 21f * sy, paint);
            if (contourEnabled.getAsBoolean() && !failed && canvas.isHardwareAccelerated()) {
                int stroke = canvas.save();
                try {
                    if (contour == null) contour = new Contour(view, true);
                    canvas.translate(3f * sx, 3f * sy);
                    contour.setBounds(0, 0, Math.round(18f * sx), Math.round(18f * sy));
                    contour.draw(canvas);
                } catch (Exception | LinkageError error) {
                    failed = true;
                    log.accept("Cannot render control-center delete badge contour", error);
                } finally { canvas.restoreToCount(stroke); }
            }
            paint.setColor(Color.WHITE);
            canvas.drawRoundRect(7f * sx, 11f * sy, 17f * sx, 13f * sy, .5f * sx, .5f * sy, paint);
            canvas.restoreToCount(saved);
        }
        @Override public int getIntrinsicWidth() { return width; }
        @Override public int getIntrinsicHeight() { return height; }
        @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
        @Override public int getAlpha() { return alpha; }
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private final class NotificationButtonDrawable extends Drawable {
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), cross = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Contour contour;
        final int width, height;
        int backgroundColor, alpha = 255;
        NotificationButtonDrawable(View view, Drawable original) throws Exception {
            int nativeSize = Math.round(48f * view.getResources().getDisplayMetrics().density);
            width = original != null && original.getIntrinsicWidth() > 0 ? original.getIntrinsicWidth() : nativeSize;
            height = original != null && original.getIntrinsicHeight() > 0 ? original.getIntrinsicHeight() : nativeSize;
            contour = new Contour(view, true, true);
            cross.setColor(Color.WHITE); cross.setStrokeWidth(3f); cross.setStrokeCap(Paint.Cap.ROUND);
        }
        public void draw(Canvas canvas) {
            Rect bounds = getBounds(); if (bounds.isEmpty()) return;
            int saved = canvas.save();
            int layer = alpha < 255 ? canvas.saveLayerAlpha(bounds.left,bounds.top,bounds.right,bounds.bottom,alpha) : -1;
            canvas.translate(bounds.left,bounds.top); canvas.scale(bounds.width()/48f,bounds.height()/48f);
            fill.setColor(backgroundColor); canvas.drawCircle(24f,24f,23f,fill);

            int strokeSave = canvas.save();
            canvas.translate(1f,1f);
            canvas.scale(48f/bounds.width(),48f/bounds.height());
            contour.setBounds(0,0,Math.round(bounds.width()*46f/48f),Math.round(bounds.height()*46f/48f));
            contour.draw(canvas); canvas.restoreToCount(strokeSave);
            canvas.drawLine(18.35f,18.35f,29.65f,29.65f,cross);
            canvas.drawLine(18.35f,29.65f,29.65f,18.35f,cross);
            if (layer != -1) canvas.restoreToCount(layer);
            canvas.restoreToCount(saved);
        }
        public int getIntrinsicWidth() { return width; }
        public int getIntrinsicHeight() { return height; }
        public void setAlpha(int value) { if (alpha != value) { alpha = value; invalidateSelf(); } }
        public void setColorFilter(ColorFilter filter) { } // Native tint must not recolor the white cross.
        public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // Invoked after SplitNetworkCardHooks has applied/restored each row's native background.
    void updateNetworkRows(View card) {
        try {
            track(card, 1);
            for (String name : new String[]{"wifiContainer", "bluetoothContainer"}) {
                if (field(card, name) instanceof View row) {
                    if (row.getParent() instanceof View parent && parent != card) track(parent, 1);
                    track(row, 2);
                }
            }
        } catch (ReflectiveOperationException error) { log.accept("Cannot bind split network contours", error); }
    }

    private void observeHeaderButtons(View header) {
        if (header == null) return;
        for (String name : new String[]{"mQsTilesSettingButton", "mQSTilesEditButton", "mQSNotificationFilterBtn"}) {
            try {
                if (optionalField(header, name) instanceof View button) track(button, 4);
            } catch (ReflectiveOperationException ignored) {}
        }
    }

    void observeDialog(View view) { track(view, 3); }
    private void track(View view) { track(view, 0); }
    private void track(View view, int networkRole) {
        settings.accept(view.getContext());
        prewarmAssets(view.getContext());
        if (isMedia(view)) mediaViews.add(view);
        if (corners != null && networkRole != 3 && networkRole != 4 && !isMedia(view)) corners.observe(view, networkRole);
        if (!hosts.containsKey(view)) {
            hosts.put(view, new Host());
            view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (l == ol && t == ot && r == or && b == ob) return;
                apply(v, false);
            });
            view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                public void onViewAttachedToWindow(View v) { apply(v); }
                public void onViewDetachedFromWindow(View v) { remove(v); }
            });
        }
        if (networkRole != 0) hosts.get(view).networkRole = networkRole;
        apply(view);
        if(networkRole==1)for(View candidate:new ArrayList<>(hosts.keySet())) {
            Host host=hosts.get(candidate);
            if(candidate!=null&&host!=null&&host.networkRole==1&&!networkContourVisible(candidate,host))
                remove(candidate);
        }
    }

    private void apply(View view) {
        apply(view, true);
    }

    private boolean networkContourVisible(View view, Host host) {
        boolean split=splitNetworkEnabled.getAsBoolean();
        if(host.networkRole==2)return split;
        if(host.networkRole!=1)return true;
        if(split)return false;

        for(android.view.ViewParent parent=view.getParent();parent instanceof View ancestor;parent=ancestor.getParent()) {
            Host owner=hosts.get(ancestor);
            if(owner!=null&&owner.networkRole==1)return false;
        }
        return true;
    }
    private void apply(View view, boolean invalidateMask) {
        if (Build.VERSION.SDK_INT < 33) return;
        Host host = hosts.get(view);
        if (host == null) return;
        try {
            boolean visible = networkContourVisible(view, host);
            boolean enabled = isMedia(view) ? notificationEnabled.getAsBoolean() : contourEnabled.getAsBoolean();
            if (!enabled || !visible) {
                remove(view);
            } else {
                if (host.outline == null) host.outline = new Contour(view, host.networkRole == 4);
                Object previous = view.getTag(TILE_CONTOUR_TAG);
                if (previous != host.outline) {
                    if (previous instanceof Drawable drawable) view.getOverlay().remove(drawable);
                    view.setTag(TILE_CONTOUR_TAG, host.outline);
                }

                if (host.outline.getCallback() == null) view.getOverlay().add(host.outline);

                if (invalidateMask) host.outline.maskWidth = 0;
                host.outline.setBounds(0, 0, view.getWidth(), view.getHeight());
                host.outline.invalidateSelf();
            }

        } catch (Exception | LinkageError error) { fail(view, error); }
    }

    private void remove(View view) {
        Host host = hosts.get(view);
        if (host == null) return;
        if (host.outline != null) {
            host.outline.renderCache.clear();
            view.getOverlay().remove(host.outline);
            if (view.getTag(TILE_CONTOUR_TAG) == host.outline) view.setTag(TILE_CONTOUR_TAG, null);
            host.outline = null;
        }

    }
    private void fail(View view, Throwable error) {
        Host host = hosts.get(view);
        if (host != null && !host.errorLogged) {
            host.errorLogged = true;
            log.accept("Cannot render ColorOS contour for " + view.getClass().getName(), error);
        }
    }
    private void prewarmAssets(Context host) {
        if (host == null || !(contourEnabled.getAsBoolean() || notificationEnabled.getAsBoolean())) return;
        if (!assetsPrewarmed.compareAndSet(false, true)) return;
        Context appContext = host.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                Context ctx = assets;
                if (ctx == null) {
                    ctx = appContext.createPackageContext("dev.rikumi.flymemod", 0);
                    assets = ctx;
                }
                for (String name : new String[]{"contour_round", "contour_native_path"}) {
                    if (!sources.containsKey(name)) {
                        try (java.io.InputStream input = ctx.getAssets().open("coloros_material/" + name + ".agsl")) {
                            sources.put(name, new String(input.readAllBytes(), StandardCharsets.UTF_8));
                        }
                    }
                }
            } catch (Exception ignored) {}
        }, "FlymeMod-contour-prewarm");
        t.setDaemon(true);
        t.start();
    }
    private String source(View view, String name) throws Exception {
        String cached = sources.get(name);
        if (cached != null) return cached;
        Context ctx = assets;
        if (ctx == null) {
            ctx = view.getContext().createPackageContext("dev.rikumi.flymemod", 0);
            assets = ctx;
        }
        try (java.io.InputStream input = ctx.getAssets().open("coloros_material/" + name + ".agsl")) {
            String value = new String(input.readAllBytes(), StandardCharsets.UTF_8); sources.put(name, value); return value;
        }
    }
    private static Field cachedField(Class<?> type, String name) {
        return FIELD_CACHE.computeIfAbsent(type, key -> new java.util.concurrent.ConcurrentHashMap<>())
                .computeIfAbsent(name, key -> {
            try { return Optional.of(type.getField(key)); }
            catch (NoSuchFieldException missing) { return Optional.empty(); }
        }).orElse(null);
    }
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Field field = cachedField(owner.getClass(), name);
        if (field == null) throw new NoSuchFieldException(name);
        return field.get(owner);
    }
    private static Object optionalField(Object owner, String name) throws IllegalAccessException {
        Field field = cachedField(owner.getClass(), name);
        return field == null ? null : field.get(owner);
    }
    private int resourceId(View view, String name, String type) {
        android.content.res.Resources resources = view.getResources();
        return resourceIds.computeIfAbsent(resources, key -> new HashMap<>())
                .computeIfAbsent(type + '/' + name,
                        key -> resources.getIdentifier(name, type, "com.android.systemui"));
    }
    private static boolean night(View view) { return (view.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES; }
    private Drawable nativeFill(View view, Drawable fallback) {

        if (notificationBackgroundClass.isInstance(view)) {
            try { if (field(view, "mBackground") instanceof Drawable drawable) return drawable; }
            catch (ReflectiveOperationException ignored) { }
        }
        try { if (optionalField(view, "backgroundDrawable") instanceof Drawable drawable) return drawable; }
        catch (ReflectiveOperationException ignored) { }
        return fallback;
    }
    private Drawable surface(View view, Drawable drawable) {
        drawable = nativeFill(view, drawable);
        if (drawable instanceof LayerDrawable layers) {
            int id = resourceId(view, "background", "id");
            Drawable surface = layers.findDrawableByLayerId(id);
            if (surface != null) drawable = surface;
        }
        while (drawable instanceof DrawableWrapper wrapper && wrapper.getDrawable() != null) drawable = wrapper.getDrawable();
        if (view instanceof SeekBar seek && seek.getProgressDrawable() instanceof LayerDrawable layers) {
            Drawable background = layers.findDrawableByLayerId(android.R.id.background);
            if (background != null) drawable = background;
        }
        return drawable;
    }
    private float radius(View view, Drawable drawable) {
        Host host = hosts.get(view);
        if (host != null && host.networkRole == 3 && drawable != null) {
            Outline outline = new Outline();
            drawable.getOutline(outline);
            if (!outline.isEmpty()) return outline.getRadius();
        }
        if (corners != null && corners.isEnabled() && !(host != null && host.networkRole == 3)
                && !notificationBackgroundClass.isInstance(view) && !mediaClass.isInstance(view))
            return corners.radius(view, view.getWidth(), view.getHeight());
        // Both slider cards use the root's native outline rather than the progress Drawable's rectangle.
        if (brightnessSliderClass.isInstance(view)) {
            int id = resourceId(view, "qs_corner_radius", "dimen");
            if (id != 0) return view.getResources().getDimension(id);
        }
        if (drawable instanceof GradientDrawable gradient && gradient.getCornerRadius() > 0) return gradient.getCornerRadius();
        if (drawable != null) {
            try { if (optionalField(drawable, "radius") instanceof Number value) return value.floatValue(); }
            catch (ReflectiveOperationException ignored) { }
        }
        try { if (optionalField(view, "mClipCornerRadius") instanceof Number value) return value.floatValue(); }
        catch (ReflectiveOperationException ignored) { }
        return 14f * view.getResources().getDisplayMetrics().density;
    }
    private static final class Host { Contour outline; int networkRole; boolean errorLogged; }

    private final class Contour extends Drawable implements View.OnAttachStateChangeListener {
        final WeakReference<View> owner;
        final boolean circularButton;
        final boolean isNotificationBg;
        final boolean notificationScene;
        final boolean isBrightnessSlider;
        RuntimeShader round, notificationRound, nativeCurve;
        Bitmap reusableMaskBitmap;
        Canvas reusableMaskCanvas;
        final Rect visibleBounds = new Rect(), canvasClip = new Rect(), outlineRect = new Rect();
        final NotificationCornerPath notificationShape = new NotificationCornerPath();
        final RectF mappedClip = new RectF();
        final Matrix toAncestor = new Matrix(), fromAncestor = new Matrix();
        final Outline ancestorOutline = new Outline();
        final MediaContourGeometry mediaGeometry;
        ViewOutlineProvider maskProvider;
        int maskWidth, maskHeight;
        float maskRadius = -1, maskStroke;
        boolean maskSmooth;
        Path maskSource;
        int maskGeneration;
        float maskSmoothness;
        final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final ContourMaskCache renderedMask = new ContourMaskCache();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final ContourRenderCache renderCache = new ContourRenderCache();
        long shaderGeneration;
        int alpha = 255;
        RuntimeShader configuredShader;
        int configuredWidth, configuredHeight;
        float configuredRadius, configuredStroke;
        boolean configuredNight, configuredLiquid;
        final float[] configuredCorners = {Float.NaN, Float.NaN, Float.NaN, Float.NaN};
        final float[] edgeParams = new float[16];
        final float[] shadowParams = new float[16];
        Contour(View view) throws Exception { this(view, false, false); }
        Contour(View view, boolean circularButton) throws Exception { this(view, circularButton, false); }
        Contour(View view, boolean circularButton, boolean notificationButton) throws Exception {
            owner = new WeakReference<>(view);
            this.circularButton = circularButton;
            this.isNotificationBg = notificationBackgroundClass.isInstance(view);
            this.isBrightnessSlider = brightnessSliderClass.isInstance(view);
            mediaGeometry = mediaClass.isInstance(view) ? new MediaContourGeometry(loader) : null;
            this.notificationScene = isNotificationBg || mediaGeometry != null || notificationButton;
            if (isNotificationBg) view.addOnAttachStateChangeListener(this);
        }
        private RuntimeShader roundShader(View view) throws Exception {
            if (round == null) round = new RuntimeShader(source(view, "contour_round"));
            return round;
        }
        private RuntimeShader notificationRoundShader(View view) throws Exception {
            if (notificationRound == null) notificationRound = new RuntimeShader(source(view,"contour_round")
                    .replace("uniform float2 u_size;", "uniform float4 u_notificationCorners; uniform float2 u_size;")
                    .replace("float corner = min(inputParams.corner, min(halfSize.x, halfSize.y));",
                            "float corner = min(pos.x < 0.0 ? (pos.y < 0.0 ? u_notificationCorners.x : u_notificationCorners.w)"
                            + " : (pos.y < 0.0 ? u_notificationCorners.y : u_notificationCorners.z), min(halfSize.x, halfSize.y));"));
            return notificationRound;
        }
        private RuntimeShader nativeCurveShader(View view) throws Exception {
            if (nativeCurve == null) nativeCurve = new RuntimeShader(source(view, "contour_native_path"));
            return nativeCurve;
        }
        @Override public void onViewAttachedToWindow(View view) { }
        @Override public void onViewDetachedFromWindow(View view) { renderCache.clear(); }
        public void draw(Canvas canvas) {
            View view = owner.get(); Rect bounds = getBounds();
            if (view == null || bounds.isEmpty()) return;
            Host host=hosts.get(view);
            if(!circularButton&&host!=null&&!networkContourVisible(view,host))return;

            if (!circularButton && !isNotificationBg && view.getTag(TILE_CONTOUR_TAG) != this) return;
            ShadeMotionBudget.beginFrameIfNeeded();
            boolean animating = ShadeMotionBudget.isAnimating();
            int mediaSave = mediaGeometry == null ? -1 : canvas.save();
            try {
                if (mediaGeometry != null) {
                    if (!notificationEnabled.getAsBoolean() || !mediaGeometry.update(view, canvas,
                            ((Number) field(view, "mClipCornerRadius")).floatValue())) return;
                    canvas.translate(mediaGeometry.visible.left, mediaGeometry.visible.top);
                    bounds = mediaGeometry.local;
                }
                Drawable surface = surface(view, view.getBackground());
                float radius = circularButton ? Math.min(bounds.width(),bounds.height()) / 2f
                        : Math.min(radius(view, surface), Math.min(bounds.width(), bounds.height()) / 2f);
                RuntimeShader shader;
                boolean slider = isBrightnessSlider;
                boolean naturalCard = smoothDrawableClass != null && surface != null && smoothDrawableClass.isInstance(surface);
                boolean notification = isNotificationBg;
                if (notification) {
                    Drawable notificationBackground = (Drawable) field(view, "mBackground");
                    float[] radii = (float[]) field(view, "mCornerRadii");

                    boolean uniform = !(notificationBackground instanceof LayerDrawable);
                    if (uniform) radius = ((Number) field(view, "mClipCornerRadius")).floatValue();
                    else {
                        uniform = true;
                        for (float corner : radii) if (corner != radii[0]) { uniform = false; break; }
                        radius = radii[0];
                    }
                    if (Double.isFinite(notificationRadius.applyAsDouble(view))) {
                        float rt=uniform?radius:radii[0], rb=uniform?radius:radii[4];
                        float strokeW = ContourInnerLight.cardMaskDepth(view.getResources().getDisplayMetrics().density);
                        Path notifPath = notificationShape.update(0,0,bounds.width(),bounds.height(),rt,rb);
                        if (animating && !renderedMask.matches(notifPath, bounds.width(), bounds.height(), strokeW)) {
                            // Avoid per-frame CPU path rasterization + 1MB bitmap upload while dragging/expanding.
                            ShadeMotionBudget.markDeferred();
                            shader = roundShader(view);
                        } else {
                            shader = nativeCurveShader(view);
                            setNativeMask(shader, notifPath, bounds, strokeW);
                        }
                    } else if (uniform) shader = roundShader(view);
                    else {
                        shader = notificationRoundShader(view);
                        if (configuredCorners[0] != radii[0] || configuredCorners[1] != radii[2]
                                || configuredCorners[2] != radii[4] || configuredCorners[3] != radii[6]) {
                            shader.setFloatUniform("u_notificationCorners",radii[0],radii[2],radii[4],radii[6]);
                            for (int i = 0; i < 4; i++) configuredCorners[i] = radii[i * 2];
                            shaderGeneration++;
                        }
                    }
                } else if (mediaGeometry != null) {
                    float strokeW = ContourInnerLight.cardMaskDepth(view.getResources().getDisplayMetrics().density);
                    if (animating && !renderedMask.matches(mediaGeometry.path, bounds.width(), bounds.height(), strokeW)) {
                        ShadeMotionBudget.markDeferred();
                        shader = roundShader(view);
                    } else {
                        shader = nativeCurveShader(view);
                        setNativeMask(shader, mediaGeometry.path, bounds, strokeW);
                    }
                } else if (slider || naturalCard) {
                    shader = updateNativeMask(view, bounds, radius, surface, slider, animating) ? nativeCurveShader(view) : roundShader(view);
                } else shader = roundShader(view);

                float density = view.getResources().getDisplayMetrics().density;
                float width = ContourInnerLight.cardMaskDepth(density);
                boolean dark = night(view);
                int scene = notificationScene
                        ? ContourInnerLight.SCENE_NOTIFICATION
                        : ((isBrightnessSlider || view instanceof SeekBar)
                                ? ContourInnerLight.SCENE_SLIDER
                                : ContourInnerLight.SCENE_TILE);
                boolean liquid = ContourInnerLight.isLiquidGlassForScene(scene);

                if (configuredShader != shader || configuredWidth != bounds.width()
                        || configuredHeight != bounds.height() || configuredRadius != radius
                        || configuredStroke != width || configuredNight != dark || configuredLiquid != liquid) {
                    shader.setFloatUniform("u_size", bounds.width(), bounds.height());
                    shader.setFloatUniform("u_fadeDistance", 0f);
                    shader.setFloatUniform("u_corner", radius);
                    shader.setFloatUniform("u_weight", .2f);
                    if (shader == nativeCurve) {
                        shader.setFloatUniform("uMaskDepth", width);
                    }
                    ContourInnerLight.configure(shader, density, dark, scene, edgeParams, shadowParams);
                    configuredShader = shader; configuredWidth = bounds.width(); configuredHeight = bounds.height();
                    configuredRadius = radius; configuredStroke = width; configuredNight = dark; configuredLiquid = liquid;
                    shaderGeneration++;
                }
                paint.setShader(shader);

                if (mediaGeometry == null && canvas.isHardwareAccelerated()) {
                    renderCache.draw(canvas, bounds, paint, shaderGeneration, alpha);
                } else {
                    paint.setAlpha(alpha); canvas.drawRect(bounds, paint);
                }
            } catch (Exception | LinkageError error) {
                if (isNotificationBg) {
                    if (notificationErrors.add(view)) log.accept("Cannot render ColorOS notification contour", error);
                } else fail(view, error);
            } finally {
                if (mediaSave >= 0) canvas.restoreToCount(mediaSave);
            }
        }
        private Rect notificationBounds(View view,Canvas canvas,Rect background) throws ReflectiveOperationException {
            visibleBounds.set(background);
            if (!canvas.getClipBounds(canvasClip)) { visibleBounds.setEmpty(); return visibleBounds; }
            visibleBounds.left=Math.max(visibleBounds.left,canvasClip.left);
            visibleBounds.right=Math.min(visibleBounds.right,canvasClip.right);
            boolean hasTransform = false;
            float offsetX = 0f, offsetY = 0f;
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
                    if (!toAncestor.invert(fromAncestor)) { visibleBounds.setEmpty(); break; }
                }

                if (notificationOutline.isInstance(ancestor)
                        && Boolean.TRUE.equals(childNeedsClipping.invoke(ancestor,child))) {
                    Path childPath = (Path)customChildClipPath.invoke(ancestor,child);
                    if (childPath == null) childPath = (Path)notificationClipPath.invoke(ancestor,false);
                    if (childPath != null) {
                        if (childPath.isEmpty()) { visibleBounds.setEmpty(); break; }
                        childPath.computeBounds(mappedClip,true);
                        intersectHorizontal(mappedClip.left,mappedClip.right,ancestor.getHeight(),hasTransform,offsetX);
                    }
                }
                if (ancestor.getClipBounds(outlineRect)) intersectHorizontal(outlineRect.left,outlineRect.right,ancestor.getHeight(),hasTransform,offsetX);
                if (ancestor instanceof android.view.ViewGroup group) {
                    if (group.getClipChildren()) intersectHorizontal(0,ancestor.getWidth(),ancestor.getHeight(),hasTransform,offsetX);
                    if (group.getClipToPadding()) intersectHorizontal(ancestor.getPaddingLeft(),
                            ancestor.getWidth()-ancestor.getPaddingRight(),ancestor.getHeight(),hasTransform,offsetX);
                }
                if (ancestor.getClipToOutline() && ancestor.getOutlineProvider()!=null) {
                    ancestorOutline.setEmpty();
                    ancestor.getOutlineProvider().getOutline(ancestor,ancestorOutline);
                    if (ancestorOutline.getRect(outlineRect))
                        intersectHorizontal(outlineRect.left,outlineRect.right,ancestor.getHeight(),hasTransform,offsetX);
                    else if (outlinePath.get(ancestorOutline) instanceof Path path && !path.isEmpty()) {
                        path.computeBounds(mappedClip,true);
                        intersectHorizontal(mappedClip.left,mappedClip.right,ancestor.getHeight(),hasTransform,offsetX);
                    }
                }
                if (notificationStackClass.isInstance(ancestor)
                        && (Boolean)field(ancestor,"mShouldUseRoundedRectClipping"))
                    intersectHorizontal(((Number)field(ancestor,"mRoundedRectClippingLeft")).floatValue(),
                            ((Number)field(ancestor,"mRoundedRectClippingRight")).floatValue(),ancestor.getHeight(),hasTransform,offsetX);
            }
            if (visibleBounds.left>=visibleBounds.right) visibleBounds.setEmpty();
            return visibleBounds;
        }
        private void intersectHorizontal(float left,float right,int height,boolean hasTransform,float offsetX) {
            if (hasTransform) {
                mappedClip.set(left,0,right,height);
                fromAncestor.mapRect(mappedClip);
                visibleBounds.left=Math.max(visibleBounds.left,(int)Math.ceil(mappedClip.left));
                visibleBounds.right=Math.min(visibleBounds.right,(int)Math.floor(mappedClip.right));
            } else {
                visibleBounds.left=Math.max(visibleBounds.left,(int)Math.ceil(left - offsetX));
                visibleBounds.right=Math.min(visibleBounds.right,(int)Math.floor(right - offsetX));
            }
        }
        private boolean updateNativeMask(View view, Rect bounds, float radius, Drawable surface, boolean slider, boolean animating)
                throws ReflectiveOperationException {
            float stroke = ContourInnerLight.cardMaskDepth(view.getResources().getDisplayMetrics().density);
            boolean natural = true;
            ViewOutlineProvider provider = slider ? view.getOutlineProvider() : null;
            Path nativePath = null;
            float smoothness = .2f;
            if (!slider && surface != null) {
                smoothness = ((Number) field(surface, "smoothness")).floatValue();
                if (field(surface, "path") instanceof Path path) nativePath = path;
            }
            if (maskWidth == bounds.width() && maskHeight == bounds.height() && maskRadius == radius
                    && maskStroke == stroke && maskSmooth == natural && maskSource == nativePath
                    && maskGeneration == (nativePath == null ? 0 : nativePath.getGenerationId())
                    && maskSmoothness == smoothness && maskProvider == provider) return true;
            // Share immutable rasterized masks across identical standard tiles to avoid 20x CPU rasterization on first shade open.
            if (!slider && !isNotificationBg && mediaGeometry == null) {
                String maskKey = bounds.width() + "x" + bounds.height() + ":" + Float.floatToIntBits(radius)
                        + ":" + Float.floatToIntBits(smoothness) + ":" + Float.floatToIntBits(stroke);
                BitmapShader shared;
                synchronized (sharedTileMasks) { shared = sharedTileMasks.get(maskKey); }
                if (shared == null) {
                    if (animating) {
                        ShadeMotionBudget.markDeferred();
                        return false;
                    }
                    Path path = nativePath != null && !nativePath.isEmpty() ? new Path(nativePath)
                            : (Path) generatePath.invoke(null, 0f, 0f, (float) bounds.width(),
                            (float) bounds.height(), smoothness, radius, false);
                    Bitmap bitmap = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888);
                    rasterizeMask(bitmap, new Canvas(bitmap), path, stroke);
                    shared = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    synchronized (sharedTileMasks) { sharedTileMasks.put(maskKey, shared); }
                }
                try {
                    nativeCurveShader(view).setInputBuffer("uMask", shared);
                    shaderGeneration++;
                } catch (Exception e) { throw new RuntimeException(e); }
                maskWidth = bounds.width(); maskHeight = bounds.height(); maskRadius = radius;
                maskStroke = stroke; maskSmooth = natural;
                maskSource = nativePath; maskSmoothness = smoothness; maskProvider = provider;
                maskGeneration = nativePath == null ? 0 : nativePath.getGenerationId();
                return true;
            }
            if (animating) {
                ShadeMotionBudget.markDeferred();
                return false;
            }
            Path path;
            if (slider) {

                if (provider == null) return false;
                Outline outline = new Outline();
                provider.getOutline(view, outline);
                Rect rect = new Rect();
                if (outline.getRect(rect)) {
                    path = new Path();
                    float outlineRadius = Math.max(0f, outline.getRadius());
                    path.addRoundRect(rect.left, rect.top, rect.right, rect.bottom,
                            outlineRadius, outlineRadius, Path.Direction.CW);
                } else if (outlinePath.get(outline) instanceof Path actual && !actual.isEmpty()) {
                    path = new Path(actual);
                } else return false;
            } else if (nativePath != null && !nativePath.isEmpty()) path = new Path(nativePath);
            else path = (Path) generatePath.invoke(null, 0f, 0f, (float) bounds.width(),
                    (float) bounds.height(), smoothness, radius, false);
            // Copy the native outline into a local mask; no compositor or background rendering is changed.
            try { setNativeMask(nativeCurveShader(view), path, bounds, stroke); }
            catch (Exception e) { throw new RuntimeException(e); }
            maskWidth = bounds.width(); maskHeight = bounds.height(); maskRadius = radius;
            maskStroke = stroke; maskSmooth = natural;
            maskSource = nativePath; maskSmoothness = smoothness; maskProvider = provider;
            maskGeneration = nativePath == null ? 0 : nativePath.getGenerationId();
            return true;
        }
        private void rasterizeMask(Bitmap bitmap, Canvas mask, Path path, float stroke) {
            int saved = mask.save();
            try {
                mask.clipPath(path);
                maskPaint.setStyle(Paint.Style.FILL);
                maskPaint.setColor(Color.RED);
                mask.drawPath(path, maskPaint);
                maskPaint.setStyle(Paint.Style.STROKE);
                float step = Math.max(1f, stroke / 6f);
                for (float distance = stroke; distance > 0f; distance -= step) {
                    int red = Math.round(255f * Math.min(1f, distance / stroke));
                    maskPaint.setColor(Color.argb(255, red, 0, 0));
                    maskPaint.setStrokeWidth(distance * 2f);
                    mask.drawPath(path, maskPaint);
                }
            } finally {
                mask.restoreToCount(saved);
            }
        }
        private void setNativeMask(RuntimeShader targetShader, Path path, Rect bounds, float stroke) {

            if (renderedMask.matches(path, bounds.width(), bounds.height(), stroke)) return;
            shaderGeneration++;
            int bw = bounds.width(), bh = bounds.height();
            Bitmap bitmap = reusableMaskBitmap;
            Canvas mask = reusableMaskCanvas;
            if (bitmap == null || bitmap.getWidth() != bw || bitmap.getHeight() != bh) {
                bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                mask = new Canvas(bitmap);
                reusableMaskBitmap = bitmap;
                reusableMaskCanvas = mask;
            } else {
                bitmap.eraseColor(0);
            }
            rasterizeMask(bitmap, mask, path, stroke);
            targetShader.setInputBuffer("uMask", new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            renderedMask.remember(path, bw, bh, stroke);
        }
        public void setAlpha(int value) { if (alpha != value) { alpha = value; invalidateSelf(); } }
        public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
