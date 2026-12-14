package dev.rikumi.flymemod;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.provider.Settings;
import java.lang.reflect.Method;
import java.util.List;

final class NightModeWhitelistHooks {
    private static final String[] EXPLICIT_SPECIAL_PACKAGES = {
            "com.android.shell",
            "com.android.documentsui",
            "com.google.android.gms",
    };

    static void install(ClassLoader loader, SharedPreferences preferences, SignalHooks.Installer installer)
            throws ReflectiveOperationException {
        String manager = "com.meizu.flyme.sdkstage.common.a";
        Class<?> base = loader.loadClass("com.meizu.flyme.sdkstage.common.d");
        var context = base.getDeclaredField("b"); context.setAccessible(true);
        Class<?> model = loader.loadClass("com.meizu.flyme.sdkstage.data.model.AppInfo");
        Method pkg = model.getDeclaredMethod("getPackageName");
        Method state = model.getDeclaredMethod("setNightModeEnabled", boolean.class);
        Method read = base.getDeclaredMethod("j", String.class);
        installer.hook(manager, "j", chain -> {
            if (!preferences.getBoolean(ModuleSettings.DARK_APP_WHITELIST_MODE, false)) return chain.proceed();
            Context ctx = (Context) context.get(chain.getThisObject());
            return NightModeWhitelistPolicy.contains(Settings.Global.getString(ctx.getContentResolver(),
                    NightModeWhitelistPolicy.KEY), (String) chain.getArg(0));
        }, String.class);
        installer.hook(manager, "t", chain -> {
            Object result = chain.proceed();
            boolean whitelist = preferences.getBoolean(ModuleSettings.DARK_APP_WHITELIST_MODE, false);
            boolean special = preferences.getBoolean(ModuleSettings.DARK_APP_SPECIAL_PACKAGES, false);
            if (whitelist || special) {
                Context ctx = (Context) context.get(chain.getThisObject());
                String targetPkg = (String) chain.getArg(0);
                boolean enabled = (boolean) chain.getArg(1);
                synchronized (NightModeWhitelistHooks.class) {
                    if (whitelist) {
                        updateSetting(ctx, NightModeWhitelistPolicy.KEY, targetPkg, enabled);
                    }
                    syncNativeLists(ctx, targetPkg, enabled, special, whitelist);
                }
            }
            return result;
        }, String.class, boolean.class);
        installer.hook(manager, "s", chain -> {
            Object result = chain.proceed();
            boolean whitelist = preferences.getBoolean(ModuleSettings.DARK_APP_WHITELIST_MODE, false);
            boolean special = preferences.getBoolean(ModuleSettings.DARK_APP_SPECIAL_PACKAGES, false);
            if (whitelist || special) {
                Context ctx = (Context) context.get(chain.getThisObject());
                boolean enabled = (boolean) chain.getArg(1);
                List<?> rows = (List<?>) chain.getArg(0);
                synchronized (NightModeWhitelistHooks.class) {
                    if (whitelist) {
                        String original = Settings.Global.getString(ctx.getContentResolver(), NightModeWhitelistPolicy.KEY);
                        String updated = original;
                        for (Object row : rows) updated = NightModeWhitelistPolicy.update(
                                updated, (String) pkg.invoke(row), enabled);
                        if (updated != null && !updated.equals(original)) {
                            Settings.Global.putString(ctx.getContentResolver(), NightModeWhitelistPolicy.KEY, updated);
                        }
                    }
                    String origBlack = Settings.Global.getString(ctx.getContentResolver(), NightModeWhitelistPolicy.BLACKLIST_KEY);
                    String nextBlack = origBlack;
                    String origIgnore = Settings.Global.getString(ctx.getContentResolver(), NightModeWhitelistPolicy.IGNORE_LIST_KEY);
                    String nextIgnore = origIgnore;
                    for (Object row : rows) {
                        String packageName = (String) pkg.invoke(row);
                        nextBlack = NightModeWhitelistPolicy.update(nextBlack, packageName, !enabled);
                        if (needsIgnoreListSync(ctx, packageName, special, whitelist)) {
                            nextIgnore = NightModeWhitelistPolicy.update(nextIgnore, packageName, !enabled);
                        }
                    }
                    if (nextBlack != null && !nextBlack.equals(origBlack)) {
                        Settings.Global.putString(ctx.getContentResolver(), NightModeWhitelistPolicy.BLACKLIST_KEY, nextBlack);
                    }
                    if (nextIgnore != null && !nextIgnore.equals(origIgnore)) {
                        Settings.Global.putString(ctx.getContentResolver(), NightModeWhitelistPolicy.IGNORE_LIST_KEY, nextIgnore);
                    }
                }
            }
            return result;
        }, List.class, boolean.class);
        // Refresh cached UI flags through the native state accessor after every load,
        // and reconcile uninjected / system special packages with native settings lists.
        installer.hook(base.getName(), "e", chain -> {
            Object result = chain.proceed();
            boolean whitelist = preferences.getBoolean(ModuleSettings.DARK_APP_WHITELIST_MODE, false);
            boolean special = preferences.getBoolean(ModuleSettings.DARK_APP_SPECIAL_PACKAGES, false);
            Context ctx = (Context) context.get(chain.getThisObject());
            if (result instanceof List<?> rows) {
                for (Object row : rows) {
                    state.invoke(row, read.invoke(chain.getThisObject(), pkg.invoke(row)));
                }
                if ((whitelist || special) && ctx != null) {
                    reconcileNativeLists(ctx, chain.getThisObject(), read, pkg, rows, whitelist, special);
                }
            }
            return result;
        });
    }

    private static void reconcileNativeLists(Context ctx, Object manager, Method read, Method pkgMethod,
                                             List<?> rows, boolean whitelist, boolean special)
            throws ReflectiveOperationException {
        synchronized (NightModeWhitelistHooks.class) {
            String origBlack = Settings.Global.getString(ctx.getContentResolver(), NightModeWhitelistPolicy.BLACKLIST_KEY);
            String nextBlack = origBlack;
            String origIgnore = Settings.Global.getString(ctx.getContentResolver(), NightModeWhitelistPolicy.IGNORE_LIST_KEY);
            String nextIgnore = origIgnore;
            for (Object row : rows) {
                String packageName = (String) pkgMethod.invoke(row);
                boolean enabled = (boolean) read.invoke(manager, packageName);
                boolean syncIgnore = needsIgnoreListSync(ctx, packageName, special, whitelist);
                if (syncIgnore || (whitelist && HookSafety.isProtected(packageName))) {
                    nextBlack = NightModeWhitelistPolicy.update(nextBlack, packageName, !enabled);
                }
                if (syncIgnore) {
                    nextIgnore = NightModeWhitelistPolicy.update(nextIgnore, packageName, !enabled);
                }
            }
            if (special || whitelist) {
                for (String explicit : EXPLICIT_SPECIAL_PACKAGES) {
                    if (!special && !HookSafety.isProtected(explicit)) continue;
                    boolean enabled = (boolean) read.invoke(manager, explicit);
                    nextBlack = NightModeWhitelistPolicy.update(nextBlack, explicit, !enabled);
                    nextIgnore = NightModeWhitelistPolicy.update(nextIgnore, explicit, !enabled);
                }
            }
            if (nextBlack != null && !nextBlack.equals(origBlack)) {
                Settings.Global.putString(ctx.getContentResolver(), NightModeWhitelistPolicy.BLACKLIST_KEY, nextBlack);
            }
            if (nextIgnore != null && !nextIgnore.equals(origIgnore)) {
                Settings.Global.putString(ctx.getContentResolver(), NightModeWhitelistPolicy.IGNORE_LIST_KEY, nextIgnore);
            }
        }
    }

    private static void syncNativeLists(Context ctx, String pkg, boolean enabled, boolean special, boolean whitelist) {
        updateSetting(ctx, NightModeWhitelistPolicy.BLACKLIST_KEY, pkg, !enabled);
        if (needsIgnoreListSync(ctx, pkg, special, whitelist)) {
            updateSetting(ctx, NightModeWhitelistPolicy.IGNORE_LIST_KEY, pkg, !enabled);
        }
    }

    private static void updateSetting(Context ctx, String key, String pkg, boolean present) {
        String original = Settings.Global.getString(ctx.getContentResolver(), key);
        String updated = NightModeWhitelistPolicy.update(original, pkg, present);
        if (!updated.equals(original)) {
            Settings.Global.putString(ctx.getContentResolver(), key, updated);
        }
    }

    /**
     * Native FlymeDarkModeInjectImpl.listenNightModeSwitch() skips registering a ContentObserver
     * for flyme_night_mode_black_list on system apps or packages without a launcher intent
     * (including com.android.shell, which hosts LSPosed's parasitic manager and is never injected
     * by Xposed modules), while unconditionally observing flyme_night_mode_dark_theme_pkg_list.
     * Packages explicitly kept visible by NightModeAppHooks.g() bypass d()'s ignore-list filter,
     * so mirroring their disabled state into flyme_night_mode_dark_theme_pkg_list triggers live
     * native onBlackListChanged() without hiding them from the settings list.
     */
    static boolean needsIgnoreListSync(Context ctx, String pkg, boolean specialEnabled, boolean whitelistEnabled) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (whitelistEnabled && HookSafety.isProtected(pkg)) return true;
        if (!specialEnabled) return false;
        for (String explicit : EXPLICIT_SPECIAL_PACKAGES) {
            if (explicit.equals(pkg)) return true;
        }
        if (pkg.startsWith("com.meizu.") || pkg.startsWith("com.flyme.")) return true;
        try {
            ApplicationInfo info = ctx.getPackageManager().getApplicationInfo(pkg, 0);
            return (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }
}
