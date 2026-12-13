package dev.rikumi.flymemod;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.TextView;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import io.github.libxposed.api.XposedInterface;

final class ThemeColorHooks {
    interface Installer { void hook(Executable target, XposedInterface.Hooker hooker); }
    private static final int[] WINDOW_IS_TRANSLUCENT_ATTR = {android.R.attr.windowIsTranslucent};
    private final SharedPreferences preferences;
    private final int legacyBackgroundFamily;
    private final String packageName;
    private final Map<View, Boolean> storePageBackgrounds = Collections.synchronizedMap(new WeakHashMap<>());
    private final BiConsumer<String, Throwable> log;
    private final WirelessDebugTextHooks wirelessDebugText;
    private final WirelessDebugPageHooks wirelessDebugPage;
    private volatile boolean blackBackground;
    private volatile ThemeBackgroundFilter backgroundFilter;
    private volatile ThemeBackgroundFilter appManagementBackgroundFilter;
    private volatile ThemeBackgroundFilter storeBackgroundFilter;
    private volatile ThemeBackgroundFilter windowBackgroundFilter;
    private final android.graphics.ColorFilter sidebarBlack = new PorterDuffColorFilter(0xff000000, PorterDuff.Mode.SRC_IN);
    private final ThreadLocal<Paint> backgroundPaint = ThreadLocal.withInitial(Paint::new);
    private static Field decorWindow;
    private static final ConcurrentHashMap<Class<?>, Boolean> FLOATING_CLASS_CACHE = new ConcurrentHashMap<>();
    private final Map<View, Boolean> rootActivityAllowed = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<View, Boolean> rootAppManagement = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Resources, android.util.SparseArray<String>> viewNames = new WeakHashMap<>();
    private boolean configured;
    private int installedHooks;
    private boolean blackHooksInstalled;
    private ClassLoader savedLoader;
    private Installer savedInstaller;
    private Consumer<Executable> savedDeoptimizer;
    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (prefs, key) -> {
        if (key == null || ModuleSettings.DARK_SYSTEM_APP_BLACK_BACKGROUND.equals(key)) {
            read();
            if (blackBackground && !blackHooksInstalled) {
                if (Looper.myLooper() == Looper.getMainLooper()) ensureBlackBackgroundHooks();
                else new Handler(Looper.getMainLooper()).post(this::ensureBlackBackgroundHooks);
            }
        }
    };

    ThemeColorHooks(String packageName, SharedPreferences preferences, BiConsumer<String, Throwable> log) {
        this.packageName = packageName;
        this.legacyBackgroundFamily = DarkBackgroundPolicy.legacyFamily(packageName);
        this.preferences = preferences;
        this.log = log;
        this.wirelessDebugText = new WirelessDebugTextHooks(packageName, preferences, log);
        this.wirelessDebugPage = new WirelessDebugPageHooks(preferences, log);
    }

    private synchronized void read() {
        try {
            boolean nextBlack = preferences.getBoolean(ModuleSettings.DARK_SYSTEM_APP_BLACK_BACKGROUND, false);
            if (configured && blackBackground == nextBlack) return;
            blackBackground = nextBlack;
            backgroundFilter = null;
            appManagementBackgroundFilter = null;
            storeBackgroundFilter = null;
            windowBackgroundFilter = null;
            if (nextBlack) {
                try {
                    backgroundFilter = new ThemeBackgroundFilter(DarkBackgroundPolicy.applicationShades(packageName, legacyBackgroundFamily));
                    windowBackgroundFilter = new ThemeBackgroundFilter(true);
                    if ("com.meizu.safe".equals(packageName) || "com.android.settings".equals(packageName))
                        appManagementBackgroundFilter = new ThemeBackgroundFilter(AppManagementBackgroundPolicy.SHADES);
                    if ("com.meizu.mstore".equals(packageName)) storeBackgroundFilter = windowBackgroundFilter;
                } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                    log.accept("Cannot create pure black background filter", error);
                }
            }
            configured = true;
            log.accept("Appearance background policy configured: package=" + packageName + ", black=" + blackBackground, null);
        } catch (RuntimeException error) {
            configured = false;
            blackBackground = false;
            backgroundFilter = null;
            appManagementBackgroundFilter = null;
            storeBackgroundFilter = null;
            windowBackgroundFilter = null;
            log.accept("Cannot read appearance background settings", error);
        }
    }

    void install(ClassLoader loader, Installer installer, Consumer<Executable> deoptimizer) {
        this.savedLoader = loader;
        this.savedInstaller = installer;
        this.savedDeoptimizer = deoptimizer;
        read();
        preferences.registerOnSharedPreferenceChangeListener(changes);
        boolean wirelessDebugHost = "com.android.settings".equals(packageName) || "com.android.systemui".equals(packageName);
        if (wirelessDebugHost) {
            wirelessDebugText.install(loader, installer);
            method(loader, installer, "android.app.Dialog", "show", chain -> {
                Object result = chain.proceed();
                wirelessDebugText.shown((Dialog) chain.getThisObject());
                return result;
            });
            method(loader, installer, "android.widget.TextView", "onDraw", chain -> {
                if (!wirelessDebugText.isActive()) return chain.proceed();
                TextView view = (TextView) chain.getThisObject();
                ColorStateList original = view.getTextColors();
                ColorStateList mapped = wirelessDebugText.textColors(view, null);
                if (mapped == null || mapped == original) return chain.proceed();
                view.setTextColor(mapped);
                try { return chain.proceed(); } finally { view.setTextColor(original); }
            }, Canvas.class);
        }
        if ("com.android.settings".equals(packageName)) {
            wirelessDebugPage.install(loader, installer, deoptimizer);
            new SettingsHomeGoogleHooks(preferences, log).install(loader, installer, deoptimizer);
        }
        if (blackBackground) {
            ensureBlackBackgroundHooks();
        }
        log.accept("Appearance background hooks registered: hooks=" + installedHooks, null);
    }

    private synchronized void ensureBlackBackgroundHooks() {
        if (blackHooksInstalled || savedLoader == null || savedInstaller == null || savedDeoptimizer == null) return;
        blackHooksInstalled = true;
        ClassLoader loader = savedLoader;
        Installer installer = savedInstaller;
        Consumer<Executable> deoptimizer = savedDeoptimizer;
        if (decorWindow == null) {
            try {
                Field field = Class.forName("com.android.internal.policy.DecorView", false, loader).getDeclaredField("mWindow");
                field.setAccessible(true);
                decorWindow = field;
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot resolve native decor window owner", error);
            }
        }
        if ("com.meizu.mstore".equals(packageName)) {
            method(loader, installer, "sg.c", "a", chain -> {
                if (!blackBackground) return chain.proceed();
                View sidebar = (View) chain.getThisObject();
                if (night(sidebar.getResources()) && storeSidebar(sidebar) && normalActivityBackground(sidebar)) return null;
                return chain.proceed();
            }, Canvas.class, float.class, float.class, int.class);
            deopt(loader, deoptimizer, "sg.c", "onDraw", Canvas.class);
            method(loader, installer, "com.meizu.mstore.page.base.BaseFragment", "onCreateView", chain -> {
                View root = (View) chain.proceed();
                if (root != null) storePageBackgrounds.put(root, Boolean.TRUE);
                try {
                    Object recycler = chain.getThisObject().getClass().getMethod("getRecyclerView").invoke(chain.getThisObject());
                    if (recycler instanceof View view) storePageBackgrounds.put(view, Boolean.TRUE);
                } catch (NoSuchMethodException ignored) {}
                return root;
            }, LayoutInflater.class, ViewGroup.class, Bundle.class);
        }
        boolean isStore = "com.meizu.mstore".equals(packageName);
        method(loader, installer, "android.view.View", "drawBackground", chain -> {
            if (!blackBackground) return chain.proceed();
            View view = (View) chain.getThisObject();
            Drawable background = view.getBackground();
            if (background == null || background instanceof BitmapDrawable) return chain.proceed();
            if (!night(view.getResources())) return chain.proceed();
            if (ThemeControlResources.spectralSlider(packageName, view.getClass())) return chain.proceed();
            boolean sidebar = isStore && storeSidebar(view);
            boolean storeGlobal = isStore
                    && (sidebar || storePageBackgrounds.containsKey(view)
                    || ThemeTabPolicy.storeGlobalBackground(packageName, viewId(view))
                    || view.getClass().getName().equals("com.ashokvarma.bottomnavigation.BottomNavigationBar"));
            if (!normalActivityBackground(view)) return chain.proceed();
            boolean windowSurface = "com.android.internal.policy.DecorView".equals(view.getClass().getName());
            ThemeBackgroundFilter filter = windowSurface ? windowBackgroundFilter
                    : storeGlobal ? storeBackgroundFilter
                    : appManagementSurface(view) ? appManagementBackgroundFilter : backgroundFilter;
            if (!sidebar && filter == null) return chain.proceed();
            Canvas canvas = (Canvas) chain.getArg(0);
            Paint paint = backgroundPaint.get();
            paint.setColorFilter(sidebar ? sidebarBlack : filter.filter);
            int saved = canvas.saveLayer(view.getScrollX(), view.getScrollY(),
                    view.getScrollX() + view.getWidth(), view.getScrollY() + view.getHeight(), paint);
            try { return chain.proceed(); }
            finally { canvas.restoreToCount(saved); }
        }, Canvas.class);
        deopt(loader, deoptimizer, "android.view.View", "draw", Canvas.class);
        deopt(loader, deoptimizer, "android.view.View", "draw", Canvas.class, ViewGroup.class, long.class);
        deopt(loader, deoptimizer, "android.view.View", "updateDisplayListIfDirty");
    }

    private void deopt(ClassLoader loader, Consumer<Executable> deoptimizer, String owner, String name, Class<?>... params) {
        try { deoptimizer.accept(Class.forName(owner, false, loader).getDeclaredMethod(name, params)); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log.accept("Cannot deopt theme caller " + owner + "#" + name, error);
        }
    }

    private boolean storeSidebar(View view) {
        if (!"com.meizu.mstore".equals(packageName)) return false;
        View current = view;
        for (int i = 0; i < 10 && current != null; i++) {
            if ("com.meizu.verticaltab.VerticalTabLayout".equals(current.getClass().getName())) return true;
            current = current.getParent() instanceof View parent ? parent : null;
        }
        return false;
    }

    private String viewId(View view) {
        int id = view.getId();
        if (id == View.NO_ID || id == 0) return "";
        Resources resources = view.getResources();
        synchronized (viewNames) {
            android.util.SparseArray<String> names = viewNames.computeIfAbsent(resources,
                    ignored -> new android.util.SparseArray<>());
            String name = names.get(id);
            if (name == null) {
                try { name = resources.getResourceEntryName(id); }
                catch (Resources.NotFoundException ignored) { name = ""; }
                names.put(id, name);
            }
            return name;
        }
    }

    private boolean appManagementSurface(View view) {
        if (appManagementBackgroundFilter == null) return false;
        View root = view.getRootView();
        Boolean cached = rootAppManagement.get(root);
        if (cached != null) return cached;
        boolean result = resolveAppManagementSurface(view, root);
        rootAppManagement.put(root, result);
        return result;
    }

    private boolean resolveAppManagementSurface(View view, View root) {
        Context context = resolveWindowContext(view, root);
        for (int i = 0; i < 8 && context != null; i++) {
            if (context instanceof Activity activity) {
                String name = activity.getClass().getName();
                String fragment = "com.android.settings.SubSettings".equals(name)
                        ? activity.getIntent().getStringExtra(":settings:show_fragment") : null;
                return AppManagementBackgroundPolicy.page(packageName, name, fragment);
            }
            if (!(context instanceof ContextWrapper wrapper)) return false;
            Context base = wrapper.getBaseContext();
            if (base == context) return false;
            context = base;
        }
        return false;
    }

    private static Context resolveWindowContext(View view, View root) {
        Context context = view.getContext();
        Field field = decorWindow;
        if (field != null && field.getDeclaringClass().isInstance(root)) {
            try {
                Window window = (Window) field.get(root);
                if (window != null) context = window.getContext();
            } catch (IllegalAccessException ignored) { }
        }
        return context;
    }

    private static boolean isFloatingType(Class<?> clazz) {
        Boolean cached = FLOATING_CLASS_CACHE.get(clazz);
        if (cached != null) return cached;
        boolean floating = false;
        for (Class<?> type = clazz; type != null && type != Object.class && type != View.class && type != ViewGroup.class;
             type = type.getSuperclass()) {
            String name = type.getName();
            if (name.equals("com.android.launcher3.AbstractFloatingView") || name.contains("Popup")
                    || name.contains("Dialog") || name.contains("BottomSheet") || name.contains("Floating")) {
                floating = true;
                break;
            }
        }
        FLOATING_CLASS_CACHE.put(clazz, floating);
        return floating;
    }

    private boolean normalActivityBackground(View view) {
        if (AnrDialogHooks.nativeSurface(view)) return false;
        View root = view.getRootView();
        if (!(root.getLayoutParams() instanceof WindowManager.LayoutParams params)
                || params.type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION) return false;
        Boolean rootAllowed = rootActivityAllowed.get(root);
        if (rootAllowed == null) {
            rootAllowed = resolveNormalActivityRoot(view, root);
            rootActivityAllowed.put(root, rootAllowed);
        }
        if (!rootAllowed) return false;
        for (View current = view; current != null; current = current.getParent() instanceof View parent ? parent : null) {
            if (isFloatingType(current.getClass())) return false;
        }
        return true;
    }

    private static boolean resolveNormalActivityRoot(View view, View root) {
        Context context = resolveWindowContext(view, root);
        for (int i = 0; i < 8 && context != null; i++) {
            if (context instanceof Activity activity) {
                if (activity.getWindow().isFloating()) return false;
                TypedArray attributes = activity.obtainStyledAttributes(WINDOW_IS_TRANSLUCENT_ATTR);
                try { return !attributes.getBoolean(0, false); } finally { attributes.recycle(); }
            }
            if (!(context instanceof ContextWrapper wrapper)) return false;
            Context base = wrapper.getBaseContext();
            if (base == context) return false;
            context = base;
        }
        return false;
    }

    private static boolean night(Resources resources) {
        return (resources.getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private void method(ClassLoader loader, Installer installer, String owner, String name,
                        XposedInterface.Hooker hooker, Class<?>... params) {
        try {
            installer.hook(Class.forName(owner, false, loader).getDeclaredMethod(name, params), hooker);
            installedHooks++;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log.accept("Cannot hook named theme resource " + owner + "#" + name, error);
        }
    }
}
