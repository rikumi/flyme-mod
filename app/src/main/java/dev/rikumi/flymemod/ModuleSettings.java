package dev.rikumi.flymemod;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

public final class ModuleSettings {
    public static final String LAUNCHER_EXTRA_ROW = "launcher_extra_row";
    public static final String LAUNCHER_ICON_LABEL_GAP_ENABLED = "launcher_icon_label_gap_enabled";
    public static final String LAUNCHER_ICON_LABEL_GAP_DP = "launcher_icon_label_gap_dp";
    public static final int LAUNCHER_ICON_LABEL_GAP_DEFAULT = 2;
    public static final int LAUNCHER_ICON_LABEL_GAP_MIN = 0;
    public static final int LAUNCHER_ICON_LABEL_GAP_MAX = 8;
    public static int launcherIconLabelGapDp(int value) {
        return Math.max(LAUNCHER_ICON_LABEL_GAP_MIN, Math.min(LAUNCHER_ICON_LABEL_GAP_MAX, value));
    }
    public static final String DARK_SYSTEM_APP_BLACK_BACKGROUND = "dark_system_app_black_background";
    public static final String WIRELESS_DEBUG_THEME_FIX = "wireless_debug_theme_fix";
    public static final String FIX_ZYGOTE_RESTART_UNLOCK = "fix_zygote_restart_unlock";
    public static final String FIX_ZYGOTE_RESTART_PASSWORD = "fix_zygote_restart_password";
    public static final String FIX_THIRD_PARTY_FILE_MANAGER_DUPLICATES = "fix_third_party_file_manager_duplicates";
    public static final String FINGERPRINT_SUCCESS_HAPTIC = "fingerprint_success_haptic";
    public static final String REMOVE_FINGERPRINT_ANIMATION = "remove_fingerprint_animation";
    public static final String SETTINGS_HOME_FORCE_GOOGLE = "settings_home_force_google";
    public static final String SYSTEM_ICON_PACK = "system_application_icon_pack";
    public static final String EDIT_APP_ICON_NAME = "edit_app_icon_name";
    public static final String LOCK_WIDGET_STARTUP_FIX = "lock_widget_startup_fix";
    public static final String HIDE_CARRIER = "hide_lockscreen_notification_carrier";
    public static final String LAUNCHER_HIDE_APP_MENU = "launcher_hide_app_menu";
    public static final String LAUNCHER_SPREAD_HIDDEN_APPS = "launcher_spread_hidden_apps";
    public static final String SETTINGS_PAGE_EXTRA = "flymemod_settings_page";
    public static final String LAUNCHER_ENTRY_EXTRA = "flymemod_launcher_entry";
    public static final String LAUNCHER_OPEN_HIDDEN_APPS_EXTRA = "flymemod_open_hidden_apps";
    public static final String LAUNCHER_MIGRATE_HIDDEN_APPS_EXTRA = "flymemod_migrate_hidden_apps";
    public static final String DARK_APP_WHITELIST_MODE = "dark_app_whitelist_mode";
    public static final String DARK_APP_SPECIAL_PACKAGES = "dark_app_special_packages";
    public static final String PHOTO_PREVIEW_SYSTEM_ROTATION = "photo_preview_system_rotation";
    public static final String CAMERA_DISABLE_AUTO_NIGHT = "camera_disable_auto_night";
    public static final String CAMERA_NIGHT_EXPOSURE_ENABLED = "camera_night_exposure_enabled";
    public static final String CAMERA_NIGHT_EXPOSURE_MS = "camera_night_exposure_ms";
    public static final int CAMERA_NIGHT_EXPOSURE_DEFAULT = 3000;
    public static final int CAMERA_NIGHT_EXPOSURE_MIN = 500;
    public static final int CAMERA_NIGHT_EXPOSURE_MAX = 10000;
    public static int cameraNightExposureMs(int value) {
        int clamped = Math.max(CAMERA_NIGHT_EXPOSURE_MIN, Math.min(CAMERA_NIGHT_EXPOSURE_MAX, value));
        return Math.round(clamped / 100f) * 100;
    }
    public static final String CAMERA_LIVE_PREROLL_ENABLED = "camera_live_preroll_enabled";
    public static final String CAMERA_LIVE_PREROLL_MS = "camera_live_preroll_ms";
    public static final int CAMERA_LIVE_PREROLL_DEFAULT = 500;
    public static int cameraLivePrerollMs(int value) {
        return Math.round(Math.max(0, Math.min(1000, value)) / 100f) * 100;
    }
    public static final String CAMERA_KEEP_FILTER = "camera_keep_filter";
    public static final String CAMERA_FILTER_STRENGTH_ENABLED = "camera_filter_strength_enabled";
    public static final String CAMERA_CORNER_BOTTOM_LEFT = "camera_corner_bottom_left";
    public static final int CAMERA_CORNER_LEFT_NONE = 0;
    public static final int CAMERA_CORNER_LEFT_FLASH = 1;
    public static final int CAMERA_CORNER_LEFT_HDR = 2;
    public static final int CAMERA_CORNER_LEFT_LIVE_PHOTO = 3;
    public static final int CAMERA_CORNER_LEFT_BEAUTY = 4;
    public static final String CAMERA_CORNER_BOTTOM_RIGHT = "camera_corner_bottom_right";
    public static final int CAMERA_CORNER_RIGHT_NONE = 0;
    public static final int CAMERA_CORNER_RIGHT_FILTER = 1;
    public static final int CAMERA_CORNER_RIGHT_MENU = 2;
    public static final String CAMERA_BEAUTY_BUTTON_MODE = "camera_beauty_button_mode";
    public static final int CAMERA_BEAUTY_BUTTON_DEFAULT = 0;
    public static final int CAMERA_BEAUTY_BUTTON_MENU = 1;
    public static final int CAMERA_BEAUTY_BUTTON_HIDE = 2;
    public static final String CAMERA_HIDE_WATERMARK_TO_MENU = "camera_hide_watermark_to_menu";
    public static final String CAMERA_SHUTTER_SCALE_ENABLED = "camera_shutter_scale_enabled";
    public static final String CAMERA_SHUTTER_SCALE_PERCENT = "camera_shutter_scale_percent";
    public static final int CAMERA_SHUTTER_SCALE_DEFAULT = 120;
    public static final int CAMERA_SHUTTER_SCALE_MIN = 100;
    public static final int CAMERA_SHUTTER_SCALE_MAX = 150;
    public static final int CAMERA_SHUTTER_SCALE_STEP = 5;
    public static int cameraShutterScalePercent(int value) {
        int clamped = Math.max(CAMERA_SHUTTER_SCALE_MIN, Math.min(CAMERA_SHUTTER_SCALE_MAX, value));
        return Math.round(clamped / (float) CAMERA_SHUTTER_SCALE_STEP) * CAMERA_SHUTTER_SCALE_STEP;
    }
    public static final int CAMERA_FILTER_STRENGTH_DEFAULT = 50;
    public static final int CAMERA_FILTER_STRENGTH_MIN = 0;
    public static final int CAMERA_FILTER_STRENGTH_MAX = 100;
    public static final int CAMERA_FILTER_STRENGTH_STEP = 5;
    public static int cameraFilterStrength(int value) {
        int clamped = Math.max(CAMERA_FILTER_STRENGTH_MIN, Math.min(CAMERA_FILTER_STRENGTH_MAX, value));
        return Math.round(clamped / (float) CAMERA_FILTER_STRENGTH_STEP) * CAMERA_FILTER_STRENGTH_STEP;
    }
    public static final String CAMERA_COLOR_SPACE_MODE = "camera_color_space_mode";
    public static final int CAMERA_COLOR_SPACE_DEFAULT = 0;
    public static final int CAMERA_COLOR_SPACE_NATIVE_SRGB = 1;
    public static final int CAMERA_COLOR_SPACE_DISABLE_P3 = 2;
    public static final int CAMERA_COLOR_SPACE_NATIVE_P3 = 3;
    public static final String CAMERA_DISABLE_HDR_FUSION = "camera_disable_hdr_fusion";
    public static final String CAMERA_DISABLE_RAW_MFNR = "camera_disable_raw_mfnr";
    public static final String CAMERA_DISABLE_ACTION_SHOT = "camera_disable_action_shot";
    public static final String CAMERA_DISABLE_QCOM_MFNR = "camera_disable_qcom_mfnr";
    public static final String CAMERA_DISABLE_SUPER_ZOOM = "camera_disable_super_zoom";
    public static final String CAMERA_NOISE_REDUCTION_MODE = "camera_noise_reduction_mode";
    public static final int CAMERA_MODE_DEFAULT = 0;
    public static final String CAMERA_EDGE_MODE = "camera_edge_mode";
    public static final String CAMERA_LTM_DARK_BOOST_ENABLED = "camera_ltm_dark_boost_enabled";
    public static final String CAMERA_LTM_DARK_BOOST = "camera_ltm_dark_boost";
    public static final int CAMERA_LTM_DARK_BOOST_DEFAULT = 30;
    public static final String CAMERA_LTM_DYNAMIC_CONTRAST_ENABLED = "camera_ltm_dynamic_contrast_enabled";
    public static final String CAMERA_LTM_DYNAMIC_CONTRAST = "camera_ltm_dynamic_contrast";
    public static final int CAMERA_LTM_DYNAMIC_CONTRAST_DEFAULT = -30;
    public static final String CAMERA_LTM_BRIGHT_SUPPRESS_ENABLED = "camera_ltm_bright_suppress_enabled";
    public static final String CAMERA_LTM_BRIGHT_SUPPRESS = "camera_ltm_bright_suppress";
    public static final int CAMERA_LTM_BRIGHT_SUPPRESS_DEFAULT = 0;
    public static final int CAMERA_LTM_STRENGTH_MIN = -100;
    public static final int CAMERA_LTM_STRENGTH_MAX = 100;
    public static int cameraLtmStrength(int value) {
        int clamped = Math.max(CAMERA_LTM_STRENGTH_MIN, Math.min(CAMERA_LTM_STRENGTH_MAX, value));
        return Math.round(clamped / 5f) * 5;
    }
    public static final String CAMERA_JPEG_QUALITY_ENABLED = "camera_jpeg_quality_enabled";
    public static final String CAMERA_JPEG_QUALITY = "camera_jpeg_quality";
    public static final int CAMERA_JPEG_QUALITY_DEFAULT = 98;
    public static final int CAMERA_JPEG_QUALITY_MIN = 85;
    public static final int CAMERA_JPEG_QUALITY_MAX = 100;
    public static int cameraJpegQuality(int value) {
        return Math.max(CAMERA_JPEG_QUALITY_MIN, Math.min(CAMERA_JPEG_QUALITY_MAX, value));
    }
    public static final String CAMERA_SHADOW_DESATURATE_ENABLED = "camera_shadow_desaturate_enabled";
    public static final String CAMERA_SHADOW_DESATURATE = "camera_shadow_desaturate";
    public static final int CAMERA_SHADOW_DESATURATE_DEFAULT = 35;
    public static final int CAMERA_SHADOW_DESATURATE_MIN = 5;
    public static final int CAMERA_SHADOW_DESATURATE_MAX = 100;
    public static int cameraShadowDesaturate(int value) {
        int clamped = Math.max(CAMERA_SHADOW_DESATURATE_MIN, Math.min(CAMERA_SHADOW_DESATURATE_MAX, value));
        return Math.round(clamped / 5f) * 5;
    }
    public static final String CAMERA_QCOM_SATURATION_ENABLED = "camera_qcom_saturation_enabled";
    public static final String CAMERA_QCOM_SATURATION = "camera_qcom_saturation";
    public static final int CAMERA_QCOM_SATURATION_DEFAULT = 4;
    public static final int CAMERA_QCOM_SATURATION_MIN = 0;
    public static final int CAMERA_QCOM_SATURATION_MAX = 10;
    public static int cameraQcomSaturation(int value) {
        return Math.max(CAMERA_QCOM_SATURATION_MIN, Math.min(CAMERA_QCOM_SATURATION_MAX, value));
    }
    public static final String CAMERA_ZERO_SHUTTER_LAG = "camera_zero_shutter_lag";
    public static final String CAMERA_SPOT_METERING_OPTIMIZATION = "camera_spot_metering_optimization";
    public static final String APP_IMMERSIVE_NAVIGATION = "wechat_immersive_navigation";
    public static final String APP_IMMERSIVE_NAVIGATION_PACKAGES = "app_immersive_navigation_packages";
    public static final String LANDSCAPE_GAME_PACKAGES = "landscape_game_packages";
    public static final String LANDSCAPE_GAME_ENABLED = "landscape_game_enabled";
    public static final String LANDSCAPE_GAME_MODE_PREFIX = "landscape_game_mode_";
    public static final String LANDSCAPE_GAME_MODES = "landscape_game_modes";
    public static java.util.Set<String> navigationApplications(SharedPreferences preferences) {
        return new java.util.HashSet<>(preferences.getStringSet(APP_IMMERSIVE_NAVIGATION_PACKAGES,
                java.util.Collections.singleton("com.tencent.mm")));
    }
    public static final String SMALL_WINDOW_LIMIT_ENABLED = "small_window_limit_enabled";
    public static final String SMALL_WINDOW_LIMIT = "small_window_limit";
    public static final int SMALL_WINDOW_LIMIT_DEFAULT = 3;
    public static final int SMALL_WINDOW_LIMIT_MAX = 6;
    public static final String MBACK_MISSING_ASSISTANT_HOME = "mback_missing_assistant_home";
    public static final String BACK_GESTURE_ARROW = "back_gesture_arrow";
    public static final String BACK_GESTURE_DARK_BACKGROUND = "back_gesture_dark_background";
    public static final String BACK_GESTURE_DARK_OPACITY = "back_gesture_dark_opacity";
    public static final int BACK_GESTURE_DARK_OPACITY_DEFAULT = 75;
    public static int backGestureDarkOpacity(int value) {
        return Math.round(Math.max(50, Math.min(100, value)) / 5f) * 5;
    }
    public static final String BACK_GESTURE_BLOCK_IME = "back_gesture_block_ime";
    public static final String BACK_GESTURE_REMOVE_SMART = "back_gesture_remove_smart";
    public static final String BACK_GESTURE_WIDTH_ENABLED = "back_gesture_width_enabled";
    public static final String BACK_GESTURE_WIDTH_DP = "back_gesture_width_dp";
    public static final int BACK_GESTURE_WIDTH_DEFAULT = 32;
    public static final String BACK_GESTURE_WIDTH_MAX_DP = "back_gesture_width_max_dp";
    public static final int BACK_GESTURE_WIDTH_MAX_DEFAULT = 64;
    public static final String MBACK_SYSTEM_TIMEOUT = "mback_system_long_press_timeout";
    public static final String GESTURE_BAR_WIDTH_ENABLED = "gesture_bar_width_enabled";
    public static final String GESTURE_BAR_WIDTH_DP = "gesture_bar_width_dp";
    public static final int GESTURE_BAR_WIDTH_DEFAULT = 100;
    public static int gestureBarWidth(int value) { return Math.max(80, Math.min(120, value)); }
    public static final String NOTIFICATION_CONTOUR = "coloros_notification_contour";
    public static final String SECONDARY_EXPANSION_FIX = "combined_secondary_expansion_fix";
    public static final String QS_TRANSLATION_ORIGIN = "control_center_translation_origin_fix";
    public static final String SEPARATE_SHADE_SWIPE = "separate_shade_bidirectional_swipe";
    public static final String ADD_PANEL_NAMES = "add_panel_names";
    public static final String COMBINED_EMPTY_SHADE_KEEP_OPEN = "combined_empty_shade_keep_open";
    public static final String COMBINED_EMPTY_SHADE_ALWAYS_COLLAPSED = "combined_empty_shade_always_collapsed";
    public static final String COMBINED_EXPAND_SINK_ENABLED = "combined_expand_sink_enabled";
    public static final String COMBINED_EXPAND_SINK_DP = "combined_expand_sink_dp";
    public static final int COMBINED_EXPAND_SINK_DEFAULT = 24;
    public static final int COMBINED_EXPAND_SINK_MIN = 0;
    public static final int COMBINED_EXPAND_SINK_MAX = 48;
    public static int combinedExpandSinkDp(int value) {
        return Math.max(COMBINED_EXPAND_SINK_MIN, Math.min(COMBINED_EXPAND_SINK_MAX, value));
    }
    public static final String COMBINED_FILTER_SETTINGS = "combined_filter_button_settings";
    public static final String COMBINED_NOTIFICATION_WIDTH = "combined_notification_width";
    public static final String HOME_ICON_MINIMUM_SIZE = "home_icon_minimum_size";
    public static final String HOME_ICON_MINIMUM_SIZE_SCALE = "home_icon_minimum_size_scale";
    public static final int HOME_ICON_MINIMUM_SIZE_SCALE_DEFAULT = 80;
    public static final int HOME_ICON_MINIMUM_SIZE_SCALE_MIN = 50;
    public static final int HOME_ICON_MINIMUM_SIZE_SCALE_MAX = 100;
    public static final int HOME_ICON_MINIMUM_SIZE_SCALE_STEP = 10;
    public static int homeIconMinimumSizeScale(int value) {
        int clamped = Math.max(HOME_ICON_MINIMUM_SIZE_SCALE_MIN, Math.min(HOME_ICON_MINIMUM_SIZE_SCALE_MAX, value));
        return Math.round(clamped / 10f) * 10;
    }
    public static final String RESTORE_COLLAPSED_CARD_HEIGHT = "restore_combined_collapsed_card_height";
    public static final String COMBINED_COLLAPSED_TILE_ROW = "combined_collapsed_tile_row";
    public static final String[][] MEDIA_FOLDERS = {
            {"Alarms", "media_folder_block_alarms"},
            {"Audiobooks", "media_folder_block_audiobooks"},
            {"Movies", "media_folder_block_movies"},
            {"Notifications", "media_folder_block_notifications"},
            {"Podcasts", "media_folder_block_podcasts"},
            {"Recordings", "media_folder_block_recordings"},
            {"Ringtones", "media_folder_block_ringtones"},
    };
    public static final String FILE = "control_center";
    public static final String BRIGHTNESS_ICON_AUTO_TOGGLE = "brightness_icon_auto_toggle";
    public static final String PSEUDO_TRUE_TONE = "pseudo_true_tone";
    public static final String TRUE_TONE_MODE = "true_tone_mode";
    public static final int TRUE_TONE_OFF = 0;
    public static final int TRUE_TONE_BRIGHTNESS = 1;
    public static final int TRUE_TONE_SENSOR = 2;
    public static int trueToneMode(SharedPreferences preferences) {
        int raw = preferences.getInt(TRUE_TONE_MODE,
                preferences.getBoolean(PSEUDO_TRUE_TONE, false) ? TRUE_TONE_BRIGHTNESS : TRUE_TONE_OFF);
        return Math.max(TRUE_TONE_OFF, Math.min(TRUE_TONE_SENSOR, raw));
    }
    public static final String EARPHONE_NOISE_CONTROL = "earphone_noise_control";
    public static final String HEYMELODY_NOISE_CONTROL = "heymelody_noise_control";
    public static final String VOLUME_FIRST_FOUR = "volume_first_four_steps";
    public static final String LIMIT_AOD_MOVEMENT = "limit_aod_movement";
    public static final String LIMIT_AOD_MOVEMENT_RANGE_DP = "limit_aod_movement_range_dp";
    public static final int LIMIT_AOD_MOVEMENT_RANGE_DEFAULT = 30;
    public static final int LIMIT_AOD_MOVEMENT_RANGE_MIN = 10;
    public static final int LIMIT_AOD_MOVEMENT_RANGE_MAX = 50;
    public static int limitAodMovementRangeDp(int value) {
        return Math.max(LIMIT_AOD_MOVEMENT_RANGE_MIN, Math.min(LIMIT_AOD_MOVEMENT_RANGE_MAX, value));
    }
    public static final String LOCK_DATE_SINK_ENABLED = "lock_date_sink_enabled";
    public static final String LOCK_DATE_SINK_DP = "lock_date_sink_dp";
    public static final int LOCK_DATE_SINK_DEFAULT = 24;
    public static final int LOCK_DATE_SINK_MIN = 0;
    public static final int LOCK_DATE_SINK_MAX = 48;
    public static int lockDateSinkDp(int value) {
        return Math.max(LOCK_DATE_SINK_MIN, Math.min(LOCK_DATE_SINK_MAX, value));
    }
    public static final String LOCK_DATE_TEXT_SIZE_ENABLED = "lock_date_text_size_enabled";
    public static final String LOCK_DATE_TEXT_SIZE_SP = "lock_date_text_size_sp";
    public static final int LOCK_DATE_TEXT_SIZE_DEFAULT = 20;
    public static final int LOCK_DATE_TEXT_SIZE_MIN = 10;
    public static final int LOCK_DATE_TEXT_SIZE_MAX = 30;
    public static int lockDateTextSizeSp(int value) {
        return Math.max(LOCK_DATE_TEXT_SIZE_MIN, Math.min(LOCK_DATE_TEXT_SIZE_MAX, value));
    }
    public static final String LOCK_DATE_WEATHER = "lock_date_weather";
    public static final String BLOCK_LOCKSCREEN_LONG_PRESS_EDIT = "block_lockscreen_long_press_edit";
    public static final String LOCK_CLOCK_FONT = "lock_clock_font";
    public static final String AOD_CLOCK_FONT = "aod_clock_font";
    public static final String STATUS_BAR_CLOCK_FONT = "status_bar_clock_font";
    public static final String TICKER_DISPLAY_MODE = "ticker_display_mode";
    public static final String TICKER_LEFT_OF_CUTOUT = "ticker_left_of_cutout";
    public static final String TICKER_LYRIC_AVOID = "ticker_lyric_avoid_enabled";
    public static final String HIDE_STATUS_BAR_LYRIC_ICON = "hide_status_bar_lyric_icon";
    public static final String STATUS_BAR_LYRIC_AVOID = "status_bar_lyric_avoid";
    public static final String STATUS_BAR_CHARGING_INFO = "status_bar_charging_info";
    public static final int STATUS_BAR_CHARGING_INFO_DEFAULT = 0;
    public static final boolean STATUS_BAR_LYRIC_AVOID_DEFAULT = false;
    public static final String CONTROL_CENTER_CLOCK_FONT = "control_center_clock_font";
    public static final String LOCK_CLOCK_MONOSPACE = "lock_clock_monospace";
    public static final String AOD_CLOCK_MONOSPACE = "aod_clock_monospace";
    public static final String STATUS_BAR_CLOCK_MONOSPACE = "status_bar_clock_monospace";
    public static final String CONTROL_CENTER_CLOCK_MONOSPACE = "control_center_clock_monospace";
    public static final String STATUS_BAR_CLOCK_WEIGHT = "status_bar_clock_weight";
    public static final String CONTROL_CENTER_CLOCK_WEIGHT = "control_center_clock_weight";
    public static final String CONTROL_CENTER_SINGLE_LINE = "control_center_date_time_single_line";
    public static final String CONTROL_CENTER_SINGLE_LINE_SIZE = "control_center_date_time_single_line_size";
    public static final int CONTROL_CENTER_SINGLE_LINE_SIZE_DEFAULT = 16;
    public static final int CONTROL_CENTER_SINGLE_LINE_SIZE_MIN = 10;
    public static final int CONTROL_CENTER_SINGLE_LINE_SIZE_MAX = 24;
    public static final String CONTROL_CENTER_CLOCK_DATE_UP = "control_center_clock_date_up";
    public static final String CONTROL_CENTER_CLOCK_DATE_UP_DISTANCE = "control_center_clock_date_up_distance";
    public static final int CONTROL_CENTER_CLOCK_DATE_UP_DISTANCE_DEFAULT = 8;
    public static final String CONTROL_CENTER_BUTTON_BACKGROUND = "control_center_button_background";
    public static final String CONTROL_CENTER_BUTTONS_UP = "control_center_buttons_up";
    public static final String CONTROL_CENTER_BUTTONS_UP_DISTANCE = "control_center_buttons_up_distance";
    public static final String CLOCK_FONT_WEIGHT = "clock_font_weight";
    public static final String LOCK_CLOCK_SPACING = "lock_clock_spacing";
    public static final String AOD_CLOCK_SPACING = "aod_clock_spacing";
    public static final String STATUS_BAR_CLOCK_SPACING = "status_bar_clock_spacing";
    public static final String CONTROL_CENTER_CLOCK_SPACING = "control_center_clock_spacing";
    public static final String LOCK_CLOCK_SPACING_ENABLED = "lock_clock_spacing_enabled";
    public static final String AOD_CLOCK_SPACING_ENABLED = "aod_clock_spacing_enabled";
    public static final String STATUS_BAR_CLOCK_SPACING_ENABLED = "status_bar_clock_spacing_enabled";
    public static final String CONTROL_CENTER_CLOCK_SPACING_ENABLED = "control_center_clock_spacing_enabled";
    public static final String[] CLOCK_FONT_NAMES = {"系统默认", "Inter", "Manrope", "Rubik", "Lato"};
    public static final String COMBINED_COLLAPSE_FIX = "combined_control_center_collapse_fix";
    public static final String COMBINED_PULL_ANIMATION = "combined_control_center_pull_animation";
    public static final String SCALE = "operation_area_scale";
    public static final String TILES_CONTOUR = "coloros_control_center_contour";
    public static final String LOCKSCREEN_DISABLE_STEPOS_LIGHTING = "lockscreen_disable_stepos_lighting";
    public static final String STEPOS_MBACK_SUPPORT = "stepos_mback_support";
    public static final String EXPERIMENTAL_LIQUID_GLASS = "experimental_liquid_glass";
    public static final String NOTIFICATION_EXPERIMENTAL_LIQUID_GLASS = "notification_experimental_liquid_glass";
    public static final String CONTOUR_STYLE = "global_contour_style";
    public static final int CONTOUR_STYLE_FROSTED = 0;
    public static final int CONTOUR_STYLE_LIQUID_GLASS = 1;
    public static int contourStyle(int value) {
        return value == CONTOUR_STYLE_LIQUID_GLASS ? CONTOUR_STYLE_LIQUID_GLASS : CONTOUR_STYLE_FROSTED;
    }
    public static final String LIGHT = "light_tile_background";
    public static final String LIGHT_OPACITY = "light_tile_background_opacity";
    public static final int LIGHT_OPACITY_DEFAULT = 15;
    public static final int LIGHT_OPACITY_MAX = 40;
    public static final String TILE_CORNERS = "control_center_tile_corners";
    public static final String TILE_FOREGROUND_BRIGHTNESS_ENABLED = "tile_foreground_brightness_enabled";
    public static final String TILE_FOREGROUND_BRIGHTNESS = "tile_foreground_brightness";
    public static final int TILE_FOREGROUND_BRIGHTNESS_DEFAULT = 100;
    public static int tileForegroundBrightness(int value) {
        return Math.round(Math.max(50, Math.min(100, value)) / 5f) * 5;
    }
    public static final String TILE_CORNER_PERCENT = "control_center_tile_corner_percent";
    public static final int TILE_CORNER_PERCENT_DEFAULT = 30;
    public static final int TILE_CORNER_PERCENT_MIN = 10;
    public static final int TILE_CORNER_PERCENT_MAX = 50;
    public static final String TILE_BACKGROUND_COLOR = "tile_background_color";
    public static final String TILE_BACKGROUND_SATURATION = "tile_background_saturation";
    public static final int TILE_BACKGROUND_SATURATION_DEFAULT = 50;
    public static final int TILE_BACKGROUND_SATURATION_MIN = 0;
    public static final int TILE_BACKGROUND_SATURATION_MAX = 100;
    public static final String NETWORK_DARK_SPINNER = "network_tile_dark_spinner_fix";
    public static final String DARKEN = "dark_mode_background_darken";
    public static final String CONTROL_CENTER_STYLE = "coloros_control_center_style";
    public static final String CONTROL_CENTER_ACTIVE_COLOR = "coloros_control_center_active_color";
    public static final int CONTROL_CENTER_ACTIVE_COLOR_DEFAULT = 0x80E6F2FF;
    public static int controlCenterStyle(SharedPreferences preferences) {
        return Math.max(0, Math.min(2, preferences.getInt(CONTROL_CENTER_STYLE,
                preferences.getBoolean(WHITE_ACTIVE, false) ? 1 : 0)));
    }
    public static final String WIFI_ACTIVITY = "status_bar_wifi_activity";
    public static final String WIFI_VERSION = "status_bar_wifi_version";
    public static final String STATUS_BAR_ICON_STYLE = "status_bar_icon_style";
    public static final String NETWORK_ICON_ORDER_ENABLED = "network_icon_order_enabled";
    public static final String MOBILE_SIGNAL_LEFT = "mobile_signal_left_of_wifi";
    public static final String NETWORK_ICON_ORDER = "network_icon_order";
    public static final String WHITE_ACTIVE = "white_active_tiles";
    public static final String WHITE_ACTIVE_OPACITY = "white_active_opacity";
    public static final int RADIANT_ACTIVE_OPACITY = 90;
    public static final String HEADS_UP_WIDTH = "wider_heads_up_notifications";
    public static final String NOTIFICATION_LIGHT = "notification_light_background";
    public static final String NOTIFICATION_LIGHT_MODE_ENABLED = "notification_light_background_light_enabled";
    public static final String NOTIFICATION_DARK_MODE_ENABLED = "notification_light_background_dark_enabled";
    public static final String NOTIFICATION_LIGHT_OPACITY_LIGHT = NotificationBackgroundOpacity.LIGHT;
    public static final String NOTIFICATION_LIGHT_OPACITY_DARK = NotificationBackgroundOpacity.DARK;
    public static final int NOTIFICATION_LIGHT_OPACITY_LIGHT_DEFAULT = NotificationBackgroundOpacity.LIGHT_DEFAULT;
    public static final int NOTIFICATION_LIGHT_OPACITY_DARK_DEFAULT = NotificationBackgroundOpacity.DARK_DEFAULT;
    public static final String NOTIFICATION_LIGHT_OPACITY = "notification_light_background_opacity";
    public static final String NOTIFICATION_BACKGROUND_COLOR = "notification_background_color";
    public static final String NOTIFICATION_BACKGROUND_SATURATION = "notification_background_saturation";
    public static final String NOTIFICATION_CUSTOM_CORNERS = "notification_custom_corners";
    public static final String NOTIFICATION_CORNER_PERCENT = "notification_corner_percent";
    public static final String NOTIFICATION_CORNERS = "larger_notification_corners";
    public static final String EMPTY_SHADE_SHRINK_FADE_ENABLED = "empty_shade_shrink_fade_enabled";
    public static final String EMPTY_SHADE_SHRINK_FADE_PERCENT = "empty_shade_shrink_fade_percent";
    public static final int EMPTY_SHADE_SHRINK_FADE_DEFAULT = 75;
    public static final int EMPTY_SHADE_SHRINK_FADE_MIN = 0;
    public static final int EMPTY_SHADE_SHRINK_FADE_MAX = 100;
    public static int emptyShadeShrinkFadePercent(int value) {
        return Math.max(EMPTY_SHADE_SHRINK_FADE_MIN, Math.min(EMPTY_SHADE_SHRINK_FADE_MAX, value));
    }
    public static final String NOTIFICATION_READ_LAYER_FIX = "notification_read_animation_layer_fix";
    public static final String ORIGINAL_NOTIFICATION_ICONS = "original_third_party_notification_icons";
    public static final String NATIVE_NOTIFICATION_EXPANSION = "native_notification_pull_expansion";
    public static final String MONOCHROME_NOTIFICATION_ACTIONS = "monochrome_notification_actions";
    public static final String DISABLE_GOOGLE_NOTIFICATION_SUGGESTIONS = "disable_google_notification_suggestions";
    public static final String MERGE_DUAL_SIGNAL = "merge_dual_sim_signal";
    public static final String SEPARATE_NETWORK_TYPE = "separate_network_type";
    public static final String BLUR_ENABLED = "qs_blur_radius_enabled";
    public static final String BLUR_RADIUS = "qs_blur_radius";
    public static final String NOTIFICATION_BLUR_ENABLED = "notification_blur_radius_enabled";
    public static final String NOTIFICATION_BLUR_RADIUS = "notification_blur_radius";
    public static final int NOTIFICATION_BLUR_DEFAULT = 15;
    public static final String BACKGROUND_SCALE_ENABLED = "qs_blur_scale_enabled";
    public static final String BACKGROUND_SCALE = "qs_blur_scale";
    public static final int BACKGROUND_SCALE_DEFAULT = 50;
    public static final int BACKGROUND_SCALE_MAX = 100;
    public static final String WALLPAPER_STARTUP_FIX = "wallpaper_startup_dim_fix";
    public static final String HIDE_GBOARD = "hide_gboard_enabled";
    public static final String HIDDEN_LAUNCHER_APPS = "hidden_launcher_apps";
    public static final String HIDDEN_LAUNCHER_APP_ORDER = "hidden_launcher_app_order";
    public static final String HIDDEN_LAUNCHER_APPS_ENABLED = "hidden_launcher_apps_enabled";
    public static final String HIDDEN_LAUNCHER_APPS_MIGRATED_TO_PRIVACY = "hidden_launcher_apps_migrated_to_privacy";
    public static final String FULLY_HIDDEN_APPS_ENABLED = FullyHiddenApps.ENABLED;
    public static final String FULLY_HIDDEN_APP_COMPONENTS = FullyHiddenApps.COMPONENTS;
    public static final String HIDE_ROOT_ENV_APPS_ENABLED = RootEnvironmentApps.ENABLED;
    public static final String HIDE_ROOT_ENV_APP_PACKAGES = RootEnvironmentApps.PACKAGES;
    public static final String COREPATCH_BYPASS_DOWNGRADE = CorePatchHooks.KEY_BYPASS_DOWNGRADE;
    public static final String COREPATCH_BYPASS_SIGNATURE = CorePatchHooks.KEY_BYPASS_SIGNATURE;
    public static final String COREPATCH_DISABLE_VERIFICATION_AGENT = CorePatchHooks.KEY_DISABLE_VERIFICATION_AGENT;
    public static final String DISABLE_FLAG_SECURE = DeviceRightsHooks.KEY_DISABLE_FLAG_SECURE;
    public static final String BLOCK_SCREENSHOT_EVENTS = DeviceRightsHooks.KEY_BLOCK_SCREENSHOT_EVENTS;
    public static final String HIDE_DEV_USB_DEBUG = DeviceRightsHooks.KEY_HIDE_DEV_USB_DEBUG;

    public static boolean hasPendingLegacyHiddenAppsMigration(SharedPreferences preferences) {
        if (preferences == null) return false;
        if (preferences.getBoolean(HIDDEN_LAUNCHER_APPS_MIGRATED_TO_PRIVACY, false)) return false;
        if (!preferences.getBoolean(HIDDEN_LAUNCHER_APPS_ENABLED, false)) return false;
        java.util.Set<String> legacy = preferences.getStringSet(HIDDEN_LAUNCHER_APPS, java.util.Collections.emptySet());
        return legacy != null && !legacy.isEmpty();
    }

    public static java.util.List<String> legacyHiddenAppsOrdered(SharedPreferences preferences) {
        if (!hasPendingLegacyHiddenAppsMigration(preferences)) return java.util.Collections.emptyList();
        return HiddenAppOrder.reconcile(
                preferences.getStringSet(HIDDEN_LAUNCHER_APPS, java.util.Collections.emptySet()),
                preferences.getString(HIDDEN_LAUNCHER_APP_ORDER, ""));
    }
    public static final String RECENTS_SWIPE_UP_KILL = "recents_swipe_up_kill_enabled";
    public static final String RECENTS_CORNER_ENABLED = "recents_corner_radius_enabled";
    public static final String RECENTS_CORNER_DP = "recents_corner_radius_dp";
    public static final String STACKED_RECENTS = "stacked_recents_enabled";
    public static final String RECENTS_SCROLL_TAP_INTERRUPT = "recents_scroll_tap_interrupt";
    public static final String RECENTS_HIDE_NOT_RUNNING = "recents_hide_not_running_enabled";
    public static final String FOLDER_PAGING = "folder_horizontal_paging";
    public static final String FIX_ICON_PACK_PREVIEW = "fix_icon_pack_preview";
    public static final String ICON_CONTOUR = "launcher_icon_contour";
    public static final String FOLDER_MENU_ALIGNMENT = "launcher_folder_menu_alignment";
    public static final String WIDGET_CONTOUR = "launcher_widget_contour";
    public static final String MENU_CONTOUR = "launcher_menu_contour";
    public static final String FOLDER_RESTORE_COLOR = "folder_restore_background_color";
    public static final String FOLDER_RADIUS_ENABLED = "folder_custom_radius_enabled";
    public static final String FOLDER_RADIUS = "folder_corner_radius_dp";
    public static final int FOLDER_RADIUS_DEFAULT = 12;
    public static final int FOLDER_RADIUS_MAX = 32;
    public static final String FOLDER_CENTER = "folder_vertical_center";
    public static final String FOLDER_CLOSE_TARGET = "folder_restore_close_animation_target";
    public static final String[] HIDE_STATUS_ICON_KEYS = {
            "status_icon_hide_zen", "status_icon_hide_vpn", "status_icon_hide_location",
            "status_icon_hide_cast", "status_icon_hide_hotspot",
            "status_icon_hide_screen_record", "status_icon_hide_camera", "status_icon_hide_microphone"
    };
    public static final String HIDE_LUNAR = "hide_control_center_lunar_date";
    public static final String WIFI_LABEL = "control_center_wifi_label";
    public static final String OPTIMIZE_2X1_TEXT = "optimize_2x1_text";
    public static final String ANIMATED_MUTE_SLASH = "animated_mute_slash";
    public static final String NETWORK_SPLIT_STYLE = "network_split_style";
    public static final String SPLIT_NETWORK_CARD = "split_network_card";
    public static final String FOLD_IDLE_MEDIA = "fold_idle_media";
    public static final String NETWORK_CARD_FOLD_MODE = "network_card_fold_mode";
    public static int networkCardFoldMode(SharedPreferences preferences) {
        return Math.max(0, Math.min(2, preferences.getInt(NETWORK_CARD_FOLD_MODE,
                preferences.getBoolean(FOLD_IDLE_MEDIA, false) ? 1 : 0)));
    }
    public static final String FIX_MEDIA_STARTUP = "fix_media_startup";
    public static final String FIX_MEDIA_SWIPE = "fix_media_swipe";
    public static final String NOTIFICATION_SWIPE_SEGMENTS = "notification_swipe_segments";
    public static final String CIRCLE_SMALL_TILES = "circle_small_tiles";
    public static final String OUTSIDE_SMALL_TILE_LABELS = "outside_small_tile_labels";
    public static final String HIDE_DISABLED_APPS = "hide_disabled_apps_enabled";
    public static final String BLOCK_STORE_SPLASH = "block_store_splash_ads";
    public static final String BLOCK_WEATHER_RECOMMENDATIONS = "block_weather_recommendations";
    public static final String SLIDER_ACTIVE_CORNERS = "slider_active_top_corners";
    public static final String STORE_EMPTY_HOME = "store_empty_home";
    public static final String STORE_HIDE_MINE_SUBSCRIBE_WISH = "store_hide_mine_subscribe_wish";
    public static final String STORE_HIDE_MINE_CAMPAIGN_QUICK_APP = "store_hide_mine_campaign_quick_app";
    public static final String STORE_HIDE_MINE_PHONE_CLEAR = "store_hide_mine_phone_clear";
    public static final String STORE_HIDE_MINE_RECOMMENDATIONS = "store_hide_mine_recommendations";
    public static final String STORE_HIDE_DETAIL_RECOMMENDATIONS = "store_hide_detail_recommendations";
    public static final String STORE_HIDE_DOWNLOAD_PAGE_RECOMMENDATIONS = "store_hide_download_page_recommendations";
    public static final String STORE_HIDE_UPDATE_PAGE_RECOMMENDATIONS = "store_hide_update_page_recommendations";
    public static final String STORE_CLEAN_SEARCH = "store_clean_search";
    public static final String STORE_HIDE_FEATURED = "store_hide_featured";
    public static final String STORE_HIDE_GAMES = "store_hide_games";
    public static final String STORE_HIDE_POPULAR = "store_hide_popular";
    public static final String STORE_HIDE_COMMUNITY = "store_hide_community";
    public static final String STORE_HIDE_DAILY = "store_hide_daily";
    public static final String STORE_HIDE_YOU_MAY_LIKE = "store_hide_you_may_like";
    public static final String STORE_HIDE_DOWNLOAD_RECOMMENDATIONS = "store_hide_download_recommendations";
    public static final String STORE_HIDE_STAR_APPS = "store_hide_star_apps";
    public static final String STORE_HIDE_HIGH_RATED = "store_hide_high_rated";
    public static final String STORE_HIDE_EVERYONE_WATCHING = "store_hide_everyone_watching";
    public static final String STORE_HIDE_SEARCH_HOT = "store_hide_search_hot";
    public static final String STORE_HIDE_SEARCH_RECOMMENDATIONS = "store_hide_search_recommendations";
    public static final String STORE_DETAIL_HIDE_SAME_MODEL = "store_detail_hide_same_model";
    public static final String STORE_DETAIL_HIDE_REVIEWS = "store_detail_hide_reviews";
    public static final String STORE_DETAIL_HIDE_TOPICS = "store_detail_hide_topics";
    public static final String STORE_EMPTY_APPLICATION_PAGE = "store_empty_application_page";
    public static final String INSTALLER_SKIP_WARNINGS = "installer_skip_warnings";
    public static final String BLOCK_WEATHER_ADS = "block_weather_ads";
    public static final String WEATHER_DARK_BACKGROUND = "weather_dark_background";
    public static final String WEATHER_COLOROS_BACKGROUND = "weather_coloros_background";
    public static final int BLUR_DEFAULT = 15;
    public static final int BLUR_MAX = 30;
    public static final int BLUR_SCALE = 10;
    public static final Uri URI = Uri.parse("content://dev.rikumi.flymemod.settings/control_center");
    private static final String CLOCK_SPACING_FORMAT_VERSION = "clock_spacing_format_version";

    public static final String ANDROID_VERSION_KERNEL = "android_version_kernel";
    public static final String STATUS_BATTERY_CAPACITY = "status_battery_capacity";

    private ModuleSettings() {}

    public static int networkSplitStyle(SharedPreferences preferences) {
        return preferences.getBoolean(SPLIT_NETWORK_CARD, false)
                ? 1 : 0;
    }

    public static SharedPreferences preferences(Context context) {
        SharedPreferences preferences = context.createDeviceProtectedStorageContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
        if (preferences.getInt(STATUS_BAR_ICON_STYLE, 0) == 3) {
            preferences.edit().putInt(STATUS_BAR_ICON_STYLE, 0).commit();
        }
        if (preferences.contains(NETWORK_ICON_ORDER_ENABLED)) {
            int order = preferences.getBoolean(NETWORK_ICON_ORDER_ENABLED, false)
                    ? preferences.getInt(NETWORK_ICON_ORDER, 2) == 1 ? 1 : 2 : 0;
            preferences.edit().putInt(NETWORK_ICON_ORDER, order).remove(NETWORK_ICON_ORDER_ENABLED).commit();
        }
        if (preferences.contains(NETWORK_ICON_ORDER)) {
            SharedPreferences.Editor editor = preferences.edit();
            if (!preferences.contains(MOBILE_SIGNAL_LEFT)) {
                editor.putBoolean(MOBILE_SIGNAL_LEFT, preferences.getInt(NETWORK_ICON_ORDER, 0) == 2);
            }
            editor.remove(NETWORK_ICON_ORDER).commit();
        }
        if (!preferences.contains(TICKER_LYRIC_AVOID) && preferences.contains("ticker_lyric_avoid")) {
            preferences.edit().putBoolean(TICKER_LYRIC_AVOID,
                    preferences.getInt("ticker_lyric_avoid", 0) == 1).remove("ticker_lyric_avoid").commit();
        }
        DesktopFeatureDefaults.initialize(preferences);
        if (!preferences.contains(NETWORK_CARD_FOLD_MODE)) {
            preferences.edit().putInt(NETWORK_CARD_FOLD_MODE,
                    preferences.getBoolean(FOLD_IDLE_MEDIA, false) ? 1 : 0).commit();
        }
        NotificationBackgroundOpacity.initialize(preferences);
        if (!preferences.contains(NOTIFICATION_LIGHT_MODE_ENABLED) || !preferences.contains(NOTIFICATION_DARK_MODE_ENABLED)) {
            boolean enabled = preferences.getBoolean(NOTIFICATION_LIGHT, false);
            SharedPreferences.Editor editor = preferences.edit();
            if (!preferences.contains(NOTIFICATION_LIGHT_MODE_ENABLED)) editor.putBoolean(NOTIFICATION_LIGHT_MODE_ENABLED, enabled);
            if (!preferences.contains(NOTIFICATION_DARK_MODE_ENABLED)) editor.putBoolean(NOTIFICATION_DARK_MODE_ENABLED, enabled);
            editor.commit();
        }
        if (!preferences.contains(NOTIFICATION_BLUR_ENABLED) || !preferences.contains(NOTIFICATION_BLUR_RADIUS)) {
            SharedPreferences.Editor editor = preferences.edit();
            if (!preferences.contains(NOTIFICATION_BLUR_ENABLED)) {
                editor.putBoolean(NOTIFICATION_BLUR_ENABLED, preferences.getBoolean(BLUR_ENABLED, false));
            }
            if (!preferences.contains(NOTIFICATION_BLUR_RADIUS)) {
                editor.putInt(NOTIFICATION_BLUR_RADIUS, preferences.getInt(BLUR_RADIUS, BLUR_DEFAULT));
            }
            editor.commit();
        }
        if(preferences.contains("launcher_folder_contour")) {
            preferences.edit().putBoolean(ICON_CONTOUR,preferences.getBoolean(ICON_CONTOUR,false)
                    ||preferences.getBoolean("launcher_folder_contour",false)).remove("launcher_folder_contour").commit();
        }
        BackGestureWidthSettings.initialize(context, preferences);
        RecentsCornerSettings.initialize(context, preferences);
        if (!preferences.contains(APP_IMMERSIVE_NAVIGATION_PACKAGES)) {
            preferences.edit().putStringSet(APP_IMMERSIVE_NAVIGATION_PACKAGES,
                    java.util.Collections.singleton("com.tencent.mm")).commit();
        }
        if (!preferences.contains(CONTROL_CENTER_STYLE)) {
            preferences.edit().putInt(CONTROL_CENTER_STYLE,
                    preferences.getBoolean(WHITE_ACTIVE, false) ? 1 : 0).commit();
        }
        if (!preferences.contains(TRUE_TONE_MODE)) {
            preferences.edit().putInt(TRUE_TONE_MODE,
                    preferences.getBoolean(PSEUDO_TRUE_TONE, false) ? TRUE_TONE_BRIGHTNESS : TRUE_TONE_OFF).commit();
        }
        if (!preferences.contains(SPLIT_NETWORK_CARD)) {
            int oldStyle = preferences.getInt(NETWORK_SPLIT_STYLE, 0);
            preferences.edit().putBoolean(SPLIT_NETWORK_CARD, oldStyle != 0).commit();
        }
        if (!preferences.contains("hidden_launcher_apps_migrated")) {
            java.util.Set<String> hidden = new java.util.HashSet<>(
                    preferences.getStringSet(HIDDEN_LAUNCHER_APPS, java.util.Collections.emptySet()));
            if (preferences.getBoolean(HIDE_GBOARD, false)) hidden.add("com.google.android.inputmethod.latin");
            preferences.edit().putStringSet(HIDDEN_LAUNCHER_APPS, hidden)
                    .putBoolean(HIDDEN_LAUNCHER_APPS_ENABLED, !hidden.isEmpty())
                    .putBoolean("hidden_launcher_apps_migrated", true).commit();
        }
        if(!preferences.contains(HIDDEN_LAUNCHER_APP_ORDER)) {
            preferences.edit().putString(HIDDEN_LAUNCHER_APP_ORDER,String.join("\n",HiddenAppOrder.reconcile(
                    preferences.getStringSet(HIDDEN_LAUNCHER_APPS,java.util.Collections.emptySet()),""))).commit();
        }
        int formatVersion = preferences.getInt(CLOCK_SPACING_FORMAT_VERSION, 0);
        if (formatVersion < 2) {
            SharedPreferences.Editor editor = preferences.edit();
            for (String key : new String[]{LOCK_CLOCK_SPACING, AOD_CLOCK_SPACING,
                    STATUS_BAR_CLOCK_SPACING, CONTROL_CENTER_CLOCK_SPACING}) {
                int oldTenths = preferences.getInt(key, 0);
                editor.putInt(key, Math.max(-10, Math.min(10, oldTenths * 10)));
            }
            editor.putInt(CLOCK_SPACING_FORMAT_VERSION, 2).commit();
            formatVersion = 2;
        }
        if (formatVersion < 3) {
            SharedPreferences.Editor editor = preferences.edit();
            if (preferences.getInt(LOCK_CLOCK_FONT, 0) == 0
                    && preferences.getInt(AOD_CLOCK_FONT, 0) != 0) {
                editor.putInt(LOCK_CLOCK_FONT, preferences.getInt(AOD_CLOCK_FONT, 0));
            }
            if (!preferences.getBoolean(LOCK_CLOCK_MONOSPACE, false)
                    && preferences.getBoolean(AOD_CLOCK_MONOSPACE, false)) {
                editor.putBoolean(LOCK_CLOCK_MONOSPACE, true);
            }
            if (!preferences.getBoolean(LOCK_CLOCK_SPACING_ENABLED, false)
                    && preferences.getBoolean(AOD_CLOCK_SPACING_ENABLED, false)) {
                editor.putBoolean(LOCK_CLOCK_SPACING_ENABLED, true);
                editor.putInt(LOCK_CLOCK_SPACING, preferences.getInt(AOD_CLOCK_SPACING, 0));
            }
            editor.putInt(CLOCK_SPACING_FORMAT_VERSION, 3).commit();
        }
        if (preferences.contains(NOTIFICATION_CORNERS)) {
            SharedPreferences.Editor editor = preferences.edit();
            if (!preferences.contains(NOTIFICATION_CUSTOM_CORNERS))
                editor.putBoolean(NOTIFICATION_CUSTOM_CORNERS, preferences.getBoolean(NOTIFICATION_CORNERS, false));
            if (!preferences.contains(NOTIFICATION_CORNER_PERCENT))
                editor.putInt(NOTIFICATION_CORNER_PERCENT, TILE_CORNER_PERCENT_DEFAULT);
            editor.remove(NOTIFICATION_CORNERS).commit();
        }
        if (!preferences.contains(HOME_ICON_MINIMUM_SIZE_SCALE)) {
            preferences.edit().putInt(HOME_ICON_MINIMUM_SIZE_SCALE, HOME_ICON_MINIMUM_SIZE_SCALE_DEFAULT).commit();
        }
        migrateStoreSettings(preferences);
        return preferences;
    }
    static void migrateStoreSettings(SharedPreferences preferences) {
        String[][] groups = {
                {STORE_EMPTY_HOME, STORE_EMPTY_APPLICATION_PAGE},
                {STORE_HIDE_MINE_RECOMMENDATIONS, STORE_HIDE_POPULAR, STORE_HIDE_COMMUNITY, STORE_HIDE_DAILY},
                {STORE_HIDE_DETAIL_RECOMMENDATIONS, STORE_DETAIL_HIDE_SAME_MODEL, STORE_DETAIL_HIDE_TOPICS, STORE_DETAIL_HIDE_REVIEWS},
                {STORE_HIDE_DOWNLOAD_PAGE_RECOMMENDATIONS, STORE_HIDE_YOU_MAY_LIKE, STORE_HIDE_DOWNLOAD_RECOMMENDATIONS},
                {STORE_HIDE_UPDATE_PAGE_RECOMMENDATIONS, STORE_HIDE_STAR_APPS, STORE_HIDE_HIGH_RATED, STORE_HIDE_EVERYONE_WATCHING},
                {STORE_CLEAN_SEARCH, STORE_HIDE_SEARCH_HOT, STORE_HIDE_SEARCH_RECOMMENDATIONS},
        };
        SharedPreferences.Editor editor = null;
        for (String[] group : groups) {
            // Existing grouped values, including explicit false, must never be overwritten.
            if (preferences.contains(group[0])) continue;
            boolean enabled = false;
            for (int i = 1; i < group.length; i++) enabled |= preferences.getBoolean(group[i], false);
            if (editor == null) editor = preferences.edit();
            editor.putBoolean(group[0], enabled);
        }
        if (editor != null) editor.commit();
    }
}
