package dev.rikumi.flymemod;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class NightModeAppHooks {
    private static final String MANAGER = "com.meizu.flyme.sdkstage.common.d";
    private final SharedPreferences preferences;
    private final BiConsumer<String, Throwable> log;
    private volatile boolean enabled;
    private boolean readErrorLogged;
    private final Map<Object, Boolean> listModes = Collections.synchronizedMap(new WeakHashMap<>());
    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (prefs, key) -> read();

    NightModeAppHooks(SharedPreferences preferences, BiConsumer<String, Throwable> log) {
        this.preferences = preferences;
        this.log = log;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        Class<?> activityClass = loader.loadClass("com.meizu.flyme.sdkstage.activity.AppManagerActivity");
        Class<?> appInfo = loader.loadClass("com.meizu.flyme.sdkstage.data.model.AppInfo");
        Method packageName = appInfo.getDeclaredMethod("getPackageName");
        appInfo.getDeclaredMethod("setTitle", CharSequence.class);
        Class<?> legacyManager = StepOsCompat.tryLoadClass(loader, MANAGER);
        if (legacyManager == null) {
            installStepOs(loader, activityClass, appInfo, packageName, installer);
            return;
        }
        Class<?> manager = legacyManager;
        manager.getDeclaredMethod("g", ApplicationInfo.class, boolean.class);
        // Raw DEX names, not JADX collision aliases (f8500b / f8501c).
        Field context = manager.getDeclaredField("b");
        Field apps = manager.getDeclaredField("c");
        if (context.getType() != Context.class || apps.getType() != List.class)
            throw new NoSuchFieldException("Unexpected SDKStage app-manager field types");
        context.setAccessible(true);
        apps.setAccessible(true);
        NightModeSpecialEntries specialEntries = new NightModeSpecialEntries(manager, appInfo);
        NightModeWhitelistHooks.install(loader, preferences, installer);
        read();
        preferences.registerOnSharedPreferenceChangeListener(changes);

        installer.hook(MANAGER, "g", chain -> {
            if (!enabled) return chain.proceed();
            ApplicationInfo info = (ApplicationInfo) chain.getArg(0);
            String pkg = info.packageName;
            if ("com.android.shell".equals(pkg) || "com.android.documentsui".equals(pkg)
                    || "com.google.android.gms".equals(pkg)) return false;
            if (NightModeSpecialPackagePolicy.nativeDark(pkg)) return true;
            boolean system = (info.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            boolean firstParty = StepOsCompat.isFirstPartyPackage(pkg);

            if ((system || firstParty) && ((Context) context.get(chain.getThisObject()))
                    .getPackageManager().getLaunchIntentForPackage(pkg) != null) return false;
            return chain.proceed();
        }, ApplicationInfo.class, boolean.class);

        installer.hook(appInfo.getName(), "setTitle", chain -> {
            if (enabled && "com.android.shell".equals(packageName.invoke(chain.getThisObject())))
                return chain.proceed(new Object[]{"LSPosed"});
            return chain.proceed();
        }, CharSequence.class);

        installer.hook(MANAGER, "e", chain -> {
            read();
            Object instance = chain.getThisObject();
            synchronized (instance) {
                boolean current = enabled;
                Boolean previous = listModes.put(instance, current);

                if (previous == null || previous != current) ((List<?>) apps.get(instance)).clear();
                Object result = chain.proceed();
                if (current && result instanceof List<?> loaded) {
                    try {
                        if (specialEntries.ensure((Context) context.get(instance), instance, loaded))
                            log.accept("Explicit packages reconciled with cached dark app list", null);
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        log.accept("Cannot reconcile explicit dark app entries", error);
                    }
                }
                if ((previous == null || previous != current) && result instanceof List<?> loaded) {
                    boolean shell = false, documents = false, wear = false, google = false;
                    for (Object item : loaded) {
                        String pkg = (String) packageName.invoke(item);
                        shell |= "com.android.shell".equals(pkg);
                        documents |= "com.android.documentsui".equals(pkg);
                        google |= "com.google.android.gms".equals(pkg);
                        wear |= "com.meizu.wear".equals(pkg);
                    }
                    log.accept("Dark app list: enabled=" + current + ", count=" + loaded.size()
                            + ", shell=" + shell + ", documents=" + documents + ", wear=" + wear + ", google=" + google, null);
                }
                return result;
            }
        });
        String activity = activityClass.getName();
        activityClass.getDeclaredMethod("onCreate", Bundle.class);
        installer.hook(activity, "onCreate", chain -> {
            read();
            log.accept("Extended dark app manager: enabled=" + enabled, null);
            return chain.proceed();
        }, Bundle.class);

        deoptimize.accept(manager.getDeclaredMethod("e"));
        deoptimize.accept(manager.getDeclaredMethod("b", String.class));
        log.accept("SDKStage dark app manager hooks registered: enabled=" + enabled, null);
    }

    private void installStepOs(ClassLoader loader, Class<?> activityClass, Class<?> appInfo,
                               Method packageName, SignalHooks.Installer installer)
            throws ReflectiveOperationException {
        Class<?> manager = null;
        for (Field f : activityClass.getDeclaredFields()) {
            Class<?> t = f.getType();
            if (t.isPrimitive() || t.getName().startsWith("android.") || t.getName().startsWith("androidx.")
                    || t.getName().startsWith("java.")) continue;
            try {
                Field ctxF = t.getDeclaredField("b");
                Field listF = t.getDeclaredField("c");
                Method filterM = t.getDeclaredMethod("c", ApplicationInfo.class);
                if (ctxF.getType() == Context.class && List.class.isAssignableFrom(listF.getType())
                        && filterM.getReturnType() == boolean.class) {
                    manager = t;
                    break;
                }
            } catch (NoSuchFieldException | NoSuchMethodException ignored) {}
        }
        if (manager == null) {
            throw new ClassNotFoundException("Cannot locate StepOS SDKStage dark app manager");
        }
        Field contextField = manager.getDeclaredField("b");
        contextField.setAccessible(true);
        Field appsField = manager.getDeclaredField("c");
        appsField.setAccessible(true);
        read();
        preferences.registerOnSharedPreferenceChangeListener(changes);
        String managerName = manager.getName();
        installer.hook(managerName, "c", chain -> {
            if (!enabled) return chain.proceed();
            ApplicationInfo info = (ApplicationInfo) chain.getArg(0);
            String pkg = info.packageName;
            if ("com.android.shell".equals(pkg) || "com.android.documentsui".equals(pkg)
                    || "com.google.android.gms".equals(pkg)) return false;
            if (NightModeSpecialPackagePolicy.nativeDark(pkg)) return true;
            boolean system = (info.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            boolean firstParty = StepOsCompat.isFirstPartyPackage(pkg);
            if ((system || firstParty) && ((Context) contextField.get(chain.getThisObject()))
                    .getPackageManager().getLaunchIntentForPackage(pkg) != null) return false;
            return chain.proceed();
        }, ApplicationInfo.class);
        installer.hook(appInfo.getName(), "setTitle", chain -> {
            if (enabled && "com.android.shell".equals(packageName.invoke(chain.getThisObject())))
                return chain.proceed(new Object[]{"LSPosed"});
            return chain.proceed();
        }, CharSequence.class);
        installer.hook(activityClass.getName(), "onCreate", chain -> {
            read();
            log.accept("Extended StepOS dark app manager: enabled=" + enabled, null);
            return chain.proceed();
        }, Bundle.class);
        log.accept("StepOS SDKStage dark app manager hooks registered: " + managerName, null);
    }

    private void read() {
        try {
            enabled = preferences.getBoolean(ModuleSettings.DARK_APP_SPECIAL_PACKAGES, false);
        } catch (RuntimeException error) {
            if (!readErrorLogged) {
                readErrorLogged = true;
                log.accept("Cannot read extended dark app manager setting", error);
            }
        }
    }
}
