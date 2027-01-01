package dev.rikumi.flymemod;

import android.app.Application;
import android.content.SharedPreferences;
import android.util.Log;
import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

public final class CameraSettingsBridge extends Application {
    static final String REMOTE_FILE = "camera_settings";
    private final Set<XposedService> services = new CopyOnWriteArraySet<>();
    private final Set<Runnable> serviceObservers = new CopyOnWriteArraySet<>();
    public java.util.List<XposedService> xposedServices() { return new java.util.ArrayList<>(services); }
    public void addServiceObserver(Runnable observer) { serviceObservers.add(observer); }
    public void removeServiceObserver(Runnable observer) { serviceObservers.remove(observer); }
    private void notifyServicesChanged() { serviceObservers.forEach(Runnable::run); }
    private SharedPreferences local;
    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (prefs, key) -> {
        if (key == null || HomeControlsTileSettings.KEY.equals(key)) HomeControlsTileSettings.sync(this);
        if (key == null
                || HomeControlsTileSettings.KEY.equals(key)
                || ModuleSettings.FIX_MEDIA_STARTUP.equals(key)
                || ModuleSettings.ANDROID_VERSION_KERNEL.equals(key)
                || ModuleSettings.STATUS_BATTERY_CAPACITY.equals(key)
                || ModuleSettings.EARPHONE_NOISE_CONTROL.equals(key)
                || ModuleSettings.HEYMELODY_NOISE_CONTROL.equals(key)
                || ModuleSettings.STATUS_BAR_LYRIC_AVOID.equals(key)
                || ModuleSettings.TICKER_LYRIC_AVOID.equals(key)
                || ModuleSettings.SYSTEM_ICON_PACK.equals(key)
                || ModuleSettings.DARK_SYSTEM_APP_BLACK_BACKGROUND.equals(key)
                || ModuleSettings.WIRELESS_DEBUG_THEME_FIX.equals(key)
                || ModuleSettings.FIX_ZYGOTE_RESTART_UNLOCK.equals(key)
                || ModuleSettings.FIX_ZYGOTE_RESTART_PASSWORD.equals(key)
                || ModuleSettings.FIX_THIRD_PARTY_FILE_MANAGER_DUPLICATES.equals(key)
                || ModuleSettings.FINGERPRINT_SUCCESS_HAPTIC.equals(key)
                || ModuleSettings.REMOVE_FINGERPRINT_ANIMATION.equals(key)
                || ModuleSettings.LOCK_CLOCK_FONT.equals(key)
                || ModuleSettings.LOCK_CLOCK_MONOSPACE.equals(key)
                || ModuleSettings.LOCK_CLOCK_SPACING_ENABLED.equals(key)
                || ModuleSettings.LOCK_CLOCK_SPACING.equals(key)
                || ModuleSettings.CLOCK_FONT_WEIGHT.equals(key)
                || ModuleSettings.LOCK_DATE_SINK_ENABLED.equals(key)
                || ModuleSettings.LOCK_DATE_SINK_DP.equals(key)
                || ModuleSettings.LOCK_DATE_TEXT_SIZE_ENABLED.equals(key)
                || ModuleSettings.LOCK_DATE_TEXT_SIZE_SP.equals(key)
                || ModuleSettings.LOCK_DATE_WEATHER.equals(key)
                || ModuleSettings.SETTINGS_HOME_FORCE_GOOGLE.equals(key)
                || ModuleSettings.PHOTO_PREVIEW_SYSTEM_ROTATION.equals(key)
                || ModuleSettings.BACK_GESTURE_REMOVE_SMART.equals(key)
                || ModuleSettings.BACK_GESTURE_WIDTH_ENABLED.equals(key)
                || ModuleSettings.BACK_GESTURE_WIDTH_DP.equals(key)
                || ModuleSettings.CAMERA_DISABLE_AUTO_NIGHT.equals(key)
                || ModuleSettings.CAMERA_NIGHT_EXPOSURE_ENABLED.equals(key)
                || ModuleSettings.CAMERA_NIGHT_EXPOSURE_MS.equals(key)
                || ModuleSettings.CAMERA_LIVE_PREROLL_ENABLED.equals(key)
                || ModuleSettings.CAMERA_LIVE_PREROLL_MS.equals(key)
                || ModuleSettings.CAMERA_KEEP_FILTER.equals(key)
                || ModuleSettings.CAMERA_FILTER_STRENGTH_ENABLED.equals(key)
                || ModuleSettings.CAMERA_CORNER_BOTTOM_LEFT.equals(key)
                || ModuleSettings.CAMERA_CORNER_BOTTOM_RIGHT.equals(key)
                || ModuleSettings.CAMERA_BEAUTY_BUTTON_MODE.equals(key)
                || ModuleSettings.CAMERA_HIDE_WATERMARK_TO_MENU.equals(key)
                || ModuleSettings.CAMERA_SHUTTER_SCALE_ENABLED.equals(key)
                || ModuleSettings.CAMERA_SHUTTER_SCALE_PERCENT.equals(key)
                || ModuleSettings.CAMERA_COLOR_SPACE_MODE.equals(key)
                || ModuleSettings.CAMERA_DISABLE_HDR_FUSION.equals(key)
                || ModuleSettings.CAMERA_DISABLE_RAW_MFNR.equals(key)
                || ModuleSettings.CAMERA_DISABLE_ACTION_SHOT.equals(key)
                || ModuleSettings.CAMERA_DISABLE_QCOM_MFNR.equals(key)
                || ModuleSettings.CAMERA_DISABLE_SUPER_ZOOM.equals(key)
                || ModuleSettings.CAMERA_NOISE_REDUCTION_MODE.equals(key)
                || ModuleSettings.CAMERA_EDGE_MODE.equals(key)
                || ModuleSettings.CAMERA_LTM_DARK_BOOST_ENABLED.equals(key)
                || ModuleSettings.CAMERA_LTM_DARK_BOOST.equals(key)
                || ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST_ENABLED.equals(key)
                || ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST.equals(key)
                || ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS_ENABLED.equals(key)
                || ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS.equals(key)
                || ModuleSettings.CAMERA_JPEG_QUALITY_ENABLED.equals(key)
                || ModuleSettings.CAMERA_JPEG_QUALITY.equals(key)
                || ModuleSettings.CAMERA_SHADOW_DESATURATE_ENABLED.equals(key)
                || ModuleSettings.CAMERA_SHADOW_DESATURATE.equals(key)
                || ModuleSettings.CAMERA_QCOM_SATURATION_ENABLED.equals(key)
                || ModuleSettings.CAMERA_QCOM_SATURATION.equals(key)
                || ModuleSettings.CAMERA_ZERO_SHUTTER_LAG.equals(key)
                || ModuleSettings.CAMERA_SPOT_METERING_OPTIMIZATION.equals(key)
                || ModuleSettings.LAUNCHER_EXTRA_ROW.equals(key)
                || ModuleSettings.APP_IMMERSIVE_NAVIGATION.equals(key)
                || ModuleSettings.APP_IMMERSIVE_NAVIGATION_PACKAGES.equals(key)
                || ModuleSettings.LANDSCAPE_GAME_PACKAGES.equals(key)
                || ModuleSettings.LANDSCAPE_GAME_ENABLED.equals(key)
                || (key != null && key.startsWith(ModuleSettings.LANDSCAPE_GAME_MODE_PREFIX))
                || ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED.equals(key)
                || ModuleSettings.SMALL_WINDOW_LIMIT.equals(key)
                || ModuleSettings.DARK_APP_WHITELIST_MODE.equals(key)
                || ModuleSettings.DARK_APP_SPECIAL_PACKAGES.equals(key)
                || ModuleSettings.HIDE_ROOT_ENV_APPS_ENABLED.equals(key)
                || ModuleSettings.HIDE_ROOT_ENV_APP_PACKAGES.equals(key)
                || ModuleSettings.COREPATCH_BYPASS_DOWNGRADE.equals(key)
                || ModuleSettings.COREPATCH_BYPASS_SIGNATURE.equals(key)
                || ModuleSettings.COREPATCH_DISABLE_VERIFICATION_AGENT.equals(key)
                || ModuleSettings.DISABLE_FLAG_SECURE.equals(key)
                || ModuleSettings.BLOCK_SCREENSHOT_EVENTS.equals(key)
                || ModuleSettings.HIDE_DEV_USB_DEBUG.equals(key)) publish();
    };

    @Override public void onCreate() {
        super.onCreate();
        FontFailureLog.initialize(this);
        SystemFontStore.INSTANCE.migrateChoices(this);
        local = ModuleSettings.preferences(this);
        if (!local.contains(ModuleSettings.CAMERA_BEAUTY_BUTTON_MODE)
                && local.getBoolean("camera_hide_beauty_to_menu", false)) {
            local.edit()
                    .putInt(ModuleSettings.CAMERA_BEAUTY_BUTTON_MODE, ModuleSettings.CAMERA_BEAUTY_BUTTON_MENU)
                    .remove("camera_hide_beauty_to_menu")
                    .apply();
        }
        local.registerOnSharedPreferenceChangeListener(changes);
        HomeControlsTileSettings.sync(this);
        SystemIconPackStore.get(this);
        new Thread(() -> SystemFontMounts.INSTANCE.resume(this), "FlymeMod-font-mount-resume").start();
        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override public void onServiceBind(XposedService service) {
                services.add(service);
                SystemFontStore.enqueueSync(CameraSettingsBridge.this, service);
                publish();
                notifyServicesChanged();
            }
            @Override public void onServiceDied(XposedService service) {
                services.remove(service);
                notifyServicesChanged();
            }
        });
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        SystemIconPackStore.get(this).rebuild();
    }

    void publishNow() {
        if (local == null) local = ModuleSettings.preferences(this);
        publish();
    }

    private void publish() {
        Set<String> gamePackages = new java.util.HashSet<>(local.getStringSet(
                ModuleSettings.LANDSCAPE_GAME_PACKAGES, java.util.Collections.emptySet()));
        if (!local.getBoolean(ModuleSettings.LANDSCAPE_GAME_ENABLED, false)) gamePackages.clear();
        String gameModes = gamePackages.stream().sorted().map(pkg -> pkg + "=" + local.getInt(
                ModuleSettings.LANDSCAPE_GAME_MODE_PREFIX + pkg, 0)).collect(java.util.stream.Collectors.joining("\n"));

        Map<String, Object> desired = new HashMap<>();
        desired.put(HomeControlsTileSettings.KEY, true);
        desired.put(ModuleSettings.FIX_MEDIA_STARTUP, local.getBoolean(ModuleSettings.FIX_MEDIA_STARTUP, false));
        desired.put(ModuleSettings.LAUNCHER_EXTRA_ROW, local.getBoolean(ModuleSettings.LAUNCHER_EXTRA_ROW, false));
        desired.put(ModuleSettings.HEYMELODY_NOISE_CONTROL, local.getBoolean(ModuleSettings.HEYMELODY_NOISE_CONTROL, false));
        desired.put(ModuleSettings.EARPHONE_NOISE_CONTROL, local.getBoolean(ModuleSettings.EARPHONE_NOISE_CONTROL, false));
        desired.put(ModuleSettings.TICKER_LYRIC_AVOID, local.getBoolean(ModuleSettings.TICKER_LYRIC_AVOID, false));
        desired.put(ModuleSettings.STATUS_BAR_LYRIC_AVOID, local.getBoolean(ModuleSettings.STATUS_BAR_LYRIC_AVOID, false));
        desired.put(ModuleSettings.SYSTEM_ICON_PACK, local.getBoolean(ModuleSettings.SYSTEM_ICON_PACK, false));
        desired.put(ModuleSettings.DARK_SYSTEM_APP_BLACK_BACKGROUND, local.getBoolean(ModuleSettings.DARK_SYSTEM_APP_BLACK_BACKGROUND, false));
        desired.put(ModuleSettings.WIRELESS_DEBUG_THEME_FIX, local.getBoolean(ModuleSettings.WIRELESS_DEBUG_THEME_FIX, false));
        desired.put(ModuleSettings.FIX_ZYGOTE_RESTART_UNLOCK, local.getBoolean(ModuleSettings.FIX_ZYGOTE_RESTART_UNLOCK, false));
        desired.put(ModuleSettings.FIX_ZYGOTE_RESTART_PASSWORD, local.getBoolean(ModuleSettings.FIX_ZYGOTE_RESTART_PASSWORD, false));
        desired.put(ModuleSettings.FIX_THIRD_PARTY_FILE_MANAGER_DUPLICATES, local.getBoolean(ModuleSettings.FIX_THIRD_PARTY_FILE_MANAGER_DUPLICATES, false));
        boolean hideRootEnvEnabled = local.getBoolean(ModuleSettings.HIDE_ROOT_ENV_APPS_ENABLED, false);
        desired.put(ModuleSettings.HIDE_ROOT_ENV_APPS_ENABLED, hideRootEnvEnabled);
        Set<String> rootEnvPackages = hideRootEnvEnabled
                ? new java.util.TreeSet<>(local.getStringSet(ModuleSettings.HIDE_ROOT_ENV_APP_PACKAGES, java.util.Collections.emptySet()))
                : java.util.Collections.emptySet();
        desired.put(ModuleSettings.HIDE_ROOT_ENV_APP_PACKAGES, String.join("\n", rootEnvPackages));
        desired.put(ModuleSettings.COREPATCH_BYPASS_DOWNGRADE, local.getBoolean(ModuleSettings.COREPATCH_BYPASS_DOWNGRADE, false));
        desired.put(ModuleSettings.COREPATCH_BYPASS_SIGNATURE, local.getBoolean(ModuleSettings.COREPATCH_BYPASS_SIGNATURE, false));
        desired.put(ModuleSettings.COREPATCH_DISABLE_VERIFICATION_AGENT, local.getBoolean(ModuleSettings.COREPATCH_DISABLE_VERIFICATION_AGENT, false));
        desired.put(ModuleSettings.DISABLE_FLAG_SECURE, local.getBoolean(ModuleSettings.DISABLE_FLAG_SECURE, false));
        desired.put(ModuleSettings.BLOCK_SCREENSHOT_EVENTS, local.getBoolean(ModuleSettings.BLOCK_SCREENSHOT_EVENTS, false));
        desired.put(ModuleSettings.HIDE_DEV_USB_DEBUG, local.getBoolean(ModuleSettings.HIDE_DEV_USB_DEBUG, false));
        desired.put(ModuleSettings.FINGERPRINT_SUCCESS_HAPTIC, local.getBoolean(ModuleSettings.FINGERPRINT_SUCCESS_HAPTIC, false));
        desired.put(ModuleSettings.REMOVE_FINGERPRINT_ANIMATION, local.getBoolean(ModuleSettings.REMOVE_FINGERPRINT_ANIMATION, false));
        desired.put(ModuleSettings.LOCK_CLOCK_FONT, local.getInt(ModuleSettings.LOCK_CLOCK_FONT, 0));
        desired.put(ModuleSettings.LOCK_CLOCK_MONOSPACE, local.getBoolean(ModuleSettings.LOCK_CLOCK_MONOSPACE, false));
        desired.put(ModuleSettings.LOCK_CLOCK_SPACING_ENABLED, local.getBoolean(ModuleSettings.LOCK_CLOCK_SPACING_ENABLED, false));
        desired.put(ModuleSettings.LOCK_CLOCK_SPACING, local.getInt(ModuleSettings.LOCK_CLOCK_SPACING, 0));
        desired.put(ModuleSettings.CLOCK_FONT_WEIGHT, local.getInt(ModuleSettings.CLOCK_FONT_WEIGHT, 0));
        desired.put(ModuleSettings.LOCK_DATE_SINK_ENABLED, local.getBoolean(ModuleSettings.LOCK_DATE_SINK_ENABLED, false));
        desired.put(ModuleSettings.LOCK_DATE_SINK_DP, local.getInt(ModuleSettings.LOCK_DATE_SINK_DP, ModuleSettings.LOCK_DATE_SINK_DEFAULT));
        desired.put(ModuleSettings.LOCK_DATE_TEXT_SIZE_ENABLED, local.getBoolean(ModuleSettings.LOCK_DATE_TEXT_SIZE_ENABLED, false));
        desired.put(ModuleSettings.LOCK_DATE_TEXT_SIZE_SP, local.getInt(ModuleSettings.LOCK_DATE_TEXT_SIZE_SP, ModuleSettings.LOCK_DATE_TEXT_SIZE_DEFAULT));
        desired.put(ModuleSettings.LOCK_DATE_WEATHER, local.getBoolean(ModuleSettings.LOCK_DATE_WEATHER, false));
        desired.put(ModuleSettings.ANDROID_VERSION_KERNEL, local.getBoolean(ModuleSettings.ANDROID_VERSION_KERNEL, false));
        desired.put(ModuleSettings.STATUS_BATTERY_CAPACITY, local.getBoolean(ModuleSettings.STATUS_BATTERY_CAPACITY, false));
        desired.put(ModuleSettings.SETTINGS_HOME_FORCE_GOOGLE, local.getBoolean(ModuleSettings.SETTINGS_HOME_FORCE_GOOGLE, false));
        desired.put(ModuleSettings.BACK_GESTURE_REMOVE_SMART, local.getBoolean(ModuleSettings.BACK_GESTURE_REMOVE_SMART, false));
        desired.put(ModuleSettings.BACK_GESTURE_WIDTH_ENABLED, local.getBoolean(ModuleSettings.BACK_GESTURE_WIDTH_ENABLED, false));
        desired.put(ModuleSettings.BACK_GESTURE_WIDTH_DP, local.getInt(ModuleSettings.BACK_GESTURE_WIDTH_DP, ModuleSettings.BACK_GESTURE_WIDTH_DEFAULT));
        desired.put(ModuleSettings.PHOTO_PREVIEW_SYSTEM_ROTATION, local.getBoolean(ModuleSettings.PHOTO_PREVIEW_SYSTEM_ROTATION, false));
        desired.put(ModuleSettings.CAMERA_DISABLE_AUTO_NIGHT, local.getBoolean(ModuleSettings.CAMERA_DISABLE_AUTO_NIGHT, false));
        desired.put(ModuleSettings.CAMERA_NIGHT_EXPOSURE_ENABLED, local.getBoolean(ModuleSettings.CAMERA_NIGHT_EXPOSURE_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_NIGHT_EXPOSURE_MS, local.getInt(ModuleSettings.CAMERA_NIGHT_EXPOSURE_MS, ModuleSettings.CAMERA_NIGHT_EXPOSURE_DEFAULT));
        desired.put(ModuleSettings.CAMERA_LIVE_PREROLL_ENABLED, local.getBoolean(ModuleSettings.CAMERA_LIVE_PREROLL_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_LIVE_PREROLL_MS, local.getInt(ModuleSettings.CAMERA_LIVE_PREROLL_MS, ModuleSettings.CAMERA_LIVE_PREROLL_DEFAULT));
        desired.put(ModuleSettings.CAMERA_KEEP_FILTER, local.getBoolean(ModuleSettings.CAMERA_KEEP_FILTER, false));
        desired.put(ModuleSettings.CAMERA_FILTER_STRENGTH_ENABLED, local.getBoolean(ModuleSettings.CAMERA_FILTER_STRENGTH_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_CORNER_BOTTOM_LEFT, local.getInt(ModuleSettings.CAMERA_CORNER_BOTTOM_LEFT, ModuleSettings.CAMERA_CORNER_LEFT_NONE));
        desired.put(ModuleSettings.CAMERA_CORNER_BOTTOM_RIGHT, local.getInt(ModuleSettings.CAMERA_CORNER_BOTTOM_RIGHT, ModuleSettings.CAMERA_CORNER_RIGHT_NONE));
        desired.put(ModuleSettings.CAMERA_BEAUTY_BUTTON_MODE, local.getInt(ModuleSettings.CAMERA_BEAUTY_BUTTON_MODE, ModuleSettings.CAMERA_BEAUTY_BUTTON_DEFAULT));
        desired.put(ModuleSettings.CAMERA_HIDE_WATERMARK_TO_MENU, local.getBoolean(ModuleSettings.CAMERA_HIDE_WATERMARK_TO_MENU, false));
        desired.put(ModuleSettings.CAMERA_SHUTTER_SCALE_ENABLED, local.getBoolean(ModuleSettings.CAMERA_SHUTTER_SCALE_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_SHUTTER_SCALE_PERCENT, local.getInt(ModuleSettings.CAMERA_SHUTTER_SCALE_PERCENT, ModuleSettings.CAMERA_SHUTTER_SCALE_DEFAULT));
        desired.put(ModuleSettings.CAMERA_COLOR_SPACE_MODE, local.getInt(ModuleSettings.CAMERA_COLOR_SPACE_MODE, ModuleSettings.CAMERA_COLOR_SPACE_DEFAULT));
        desired.put(ModuleSettings.CAMERA_DISABLE_HDR_FUSION, local.getBoolean(ModuleSettings.CAMERA_DISABLE_HDR_FUSION, false));
        desired.put(ModuleSettings.CAMERA_DISABLE_RAW_MFNR, local.getBoolean(ModuleSettings.CAMERA_DISABLE_RAW_MFNR, false));
        desired.put(ModuleSettings.CAMERA_DISABLE_ACTION_SHOT, local.getBoolean(ModuleSettings.CAMERA_DISABLE_ACTION_SHOT, false));
        desired.put(ModuleSettings.CAMERA_DISABLE_QCOM_MFNR, local.getBoolean(ModuleSettings.CAMERA_DISABLE_QCOM_MFNR, false));
        desired.put(ModuleSettings.CAMERA_DISABLE_SUPER_ZOOM, local.getBoolean(ModuleSettings.CAMERA_DISABLE_SUPER_ZOOM, false));
        desired.put(ModuleSettings.CAMERA_NOISE_REDUCTION_MODE, local.getInt(ModuleSettings.CAMERA_NOISE_REDUCTION_MODE, ModuleSettings.CAMERA_MODE_DEFAULT));
        desired.put(ModuleSettings.CAMERA_EDGE_MODE, local.getInt(ModuleSettings.CAMERA_EDGE_MODE, ModuleSettings.CAMERA_MODE_DEFAULT));
        desired.put(ModuleSettings.CAMERA_LTM_DARK_BOOST_ENABLED, local.getBoolean(ModuleSettings.CAMERA_LTM_DARK_BOOST_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_LTM_DARK_BOOST, local.getInt(ModuleSettings.CAMERA_LTM_DARK_BOOST, ModuleSettings.CAMERA_LTM_DARK_BOOST_DEFAULT));
        desired.put(ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST_ENABLED, local.getBoolean(ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST, local.getInt(ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST, ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST_DEFAULT));
        desired.put(ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS_ENABLED, local.getBoolean(ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS, local.getInt(ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS, ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS_DEFAULT));
        desired.put(ModuleSettings.CAMERA_JPEG_QUALITY_ENABLED, local.getBoolean(ModuleSettings.CAMERA_JPEG_QUALITY_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_JPEG_QUALITY, local.getInt(ModuleSettings.CAMERA_JPEG_QUALITY, ModuleSettings.CAMERA_JPEG_QUALITY_DEFAULT));
        desired.put(ModuleSettings.CAMERA_SHADOW_DESATURATE_ENABLED, local.getBoolean(ModuleSettings.CAMERA_SHADOW_DESATURATE_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_SHADOW_DESATURATE, local.getInt(ModuleSettings.CAMERA_SHADOW_DESATURATE, ModuleSettings.CAMERA_SHADOW_DESATURATE_DEFAULT));
        desired.put(ModuleSettings.CAMERA_QCOM_SATURATION_ENABLED, local.getBoolean(ModuleSettings.CAMERA_QCOM_SATURATION_ENABLED, false));
        desired.put(ModuleSettings.CAMERA_QCOM_SATURATION, local.getInt(ModuleSettings.CAMERA_QCOM_SATURATION, ModuleSettings.CAMERA_QCOM_SATURATION_DEFAULT));
        desired.put(ModuleSettings.CAMERA_ZERO_SHUTTER_LAG, local.getBoolean(ModuleSettings.CAMERA_ZERO_SHUTTER_LAG, false));
        desired.put(ModuleSettings.CAMERA_SPOT_METERING_OPTIMIZATION, local.getBoolean(ModuleSettings.CAMERA_SPOT_METERING_OPTIMIZATION, false));
        desired.put(ModuleSettings.APP_IMMERSIVE_NAVIGATION, local.getBoolean(ModuleSettings.APP_IMMERSIVE_NAVIGATION, false));
        desired.put(ModuleSettings.APP_IMMERSIVE_NAVIGATION_PACKAGES, ModuleSettings.navigationApplications(local));
        desired.put(ModuleSettings.LANDSCAPE_GAME_MODES, gameModes);
        desired.put(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED, local.getBoolean(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED, false));
        desired.put(ModuleSettings.SMALL_WINDOW_LIMIT, local.getInt(ModuleSettings.SMALL_WINDOW_LIMIT, ModuleSettings.SMALL_WINDOW_LIMIT_DEFAULT));
        desired.put(ModuleSettings.DARK_APP_WHITELIST_MODE, local.getBoolean(ModuleSettings.DARK_APP_WHITELIST_MODE, false));
        desired.put(ModuleSettings.DARK_APP_SPECIAL_PACKAGES, local.getBoolean(ModuleSettings.DARK_APP_SPECIAL_PACKAGES, false));

        String[] legacyKeys = {
                "auto_brightness_offset_enabled",
                "auto_brightness_offset",
                "camera_disable_color_enhancement",
                "camera_hide_beauty_to_menu",
                "camera_filter_strength",
                "camera_native_qcom_pipeline",
                "camera_disable_super_portrait",
                "camera_disable_ai_moon",
                "camera_disable_depurple",
                "camera_disable_face_undistort"
        };

        for (XposedService service : services) {
            try {
                SharedPreferences remote = service.getRemotePreferences(REMOTE_FILE);
                Map<String, ?> existing = remote.getAll();
                SharedPreferences.Editor editor = remote.edit();
                boolean dirty = false;

                for (String legacyKey : legacyKeys) {
                    if (existing.containsKey(legacyKey)) {
                        editor.remove(legacyKey);
                        dirty = true;
                    }
                }
                for (Map.Entry<String, Object> entry : desired.entrySet()) {
                    String k = entry.getKey();
                    Object v = entry.getValue();
                    if (existing.containsKey(k) && Objects.equals(existing.get(k), v)) {
                        continue;
                    }
                    dirty = true;
                    if (v instanceof Boolean) {
                        editor.putBoolean(k, (Boolean) v);
                    } else if (v instanceof Integer) {
                        editor.putInt(k, (Integer) v);
                    } else if (v instanceof String) {
                        editor.putString(k, (String) v);
                    } else if (v instanceof Set<?>) {
                        @SuppressWarnings("unchecked")
                        Set<String> setVal = (Set<String>) v;
                        editor.putStringSet(k, setVal);
                    }
                }
                if (dirty) {
                    editor.commit();
                }
            } catch (RuntimeException error) {
                Log.e("FlymeMod", "Cannot publish camera settings", error);
            }
        }
    }
}
