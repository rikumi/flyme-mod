package dev.rikumi.flymemod;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class FullyHiddenApps {
    public static final String ENABLED = "fully_hidden_apps_enabled";
    public static final String COMPONENTS = "fully_hidden_app_components";
    public static final String GBOARD_COMPONENT =
            "com.google.android.inputmethod.latin/com.google.android.libraries.inputmethod.launcher.LauncherActivity";

    private static final String[] DEFAULT_COMPONENTS = {
            GBOARD_COMPONENT,
    };

    private FullyHiddenApps() {}

    @SuppressWarnings("deprecation")
    public static List<ResolveInfo> queryActivities(Context context) {
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        return context.getPackageManager().queryIntentActivities(intent,
                PackageManager.GET_META_DATA | PackageManager.MATCH_DIRECT_BOOT_AWARE
                        | PackageManager.MATCH_DIRECT_BOOT_UNAWARE);
    }

    public static Set<String> installedDefaults(Context context) {
        Set<String> installed = new HashSet<>();
        for (ResolveInfo info : queryActivities(context)) {
            if (info.activityInfo == null) continue;
            installed.add(new ComponentName(info.activityInfo.packageName, info.activityInfo.name)
                    .flattenToString());
        }
        Set<String> defaults = new HashSet<>();
        for (String component : DEFAULT_COMPONENTS) {
            if (installed.contains(component)) defaults.add(component);
        }
        return defaults;
    }

    public static boolean addDefaultComponents(Context context, SharedPreferences prefs) {
        Set<String> defaults = installedDefaults(context);
        if (defaults.isEmpty()) return false;
        Set<String> current = new HashSet<>(prefs.getStringSet(COMPONENTS, Collections.emptySet()));
        boolean changed = false;
        for (String component : defaults) {
            changed = current.add(component) || changed;
        }
        if (changed) {
            prefs.edit().putStringSet(COMPONENTS, current).commit();
        }
        return changed;
    }

    public static Set<String> ensureInitialized(Context context, SharedPreferences prefs) {
        if (prefs.contains(COMPONENTS)) {
            return new HashSet<>(prefs.getStringSet(COMPONENTS, Collections.emptySet()));
        }
        Set<String> defaults = installedDefaults(context);
        if (!defaults.isEmpty()) {
            prefs.edit().putStringSet(COMPONENTS, defaults).commit();
        }
        return defaults;
    }
}
