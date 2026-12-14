package dev.rikumi.flymemod;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class StatusBarIconStyle {
    static final int DEFAULT = 0, COLOR_OS = 1, COLOR_OS_VERTICAL = 2, HYPER_OS = 4;
    private static final Pattern WIFI = Pattern.compile("stat_sys_wifi(?:_[67])?_signal_(\\d+|null)(?:_.*)?");
    private static final Pattern MOBILE = Pattern.compile("stat_sys_signal[12]?_(\\d+|null)(?:_.*)?");
    record Signal(boolean wifi, int level, int maximum, boolean unavailable) {}
    static int clamp(int style) { return style == COLOR_OS || style == COLOR_OS_VERTICAL || style == HYPER_OS ? style : DEFAULT; }
    static Signal signal(String name) {
        if (name == null) return null;
        Matcher match = WIFI.matcher(name);
        boolean wifi = match.matches();
        if (!wifi) { match = MOBILE.matcher(name); if (!match.matches()) return null; }
        boolean unavailable = "null".equals(match.group(1));
        int maximum = wifi ? 3 : 5;
        int level;
        try {
            int raw = unavailable ? 0 : Integer.parseInt(match.group(1));
            // Flyme names its three physical Wi-Fi bars 2, 3 and 4; activity
            // layer-lists instead use logical names 1, 2, 3 (4 repeats full).
            boolean activity = wifi && name.matches(".*_\\d+_(?:fully_)?(?:in|out|inout)");
            level = Math.min(maximum, wifi && !activity ? Math.max(0, raw - 1) : raw);
        }
        catch (NumberFormatException error) { return null; }
        return new Signal(wifi, level, maximum, unavailable);
    }
    static Signal cellular(int encoded) {
        int value = encoded & 255;
        boolean unavailable = value == 99;
        if (value >= 90 && !unavailable) value -= 90;
        int maximum = Math.max(1, ((encoded >>> 8) & 255) - 1);
        if (maximum == 1) maximum = 4;
        // State 2 marks an unvalidated network, including a non-data SIM.
        // It does not mean that the SIM is absent. Only the empty level is unavailable.
        return new Signal(false, unavailable ? 0 : Math.max(0, Math.min(maximum, value)), maximum, unavailable);
    }
    static int bars(Signal signal, int count) {
        if (signal.wifi() && signal.maximum == 3 && count == 4) {
            if (signal.unavailable() || signal.level <= 0) return 0;
            // Optimistic 3 -> 4 mapping (1/2/3 -> 2/3/4) when live RSSI is unavailable.
            return Math.min(4, signal.level + 1);
        }
        return Math.round(signal.level * (float) count / signal.maximum);
    }
    static int optimisticWifiBars4(int rssi) {
        if (rssi >= -65) return 4;
        if (rssi >= -74) return 3;
        if (rssi >= -82) return 2;
        if (rssi >= -90) return 1;
        return 0;
    }
    static boolean isValidWifiRssi(int rssi) {
        return rssi >= -120 && rssi <= 0;
    }
}
