package dev.rikumi.flymemod;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

final class StatusBarIconHooks {
    private static final String BATTERY = "com.flyme.statusbar.battery.FlymeBatteryMeterView";
    private static final String WIFI = "com.flyme.systemui.statusbar.net.wifi.FlymeStatusBarWifiView";
    private final Consumer<Context> settings;
    private final IntSupplier style;
    private final Map<ImageView, Entry> images = new WeakHashMap<>();
    private final Map<View, Boolean> batteries = new WeakHashMap<>();
    private final Map<View, RightPadding> rightPadding = new WeakHashMap<>();
    private final ThreadLocal<Boolean> writing = new ThreadLocal<>();
    private final Field level, charging, powerSave, tint, position, hidePercent, circle;
    private final Method measured, togglePercent;
    private final Map<View, StatusBarBatteryDrawing> batteryDrawings = new WeakHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<Integer, Boolean> signalViewIds = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<Integer, Boolean> systemIconsIds = new java.util.concurrent.ConcurrentHashMap<>();
    private Field wifiActivityInField, wifiActivityOutField;
    private boolean wifiActivityFieldsResolved;
    private int cachedBatteryMode = -1, cachedBatteryWidth, cachedBatteryHeight;
    private StatusBarIconAssets assets;
    private java.util.function.BooleanSupplier wifiActivity = () -> false, wifiVersion = () -> false;
    private Consumer<View> batteryVisibleListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile int liveWifiRssi = Integer.MIN_VALUE;
    private int lastWifiBars4 = -1;
    private boolean wifiRssiRegistered;
    void setBatteryVisibleListener(Consumer<View> listener) { batteryVisibleListener = listener; }
    void setWifiDetails(java.util.function.BooleanSupplier activity, java.util.function.BooleanSupplier version) {
        wifiActivity = activity; wifiVersion = version;
    }
    private StatusBarIconAssets assets(Context context) {
        if (assets == null) {
            try { assets = new StatusBarIconAssets(context); }
            catch (android.content.pm.PackageManager.NameNotFoundException ignored) { return null; }
        }
        return assets;
    }
    private int mode(Context context) {
        int mode = StatusBarIconStyle.clamp(style.getAsInt());
        if (mode == 0) return 0;
        StatusBarIconAssets resources = assets(context);
        return resources != null && resources.available(mode) ? mode : 0;
    }

    private static final class Entry {
        Drawable original;
        StatusBarIconStyle.Signal signal;
        int applied;
        String resourceName = "";
        final WifiIconDetails wifi = new WifiIconDetails();
        boolean hasWifiState;
        Entry(Drawable original, StatusBarIconStyle.Signal signal) { this.original = original; this.signal = signal; }
    }
    private static final class RightPadding {
        int original, applied;
        RightPadding(int value) { original = applied = value; }
    }
    StatusBarIconHooks(ClassLoader loader, Consumer<Context> settings, IntSupplier style) throws ReflectiveOperationException {
        this.settings = settings; this.style = style;
        Class<?> battery = loader.loadClass(BATTERY);
        level = battery.getField("mLastLevel"); charging = battery.getField("mCharging");
        powerSave = battery.getField("mLowPowerMode"); tint = battery.getField("mFilterColor");
        position = battery.getField("mLevelPosition"); hidePercent = battery.getField("mHidePercentAnyWay");
        circle = battery.getField("mShowingCircleBattery");
        togglePercent = battery.getMethod("toggleBatteryPercent", boolean.class);
        measured = View.class.getDeclaredMethod("setMeasuredDimension", int.class, int.class); measured.setAccessible(true);
    }
    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ReflectiveOperationException {
        installer.hook("android.widget.LinearLayout", "onMeasure", chain -> {
            View view = (View) chain.getThisObject();
            if (isSystemIcons(view)) {
                settings.accept(view.getContext());
                RightPadding padding = rightPadding.computeIfAbsent(view, key -> new RightPadding(key.getPaddingRight()));
                int current = view.getPaddingRight();
                // System inset/configuration changes may replace the native padding.
                if (current != padding.applied) padding.original = current;
                int extra = mode(view.getContext()) == 0 ? 0
                        : Math.round(2f * view.getResources().getDisplayMetrics().density);
                padding.applied = padding.original + extra;
                if (current != padding.applied) view.setPadding(view.getPaddingLeft(), view.getPaddingTop(),
                        padding.applied, view.getPaddingBottom());
            }
            return chain.proceed();
        }, int.class, int.class);
        installer.hook("android.widget.ImageView", "setImageResource", chain -> {
            if (Boolean.TRUE.equals(writing.get())) return chain.proceed();
            ImageView image = (ImageView) chain.getThisObject();
            Boolean previous = writing.get(); writing.set(true);
            Object result;
            try { result = chain.proceed(); }
            finally { if (previous == null) writing.remove(); else writing.set(previous); }
            if (isSignalView(image)) capture(image, (Integer) chain.getArg(0));
            return result;
        }, int.class);
        installer.hook("android.widget.ImageView", "setImageDrawable", chain -> {
            if (Boolean.TRUE.equals(writing.get())) return chain.proceed();
            ImageView image = (ImageView) chain.getThisObject();
            Drawable drawable = (Drawable) chain.getArg(0);
            if (StatusBarSignalDrawable.isCellular(drawable) && isSignalView(image)) {
                settings.accept(image.getContext());
                int currentMode = mode(image.getContext());
                if (currentMode != 0 && image.getDrawable() instanceof StatusBarSignalDrawable existing
                        && existing.wraps(drawable, currentMode)) {
                    Entry entry = images.get(image);
                    if (entry != null) {
                        entry.original = drawable;
                        entry.signal = StatusBarIconStyle.cellular(drawable.getLevel());
                        entry.applied = currentMode;
                    }
                    existing.syncTint(image.getImageTintList());
                    existing.connect();
                    existing.syncLiveCellular();
                    return null;
                }
                Object result = chain.proceed();
                Entry entry = new Entry(drawable, StatusBarIconStyle.cellular(drawable.getLevel()));
                images.put(image, entry); apply(image, entry);
                return result;
            }
            Object result = chain.proceed();
            if (!images.isEmpty()) {
                Entry entry = images.get(image);
                if (entry != null && !(drawable instanceof StatusBarSignalDrawable)) {
                    if (StatusBarSignalDrawable.isCellular(entry.original)) images.remove(image);
                    else { entry.original = drawable; entry.applied = -1; apply(image, entry); }
                }
            }
            return result;
        }, Drawable.class);
        Class<?> wifi = loader.loadClass(WIFI);
        Field wifiImage = wifi.getField("mWifiIcon"), wifiState = wifi.getField("mState");
        Field wifiResource = wifiState.getType().getField("resId");
        installer.hook(WIFI, "applyWifiState", chain -> {
            Object result = chain.proceed();
            Object state = wifiState.get(chain.getThisObject());
            ImageView image = (ImageView) wifiImage.get(chain.getThisObject());
            if (state != null && image != null) {
                capture(image, wifiResource.getInt(state));
                Entry entry = images.get(image);
                if (entry != null) {
                    entry.hasWifiState = true;
                    entry.wifi.incoming = activity(state, "activityIn");
                    entry.wifi.outgoing = activity(state, "activityOut");
                    apply(image, entry);
                }
            }
            return result;
        }, wifiState.getType());
        installer.hook(BATTERY, "toggleBatteryPercent", chain -> {
            View view = (View) chain.getThisObject();
            settings.accept(view.getContext());
            batteries.putIfAbsent(view, false);
            int original = position.getInt(view);
            if (mode(view.getContext()) != StatusBarIconStyle.COLOR_OS_VERTICAL || original != 2) return chain.proceed();
            // Let Flyme manage its existing external TextView; keep the user's
            // configured position intact for other styles and native settings.
            position.setInt(view, 1);
            try { return chain.proceed(); }
            finally { position.setInt(view, original); }
        }, boolean.class);
        installer.hook(BATTERY, "onMeasure", chain -> {
            View view = (View) chain.getThisObject();
            settings.accept(view.getContext());
            int mode = mode(view.getContext());
            syncBatteryPercent(view, mode);
            Object result = chain.proceed();
            if (mode == 0 || nativeBattery(view)) return result;
            if (cachedBatteryMode != mode) {
                StatusBarIconAssets resources = assets(view.getContext());
                Drawable frame = resources.battery(mode, "frame");
                int height = frame.getIntrinsicHeight(), width = frame.getIntrinsicWidth();
                cachedBatteryWidth = height > 0 && width > 0 ? width + (int) Math.ceil(resources.batterySpacing(mode)) : 0;
                cachedBatteryHeight = height > 0 && width > 0 ? height : 0;
                cachedBatteryMode = mode;
            }
            if (cachedBatteryHeight > 0 && cachedBatteryWidth > 0) measured.invoke(view, cachedBatteryWidth, cachedBatteryHeight);
            return result;
        }, int.class, int.class);
        installer.hook(BATTERY, "onDraw", chain -> {
            View view = (View) chain.getThisObject(); settings.accept(view.getContext()); batteries.putIfAbsent(view, false);
            Consumer<View> visibleListener = batteryVisibleListener;
            if (visibleListener != null) visibleListener.accept(view);
            int mode = mode(view.getContext());
            if (mode == StatusBarIconStyle.COLOR_OS_VERTICAL && position.getInt(view) == 2
                    && !Boolean.TRUE.equals(batteries.get(view))) {
                view.post(() -> {
                    try {
                        syncBatteryPercent(view, mode(view.getContext()));
                        view.requestLayout();
                        view.invalidate();
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                });
            }
            if (mode == 0 || nativeBattery(view) || level.getInt(view) < 0) return chain.proceed();
            StatusBarIconAssets resources = assets(view.getContext());
            Canvas canvas = (Canvas) chain.getArg(0);
            float spacing = resources.batterySpacing(mode);
            int reserved = (int) Math.ceil(spacing);
            int saved = canvas.save();
            try {
                // Reserve space on the signal-facing side without scaling the battery.
                float offset = view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? reserved - spacing : spacing;
                if (offset != 0f) canvas.translate(offset, 0);
                batteryDrawings.computeIfAbsent(view, ignored -> new StatusBarBatteryDrawing())
                        .draw(resources, canvas, mode, view.getWidth() - reserved, view.getHeight(), level.getInt(view),
                        tint.getInt(view), charging.getBoolean(view), powerSave.getBoolean(view),
                        mode != StatusBarIconStyle.COLOR_OS_VERTICAL && position.getInt(view) == 2 && !hidePercent.getBoolean(view));
            } finally {
                canvas.restoreToCount(saved);
            }
            return null;
        }, Canvas.class);
        for (String name : new String[]{BATTERY, WIFI}) for (Method method : loader.loadClass(name).getDeclaredMethods())
            if (method.getName().equals("onMeasure") || method.getName().equals("onDraw")
                    || method.getName().equals("initViewState") || method.getName().equals("updateState")
                    || method.getName().equals("applyWifiState") || method.getName().equals("toggleBatteryPercent")) deoptimize.accept(method);
    }
    private void syncBatteryPercent(View view, int mode) throws ReflectiveOperationException {
        boolean external = mode == StatusBarIconStyle.COLOR_OS_VERTICAL && position.getInt(view) == 2;
        Boolean previous = batteries.put(view, external);
        if (external || Boolean.TRUE.equals(previous)) togglePercent.invoke(view, false);
    }
    private boolean nativeBattery(Object battery) throws IllegalAccessException {
        return position.getInt(battery) == 3 || circle.getBoolean(battery);
    }
    private boolean isSignalView(ImageView image) {
        int id = image.getId();
        if (id == View.NO_ID) return false;
        Boolean cached = signalViewIds.get(id);
        if (cached != null) return cached;
        if (!"com.android.systemui".equals(image.getContext().getPackageName())) return false;
        boolean match;
        try {
            String name = image.getResources().getResourceEntryName(id);
            match = "mobile_signal".equals(name) || "wifi_signal".equals(name);
        } catch (android.content.res.Resources.NotFoundException ignored) { match = false; }
        signalViewIds.put(id, match);
        return match;
    }
    private boolean isSystemIcons(View view) {
        int id = view.getId();
        if (id == View.NO_ID) return false;
        Boolean cached = systemIconsIds.get(id);
        if (cached != null) return cached;
        if (!"com.android.systemui".equals(view.getContext().getPackageName())) return false;
        boolean match;
        try { match = "system_icons".equals(view.getResources().getResourceEntryName(id)); }
        catch (android.content.res.Resources.NotFoundException ignored) { match = false; }
        systemIconsIds.put(id, match);
        return match;
    }
    private void capture(ImageView image, int resource) {
        StatusBarIconStyle.Signal signal;
        String resourceName;
        try { resourceName = image.getResources().getResourceEntryName(resource); signal = StatusBarIconStyle.signal(resourceName); }
        catch (android.content.res.Resources.NotFoundException ignored) { resourceName = ""; signal = null; }
        if (signal == null) {
            Entry old = images.remove(image);
            if (old != null && image.getDrawable() instanceof StatusBarSignalDrawable) write(image, old.original);
            return;
        }
        settings.accept(image.getContext());
        Drawable current = image.getDrawable(); if (current == null) return;
        Entry entry = images.get(image);
        if (entry == null) { entry = new Entry(current, signal); images.put(image, entry); }
        else {
            if (!(current instanceof StatusBarSignalDrawable)) entry.original = current;
            if (!signal.equals(entry.signal) || !(current instanceof StatusBarSignalDrawable)) entry.applied = -1;
            entry.signal = signal;
        }
        entry.resourceName = resourceName;
        apply(image, entry);
    }
    private boolean activity(Object state, String name) {
        if (!wifiActivityFieldsResolved) {
            Class<?> cls = state.getClass();
            try { wifiActivityInField = cls.getField("activityIn"); } catch (ReflectiveOperationException ignored) {}
            try { wifiActivityOutField = cls.getField("activityOut"); } catch (ReflectiveOperationException ignored) {}
            wifiActivityFieldsResolved = true;
        }
        Field field = "activityIn".equals(name) ? wifiActivityInField : wifiActivityOutField;
        if (field == null) return false;
        try { return field.getBoolean(state); }
        catch (ReflectiveOperationException ignored) { return false; }
    }
    private int wifiVersion(ImageView image, Entry entry) {
        int version = WifiIconDetails.version(entry.resourceName);
        if (version > 0) return version;
        try {
            android.net.wifi.WifiManager manager = image.getContext().getSystemService(android.net.wifi.WifiManager.class);
            android.net.wifi.WifiInfo info = manager == null ? null : manager.getConnectionInfo();
            if (info == null) return 0;
            return switch (info.getWifiStandard()) {
                case 4 -> 4; // 802.11n
                case 5 -> 5; // 802.11ac
                case 6 -> 6; // 802.11ax
                case 8 -> 7; // 802.11be
                default -> 0;
            };
        } catch (RuntimeException ignored) { return 0; }
    }
    private Drawable nativeWifiBase(ImageView image, Entry entry) {
        // Strip Flyme's built-in version/activity overlays before drawing ours.
        // Bare Wi-Fi vectors use physical levels 2..4 rather than logical 1..3.
        String name = "stat_sys_wifi_signal_" + (entry.signal.unavailable() ? "null" : entry.signal.level() + 1);
        int id = image.getResources().getIdentifier(name, "drawable", "com.android.systemui");
        return id == 0 ? entry.original : image.getContext().getDrawable(id);
    }
    private static boolean isColorOs(int mode) {
        return mode == StatusBarIconStyle.COLOR_OS || mode == StatusBarIconStyle.COLOR_OS_VERTICAL;
    }
    private void ensureWifiRssiWatcher(Context context) {
        if (wifiRssiRegistered || context == null) return;
        wifiRssiRegistered = true;
        try {
            ConnectivityManager cm = context.getApplicationContext().getSystemService(ConnectivityManager.class);
            if (cm == null) return;
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build();
            cm.registerNetworkCallback(request, new ConnectivityManager.NetworkCallback(
                    ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    int rssi = extractRssi(caps);
                    if (StatusBarIconStyle.isValidWifiRssi(rssi)) {
                        liveWifiRssi = rssi;
                        int bars = StatusBarIconStyle.optimisticWifiBars4(rssi);
                        if (bars != lastWifiBars4) {
                            lastWifiBars4 = bars;
                            mainHandler.post(StatusBarIconHooks.this::refreshWifiSignals);
                        }
                    }
                }
                @Override public void onLost(Network network) {
                    liveWifiRssi = Integer.MIN_VALUE;
                    lastWifiBars4 = -1;
                }
            });
        } catch (RuntimeException ignored) {}
    }
    private static int extractRssi(NetworkCapabilities caps) {
        if (caps == null) return Integer.MIN_VALUE;
        if (caps.getTransportInfo() instanceof WifiInfo info) {
            int rssi = info.getRssi();
            if (StatusBarIconStyle.isValidWifiRssi(rssi)) return rssi;
        }
        int strength = caps.getSignalStrength();
        return StatusBarIconStyle.isValidWifiRssi(strength) ? strength : Integer.MIN_VALUE;
    }
    private int resolveWifiRssi(Context context) {
        int rssi = liveWifiRssi;
        if (StatusBarIconStyle.isValidWifiRssi(rssi)) return rssi;
        try {
            WifiManager manager = context.getSystemService(WifiManager.class);
            WifiInfo info = manager == null ? null : manager.getConnectionInfo();
            if (info != null) {
                int current = info.getRssi();
                if (StatusBarIconStyle.isValidWifiRssi(current)) {
                    liveWifiRssi = current;
                    lastWifiBars4 = StatusBarIconStyle.optimisticWifiBars4(current);
                    return current;
                }
            }
        } catch (RuntimeException ignored) {}
        return Integer.MIN_VALUE;
    }
    private StatusBarIconStyle.Signal effectiveSignal(Context context, StatusBarIconStyle.Signal raw, int mode) {
        if (!raw.wifi() || raw.unavailable() || !isColorOs(mode)) return raw;
        ensureWifiRssiWatcher(context);
        int rssi = resolveWifiRssi(context);
        if (StatusBarIconStyle.isValidWifiRssi(rssi)) {
            return new StatusBarIconStyle.Signal(true, StatusBarIconStyle.optimisticWifiBars4(rssi), 4, false);
        }
        return raw;
    }
    private void refreshWifiSignals() {
        for (Map.Entry<ImageView, Entry> item : new ArrayList<>(images.entrySet())) {
            ImageView image = item.getKey();
            Entry entry = item.getValue();
            if (image != null && entry != null && entry.signal != null && entry.signal.wifi()) {
                apply(image, entry);
            }
        }
    }
    private void apply(ImageView image, Entry entry) {
        int mode = mode(image.getContext());
        if (entry.original == null) return;
        if (StatusBarSignalDrawable.isCellular(entry.original)) {
            entry.signal = StatusBarIconStyle.cellular(entry.original.getLevel());
        }
        boolean details = entry.signal.wifi() && (wifiActivity.getAsBoolean() || wifiVersion.getAsBoolean());
        if (mode == 0 && !details) {
            if (image.getDrawable() instanceof StatusBarSignalDrawable) write(image, entry.original);
            entry.applied = 0;
        } else {
            StatusBarIconStyle.Signal displaySignal = effectiveSignal(image.getContext(), entry.signal, mode);
            if (entry.applied != mode || !(image.getDrawable() instanceof StatusBarSignalDrawable)) {
                Drawable original = mode == 0 ? nativeWifiBase(image, entry) : entry.original;
                write(image, new StatusBarSignalDrawable(assets(image.getContext()), displaySignal, mode, original)); entry.applied = mode;
            } else if (image.getDrawable() instanceof StatusBarSignalDrawable drawable) {
                drawable.updateSignal(displaySignal);
            }
            if (entry.signal.wifi() && image.getDrawable() instanceof StatusBarSignalDrawable drawable) {
                entry.wifi.showActivity = wifiActivity.getAsBoolean();
                entry.wifi.showVersion = wifiVersion.getAsBoolean();
                entry.wifi.version = entry.wifi.showVersion ? wifiVersion(image, entry) : 0;
                if (!entry.hasWifiState) {
                    entry.wifi.incoming = entry.resourceName.endsWith("_in") || entry.resourceName.endsWith("_inout");
                    entry.wifi.outgoing = entry.resourceName.endsWith("_out") || entry.resourceName.endsWith("_inout");
                }
                drawable.wifiDetails(entry.wifi, image.getResources().getDisplayMetrics().density);
            }
        }
    }
    private void write(ImageView image, Drawable drawable) {
        Boolean previous = writing.get(); writing.set(true);
        try {
            image.setImageDrawable(drawable);
            if (drawable instanceof StatusBarSignalDrawable signal) {
                signal.syncTint(image.getImageTintList());
                signal.connect();
            }
        }
        finally { if (previous == null) writing.remove(); else writing.set(previous); }
    }
    void refresh() {
        for (Map.Entry<ImageView, Entry> entry : new ArrayList<>(images.entrySet())) apply(entry.getKey(), entry.getValue());
        for (View view : new ArrayList<>(batteries.keySet())) {
            if (view == null) continue;
            try { syncBatteryPercent(view, mode(view.getContext())); }
            catch (ReflectiveOperationException | RuntimeException ignored) {}
            view.requestLayout();
            view.invalidate();
        }
        for (View view : new ArrayList<>(rightPadding.keySet())) view.requestLayout();
    }
}
