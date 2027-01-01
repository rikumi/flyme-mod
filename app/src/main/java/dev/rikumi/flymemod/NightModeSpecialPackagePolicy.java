package dev.rikumi.flymemod;

import java.util.Set;

final class NightModeSpecialPackagePolicy {
    private static final Set<String> NATIVE_DARK = Set.of(
            "com.android.dialer", "com.meizu.mznfcpay", "com.stepos.wallet", "com.android.vending",
            "com.android.settings", "com.android.alarmclock",
            "com.meizu.media.gallery", "com.stepos.media.gallery",
            "com.meizu.filemanager", "com.stepos.filemanager",
            "com.meizu.media.camera", "com.stepos.media.camera",
            "com.android.mms", "com.android.traceur",
            "com.meizu.mstore", "com.stepos.appstore");

    static boolean nativeDark(String pkg) { return NATIVE_DARK.contains(pkg); }
}
