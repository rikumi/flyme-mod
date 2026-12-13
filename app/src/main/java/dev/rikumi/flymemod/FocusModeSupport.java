package dev.rikumi.flymemod;

import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.service.quicksettings.TileService;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class FocusModeSupport {
    enum FocusKind {
        DND,
        SLEEP,
        DRIVE,
    }

    record FocusSnapshot(boolean enabled, FocusKind kind, String name, String subtitle, String ruleId) {}

    static final int RADIANT_BLUE = 0xFF0066FF;
    static final int RADIANT_PURPLE = 0xFF5A47FF;
    static final int RADIANT_YELLOW = 0xFFEBAB22;

    private static final String PREF_LAST_KIND = "focus_dnd_last_kind";
    private static final String PREF_LAST_NAME = "focus_dnd_last_name";
    private static final Pattern NAME_PATTERN = Pattern.compile("(?:name|title)=([^,}\\]\\n]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ID_PATTERN = Pattern.compile("(?:ruleId|id)=([^,}\\]\\n]+)", Pattern.CASE_INSENSITIVE);

    private FocusModeSupport() {}

    static FocusKind classify(String ruleId, String name, String iconName, boolean driving) {
        if (driving) return FocusKind.DRIVE;
        String id = ruleId == null ? "" : ruleId.toLowerCase(Locale.ROOT);
        String label = name == null ? "" : name.toLowerCase(Locale.ROOT);
        String icon = iconName == null ? "" : iconName.toLowerCase(Locale.ROOT);
        if (id.contains("drive") || label.contains("驾驶") || label.contains("駕駛") || label.contains("driv")
                || icon.contains("drive") || icon.contains("car")) {
            return FocusKind.DRIVE;
        }
        if (id.contains("sleep") || id.contains("bedtime") || label.contains("睡眠") || label.contains("sleep")
                || label.contains("bedtime") || icon.contains("sleep") || icon.contains("moon")) {
            return FocusKind.SLEEP;
        }
        return FocusKind.DND;
    }

    static int radiantColor(FocusKind kind) {
        return switch (kind) {
            case SLEEP -> RADIANT_PURPLE;
            case DRIVE -> RADIANT_YELLOW;
            case DND -> RADIANT_BLUE;
        };
    }

    static int iconRes(FocusKind kind) {
        return switch (kind) {
            case SLEEP -> R.drawable.ic_focus_sleep;
            case DRIVE -> R.drawable.ic_focus_drive;
            case DND -> R.drawable.ic_module_dnd;
        };
    }

    static String defaultLabel(Context context, FocusKind kind) {
        return switch (kind) {
            case SLEEP -> "睡眠";
            case DRIVE -> "驾驶模式";
            case DND -> context.getString(R.string.dnd_tile);
        };
    }

    static boolean isSystemDndEnabled(Context context) {
        try {
            int zen = Settings.Global.getInt(context.getContentResolver(), "zen_mode", -1);
            if (zen >= 0) return zen != 0;
        } catch (RuntimeException ignored) {}
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null) {
            try { return nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL; }
            catch (RuntimeException ignored) {}
        }
        return false;
    }

    static void saveLastFocus(Context context, FocusKind kind, String name) {
        if (kind == null) return;
        SharedPreferences prefs = ModuleSettings.preferences(context);
        SharedPreferences.Editor ed = prefs.edit().putString(PREF_LAST_KIND, kind.name());
        if (name != null && !name.isBlank()) ed.putString(PREF_LAST_NAME, name);
        ed.apply();
    }

    static FocusSnapshot loadLastOrDefault(Context context, boolean enabled, boolean useRemembered) {
        FocusKind kind = FocusKind.DND;
        String name = context.getString(R.string.focus_dnd_tile);
        if (useRemembered) {
            SharedPreferences prefs = ModuleSettings.preferences(context);
            String savedKind = prefs.getString(PREF_LAST_KIND, null);
            if (savedKind != null) {
                try { kind = FocusKind.valueOf(savedKind); }
                catch (IllegalArgumentException ignored) {}
            }
            String savedName = prefs.getString(PREF_LAST_NAME, null);
            name = (savedName != null && !savedName.isBlank()) ? savedName : defaultLabel(context, kind);
        }
        return new FocusSnapshot(enabled, kind, name, enabled ? "已开启" : "已关闭", null);
    }

    static FocusSnapshot queryViaRoot(Context context) {
        String zenOut = SystemSettingsKt.runRoot("settings get global zen_mode");
        if (zenOut == null) return null;
        boolean enabled;
        try { enabled = Integer.parseInt(zenOut.trim()) != 0; }
        catch (NumberFormatException ignored) { enabled = isSystemDndEnabled(context); }
        String dump = SystemSettingsKt.runRoot("dumpsys notification --noredact | grep -iE 'FocusMode|ZenRule|zenMode|manualRule|automaticRules' | head -n 40");
        FocusSnapshot parsed = parseRootDump(context, enabled, dump);
        if (parsed != null) {
            saveLastFocus(context, parsed.kind(), parsed.name());
            return parsed;
        }
        return loadLastOrDefault(context, enabled, true);
    }

    static FocusSnapshot parseRootDump(Context context, boolean enabled, String dump) {
        if (dump == null || dump.isBlank()) return null;
        String matchedLine = null;
        for (String raw : dump.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.contains("FocusMode") || (line.contains("enabled=true") && line.contains("ZenRule"))) {
                matchedLine = line;
                if (line.contains("FocusMode") || line.contains("snoozing=false")) break;
            }
        }
        if (matchedLine == null) return null;
        String ruleId = extractGroup(ID_PATTERN, matchedLine);
        String name = extractGroup(NAME_PATTERN, matchedLine);
        boolean driving = matchedLine.toLowerCase(Locale.ROOT).contains("drivingmode=true")
                || matchedLine.toLowerCase(Locale.ROOT).contains("isdriving=true");
        FocusKind kind = classify(ruleId, name, null, driving);
        String finalName = (name != null && !name.isBlank() && !"null".equalsIgnoreCase(name))
                ? name : defaultLabel(context, kind);
        return new FocusSnapshot(enabled, kind, finalName, enabled ? "已开启" : "已关闭", ruleId);
    }

    private static String extractGroup(Pattern pattern, String input) {
        Matcher m = pattern.matcher(input);
        return m.find() ? m.group(1).trim().replace("\"", "") : null;
    }

    static boolean toggleViaPolicyOrRoot(Context context, boolean targetEnabled) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null && nm.isNotificationPolicyAccessGranted()) {
            try {
                nm.setInterruptionFilter(targetEnabled
                        ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        : NotificationManager.INTERRUPTION_FILTER_ALL);
                return true;
            } catch (RuntimeException ignored) {}
        }
        String cmd = targetEnabled ? "cmd notification set_dnd priority" : "cmd notification set_dnd off";
        return SystemSettingsKt.runRoot(cmd) != null;
    }

    static boolean launchActivityAndCollapse(TileService service, List<Intent> candidates) {
        for (Intent intent : candidates) {
            if (intent == null) continue;
            Intent copy = new Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    PendingIntent pi = PendingIntent.getActivity(service, copy.hashCode(), copy,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                    service.startActivityAndCollapse(pi);
                } else {
                    @SuppressWarnings("deprecation")
                    Runnable launch = () -> service.startActivityAndCollapse(copy);
                    launch.run();
                }
                return true;
            } catch (RuntimeException ignored) {}
        }
        return false;
    }

    static boolean openDndSettings(TileService service) {
        return launchActivityAndCollapse(service, List.of(
                new Intent("android.settings.ZEN_MODE_SETTINGS"),
                new Intent(Settings.ACTION_SOUND_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS)
        ));
    }
}
