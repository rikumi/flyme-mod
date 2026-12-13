package dev.rikumi.flymemod;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

public final class HomeControlsTileSettings {
    public static final String KEY = "module_home_controls_tile_enabled";
    public static final String SERVICE = "dev.rikumi.flymemod.HomeControlsTileService";

    public static boolean enabled(Context context) {
        return true;
    }

    public static void sync(Context context) {
        PackageManager pm = context.getPackageManager();
        ComponentName service = new ComponentName(context.getPackageName(), SERVICE);
        int current = pm.getComponentEnabledSetting(service);
        if (current != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            pm.setComponentEnabledSetting(service, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
        }
    }
}
