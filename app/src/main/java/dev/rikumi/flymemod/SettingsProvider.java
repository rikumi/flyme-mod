package dev.rikumi.flymemod;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Process;

public final class SettingsProvider extends ContentProvider {
    private static final String[] QUERY_PACKAGES = {
            "com.android.systemui", "com.meizu.flyme.launcher", "com.android.launcher3",
            "com.android.settings", "com.meizu.mstore", "com.stepos.appstore",
            "com.meizu.flyme.weather", "com.stepos.weather", "com.android.packageinstaller",
            "com.meizu.media.camera", "com.stepos.media.camera",
            "com.flyme.systemuieditor", "com.stepos.systemuieditor"
    };
    private static volatile String cachedWeatherTemp;
    private static volatile int cachedWeatherGlyph = LockscreenWeatherSupport.WeatherGlyphDrawable.SUN;
    private final ChargingInputReader chargingInputReader = new ChargingInputReader();
    private final java.util.concurrent.ConcurrentHashMap<Integer, Boolean> allowedQueryUids =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile int cachedSystemUiUid = -1;
    private volatile int cachedLauncherUid = -1;
    @Override public boolean onCreate() { return true; }

    private boolean isPackageUid(int uid, String pkg, boolean isSystemUi) {
        if (uid == Process.myUid()) return true;
        int cached = isSystemUi ? cachedSystemUiUid : cachedLauncherUid;
        if (cached == uid) return true;
        try {
            int resolved = getContext().getPackageManager().getPackageUid(pkg, 0);
            if (isSystemUi) cachedSystemUiUid = resolved; else cachedLauncherUid = resolved;
            return uid == resolved;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }

    private boolean isQueryAllowed(int uid) {
        if (uid == Process.myUid()) return true;
        Boolean cached = allowedQueryUids.get(uid);
        if (cached != null) return cached;
        boolean allowed = false;
        android.content.pm.PackageManager pm = getContext().getPackageManager();
        for (String pkg : QUERY_PACKAGES) {
            try {
                if (uid == pm.getPackageUid(pkg, 0)) {
                    allowed = true;
                    break;
                }
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
                // An absent launcher must not prevent SystemUI reading settings.
            }
        }
        if (allowed) allowedQueryUids.put(uid, Boolean.TRUE);
        return allowed;
    }

    @Override public android.os.Bundle call(String method, String arg, android.os.Bundle extras) {
        if (LockscreenWeatherSupport.METHOD_PUT_WEATHER.equals(method)) {
            if (!isPackageUid(Binder.getCallingUid(), "com.android.systemui", true))
                throw new SecurityException("Only SystemUI may publish lockscreen weather");
            if (extras != null) {
                String temp = extras.getString(LockscreenWeatherSupport.KEY_TEMP);
                if (temp != null && !temp.isEmpty()) {
                    cachedWeatherTemp = temp;
                    cachedWeatherGlyph = extras.getInt(LockscreenWeatherSupport.KEY_GLYPH,
                            LockscreenWeatherSupport.WeatherGlyphDrawable.SUN);
                }
            }
            return new android.os.Bundle();
        }
        if (LockscreenWeatherSupport.METHOD_GET_WEATHER.equals(method)) {
            if (!isQueryAllowed(Binder.getCallingUid()))
                throw new SecurityException("Only supported system apps may read lockscreen weather");
            android.os.Bundle result = new android.os.Bundle();
            String temp = cachedWeatherTemp;
            if (temp != null && !temp.isEmpty()) {
                result.putString(LockscreenWeatherSupport.KEY_TEMP, temp);
                result.putInt(LockscreenWeatherSupport.KEY_GLYPH, cachedWeatherGlyph);
            }
            return result;
        }
        if (ChargingInfo.METHOD.equals(method)) {
            if (!isPackageUid(Binder.getCallingUid(), "com.android.systemui", true))
                throw new SecurityException("Only SystemUI may read charging input");
            android.os.Bundle result = new android.os.Bundle();
            int mode = ModuleSettings.preferences(getContext()).getInt(ModuleSettings.STATUS_BAR_CHARGING_INFO, ModuleSettings.STATUS_BAR_CHARGING_INFO_DEFAULT);
            if (ChargingInfo.enabled(mode)) {
                long identity = Binder.clearCallingIdentity();
                try {
                    String raw = chargingInputReader.read(mode == ChargingInfo.POWER_PROTOCOL);
                    if (mode == ChargingInfo.POWER_PROTOCOL) result.putString("protocol", chargingInputReader.protocol());
                    result.putString("sample_micro", raw);
                    result.putString("sample", ChargingInfo.legacySample(raw));
                    result.putString("status", chargingInputReader.status());
                }
                finally { Binder.restoreCallingIdentity(identity); }
            }
            return result;
        }
        boolean getLegacyHidden = "get_legacy_hidden_launcher_applications".equals(method);
        boolean completeMigration = "complete_hidden_apps_migration".equals(method);
        boolean getHidden = "get_hidden_launcher_applications".equals(method);
        boolean addHidden = "add_hidden_launcher_applications".equals(method);
        boolean reorderHidden = "reorder_hidden_launcher_applications".equals(method);
        boolean unhide = "unhide_launcher_application".equals(method);
        boolean hideMenu = "hide_launcher_application".equals(method);
        if (!getLegacyHidden && !completeMigration && !getHidden && !addHidden && !reorderHidden && !unhide && !hideMenu) {
            return super.call(method, arg, extras);
        }
        if (!isPackageUid(Binder.getCallingUid(), "com.meizu.flyme.launcher", false)
                && !isPackageUid(Binder.getCallingUid(), "com.android.launcher3", false))
            throw new SecurityException("Only the launcher may manage hidden applications");
        SharedPreferences prefs = ModuleSettings.preferences(getContext());
        if (getLegacyHidden) {
            android.os.Bundle result = new android.os.Bundle();
            boolean pending = ModuleSettings.hasPendingLegacyHiddenAppsMigration(prefs);
            result.putBoolean("hasPending", pending);
            result.putStringArrayList("packages", new java.util.ArrayList<>(
                    pending ? ModuleSettings.legacyHiddenAppsOrdered(prefs) : java.util.Collections.emptyList()));
            return result;
        }
        if (completeMigration) {
            if (!prefs.edit()
                    .putBoolean(ModuleSettings.HIDDEN_LAUNCHER_APPS_MIGRATED_TO_PRIVACY, true)
                    .putBoolean(ModuleSettings.HIDDEN_LAUNCHER_APPS_ENABLED, false)
                    .remove(ModuleSettings.HIDDEN_LAUNCHER_APPS)
                    .remove(ModuleSettings.HIDDEN_LAUNCHER_APP_ORDER)
                    .commit()) {
                throw new IllegalStateException("完成隐藏应用迁移失败");
            }
            getContext().getContentResolver().notifyChange(ModuleSettings.URI, null);
            android.os.Bundle result = new android.os.Bundle();
            result.putBoolean("success", true);
            return result;
        }
        if (getHidden) {
            android.os.Bundle result = new android.os.Bundle();
            result.putStringArrayList("packages", new java.util.ArrayList<>(ModuleSettings.legacyHiddenAppsOrdered(prefs)));
            return result;
        }
        java.util.Set<String> packages = new java.util.HashSet<>(
                ModuleSettings.hasPendingLegacyHiddenAppsMigration(prefs)
                        ? prefs.getStringSet(ModuleSettings.HIDDEN_LAUNCHER_APPS, java.util.Collections.emptySet())
                        : java.util.Collections.emptySet());
        if (reorderHidden) {
            java.util.ArrayList<String> requested = extras == null ? null : extras.getStringArrayList("packages");
            if (requested == null) throw new IllegalArgumentException("Missing packages");
            java.util.List<String> ordered = HiddenAppOrder.reconcile(packages, String.join("\n", requested));
            if (!prefs.edit()
                    .putString(ModuleSettings.HIDDEN_LAUNCHER_APP_ORDER, String.join("\n", ordered))
                    .commit())
                throw new IllegalStateException("保存隐藏应用排序失败");
            android.os.Bundle result = new android.os.Bundle();
            result.putBoolean("success", true);
            result.putStringArrayList("packages", new java.util.ArrayList<>(ordered));
            return result;
        }
        if (hideMenu) {
            if (arg == null || !arg.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+"))
                throw new IllegalArgumentException("Invalid package name");
            if (!prefs.getBoolean(ModuleSettings.LAUNCHER_HIDE_APP_MENU, false))
                throw new IllegalStateException("允许长按隐藏应用未开启");
            packages.add(arg);
        } else if (addHidden) {
            java.util.ArrayList<String> added = extras == null ? null : extras.getStringArrayList("packages");
            if (added == null) throw new IllegalArgumentException("Missing packages");
            for (String pkg : added) {
                if (pkg == null || !pkg.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+"))
                    throw new IllegalArgumentException("Invalid package name");
                packages.add(pkg);
            }
        } else {
            if (arg == null || !arg.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+"))
                throw new IllegalArgumentException("Invalid package name");
            packages.remove(arg);
        }
        java.util.List<String> ordered = HiddenAppOrder.reconcile(
                packages, prefs.getString(ModuleSettings.HIDDEN_LAUNCHER_APP_ORDER, ""));
        if (!prefs.edit().putStringSet(ModuleSettings.HIDDEN_LAUNCHER_APPS, packages)
                .putString(ModuleSettings.HIDDEN_LAUNCHER_APP_ORDER, String.join("\n", ordered))
                .putBoolean(ModuleSettings.HIDDEN_LAUNCHER_APPS_ENABLED, !packages.isEmpty()).commit())
            throw new IllegalStateException("保存隐藏应用失败");
        getContext().getContentResolver().notifyChange(ModuleSettings.URI, null);
        android.os.Bundle result = new android.os.Bundle();
        result.putBoolean("success", true);
        result.putStringArrayList("packages", new java.util.ArrayList<>(ordered));
        return result;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        if (!isQueryAllowed(Binder.getCallingUid())) {
            throw new SecurityException("Only supported system apps may read module settings");
        }
        if (!ModuleSettings.URI.equals(uri)) throw new IllegalArgumentException("Unknown URI");
        SharedPreferences prefs = ModuleSettings.preferences(getContext());
        java.util.List<String> columns = new java.util.ArrayList<>(java.util.Arrays.asList(new String[]{ModuleSettings.SCALE, ModuleSettings.LIGHT,
                ModuleSettings.DARKEN, ModuleSettings.WHITE_ACTIVE, ModuleSettings.NETWORK_DARK_SPINNER, ModuleSettings.HEADS_UP_WIDTH,
                ModuleSettings.BLUR_ENABLED, ModuleSettings.BLUR_RADIUS, ModuleSettings.WALLPAPER_STARTUP_FIX,
                ModuleSettings.HIDE_GBOARD, ModuleSettings.RECENTS_SWIPE_UP_KILL, ModuleSettings.RECENTS_HIDE_NOT_RUNNING, ModuleSettings.STACKED_RECENTS, ModuleSettings.FOLDER_PAGING, ModuleSettings.FOLDER_CENTER, ModuleSettings.FOLDER_RESTORE_COLOR, ModuleSettings.FOLDER_RADIUS_ENABLED, ModuleSettings.FOLDER_RADIUS,
                ModuleSettings.ORIGINAL_NOTIFICATION_ICONS, ModuleSettings.MONOCHROME_NOTIFICATION_ACTIONS,
                ModuleSettings.MERGE_DUAL_SIGNAL, ModuleSettings.SEPARATE_NETWORK_TYPE, ModuleSettings.HIDE_DISABLED_APPS, ModuleSettings.HIDE_LUNAR, ModuleSettings.BLOCK_STORE_SPLASH, ModuleSettings.BLOCK_WEATHER_RECOMMENDATIONS, ModuleSettings.SLIDER_ACTIVE_CORNERS, ModuleSettings.STORE_HIDE_FEATURED, ModuleSettings.STORE_HIDE_GAMES, ModuleSettings.STORE_HIDE_POPULAR, ModuleSettings.STORE_HIDE_COMMUNITY, ModuleSettings.STORE_HIDE_DAILY, ModuleSettings.BLOCK_WEATHER_ADS, ModuleSettings.WEATHER_DARK_BACKGROUND, ModuleSettings.STORE_HIDE_SEARCH_HOT, ModuleSettings.STORE_EMPTY_APPLICATION_PAGE, ModuleSettings.INSTALLER_SKIP_WARNINGS, ModuleSettings.STORE_DETAIL_HIDE_SAME_MODEL, ModuleSettings.STORE_DETAIL_HIDE_TOPICS, ModuleSettings.STORE_HIDE_SEARCH_RECOMMENDATIONS, ModuleSettings.STORE_DETAIL_HIDE_REVIEWS, ModuleSettings.COMBINED_PULL_ANIMATION, ModuleSettings.LIMIT_AOD_MOVEMENT, ModuleSettings.COMBINED_COLLAPSE_FIX, ModuleSettings.VOLUME_FIRST_FOUR, ModuleSettings.RESTORE_COLLAPSED_CARD_HEIGHT, ModuleSettings.QS_TRANSLATION_ORIGIN, ModuleSettings.COMBINED_EMPTY_SHADE_KEEP_OPEN, ModuleSettings.COMBINED_FILTER_SETTINGS, ModuleSettings.HOME_ICON_MINIMUM_SIZE, ModuleSettings.HOME_ICON_MINIMUM_SIZE_SCALE}));
        columns.add(ModuleSettings.WIFI_ACTIVITY);
        columns.add(ModuleSettings.WIFI_VERSION);
        columns.add(ModuleSettings.STATUS_BAR_ICON_STYLE);
        columns.add(ModuleSettings.NETWORK_ICON_ORDER);
        columns.add(ModuleSettings.COMBINED_COLLAPSED_TILE_ROW);
        columns.add(ModuleSettings.SECONDARY_EXPANSION_FIX);
        columns.add(ModuleSettings.ADD_PANEL_NAMES);
        for (String[] folder : ModuleSettings.MEDIA_FOLDERS) columns.add(folder[1]);
        columns.addAll(java.util.Arrays.asList(ModuleSettings.HIDE_STATUS_ICON_KEYS));
        columns.add(ModuleSettings.LOCK_CLOCK_FONT);
        columns.add(ModuleSettings.AOD_CLOCK_FONT);
        columns.add(ModuleSettings.STATUS_BAR_CLOCK_FONT);
        columns.add(ModuleSettings.STATUS_BAR_LYRIC_AVOID);
        columns.add(ModuleSettings.HIDE_STATUS_BAR_LYRIC_ICON);
        columns.add(ModuleSettings.TICKER_LYRIC_AVOID);
        columns.add(ModuleSettings.TICKER_DISPLAY_MODE);
        columns.add(ModuleSettings.TICKER_LEFT_OF_CUTOUT);
        columns.add(ModuleSettings.STATUS_BAR_CHARGING_INFO);
        columns.add(ModuleSettings.CONTROL_CENTER_CLOCK_FONT);
        columns.add(ModuleSettings.LOCK_CLOCK_MONOSPACE);
        columns.add(ModuleSettings.AOD_CLOCK_MONOSPACE);
        columns.add(ModuleSettings.STATUS_BAR_CLOCK_MONOSPACE);
        columns.add(ModuleSettings.CONTROL_CENTER_CLOCK_MONOSPACE);
        columns.add(ModuleSettings.STATUS_BAR_CLOCK_WEIGHT);
        columns.add(ModuleSettings.CONTROL_CENTER_CLOCK_WEIGHT);
        columns.add(ModuleSettings.CONTROL_CENTER_SINGLE_LINE);
        columns.add(ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE);
        columns.add(ModuleSettings.CONTROL_CENTER_CLOCK_DATE_UP);
        columns.add(ModuleSettings.CLOCK_FONT_WEIGHT);
        columns.add(ModuleSettings.LOCK_CLOCK_SPACING);
        columns.add(ModuleSettings.AOD_CLOCK_SPACING);
        columns.add(ModuleSettings.STATUS_BAR_CLOCK_SPACING);
        columns.add(ModuleSettings.CONTROL_CENTER_CLOCK_SPACING);
        columns.add(ModuleSettings.LOCK_CLOCK_SPACING_ENABLED);
        columns.add(ModuleSettings.AOD_CLOCK_SPACING_ENABLED);
        columns.add(ModuleSettings.STATUS_BAR_CLOCK_SPACING_ENABLED);
        columns.add(ModuleSettings.CONTROL_CENTER_CLOCK_SPACING_ENABLED);
        columns.add(ModuleSettings.HIDDEN_LAUNCHER_APPS);
        columns.add(ModuleSettings.CONTROL_CENTER_CLOCK_DATE_UP_DISTANCE);
        columns.add(ModuleSettings.SPLIT_NETWORK_CARD);
        columns.add(ModuleSettings.WHITE_ACTIVE_OPACITY);
        columns.add(ModuleSettings.CIRCLE_SMALL_TILES);
        columns.add(ModuleSettings.OUTSIDE_SMALL_TILE_LABELS);
        columns.add(ModuleSettings.COMBINED_NOTIFICATION_WIDTH);
        columns.add(ModuleSettings.NETWORK_CARD_FOLD_MODE);
        columns.add(ModuleSettings.FIX_MEDIA_SWIPE);
        columns.add(ModuleSettings.BRIGHTNESS_ICON_AUTO_TOGGLE);
        columns.add(ModuleSettings.EARPHONE_NOISE_CONTROL);
        columns.add(ModuleSettings.HEYMELODY_NOISE_CONTROL);
        columns.add(ModuleSettings.NOTIFICATION_SWIPE_SEGMENTS);
        columns.add(ModuleSettings.NETWORK_SPLIT_STYLE);
        columns.add(ModuleSettings.OPTIMIZE_2X1_TEXT);
        columns.add(ModuleSettings.ANIMATED_MUTE_SLASH);
        columns.add(ModuleSettings.WIFI_LABEL);
        columns.add(ModuleSettings.LIGHT_OPACITY);
        columns.add(ModuleSettings.NOTIFICATION_LIGHT);
        columns.add(ModuleSettings.NOTIFICATION_LIGHT_MODE_ENABLED);
        columns.add(ModuleSettings.NOTIFICATION_DARK_MODE_ENABLED);
        columns.add(ModuleSettings.NOTIFICATION_LIGHT_OPACITY);
        columns.add(ModuleSettings.NOTIFICATION_LIGHT_OPACITY_LIGHT);
        columns.add(ModuleSettings.NOTIFICATION_LIGHT_OPACITY_DARK);
        columns.add(ModuleSettings.NOTIFICATION_BACKGROUND_COLOR);
        columns.add(ModuleSettings.NOTIFICATION_BACKGROUND_SATURATION);
        columns.add(ModuleSettings.NOTIFICATION_CUSTOM_CORNERS);
        columns.add(ModuleSettings.NOTIFICATION_CORNER_PERCENT);
        columns.add(ModuleSettings.NOTIFICATION_READ_LAYER_FIX);
        columns.add(ModuleSettings.TILE_CORNERS);
        columns.add(ModuleSettings.TILE_CORNER_PERCENT);
        columns.add(ModuleSettings.TILE_BACKGROUND_COLOR);
        columns.add(ModuleSettings.TILE_BACKGROUND_SATURATION);
        columns.add(ModuleSettings.CONTROL_CENTER_BUTTON_BACKGROUND);
        columns.add(ModuleSettings.CONTROL_CENTER_BUTTONS_UP);
        columns.add(ModuleSettings.CONTROL_CENTER_BUTTONS_UP_DISTANCE);
        columns.add(ModuleSettings.NATIVE_NOTIFICATION_EXPANSION);
        columns.add(ModuleSettings.DISABLE_GOOGLE_NOTIFICATION_SUGGESTIONS);
        columns.add(ModuleSettings.FOLDER_CLOSE_TARGET);
        columns.add(ModuleSettings.EDIT_APP_ICON_NAME);
        columns.add(ModuleSettings.SYSTEM_ICON_PACK);
        columns.add(ModuleSettings.LOCK_WIDGET_STARTUP_FIX);
        columns.add(ModuleSettings.BLOCK_LOCKSCREEN_LONG_PRESS_EDIT);
        columns.add(ModuleSettings.HIDE_CARRIER);
        columns.add(ModuleSettings.LAUNCHER_HIDE_APP_MENU);
        columns.add(ModuleSettings.LAUNCHER_SPREAD_HIDDEN_APPS);
        columns.add(ModuleSettings.RECENTS_CORNER_ENABLED);
        columns.add(ModuleSettings.RECENTS_CORNER_DP);
        columns.add(ModuleSettings.RECENTS_SCROLL_TAP_INTERRUPT);
        columns.add(ModuleSettings.TILES_CONTOUR);
        columns.add(ModuleSettings.BACK_GESTURE_REMOVE_SMART);
        columns.add(ModuleSettings.BACK_GESTURE_BLOCK_IME);
        columns.add(ModuleSettings.BACK_GESTURE_WIDTH_ENABLED);
        columns.add(ModuleSettings.BACK_GESTURE_WIDTH_DP);
        columns.add(ModuleSettings.MBACK_SYSTEM_TIMEOUT);
        columns.add(ModuleSettings.GESTURE_BAR_WIDTH_ENABLED);
        columns.add(ModuleSettings.GESTURE_BAR_WIDTH_DP);
        columns.add(ModuleSettings.MBACK_MISSING_ASSISTANT_HOME);
        columns.add(ModuleSettings.NOTIFICATION_CONTOUR);
        columns.add(ModuleSettings.CONTROL_CENTER_STYLE);
        columns.add(ModuleSettings.CONTROL_CENTER_ACTIVE_COLOR);
        columns.add(ModuleSettings.TILE_FOREGROUND_BRIGHTNESS_ENABLED);
        columns.add(ModuleSettings.TILE_FOREGROUND_BRIGHTNESS);
        columns.add(ModuleSettings.PHOTO_PREVIEW_SYSTEM_ROTATION);
        columns.add(ModuleSettings.STORE_EMPTY_HOME);
        columns.add(ModuleSettings.STORE_HIDE_MINE_SUBSCRIBE_WISH);
        columns.add(ModuleSettings.STORE_HIDE_MINE_CAMPAIGN_QUICK_APP);
        columns.add(ModuleSettings.STORE_HIDE_MINE_PHONE_CLEAR);
        columns.add(ModuleSettings.STORE_HIDE_MINE_RECOMMENDATIONS);
        columns.add(ModuleSettings.STORE_HIDE_DETAIL_RECOMMENDATIONS);
        columns.add(ModuleSettings.STORE_HIDE_DOWNLOAD_PAGE_RECOMMENDATIONS);
        columns.add(ModuleSettings.STORE_HIDE_UPDATE_PAGE_RECOMMENDATIONS);
        columns.add(ModuleSettings.STORE_CLEAN_SEARCH);
        columns.add(ModuleSettings.STORE_HIDE_YOU_MAY_LIKE);
        columns.add(ModuleSettings.STORE_HIDE_DOWNLOAD_RECOMMENDATIONS);
        columns.add(ModuleSettings.STORE_HIDE_STAR_APPS);
        columns.add(ModuleSettings.STORE_HIDE_HIGH_RATED);
        columns.add(ModuleSettings.STORE_HIDE_EVERYONE_WATCHING);
        columns.add(ModuleSettings.DARK_SYSTEM_APP_BLACK_BACKGROUND);
        columns.add(ModuleSettings.WIRELESS_DEBUG_THEME_FIX);
        columns.add(ModuleSettings.FIX_ZYGOTE_RESTART_UNLOCK);
        columns.add(ModuleSettings.FIX_ZYGOTE_RESTART_PASSWORD);
        columns.add(ModuleSettings.FIX_THIRD_PARTY_FILE_MANAGER_DUPLICATES);
        columns.add(ModuleSettings.FINGERPRINT_SUCCESS_HAPTIC);
        columns.add(ModuleSettings.REMOVE_FINGERPRINT_ANIMATION);
        columns.add(ModuleSettings.DARK_APP_WHITELIST_MODE);
        columns.add(ModuleSettings.SETTINGS_HOME_FORCE_GOOGLE);
        columns.add(ModuleSettings.FIX_ICON_PACK_PREVIEW);
        columns.add(ModuleSettings.ICON_CONTOUR);
        columns.add(ModuleSettings.FOLDER_MENU_ALIGNMENT);
        columns.add(ModuleSettings.WIDGET_CONTOUR);
        columns.add(ModuleSettings.MENU_CONTOUR);
        columns.add(ModuleSettings.BACK_GESTURE_ARROW);
        columns.add(ModuleSettings.BACK_GESTURE_DARK_BACKGROUND);
        columns.add(ModuleSettings.BACK_GESTURE_DARK_OPACITY);
        columns.add(ModuleSettings.SEPARATE_SHADE_SWIPE);
        columns.add(ModuleSettings.BACKGROUND_SCALE_ENABLED);
        columns.add(ModuleSettings.BACKGROUND_SCALE);
        columns.add(ModuleSettings.LAUNCHER_ICON_LABEL_GAP_ENABLED);
        columns.add(ModuleSettings.LAUNCHER_ICON_LABEL_GAP_DP);
        columns.add(ModuleSettings.FULLY_HIDDEN_APPS_ENABLED);
        columns.add(ModuleSettings.FULLY_HIDDEN_APP_COMPONENTS);
        columns.add(ModuleSettings.HIDE_ROOT_ENV_APPS_ENABLED);
        columns.add(ModuleSettings.HIDE_ROOT_ENV_APP_PACKAGES);
        columns.add(ModuleSettings.LIMIT_AOD_MOVEMENT_RANGE_DP);
        columns.add(ModuleSettings.COMBINED_EMPTY_SHADE_ALWAYS_COLLAPSED);
        columns.add(ModuleSettings.LOCK_DATE_SINK_ENABLED);
        columns.add(ModuleSettings.LOCK_DATE_SINK_DP);
        columns.add(ModuleSettings.LOCK_DATE_TEXT_SIZE_ENABLED);
        columns.add(ModuleSettings.LOCK_DATE_TEXT_SIZE_SP);
        columns.add(ModuleSettings.LOCK_DATE_WEATHER);
        columns.add(ModuleSettings.PSEUDO_TRUE_TONE);
        columns.add(ModuleSettings.TRUE_TONE_MODE);
        columns.add(ModuleSettings.EMPTY_SHADE_SHRINK_FADE_ENABLED);
        columns.add(ModuleSettings.EMPTY_SHADE_SHRINK_FADE_PERCENT);
        columns.add(ModuleSettings.COMBINED_EXPAND_SINK_ENABLED);
        columns.add(ModuleSettings.COMBINED_EXPAND_SINK_DP);
        columns.add(ModuleSettings.WEATHER_COLOROS_BACKGROUND);
        columns.add(ModuleSettings.EXPERIMENTAL_LIQUID_GLASS);
        columns.add(ModuleSettings.NOTIFICATION_EXPERIMENTAL_LIQUID_GLASS);
        columns.add(ModuleSettings.NOTIFICATION_BLUR_ENABLED);
        columns.add(ModuleSettings.NOTIFICATION_BLUR_RADIUS);
        columns.add(ModuleSettings.LOCKSCREEN_DISABLE_STEPOS_LIGHTING);
        columns.add(ModuleSettings.STEPOS_MBACK_SUPPORT);
        MatrixCursor cursor = new MatrixCursor(columns.toArray(new String[0]));
        java.util.List<Object> values = new java.util.ArrayList<>(java.util.Arrays.asList(new Object[]{prefs.getBoolean(ModuleSettings.SCALE, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.LIGHT, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.DARKEN, false) ? 1 : 0,
                ModuleSettings.controlCenterStyle(prefs) != 0 ? 1 : 0,
                prefs.getBoolean(ModuleSettings.NETWORK_DARK_SPINNER, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.HEADS_UP_WIDTH, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.BLUR_ENABLED, false) ? 1 : 0,
                prefs.getInt(ModuleSettings.BLUR_RADIUS, ModuleSettings.BLUR_DEFAULT),
                prefs.getBoolean(ModuleSettings.WALLPAPER_STARTUP_FIX, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.HIDE_GBOARD, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.RECENTS_SWIPE_UP_KILL, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.RECENTS_HIDE_NOT_RUNNING, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STACKED_RECENTS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.FOLDER_PAGING, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.FOLDER_CENTER, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.FOLDER_RESTORE_COLOR, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.FOLDER_RADIUS_ENABLED, false) ? 1 : 0,
                prefs.getInt(ModuleSettings.FOLDER_RADIUS, ModuleSettings.FOLDER_RADIUS_DEFAULT),
                prefs.getBoolean(ModuleSettings.ORIGINAL_NOTIFICATION_ICONS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.MONOCHROME_NOTIFICATION_ACTIONS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.MERGE_DUAL_SIGNAL, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.SEPARATE_NETWORK_TYPE, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.HIDE_DISABLED_APPS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.HIDE_LUNAR, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.BLOCK_STORE_SPLASH, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.BLOCK_WEATHER_RECOMMENDATIONS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.SLIDER_ACTIVE_CORNERS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_HIDE_FEATURED, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_HIDE_GAMES, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_HIDE_POPULAR, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_HIDE_COMMUNITY, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_HIDE_DAILY, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.BLOCK_WEATHER_ADS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.WEATHER_DARK_BACKGROUND, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_HIDE_SEARCH_HOT, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_EMPTY_APPLICATION_PAGE, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.INSTALLER_SKIP_WARNINGS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_DETAIL_HIDE_SAME_MODEL, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_DETAIL_HIDE_TOPICS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_HIDE_SEARCH_RECOMMENDATIONS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.STORE_DETAIL_HIDE_REVIEWS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.COMBINED_PULL_ANIMATION, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.LIMIT_AOD_MOVEMENT, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.COMBINED_COLLAPSE_FIX, false) ? 1 : 0,
                prefs.getInt(ModuleSettings.VOLUME_FIRST_FOUR, 0),
                prefs.getBoolean(ModuleSettings.RESTORE_COLLAPSED_CARD_HEIGHT, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.QS_TRANSLATION_ORIGIN, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.COMBINED_EMPTY_SHADE_KEEP_OPEN, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.COMBINED_FILTER_SETTINGS, false) ? 1 : 0,
                prefs.getBoolean(ModuleSettings.HOME_ICON_MINIMUM_SIZE, false) ? 1 : 0,
                ModuleSettings.homeIconMinimumSizeScale(prefs.getInt(
                        ModuleSettings.HOME_ICON_MINIMUM_SIZE_SCALE,
                        ModuleSettings.HOME_ICON_MINIMUM_SIZE_SCALE_DEFAULT))}));
        values.add(prefs.getBoolean(ModuleSettings.WIFI_ACTIVITY, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.WIFI_VERSION, false) ? 1 : 0);
        values.add(StatusBarIconStyle.clamp(prefs.getInt(ModuleSettings.STATUS_BAR_ICON_STYLE, 0)));
        values.add(prefs.getBoolean(ModuleSettings.MOBILE_SIGNAL_LEFT, false) ? 2 : 0);
        values.add(prefs.getBoolean(ModuleSettings.COMBINED_COLLAPSED_TILE_ROW, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.SECONDARY_EXPANSION_FIX, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.ADD_PANEL_NAMES, false) ? 1 : 0);
        for (String[] folder : ModuleSettings.MEDIA_FOLDERS) values.add(prefs.getBoolean(folder[1], false) ? 1 : 0);
        for (String key : ModuleSettings.HIDE_STATUS_ICON_KEYS) values.add(prefs.getBoolean(key, false) ? 1 : 0);
        values.add(prefs.getInt(ModuleSettings.LOCK_CLOCK_FONT, 0));
        values.add(prefs.getInt(ModuleSettings.AOD_CLOCK_FONT, 0));
        values.add(prefs.getInt(ModuleSettings.STATUS_BAR_CLOCK_FONT, 0));
        values.add(prefs.getBoolean(ModuleSettings.STATUS_BAR_LYRIC_AVOID, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.HIDE_STATUS_BAR_LYRIC_ICON, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.TICKER_LYRIC_AVOID, false) ? 1 : 0);
        values.add(Math.max(0, Math.min(2, prefs.getInt(ModuleSettings.TICKER_DISPLAY_MODE, 0))));
        values.add(prefs.getBoolean(ModuleSettings.TICKER_LEFT_OF_CUTOUT, false) ? 1 : 0);
        values.add(Math.max(0, Math.min(ChargingInfo.POWER_PROTOCOL, prefs.getInt(ModuleSettings.STATUS_BAR_CHARGING_INFO, ModuleSettings.STATUS_BAR_CHARGING_INFO_DEFAULT))));
        values.add(prefs.getInt(ModuleSettings.CONTROL_CENTER_CLOCK_FONT, 0));
        values.add(prefs.getBoolean(ModuleSettings.LOCK_CLOCK_MONOSPACE, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.AOD_CLOCK_MONOSPACE, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STATUS_BAR_CLOCK_MONOSPACE, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.CONTROL_CENTER_CLOCK_MONOSPACE, false) ? 1 : 0);
        values.add(prefs.getInt(ModuleSettings.STATUS_BAR_CLOCK_WEIGHT, 0));
        values.add(prefs.getInt(ModuleSettings.CONTROL_CENTER_CLOCK_WEIGHT, 0));
        values.add(prefs.getBoolean(ModuleSettings.CONTROL_CENTER_SINGLE_LINE, false) ? 1 : 0);
        values.add(Math.max(ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE_MIN, Math.min(ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE_MAX,
                prefs.getInt(ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE, ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE_DEFAULT))));
        values.add(prefs.getBoolean(ModuleSettings.CONTROL_CENTER_CLOCK_DATE_UP, false) ? 1 : 0);
        values.add(prefs.getInt(ModuleSettings.CLOCK_FONT_WEIGHT, 0));
        values.add(prefs.getInt(ModuleSettings.LOCK_CLOCK_SPACING, 0));
        values.add(prefs.getInt(ModuleSettings.AOD_CLOCK_SPACING, 0));
        values.add(prefs.getInt(ModuleSettings.STATUS_BAR_CLOCK_SPACING, 0));
        values.add(prefs.getInt(ModuleSettings.CONTROL_CENTER_CLOCK_SPACING, 0));
        values.add(prefs.getBoolean(ModuleSettings.LOCK_CLOCK_SPACING_ENABLED, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.AOD_CLOCK_SPACING_ENABLED, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STATUS_BAR_CLOCK_SPACING_ENABLED, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.CONTROL_CENTER_CLOCK_SPACING_ENABLED, false) ? 1 : 0);
        values.add(ModuleSettings.hasPendingLegacyHiddenAppsMigration(prefs)
                ? String.join("\n", prefs.getStringSet(ModuleSettings.HIDDEN_LAUNCHER_APPS, java.util.Collections.emptySet())) : "");
        values.add(Math.max(0, Math.min(40, prefs.getInt(ModuleSettings.CONTROL_CENTER_CLOCK_DATE_UP_DISTANCE,
                ModuleSettings.CONTROL_CENTER_CLOCK_DATE_UP_DISTANCE_DEFAULT))));
        values.add(ModuleSettings.networkSplitStyle(prefs) != 0 ? 1 : 0);
        // Retain the provider column for compatibility; radiant backgrounds use fixed opacity.
        values.add(ModuleSettings.RADIANT_ACTIVE_OPACITY);
        values.add(prefs.getBoolean(ModuleSettings.CIRCLE_SMALL_TILES, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.OUTSIDE_SMALL_TILE_LABELS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.COMBINED_NOTIFICATION_WIDTH, false) ? 1 : 0);
        values.add(ModuleSettings.networkCardFoldMode(prefs));
        values.add(prefs.getBoolean(ModuleSettings.FIX_MEDIA_SWIPE, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.BRIGHTNESS_ICON_AUTO_TOGGLE, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.EARPHONE_NOISE_CONTROL, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.HEYMELODY_NOISE_CONTROL, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_SWIPE_SEGMENTS, false) ? 1 : 0);
        values.add(ModuleSettings.networkSplitStyle(prefs));
        values.add(prefs.getBoolean(ModuleSettings.OPTIMIZE_2X1_TEXT, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.ANIMATED_MUTE_SLASH, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.WIFI_LABEL, false) ? 1 : 0);
        values.add(Math.max(0, Math.min(ModuleSettings.LIGHT_OPACITY_MAX, prefs.getInt(ModuleSettings.LIGHT_OPACITY, ModuleSettings.LIGHT_OPACITY_DEFAULT))));
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_LIGHT, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_LIGHT_MODE_ENABLED, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_DARK_MODE_ENABLED, false) ? 1 : 0);
        values.add(Math.max(0, Math.min(ModuleSettings.LIGHT_OPACITY_MAX,
                prefs.getInt(ModuleSettings.NOTIFICATION_LIGHT_OPACITY, ModuleSettings.LIGHT_OPACITY_DEFAULT))));
        values.add(NotificationBackgroundOpacity.clamp(prefs.getInt(ModuleSettings.NOTIFICATION_LIGHT_OPACITY_LIGHT,
                ModuleSettings.NOTIFICATION_LIGHT_OPACITY_LIGHT_DEFAULT)));
        values.add(NotificationBackgroundOpacity.clamp(prefs.getInt(ModuleSettings.NOTIFICATION_LIGHT_OPACITY_DARK,
                ModuleSettings.NOTIFICATION_LIGHT_OPACITY_DARK_DEFAULT)));
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_BACKGROUND_COLOR, false) ? 1 : 0);
        values.add(Math.max(ModuleSettings.TILE_BACKGROUND_SATURATION_MIN,
                Math.min(ModuleSettings.TILE_BACKGROUND_SATURATION_MAX,
                        prefs.getInt(ModuleSettings.NOTIFICATION_BACKGROUND_SATURATION, ModuleSettings.TILE_BACKGROUND_SATURATION_DEFAULT))));
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_CUSTOM_CORNERS, false) ? 1 : 0);
        values.add(Math.max(ModuleSettings.TILE_CORNER_PERCENT_MIN, Math.min(ModuleSettings.TILE_CORNER_PERCENT_MAX,
                prefs.getInt(ModuleSettings.NOTIFICATION_CORNER_PERCENT, ModuleSettings.TILE_CORNER_PERCENT_DEFAULT))));
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_READ_LAYER_FIX, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.TILE_CORNERS, false) ? 1 : 0);
        values.add(Math.max(ModuleSettings.TILE_CORNER_PERCENT_MIN, Math.min(ModuleSettings.TILE_CORNER_PERCENT_MAX,
                prefs.getInt(ModuleSettings.TILE_CORNER_PERCENT, ModuleSettings.TILE_CORNER_PERCENT_DEFAULT))));
        values.add(prefs.getBoolean(ModuleSettings.TILE_BACKGROUND_COLOR, false) ? 1 : 0);
        values.add(Math.max(ModuleSettings.TILE_BACKGROUND_SATURATION_MIN,
                Math.min(ModuleSettings.TILE_BACKGROUND_SATURATION_MAX,
                        prefs.getInt(ModuleSettings.TILE_BACKGROUND_SATURATION, ModuleSettings.TILE_BACKGROUND_SATURATION_DEFAULT))));
        values.add(prefs.getBoolean(ModuleSettings.CONTROL_CENTER_BUTTON_BACKGROUND, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.CONTROL_CENTER_BUTTONS_UP, false) ? 1 : 0);
        values.add(Math.max(0, Math.min(40, prefs.getInt(ModuleSettings.CONTROL_CENTER_BUTTONS_UP_DISTANCE, 8))));
        values.add(prefs.getBoolean(ModuleSettings.NATIVE_NOTIFICATION_EXPANSION, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.DISABLE_GOOGLE_NOTIFICATION_SUGGESTIONS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.FOLDER_CLOSE_TARGET, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.EDIT_APP_ICON_NAME, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.SYSTEM_ICON_PACK, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.LOCK_WIDGET_STARTUP_FIX, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.BLOCK_LOCKSCREEN_LONG_PRESS_EDIT, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.HIDE_CARRIER, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.LAUNCHER_HIDE_APP_MENU, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.LAUNCHER_SPREAD_HIDDEN_APPS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.RECENTS_CORNER_ENABLED, false) ? 1 : 0);
        values.add(RecentsCornerSettings.radiusDp(getContext(), prefs));
        values.add(prefs.getBoolean(ModuleSettings.RECENTS_SCROLL_TAP_INTERRUPT, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.TILES_CONTOUR, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.BACK_GESTURE_REMOVE_SMART, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.BACK_GESTURE_BLOCK_IME, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.BACK_GESTURE_WIDTH_ENABLED, false) ? 1 : 0);
        values.add(Math.max(0, Math.min(prefs.getInt(ModuleSettings.BACK_GESTURE_WIDTH_MAX_DP, ModuleSettings.BACK_GESTURE_WIDTH_MAX_DEFAULT),
                prefs.getInt(ModuleSettings.BACK_GESTURE_WIDTH_DP, ModuleSettings.BACK_GESTURE_WIDTH_DEFAULT))));
        values.add(prefs.getBoolean(ModuleSettings.MBACK_SYSTEM_TIMEOUT, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.GESTURE_BAR_WIDTH_ENABLED, false) ? 1 : 0);
        values.add(ModuleSettings.gestureBarWidth(prefs.getInt(ModuleSettings.GESTURE_BAR_WIDTH_DP,
                ModuleSettings.GESTURE_BAR_WIDTH_DEFAULT)));
        values.add(prefs.getBoolean(ModuleSettings.MBACK_MISSING_ASSISTANT_HOME, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_CONTOUR, false) ? 1 : 0);
        values.add(ModuleSettings.controlCenterStyle(prefs));
        values.add(prefs.getInt(ModuleSettings.CONTROL_CENTER_ACTIVE_COLOR, ModuleSettings.CONTROL_CENTER_ACTIVE_COLOR_DEFAULT));
        values.add(prefs.getBoolean(ModuleSettings.TILE_FOREGROUND_BRIGHTNESS_ENABLED, false) ? 1 : 0);
        values.add(ModuleSettings.tileForegroundBrightness(prefs.getInt(ModuleSettings.TILE_FOREGROUND_BRIGHTNESS,
                ModuleSettings.TILE_FOREGROUND_BRIGHTNESS_DEFAULT)));
        values.add(prefs.getBoolean(ModuleSettings.PHOTO_PREVIEW_SYSTEM_ROTATION, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_EMPTY_HOME, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_MINE_SUBSCRIBE_WISH, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_MINE_CAMPAIGN_QUICK_APP, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_MINE_PHONE_CLEAR, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_MINE_RECOMMENDATIONS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_DETAIL_RECOMMENDATIONS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_DOWNLOAD_PAGE_RECOMMENDATIONS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_UPDATE_PAGE_RECOMMENDATIONS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_CLEAN_SEARCH, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_YOU_MAY_LIKE, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_DOWNLOAD_RECOMMENDATIONS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_STAR_APPS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_HIGH_RATED, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STORE_HIDE_EVERYONE_WATCHING, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.DARK_SYSTEM_APP_BLACK_BACKGROUND, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.WIRELESS_DEBUG_THEME_FIX, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.FIX_ZYGOTE_RESTART_UNLOCK, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.FIX_ZYGOTE_RESTART_PASSWORD, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.FIX_THIRD_PARTY_FILE_MANAGER_DUPLICATES, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.FINGERPRINT_SUCCESS_HAPTIC, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.REMOVE_FINGERPRINT_ANIMATION, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.DARK_APP_WHITELIST_MODE, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.SETTINGS_HOME_FORCE_GOOGLE, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.FIX_ICON_PACK_PREVIEW, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.ICON_CONTOUR, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.FOLDER_MENU_ALIGNMENT, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.WIDGET_CONTOUR, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.MENU_CONTOUR, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.BACK_GESTURE_ARROW, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.BACK_GESTURE_DARK_BACKGROUND, false) ? 1 : 0);
        values.add(ModuleSettings.backGestureDarkOpacity(prefs.getInt(ModuleSettings.BACK_GESTURE_DARK_OPACITY,
                ModuleSettings.BACK_GESTURE_DARK_OPACITY_DEFAULT)));
        values.add(prefs.getBoolean(ModuleSettings.SEPARATE_SHADE_SWIPE, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.BACKGROUND_SCALE_ENABLED, false) ? 1 : 0);
        values.add(prefs.getInt(ModuleSettings.BACKGROUND_SCALE, ModuleSettings.BACKGROUND_SCALE_DEFAULT));
        values.add(prefs.getBoolean(ModuleSettings.LAUNCHER_ICON_LABEL_GAP_ENABLED, false) ? 1 : 0);
        values.add(ModuleSettings.launcherIconLabelGapDp(prefs.getInt(
                ModuleSettings.LAUNCHER_ICON_LABEL_GAP_DP,
                ModuleSettings.LAUNCHER_ICON_LABEL_GAP_DEFAULT)));
        boolean fullyHiddenEnabled = prefs.getBoolean(ModuleSettings.FULLY_HIDDEN_APPS_ENABLED, false);
        values.add(fullyHiddenEnabled ? 1 : 0);
        values.add(fullyHiddenEnabled
                ? String.join("\n", prefs.getStringSet(ModuleSettings.FULLY_HIDDEN_APP_COMPONENTS, java.util.Collections.emptySet()))
                : "");
        boolean hideRootEnvEnabled = prefs.getBoolean(ModuleSettings.HIDE_ROOT_ENV_APPS_ENABLED, false);
        values.add(hideRootEnvEnabled ? 1 : 0);
        values.add(hideRootEnvEnabled
                ? String.join("\n", prefs.getStringSet(ModuleSettings.HIDE_ROOT_ENV_APP_PACKAGES, java.util.Collections.emptySet()))
                : "");
        values.add(ModuleSettings.limitAodMovementRangeDp(prefs.getInt(
                ModuleSettings.LIMIT_AOD_MOVEMENT_RANGE_DP,
                ModuleSettings.LIMIT_AOD_MOVEMENT_RANGE_DEFAULT)));
        values.add(prefs.getBoolean(ModuleSettings.COMBINED_EMPTY_SHADE_ALWAYS_COLLAPSED, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.LOCK_DATE_SINK_ENABLED, false) ? 1 : 0);
        values.add(ModuleSettings.lockDateSinkDp(prefs.getInt(
                ModuleSettings.LOCK_DATE_SINK_DP, ModuleSettings.LOCK_DATE_SINK_DEFAULT)));
        values.add(prefs.getBoolean(ModuleSettings.LOCK_DATE_TEXT_SIZE_ENABLED, false) ? 1 : 0);
        values.add(ModuleSettings.lockDateTextSizeSp(prefs.getInt(
                ModuleSettings.LOCK_DATE_TEXT_SIZE_SP, ModuleSettings.LOCK_DATE_TEXT_SIZE_DEFAULT)));
        values.add(prefs.getBoolean(ModuleSettings.LOCK_DATE_WEATHER, false) ? 1 : 0);
        int trueToneMode = ModuleSettings.trueToneMode(prefs);
        values.add(trueToneMode != ModuleSettings.TRUE_TONE_OFF ? 1 : 0);
        values.add(trueToneMode);
        values.add(prefs.getBoolean(ModuleSettings.EMPTY_SHADE_SHRINK_FADE_ENABLED, false) ? 1 : 0);
        values.add(ModuleSettings.emptyShadeShrinkFadePercent(prefs.getInt(
                ModuleSettings.EMPTY_SHADE_SHRINK_FADE_PERCENT,
                ModuleSettings.EMPTY_SHADE_SHRINK_FADE_DEFAULT)));
        values.add(prefs.getBoolean(ModuleSettings.COMBINED_EXPAND_SINK_ENABLED, false) ? 1 : 0);
        values.add(ModuleSettings.combinedExpandSinkDp(prefs.getInt(
                ModuleSettings.COMBINED_EXPAND_SINK_DP,
                ModuleSettings.COMBINED_EXPAND_SINK_DEFAULT)));
        values.add(prefs.getBoolean(ModuleSettings.WEATHER_COLOROS_BACKGROUND, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.EXPERIMENTAL_LIQUID_GLASS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_EXPERIMENTAL_LIQUID_GLASS, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.NOTIFICATION_BLUR_ENABLED, false) ? 1 : 0);
        values.add(prefs.getInt(ModuleSettings.NOTIFICATION_BLUR_RADIUS, ModuleSettings.NOTIFICATION_BLUR_DEFAULT));
        values.add(prefs.getBoolean(ModuleSettings.LOCKSCREEN_DISABLE_STEPOS_LIGHTING, false) ? 1 : 0);
        values.add(prefs.getBoolean(ModuleSettings.STEPOS_MBACK_SUPPORT, false) ? 1 : 0);
        cursor.addRow(values);
        return cursor;
    }

    @Override public String getType(Uri uri) { return "vnd.android.cursor.item/vnd.flymemod.settings"; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
