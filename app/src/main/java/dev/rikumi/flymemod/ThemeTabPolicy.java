package dev.rikumi.flymemod;

final class ThemeTabPolicy {
    static boolean hasIconViewRules(String pkg) {
        return StepOsCompat.isGalleryPackage(pkg) || StepOsCompat.isStorePackage(pkg)
                || "com.android.packageinstaller".equals(pkg);
    }
    static boolean galleryIcon(String pkg, String id) {
        return StepOsCompat.isGalleryPackage(pkg) &&
                ("photo1".equals(id) || "album1".equals(id) || "time1".equals(id));
    }
    static boolean galleryText(String pkg, String id) {
        return StepOsCompat.isGalleryPackage(pkg) &&
                ("tab_name".equals(id) || "tab2_name".equals(id) || "tab3_name".equals(id));
    }
    static boolean storeIcon(String pkg, String id) {
        return StepOsCompat.isStorePackage(pkg) &&
                ("fixed_bottom_navigation_icon".equals(id) || "shifting_bottom_navigation_icon".equals(id));
    }
    static boolean installerUpgradeIcon(String pkg, String id) {
        return "com.android.packageinstaller".equals(pkg) && "update_logo".equals(id);
    }
    static boolean storeGlobalBackground(String pkg, String id) {
        return StepOsCompat.isStorePackage(pkg) &&
                ("bottom_navigation_bar_container".equals(id) || "bottom_navigation_bar_item_container".equals(id)
                        || "bottom_navigation_bar_overLay".equals(id));
    }
    static boolean primaryAttribute(String name) {
        return "colorPrimary".equals(name) || "colorAccent".equals(name) || "colorControlActivated".equals(name);
    }
}
