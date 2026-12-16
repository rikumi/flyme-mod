package dev.rikumi.flymemod;

import android.content.SharedPreferences;

/** Notification percentages map brightness from charcoal gray (#1A1A1A) to white (#FFFFFF) at fixed opacity. */
final class NotificationBackgroundOpacity {
    static final String LIGHT = "notification_light_background_opacity_light";
    static final String DARK = "notification_light_background_opacity_dark";
    static final int LIGHT_DEFAULT = 70, DARK_DEFAULT = 15;
    static final int MIN_CHANNEL = 0x1A, MAX_CHANNEL = 0xFF;
    static final int BLUR_ALPHA = 0xB2, SOLID_ALPHA = 0xFF;
    static int clamp(int value) { return Math.max(0, Math.min(100, value)); }
    static int effective(int light, int dark, boolean night) { return clamp(night ? dark : light); }
    static int color(int value, boolean blur) {
        int clamped = clamp(value);
        int channel = MIN_CHANNEL + Math.round((MAX_CHANNEL - MIN_CHANNEL) * clamped / 100f);
        int alpha = blur ? BLUR_ALPHA : SOLID_ALPHA;
        return (alpha << 24) | (channel << 16) | (channel << 8) | channel;
    }
    static void initialize(SharedPreferences preferences) {
        if (preferences.contains(LIGHT) && preferences.contains(DARK)) return;
        boolean hasLegacy = preferences.contains("notification_light_background_opacity");
        int legacy = hasLegacy ? preferences.getInt("notification_light_background_opacity", DARK_DEFAULT) : 0;
        SharedPreferences.Editor editor = preferences.edit();
        // Preserve each theme's exact previous appearance, even values between slider steps.
        if (!preferences.contains(LIGHT)) {
            editor.putInt(LIGHT, hasLegacy ? LightBackgroundOpacity.effective(legacy, false) : LIGHT_DEFAULT);
        }
        if (!preferences.contains(DARK)) {
            editor.putInt(DARK, hasLegacy ? LightBackgroundOpacity.effective(legacy, true) : DARK_DEFAULT);
        }
        editor.commit();
    }
    private NotificationBackgroundOpacity() {}
}
