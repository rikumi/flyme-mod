package dev.rikumi.flymemod;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ImageView;
import io.github.libxposed.api.XposedInterface;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Adds a circular ripple press state to the brightness slider icon, lets tapping it toggle
 * automatic brightness without disturbing slider drags, drives icon tint purely from the
 * auto-brightness state (yellow vs gray/white), and draws a knocked-out "A" badge in the
 * bottom-right corner when automatic brightness is active.
 */
final class BrightnessAutoToggleHooks {
    private static final String SLIDER_OWNER = "com.android.systemui.settings.brightness.BrightnessSliderView";
    private static final int USER_CURRENT = -2;
    private static final int USER_ALL = -1;
    private static final int AUTO_YELLOW_COLOR = 0xFFEBAB22;
    private static final int MANUAL_GRAY_COLOR = 0xFF7A7A7E;
    private static final int MANUAL_LIGHT_COLOR = 0xFFC8C8CC;
    private static final long TAP_DEDUP_MS = 250L;

    private final BooleanSupplier enabled;
    private final Predicate<ImageView> isVolumeIcon;
    private final Consumer<View> onStateChanged;
    private final BiConsumer<String, Throwable> log;

    private final Class<?> ownerClass;
    private final Class<?> customDispatchClass;
    private final Field iconField;
    private final Field sliderField;
    private final Field cellSpecField;
    private final Method getIntForUser;
    private final Method putIntForUser;
    private final Method getCurrentUser;
    private final Method registerObserverForUser;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<ImageView, WeakReference<View>> icons = new WeakHashMap<>();
    private final Map<ImageView, Boolean> origClickable = new WeakHashMap<>();
    private final Map<ImageView, Boolean> origEnabled = new WeakHashMap<>();
    private final Map<ImageView, Drawable> origForeground = new WeakHashMap<>();
    private final Map<ViewGroup, DeferredSliderTouchGesture> touchGestures = new WeakHashMap<>();
    private final ThreadLocal<Boolean> forwarding = new ThreadLocal<>();
    private final ThreadLocal<Boolean> suppressIconClickable = new ThreadLocal<>();
    private final Matrix hitMatrix = new Matrix();
    private final RectF hitRectF = new RectF();

    private final Paint cutoutPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint letterPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Rect textBounds = new Rect();

    private volatile boolean autoBrightness;
    private volatile Context appContext;
    private boolean observerRegistered;
    private long lastTapUptimeMs;
    private final ContentObserver brightnessModeObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            Context ctx = appContext;
            if (ctx == null) return;
            boolean next = readAutoBrightness(ctx);
            if (next != autoBrightness) {
                autoBrightness = next;
                notifyAllIcons();
            }
        }
    };

    BrightnessAutoToggleHooks(ClassLoader loader, BooleanSupplier enabled, Predicate<ImageView> isVolumeIcon,
            Consumer<View> onStateChanged, BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.enabled = enabled;
        this.isVolumeIcon = isVolumeIcon;
        this.onStateChanged = onStateChanged;
        this.log = log;

        ownerClass = loader.loadClass(SLIDER_OWNER);
        iconField = ownerClass.getField("mIconView");
        sliderField = ownerClass.getField("mSlider");
        customDispatchClass = findDeclaredDispatchTouchEventClass(ownerClass);

        Field spec = null;
        try {
            spec = loader.loadClass("com.flyme.systemui.controlcenter.qs.CellLayoutLayoutParams").getField("spec");
        } catch (ReflectiveOperationException ignored) {}
        cellSpecField = spec;

        Method getUser = null, putUser = null, currentUser = null, regObserver = null;
        try {
            getUser = Settings.System.class.getMethod("getIntForUser",
                    ContentResolver.class, String.class, int.class, int.class);
            putUser = Settings.System.class.getMethod("putIntForUser",
                    ContentResolver.class, String.class, int.class, int.class);
        } catch (NoSuchMethodException ignored) {}
        try {
            currentUser = ActivityManager.class.getMethod("getCurrentUser");
        } catch (NoSuchMethodException ignored) {}
        try {
            regObserver = ContentResolver.class.getMethod("registerContentObserver",
                    Uri.class, boolean.class, ContentObserver.class, int.class);
        } catch (NoSuchMethodException ignored) {}
        getIntForUser = getUser;
        putIntForUser = putUser;
        getCurrentUser = currentUser;
        registerObserverForUser = regObserver;

        Typeface bold = Typeface.create("sans-serif", Typeface.BOLD);
        cutoutPaint.setTypeface(bold);
        cutoutPaint.setStyle(Paint.Style.FILL_AND_STROKE);
        cutoutPaint.setStrokeJoin(Paint.Join.ROUND);
        cutoutPaint.setStrokeCap(Paint.Cap.ROUND);
        cutoutPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));

        letterPaint.setTypeface(bold);
        letterPaint.setStyle(Paint.Style.FILL);
        letterPaint.setColor(AUTO_YELLOW_COLOR);
    }

    private static Class<?> findDeclaredDispatchTouchEventClass(Class<?> cls) {
        for (Class<?> current = cls; current != null && current != ViewGroup.class && current != View.class;
                current = current.getSuperclass()) {
            try {
                Method m = current.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
                if (!Modifier.isAbstract(m.getModifiers())) return current;
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimizer) {
        installer.hook(SLIDER_OWNER, "initBrightnessViewComponents", chain -> {
            Object result = chain.proceed();
            View owner = (View) chain.getThisObject();
            observeOwner(owner);
            return result;
        });

        installer.hook("android.view.View", "performClick", chain -> {
            if (enabled.getAsBoolean() && !icons.isEmpty()
                    && chain.getThisObject() instanceof ImageView icon
                    && icons.containsKey(icon) && isBrightnessIcon(icon)) {
                if (SystemClock.uptimeMillis() - lastTapUptimeMs >= TAP_DEDUP_MS) {
                    toggleAutoBrightness(icon);
                }
                return true;
            }
            return chain.proceed();
        });

        if (customDispatchClass != null) {
            installer.hook(customDispatchClass.getName(), "dispatchTouchEvent", chain -> {
                if (Boolean.TRUE.equals(forwarding.get())) {
                    return chain.proceed();
                }
                ViewGroup container = (ViewGroup) chain.getThisObject();
                MotionEvent event = (MotionEvent) chain.getArg(0);
                return dispatchWithIconTapGuard(container, event, chain);
            }, MotionEvent.class);
        }

        installer.hook("android.view.ViewGroup", "dispatchTouchEvent", chain -> {
            if (Boolean.TRUE.equals(forwarding.get())
                    || (touchGestures.isEmpty() && (!enabled.getAsBoolean() || icons.isEmpty()))) {
                return chain.proceed();
            }
            ViewGroup container = (ViewGroup) chain.getThisObject();
            if (customDispatchClass != null && customDispatchClass.isInstance(container)) {
                return chain.proceed();
            }
            MotionEvent event = (MotionEvent) chain.getArg(0);
            return dispatchWithIconTapGuard(container, event, chain);
        }, MotionEvent.class);

        installer.hook("android.widget.ImageView", "onDraw", chain -> {
            if (!enabled.getAsBoolean() || !autoBrightness || icons.isEmpty()) {
                return chain.proceed();
            }
            ImageView icon = (ImageView) chain.getThisObject();
            if (!icons.containsKey(icon) || !isBrightnessIcon(icon)) {
                return chain.proceed();
            }
            Canvas canvas = (Canvas) chain.getArg(0);
            int w = icon.getWidth(), h = icon.getHeight();
            if (canvas == null || w <= 0 || h <= 0) {
                return chain.proceed();
            }
            int save = canvas.saveLayer(0f, 0f, w, h, null);
            Object result = chain.proceed();
            drawAutoBadge(canvas, icon, w, h);
            canvas.restoreToCount(save);
            return result;
        }, Canvas.class);

        if (deoptimizer != null) {
            if (customDispatchClass != null && customDispatchClass != ownerClass) {
                try {
                    Method m = customDispatchClass.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
                    if (!Modifier.isAbstract(m.getModifiers()) && !Modifier.isNative(m.getModifiers())) {
                        deoptimizer.accept(m);
                    }
                } catch (NoSuchMethodException ignored) {}
            }
            for (String methodName : new String[]{"dispatchTouchEvent", "onInterceptTouchEvent", "onTouchEvent"}) {
                try {
                    Method m = ownerClass.getDeclaredMethod(methodName, MotionEvent.class);
                    if (!Modifier.isAbstract(m.getModifiers()) && !Modifier.isNative(m.getModifiers())) {
                        deoptimizer.accept(m);
                    }
                } catch (NoSuchMethodException ignored) {}
            }
        }
    }

    private Object dispatchWithIconTapGuard(ViewGroup container, MotionEvent event,
            XposedInterface.Chain chain) throws Throwable {
        if (container == null || event == null) return chain.proceed();
        if (touchGestures.isEmpty() && (!enabled.getAsBoolean()
                || (icons.isEmpty() && !ownerClass.isInstance(container)))) {
            return chain.proceed();
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            DeferredSliderTouchGesture prev = touchGestures.remove(container);
            if (prev != null) prev.recycle();
            if (enabled.getAsBoolean()) {
                if (ownerClass.isInstance(container)) {
                    observeOwner(container);
                }
                for (Map.Entry<ImageView, WeakReference<View>> entry : icons.entrySet()) {
                    ImageView icon = entry.getKey();
                    View owner = entry.getValue() == null ? null : entry.getValue().get();
                    if (icon == null || owner == null || !icon.isShown() || !isBrightnessIcon(icon)) {
                        continue;
                    }
                    // Always intercept at the BrightnessSliderView root so nested layouts or
                    // overridden onInterceptTouchEvent/dispatchTouchEvent cannot swallow icon taps.
                    if (owner != container) {
                        continue;
                    }
                    Rect bounds = computeIconHitBounds(container, icon);
                    if (bounds == null) continue;
                    if (bounds.contains(Math.round(event.getX()), Math.round(event.getY()))) {
                        View slider;
                        try {
                            slider = (View) sliderField.get(owner);
                        } catch (IllegalAccessException ignored) {
                            continue;
                        }
                        if (slider == null) continue;
                        applyInteractiveState(icon, true);
                        touchGestures.put(container, new DeferredSliderTouchGesture(
                                container, icon, bounds, event, () -> toggleFromTap(icon)));
                        break;
                    }
                }
            }
        }
        DeferredSliderTouchGesture gesture = touchGestures.get(container);
        if (gesture == null) return chain.proceed();
        boolean finish = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        boolean active = enabled.getAsBoolean();
        try {
            if (gesture.cancelled) return true;
            boolean cancel = !active || action == MotionEvent.ACTION_CANCEL;
            boolean moved = Math.abs(event.getX() - gesture.startX) > gesture.slop
                    || Math.abs(event.getY() - gesture.startY) > gesture.slop
                    || event.getPointerCount() > 1;
            if (!gesture.iconCancelled) {
                MotionEvent copy = MotionEvent.obtain(event);
                try {
                    if (cancel || moved) {
                        copy.setAction(MotionEvent.ACTION_CANCEL);
                        gesture.iconCancelled = true;
                    }
                    gesture.icon.onTouchEvent(copy);
                } finally {
                    copy.recycle();
                }
            }
            if (!cancel && moved && !gesture.forwardedToContainer) {
                gesture.forwardedToContainer = true;
                MotionEvent down = gesture.deferredDown;
                gesture.deferredDown = null;
                if (down != null) {
                    try {
                        dispatchDownToContainer(container, down);
                    } finally {
                        down.recycle();
                    }
                }
            }
            if (gesture.forwardedToContainer) {
                if (cancel) {
                    gesture.cancelled = true;
                    container.requestDisallowInterceptTouchEvent(false);
                    if (action == MotionEvent.ACTION_CANCEL) {
                        return proceedForwarding(chain);
                    }
                    MotionEvent cancelCopy = MotionEvent.obtain(event);
                    try {
                        cancelCopy.setAction(MotionEvent.ACTION_CANCEL);
                        return proceedForwarding(chain, cancelCopy);
                    } finally {
                        cancelCopy.recycle();
                    }
                }
                return proceedForwarding(chain);
            }
            if (!cancel && !moved && action == MotionEvent.ACTION_UP) {
                gesture.onTap.run();
            }
            if (cancel) {
                gesture.cancelled = true;
                container.requestDisallowInterceptTouchEvent(false);
            }
            return true;
        } finally {
            if (finish) {
                DeferredSliderTouchGesture done = touchGestures.remove(container);
                if (done != null) done.recycle();
                container.requestDisallowInterceptTouchEvent(false);
            }
        }
    }

    private Object proceedForwarding(XposedInterface.Chain chain) throws Throwable {
        Boolean prev = forwarding.get();
        forwarding.set(Boolean.TRUE);
        try {
            return chain.proceed();
        } finally {
            if (prev == null) forwarding.remove();
            else forwarding.set(prev);
        }
    }

    private Object proceedForwarding(XposedInterface.Chain chain, MotionEvent replacement) throws Throwable {
        Boolean prev = forwarding.get();
        forwarding.set(Boolean.TRUE);
        try {
            return chain.proceed(new Object[]{replacement});
        } finally {
            if (prev == null) forwarding.remove();
            else forwarding.set(prev);
        }
    }

    /**
     * Replays the deferred ACTION_DOWN through BrightnessSliderView.dispatchTouchEvent so native
     * mirror touch listeners receive the gesture stream while keeping brightness icons temporarily
     * non-clickable so the event falls through to ToggleSeekBar in both the panel and mirror.
     */
    private void dispatchDownToContainer(ViewGroup container, MotionEvent down) {
        Boolean prevForwarding = forwarding.get();
        Boolean prevSuppress = suppressIconClickable.get();
        List<ImageView> suppressed = new ArrayList<>();
        for (ImageView icon : new ArrayList<>(icons.keySet())) {
            if (icon != null && icon.isClickable() && isBrightnessIcon(icon)) {
                icon.setClickable(false);
                suppressed.add(icon);
            }
        }
        forwarding.set(Boolean.TRUE);
        suppressIconClickable.set(Boolean.TRUE);
        MotionEvent copy = MotionEvent.obtain(down);
        try {
            container.dispatchTouchEvent(copy);
        } finally {
            copy.recycle();
            if (prevSuppress == null) suppressIconClickable.remove();
            else suppressIconClickable.set(prevSuppress);
            if (prevForwarding == null) forwarding.remove();
            else forwarding.set(prevForwarding);
            boolean active = enabled.getAsBoolean();
            if (!Boolean.TRUE.equals(prevSuppress)) {
                for (ImageView icon : suppressed) {
                    if (!icon.isClickable()
                            && (!origClickable.containsKey(icon) || (active && isBrightnessIcon(icon)))) {
                        icon.setClickable(true);
                    }
                }
                if (active) {
                    for (ImageView icon : new ArrayList<>(icons.keySet())) {
                        if (icon != null && origClickable.containsKey(icon)
                                && !icon.isClickable() && isBrightnessIcon(icon)) {
                            icon.setClickable(true);
                        }
                    }
                }
            }
        }
    }

    private Rect computeIconHitBounds(ViewGroup container, ImageView icon) {
        int w = icon.getWidth();
        int h = icon.getHeight();
        if (w <= 0 || h <= 0) return null;
        Rect bounds = new Rect();
        if (icon.getParent() == container) {
            icon.getHitRect(bounds);
        } else {
            hitMatrix.reset();
            icon.transformMatrixToGlobal(hitMatrix);
            container.transformMatrixToLocal(hitMatrix);
            hitRectF.set(0f, 0f, w, h);
            hitMatrix.mapRect(hitRectF);
            bounds.set(Math.round(hitRectF.left), Math.round(hitRectF.top),
                    Math.round(hitRectF.right), Math.round(hitRectF.bottom));
        }
        if (bounds.isEmpty()) return null;
        float density = icon.getResources().getDisplayMetrics().density;
        int size = Math.max(Math.round(48 * density),
                Math.max(bounds.width(), bounds.height()) + Math.round(16 * density));
        int cx = bounds.centerX();
        int cy = bounds.centerY();
        bounds.set(cx - size / 2, cy - size / 2, cx + (size + 1) / 2, cy + (size + 1) / 2);
        return bounds;
    }

    private void toggleFromTap(ImageView icon) {
        if (!enabled.getAsBoolean() || icon == null || !isBrightnessIcon(icon)) return;
        lastTapUptimeMs = SystemClock.uptimeMillis();
        toggleAutoBrightness(icon);
    }

    void observeOwner(View owner) {
        if (owner == null) return;
        try {
            ImageView icon = (ImageView) iconField.get(owner);
            if (icon == null) return;
            WeakReference<View> existing = icons.get(icon);
            boolean alreadyTracked = existing != null && existing.get() == owner;
            if (!alreadyTracked) {
                icons.put(icon, new WeakReference<>(owner));
                ensureObserver(icon.getContext());
            } else if (!observerRegistered) {
                ensureObserver(icon.getContext());
            }
            if (isBrightnessIcon(icon)) {
                applyInteractiveState(icon, enabled.getAsBoolean());
            } else {
                applyInteractiveState(icon, false);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot observe brightness slider icon", error);
        }
    }

    void onVolumeIconMarked(ImageView icon) {
        if (icon == null || !origClickable.containsKey(icon)) return;
        applyInteractiveState(icon, false);
        icon.invalidate();
    }

    boolean isAutoBrightness() {
        return autoBrightness;
    }

    int iconColor(ImageView icon, boolean whiteActive, boolean lightEnabled) {
        if (autoBrightness) {
            return AUTO_YELLOW_COLOR;
        }
        boolean night = (icon.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (whiteActive || (lightEnabled && !night)) {
            return MANUAL_GRAY_COLOR;
        }
        return MANUAL_LIGHT_COLOR;
    }

    void refresh() {
        Context ctx = appContext;
        if (ctx != null) {
            autoBrightness = readAutoBrightness(ctx);
        }
        boolean active = enabled.getAsBoolean();
        for (ImageView icon : new ArrayList<>(icons.keySet())) {
            if (icon == null) continue;
            boolean isBrightness = isBrightnessIcon(icon);
            applyInteractiveState(icon, active && isBrightness);
            if (isBrightness) {
                notifyOwner(icon);
            }
            icon.invalidate();
        }
    }

    private boolean isBrightnessIcon(ImageView icon) {
        if (icon == null || isVolumeIcon.test(icon)) return false;
        WeakReference<View> ownerRef = icons.get(icon);
        View owner = ownerRef == null ? null : ownerRef.get();
        if (owner != null && cellSpecField != null) {
            for (View current = owner; current != null;
                    current = current.getParent() instanceof View parent ? parent : null) {
                ViewGroup.LayoutParams lp = current.getLayoutParams();
                if (lp != null && cellSpecField.getDeclaringClass().isInstance(lp)) {
                    try {
                        Object raw = cellSpecField.get(lp);
                        if ("volume".equals(raw) || "sound".equals(raw)) return false;
                    } catch (IllegalAccessException ignored) {}
                    break;
                }
            }
        }
        return true;
    }

    private void applyInteractiveState(ImageView icon, boolean active) {
        if (active) {
            if (!origClickable.containsKey(icon)) {
                origClickable.put(icon, icon.isClickable());
                origEnabled.put(icon, icon.isEnabled());
                origForeground.put(icon, icon.getForeground());
                icon.setForeground(EarphoneNoiseRipple.create());
            }
            boolean wantClickable = !Boolean.TRUE.equals(suppressIconClickable.get());
            if (icon.isClickable() != wantClickable) icon.setClickable(wantClickable);
            if (!icon.isEnabled()) icon.setEnabled(true);
        } else if (origClickable.containsKey(icon)) {
            Boolean prevClickable = origClickable.remove(icon);
            Boolean prevEnabled = origEnabled.remove(icon);
            Drawable prevFg = origForeground.remove(icon);
            icon.setClickable(Boolean.TRUE.equals(prevClickable));
            if (prevEnabled != null) icon.setEnabled(prevEnabled);
            icon.setForeground(prevFg);
        }
    }

    private void ensureObserver(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        appContext = app;
        autoBrightness = readAutoBrightness(app);
        if (observerRegistered) return;
        Uri uri = Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE);
        ContentResolver cr = app.getContentResolver();
        try {
            if (registerObserverForUser != null) {
                registerObserverForUser.invoke(cr, uri, false, brightnessModeObserver, USER_ALL);
            } else {
                cr.registerContentObserver(uri, false, brightnessModeObserver);
            }
            observerRegistered = true;
        } catch (Throwable error) {
            try {
                cr.registerContentObserver(uri, false, brightnessModeObserver);
                observerRegistered = true;
            } catch (RuntimeException fallbackError) {
                log.accept("Cannot observe automatic brightness setting", fallbackError);
            }
        }
    }

    private int resolveCurrentUserId() {
        if (getCurrentUser != null) {
            try {
                Object value = getCurrentUser.invoke(null);
                if (value instanceof Integer id && id >= 0) return id;
            } catch (Throwable ignored) {}
        }
        return USER_CURRENT;
    }

    private boolean readAutoBrightness(Context context) {
        ContentResolver cr = context.getContentResolver();
        int mode;
        int userId = resolveCurrentUserId();
        try {
            if (getIntForUser != null) {
                mode = (Integer) getIntForUser.invoke(null, cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL, userId);
            } else {
                mode = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            }
        } catch (Throwable ignored) {
            mode = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
        }
        return mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
    }

    private boolean writeAutoBrightness(Context context, int targetMode, boolean expectedAuto) {
        ContentResolver cr = context.getContentResolver();
        Throwable lastError = null;
        int userId = resolveCurrentUserId();
        if (putIntForUser != null && userId >= 0) {
            try {
                Object ok = putIntForUser.invoke(null, cr, Settings.System.SCREEN_BRIGHTNESS_MODE, targetMode, userId);
                if (Boolean.TRUE.equals(ok) && readAutoBrightness(context) == expectedAuto) return true;
            } catch (Throwable error) {
                lastError = error;
            }
        }
        if (putIntForUser != null) {
            try {
                Object ok = putIntForUser.invoke(null, cr, Settings.System.SCREEN_BRIGHTNESS_MODE, targetMode, USER_CURRENT);
                if (Boolean.TRUE.equals(ok) && readAutoBrightness(context) == expectedAuto) return true;
            } catch (Throwable error) {
                lastError = error;
            }
        }
        try {
            if (Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, targetMode)
                    && readAutoBrightness(context) == expectedAuto) {
                return true;
            }
        } catch (Throwable error) {
            lastError = error;
        }
        log.accept("Cannot toggle automatic brightness to " + targetMode, lastError);
        return false;
    }

    private void toggleAutoBrightness(ImageView icon) {
        Context context = icon.getContext();
        ensureObserver(context);
        boolean nextAuto = !readAutoBrightness(context);
        int targetMode = nextAuto
                ? Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                : Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL;
        if (writeAutoBrightness(context, targetMode, nextAuto)) {
            autoBrightness = nextAuto;
            icon.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            notifyAllIcons();
        }
    }

    private void notifyAllIcons() {
        for (ImageView icon : new ArrayList<>(icons.keySet())) {
            if (icon == null || !isBrightnessIcon(icon)) continue;
            notifyOwner(icon);
            icon.invalidate();
        }
    }

    private void notifyOwner(ImageView icon) {
        WeakReference<View> ownerRef = icons.get(icon);
        View owner = ownerRef == null ? null : ownerRef.get();
        if (owner == null) return;
        try {
            View slider = (View) sliderField.get(owner);
            if (slider != null) {
                onStateChanged.accept(slider);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private void drawAutoBadge(Canvas canvas, ImageView icon, int w, int h) {
        int pl = icon.getPaddingLeft();
        int pt = icon.getPaddingTop();
        int pr = icon.getPaddingRight();
        int pb = icon.getPaddingBottom();
        float cw = Math.max(1f, w - pl - pr);
        float ch = Math.max(1f, h - pt - pb);
        float size = Math.min(cw, ch);
        float cx = pl + cw * 0.5f;
        float cy = pt + ch * 0.5f;

        float textSize = size * 0.44f;
        letterPaint.setTextSize(textSize);
        letterPaint.getTextBounds("A", 0, 1, textBounds);

        float right = Math.min(w - 0.5f, cx + size * 0.49f);
        float bottom = Math.min(h - 0.5f, cy + size * 0.49f);
        float x = right - textBounds.width() - textBounds.left;
        float y = bottom - textBounds.bottom;

        cutoutPaint.setTextSize(textSize);
        cutoutPaint.setStrokeWidth(Math.max(2f, size * 0.16f));
        canvas.drawText("A", x, y, cutoutPaint);

        letterPaint.setColor(AUTO_YELLOW_COLOR);
        canvas.drawText("A", x, y, letterPaint);
    }

    /**
     * Routes taps on the brightness icon exclusively to the icon (so tapping does not jump the
     * brightness seekbar to the bottom) while seamlessly forwarding drag gestures through the
     * container's native dispatch path so both the panel slider and brightness mirror stay in sync.
     */
    private static final class DeferredSliderTouchGesture {
        final TouchDelegate icon;
        final Runnable onTap;
        final float startX, startY;
        final int slop;
        MotionEvent deferredDown;
        boolean forwardedToContainer;
        boolean iconCancelled;
        boolean cancelled;

        DeferredSliderTouchGesture(ViewGroup parent, View icon, Rect bounds, MotionEvent down,
                Runnable onTap) {
            this.icon = new TouchDelegate(bounds, icon);
            this.onTap = onTap;
            this.startX = down.getX();
            this.startY = down.getY();
            this.slop = ViewConfiguration.get(parent.getContext()).getScaledTouchSlop();
            this.deferredDown = MotionEvent.obtain(down);
            parent.requestDisallowInterceptTouchEvent(true);
        }

        void recycle() {
            if (deferredDown != null) {
                deferredDown.recycle();
                deferredDown = null;
            }
        }
    }
}
