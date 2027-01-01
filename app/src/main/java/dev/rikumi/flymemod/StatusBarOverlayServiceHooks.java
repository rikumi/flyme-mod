package dev.rikumi.flymemod;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class StatusBarOverlayServiceHooks {
    private final SharedPreferences preferences;
    private final BiConsumer<String, Throwable> log;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "FlymeMod-overlay-io");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<Object, Boolean> pending = new IdentityHashMap<>();
    private final Map<Object, StatusBarOverlayFrames.Frame> frames = new IdentityHashMap<>();
    private final Map<Integer, Boolean> owners = new HashMap<>();
    private volatile boolean enabled;
    private boolean posted;
    private volatile Object service;
    private Context context;
    private Object windowLock;
    private Field attrs, uid, animator, shown, visibility, serviceField, windows;
    private Method frame, display, visible;
    private String published;
    private boolean windowHooksInstalled;
    private ClassLoader savedLoader;
    private SignalHooks.Installer savedInstaller;
    private Consumer<Method> savedDeoptimize;
    // Retain the listener for the lifetime of system_server.
    private final SharedPreferences.OnSharedPreferenceChangeListener changes;

    private record Candidate(Object window, int ownerUid, StatusBarOverlayFrames.Frame frame) {}

    StatusBarOverlayServiceHooks(SharedPreferences preferences, BiConsumer<String, Throwable> log) {
        this.preferences = preferences; this.log = log;
        this.enabled = trackingEnabled();
        this.changes = (prefs, key) -> {
            if (key == null || ModuleSettings.STATUS_BAR_LYRIC_AVOID.equals(key)
                    || ModuleSettings.TICKER_LYRIC_AVOID.equals(key)) {
                enabled = trackingEnabled();
                if (enabled && !windowHooksInstalled) {
                    try { installWindowHooks(); }
                    catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                        this.log.accept("Cannot lazily install status-bar overlay window hooks", error);
                    }
                }
                handler.post(this::rescan);
            }
        };
    }

    private boolean trackingEnabled() {
        return preferences.getBoolean(ModuleSettings.STATUS_BAR_LYRIC_AVOID, false)
                || preferences.getBoolean(ModuleSettings.TICKER_LYRIC_AVOID, false);
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        this.savedLoader = loader;
        this.savedInstaller = installer;
        this.savedDeoptimize = deoptimize;
        Class<?> wms = loader.loadClass("com.android.server.wm.WindowManagerService");
        windows = field(wms, "mWindowMap");
        installer.hook(wms.getName(), "onInitReady", chain -> {
            Object result = chain.proceed();
            initialize(chain.getThisObject());
            return result;
        });
        preferences.registerOnSharedPreferenceChangeListener(changes);
        if (enabled) installWindowHooks();
    }

    private synchronized void installWindowHooks() throws ReflectiveOperationException {
        if (windowHooksInstalled || savedLoader == null) return;
        windowHooksInstalled = true;
        ClassLoader loader = savedLoader;
        SignalHooks.Installer installer = savedInstaller;
        Consumer<Method> deoptimize = savedDeoptimize;
        Class<?> win = loader.loadClass("com.android.server.wm.WindowState");
        attrs = field(win, "mAttrs"); uid = field(win, "mOwnerUid");
        animator = field(win, "mWinAnimator"); visibility = field(win, "mViewVisibility");
        shown = field(animator.getType(), "mSurfaceShown"); serviceField = field(win, "mWmService");
        frame = win.getDeclaredMethod("getFrame"); frame.setAccessible(true);
        display = win.getDeclaredMethod("getDisplayId"); display.setAccessible(true);
        visible = win.getDeclaredMethod("isVisible"); visible.setAccessible(true);
        for (String name : new String[]{"setFrames", "setViewVisibility", "onSurfaceShownChanged",
                "show", "hide", "onDisplayChanged", "removeImmediately"}) {
            for (Method method : win.getDeclaredMethods()) {
                if (!method.getName().equals(name)) continue;
                boolean isRemove = name.equals("removeImmediately");
                installer.hook(win.getName(), name, chain -> {
                    Object result = chain.proceed();
                    event(chain.getThisObject(), isRemove);
                    return result;
                }, method.getParameterTypes());
                deoptimize.accept(method);
            }
        }
        log.accept("Status-bar overlay window lifecycle hooks registered", null);
    }

    private void initialize(Object wms) {
        try {
            synchronized (this) {
                if (service != null) return;
                service = wms;
                context = (Context) field(wms.getClass(), "mContext").get(wms);
                windowLock = field(wms.getClass(), "mGlobalLock").get(wms);
            }
            if (enabled) handler.post(this::rescan);
        } catch (ReflectiveOperationException | RuntimeException error) { log.accept("Overlay bridge initialization", error); }
    }

    private void event(Object window, boolean removed) {
        if (!enabled) return;
        try {
            WindowManager.LayoutParams params = (WindowManager.LayoutParams) attrs.get(window);
            if (!StatusBarOverlayFrames.overlayType(params.type)) {
                synchronized (this) { if (!frames.containsKey(window) && !pending.containsKey(window)) return; }
                removed = true;
            }
            if (service == null) initialize(serviceField.get(window));
            synchronized (this) {
                pending.put(window, removed);
                if (!posted) { posted = true; handler.post(this::flush); }
            }
        } catch (ReflectiveOperationException | RuntimeException error) { log.accept("Overlay window event", error); }
    }

    private void rescan() {
        if (service == null) return;
        if (!enabled) {
            synchronized (this) { pending.clear(); frames.clear(); }
            publish();
            return;
        }
        if (attrs == null) return;
        try {
            List<Candidate> candidates = new ArrayList<>();
            synchronized (windowLock) {
                synchronized (this) {
                    pending.clear(); frames.clear(); owners.clear();
                    for (Object window : ((Map<?, ?>) windows.get(service)).values()) {
                        Candidate candidate = inspectLocked(window);
                        if (candidate != null) candidates.add(candidate);
                    }
                }
            }
            // Resolve PackageManager ownership outside WMS.mGlobalLock.
            applyCandidates(candidates);
            publish();
        } catch (ReflectiveOperationException | RuntimeException error) { log.accept("Overlay initial window snapshot", error); }
    }

    private void flush() {
        if (service == null) return;
        try {
            List<Candidate> candidates = null;
            synchronized (windowLock) {
                synchronized (this) {
                    posted = false;
                    if (!enabled) { pending.clear(); frames.clear(); }
                    else {
                        candidates = new ArrayList<>(pending.size());
                        for (Map.Entry<Object, Boolean> entry : pending.entrySet()) {
                            Object window = entry.getKey();
                            frames.remove(window);
                            if (!entry.getValue()) {
                                Candidate candidate = inspectLocked(window);
                                if (candidate != null) candidates.add(candidate);
                            }
                        }
                        pending.clear();
                    }
                }
            }
            if (candidates != null && !candidates.isEmpty()) applyCandidates(candidates);
            publish();
        } catch (ReflectiveOperationException | RuntimeException error) {
            synchronized (this) { posted = false; pending.clear(); frames.clear(); }
            publish(); log.accept("Overlay window snapshot", error);
        }
    }

    private Candidate inspectLocked(Object window) throws ReflectiveOperationException {
        WindowManager.LayoutParams params = (WindowManager.LayoutParams) attrs.get(window);
        if (!StatusBarOverlayFrames.overlayType(params.type) || params.alpha <= 0
                || visibility.getInt(window) != View.VISIBLE || !(Boolean) visible.invoke(window)
                || !shown.getBoolean(animator.get(window))) return null;
        Rect r = (Rect) frame.invoke(window);
        StatusBarOverlayFrames.Frame next = new StatusBarOverlayFrames.Frame((Integer) display.invoke(window),
                r.left, r.top, r.right, r.bottom);
        if (!next.valid()) return null;
        return new Candidate(window, uid.getInt(window), next);
    }

    private void applyCandidates(List<Candidate> candidates) {
        for (Candidate candidate : candidates) {
            if (thirdParty(candidate.ownerUid)) {
                synchronized (this) {
                    if (enabled) frames.put(candidate.window, candidate.frame);
                }
            }
        }
    }

    private boolean thirdParty(int owner) {
        synchronized (owners) {
            Boolean known = owners.get(owner);
            if (known != null) return known;
        }
        boolean eligible = owner % 100000 >= 10000;
        if (eligible && context != null) {
            try {
                String[] packages = context.getPackageManager().getPackagesForUid(owner);
                if (packages == null || packages.length == 0) eligible = false;
                else for (String pkg : packages) {
                    ApplicationInfo info = context.getPackageManager().getApplicationInfo(pkg, 0);
                    if (pkg.equals("dev.rikumi.flymemod") || pkg.equals("com.android.systemui")
                            || (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0)
                        eligible = false;
                }
            } catch (Exception ignored) { eligible = false; }
        }
        synchronized (owners) { owners.put(owner, eligible); }
        return eligible;
    }

    private void publish() {
        Context ctx = context;
        if (ctx == null) return;
        String value;
        synchronized (this) {
            value = enabled ? StatusBarOverlayFrames.encode(frames.values()) : "";
            if (value.equals(published)) return;
            published = value;
        }
        ioExecutor.execute(() -> {
            try {
                Settings.Global.putString(ctx.getContentResolver(), StatusBarOverlayFrames.KEY, value);
            } catch (RuntimeException error) { log.accept("Overlay snapshot publication", error); }
        });
    }

    static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try { Field f = c.getDeclaredField(name); f.setAccessible(true); return f; }
            catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }
}
