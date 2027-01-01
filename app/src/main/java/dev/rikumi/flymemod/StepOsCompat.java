package dev.rikumi.flymemod;

import android.content.res.Resources;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dual-stack compatibility layer for original Flyme 12.x and StepAOS 1.x system packages.
 * On stock Flyme, {@link #wrapClassLoader(String, ClassLoader)} returns the original ClassLoader
 * directly with zero runtime overhead.
 */
final class StepOsCompat {
    private static final String STEPOS_SYSUI_MARKER = "com.stepos.systemui.controlcenter.phone.CenterController";
    private static final String STEPOS_SERVER_MARKER = "com.android.server.wm.StepOSFeatureFactory";
    private static final String STEPOS_LAUNCHER_MARKER = "com.stepos.launcher.LauncherApplication";
    private static final String STEPOS_SETTINGS_MARKER = "com.stepos.settings.StepOSSettingsApplication";
    private static final String STEPOS_INSTALLER_MARKER = "com.android.packageinstaller.StepOSPackageInstallerActivity";
    private static final Map<String, String> EXACT_CLASS_MAP;

    static {
        Map<String, String> map = new HashMap<>();
        // SystemUI
        map.put("com.flyme.systemui.controlcenter.phone.MzQQSPanel",
                "com.stepos.systemui.controlcenter.phone.StepOSQQSPanel");
        map.put("com.flyme.systemui.controlcenter.phone.MzQQSPanelController",
                "com.stepos.systemui.controlcenter.phone.StepOSQQSPanelController");
        map.put("com.flyme.systemui.controlcenter.phone.MzQSPanel",
                "com.stepos.systemui.controlcenter.phone.StepOSQSPanel");
        map.put("com.flyme.systemui.controlcenter.phone.MzQSPanelController",
                "com.stepos.systemui.controlcenter.phone.StepOSQSPanelController");
        map.put("com.flyme.systemui.controlcenter.phone.MzQSContainerImpl",
                "com.stepos.systemui.controlcenter.phone.StepOSQSContainerImpl");
        map.put("com.flyme.systemui.controlcenter.qs.customize.MzQSCustomizer",
                "com.stepos.systemui.controlcenter.qs.customize.StepOSQSCustomizer");
        map.put("com.flyme.systemui.controlcenter.qs.customize.MzQSCustomizerController",
                "com.stepos.systemui.controlcenter.qs.customize.StepOSQSCustomizerController");
        map.put("com.flyme.systemui.qs.MzQSImpl",
                "com.stepos.systemui.qs.StepOSQSImpl");
        map.put("com.flyme.systemui.qs.MzQSFragmentLegacy",
                "com.stepos.systemui.qs.StepOSQSFragmentLegacy");
        map.put("com.flyme.systemui.qs.dagger.MzQsFragmentComponent",
                "com.stepos.systemui.qs.dagger.StepOSQsFragmentComponent");
        map.put("com.flyme.systemui.statusbar.phone.MzTextClockAlignBottom",
                "com.stepos.systemui.statusbar.phone.StepOSTextClockAlignBottom");
        map.put("com.flyme.systemui.utils.MzBlurUtils",
                "com.stepos.systemui.utils.StepOSBlurUtils");
        map.put("com.flyme.systemui.controlcenter.ui.binder.MzRootContainerBlurBinder",
                "com.stepos.systemui.controlcenter.ui.binder.StepOSRootContainerBlurBinder");
        map.put("com.meizu.common.animator.MzPressAnimationHelper",
                "com.stepos.common.animator.StepOSPressAnimationHelper");
        map.put("com.flyme.systemui.qs.tileimpl.FlymeCustomQSTileView",
                "com.stepos.systemui.qs.tileimpl.StepOSCustomQSTileView");
        map.put("com.flyme.systemui.biometrics.FlymeFpAuthAnimView",
                "com.stepos.systemui.biometrics.StepOSFpAuthAnimView");
        map.put("com.flyme.systemui.statusbar.net.mobile.ui.view.FlymeModernStatusBarMobileView",
                "com.stepos.systemui.statusbar.net.mobile.ui.view.StepOSModernStatusBarMobileView");
        map.put("com.flyme.systemui.statusbar.net.wifi.FlymeStatusBarWifiView",
                "com.stepos.systemui.statusbar.net.wifi.StepOSStatusBarWifiView");
        map.put("com.flyme.systemui.statusbar.net.mobile.ui.binder.FlymeMobileIconBinder",
                "com.stepos.systemui.statusbar.net.mobile.ui.binder.StepOSMobileIconBinder");
        map.put("com.flyme.systemui.privacy.FlymeOngoingPrivacyChip",
                "com.stepos.systemui.privacy.StepOSOngoingPrivacyChip");
        map.put("com.flyme.systemui.statusbar.ticker.FlymeMarqueeTicker",
                "com.stepos.systemui.statusbar.ticker.StepOSMarqueeTicker");
        map.put("com.flyme.systemui.statusbar.ticker.FlymeTickerEx",
                "com.stepos.systemui.statusbar.ticker.StepOSTickerEx");
        map.put("com.flyme.statusbar.battery.FlymeBatteryMeterView",
                "com.stepos.statusbar.battery.StepOSBatteryMeterView");
        map.put("com.flyme.notification.utils.FlymeNotificationIconUtils",
                "com.stepos.notification.utils.StepOSNotificationIconUtils");
        map.put("com.flyme.keyguard.clock.FlymeDigitalClockLockScreen",
                "com.stepos.keyguard.clock.StepOSDigitalClockLockScreen");
        map.put("com.flyme.keyguard.clock.FlymeDigitalClockForLockScreenExt",
                "com.stepos.keyguard.clock.StepOSDigitalClockForLockScreenExt");
        map.put("com.flyme.systemui.clock.viewmodel.ClockContainerViewModel",
                "com.stepos.systemui.keyguard.ui.viewmodel.ClockContainerViewModel");
        map.put("com.flyme.aod.ui.viewmodel.ClockContainerViewModel",
                "com.stepos.systemui.keyguard.ui.viewmodel.ClockContainerViewModel");
        map.put("com.flyme.keyguard.ui.viewmodel.ClockContainerViewModel",
                "com.stepos.systemui.keyguard.ui.viewmodel.ClockContainerViewModel");

        // system_server (WindowManager / small window / gesture)
        map.put("com.android.server.wm.FlymeWindowControllerBase",
                "com.android.server.wm.StepOSWindowControllerBase");
        map.put("com.android.server.wm.FlymeMiniWindowControllerImpl",
                "com.android.server.wm.StepOSMiniWindowControllerImpl");
        map.put("com.android.server.wm.FlymeFreeFormWindowControllerImpl",
                "com.android.server.wm.StepOSFreeFormWindowControllerImpl");
        map.put("com.android.server.wm.FlymeWeltWindowControllerImpl",
                "com.android.server.wm.StepOSWeltWindowControllerImpl");
        map.put("com.android.server.wm.FlymePinWindowControllerImpl",
                "com.android.server.wm.StepOSPinWindowControllerImpl");
        map.put("com.android.server.wm.FlymeFeatureFactory",
                "com.android.server.wm.StepOSFeatureFactory");
        map.put("com.android.server.wm.FlymeWindowInfo",
                "com.android.server.wm.StepOSWindowInfo");
        map.put("com.android.server.wm.FlymeFloatWindowInfo",
                "com.android.server.wm.StepOSFloatWindowInfo");
        map.put("com.android.server.wm.FlymePinWindowInfo",
                "com.android.server.wm.StepOSPinWindowInfo");
        map.put("com.android.server.wm.FlymeMiniWindowInfo",
                "com.android.server.wm.StepOSMiniWindowInfo");
        map.put("com.android.server.wm.FlymeTaskExt",
                "com.android.server.wm.StepOSTaskExtImpl");
        map.put("com.android.server.policy.gesture.SystemGesture",
                "com.android.server.policy.gesture.StepOSSystemGesture");

        // Launcher (StepOSLauncher / com.android.launcher3)
        map.put("com.meizu.flyme.launcher.MzLauncher",
                "com.stepos.launcher.StepOSLauncher");
        map.put("com.meizu.flyme.launcher.folder.FlymeFolder",
                "com.stepos.launcher.folder.StepOSFolder");
        map.put("com.meizu.flyme.launcher.folder.MzFolderHelper",
                "com.stepos.launcher.folder.StepOSFolderHelper");
        map.put("com.meizu.flyme.launcher.folder.MzFolderIconHelper",
                "com.stepos.launcher.folder.StepOSFolderIconHelper");
        map.put("com.meizu.flyme.launcher.folder.MzFolderPagedViewHelper",
                "com.stepos.launcher.folder.StepOSFolderPagedViewHelper");
        map.put("com.meizu.flyme.launcher.folder.MzFolderScrollView",
                "com.stepos.launcher.folder.StepOSFolderScrollView");
        map.put("com.meizu.flyme.launcher.utils.MzFolderAnimationUtils",
                "com.stepos.launcher.utils.StepOSFolderAnimationUtils");
        map.put("com.meizu.flyme.launcher.utils.MzCommonUtils",
                "com.stepos.launcher.utils.StepOSCommonUtils");
        map.put("com.meizu.flyme.launcher.view.MzIconPageIndicator",
                "com.stepos.launcher.view.StepOSIconPageIndicator");
        map.put("com.meizu.flyme.launcher.view.indicator.FlymeWorkspaceIndicatorView",
                "com.stepos.launcher.view.indicator.StepOSWorkspaceIndicatorView");
        map.put("com.meizu.flyme.launcher.quickstep.util.FlymeRectFSpringAnim",
                "com.stepos.launcher.quickstep.util.StepOSRectFSpringAnim");
        map.put("com.meizu.flyme.launcher.quickstep.util.FlymeSpringConfig",
                "com.stepos.launcher.quickstep.util.StepOSSpringConfig");
        map.put("com.meizu.flyme.launcher.quickstep.util.FlymeSpringConstants",
                "com.stepos.launcher.quickstep.util.StepOSSpringConstants");
        map.put("com.meizu.flyme.launcher.utils.FlymeWidgetUtils",
                "com.stepos.launcher.utils.StepOSWidgetUtils");
        map.put("com.meizu.flyme.launcher.widget.BaseFlymeAppWidgetHostView",
                "com.stepos.launcher.widget.BaseStepOSAppWidgetHostView");
        map.put("com.meizu.flyme.launcher.widget.FlymeLauncherAppWidgetHostView",
                "com.stepos.launcher.widget.StepOSLauncherAppWidgetHostView");
        map.put("com.meizu.flyme.launcher.widget.view.FlymeWidgetTitleContainer",
                "com.stepos.launcher.widget.view.StepOSWidgetTitleContainer");
        map.put("com.meizu.flyme.launcher.view.FlymeTopFunctionGroupLayout",
                "com.stepos.launcher.view.StepOSTopFunctionGroupLayout");
        map.put("com.meizu.flyme.launcher.view.MzBottomFunctionGroupLayout",
                "com.stepos.launcher.view.StepOSBottomFunctionGroupLayout");
        map.put("com.meizu.flyme.launcher.backup.MzLauncherBackupHelper",
                "com.stepos.launcher.backup.StepOSLauncherBackupHelper");
        map.put("com.meizu.flyme.launcher.deviceprofile.FlymeDeviceProfile",
                "com.stepos.launcher.deviceprofile.StepOSDeviceProfile");
        map.put("com.meizu.flyme.launcher.bubbletextview.FlymeAppBubbleTextView",
                "com.stepos.launcher.bubbletextview.StepOSAppBubbleTextView");
        map.put("com.meizu.flyme.launcher.view.MzIconPacksContainer",
                "com.stepos.launcher.view.StepOSIconPacksContainer");
        map.put("com.meizu.flyme.launcher.view.MzLauncherIconPanelLayout",
                "com.stepos.launcher.view.StepOSLauncherIconPanelLayout");
        map.put("com.meizu.flyme.view.SystemShortcutContainer",
                "com.stepos.launcher.popup.view.SystemShortcutContainer");

        // Settings
        map.put("com.meizu.settings.FlymeSettingsApplication",
                "com.stepos.settings.StepOSSettingsApplication");
        map.put("com.meizu.settings.display.MzDisplayModeSettings",
                "com.stepos.settings.display.StepOSDisplayModeSettings");
        map.put("com.meizu.settings.fingerprint.FlymeFingerprintManagementFragment",
                "com.stepos.settings.fingerprint.StepOSFingerprintManagementFragment");
        map.put("com.meizu.settings.MzSettingsActivity",
                "com.stepos.settings.StepOSSettingsActivity");
        map.put("com.meizu.settings.deviceinfo.FlymeAndroidVersionFragment",
                "com.stepos.settings.deviceinfo.StepOSAndroidVersionFragment");
        map.put("com.meizu.settings.deviceinfo.FlymeStatus",
                "com.stepos.settings.deviceinfo.StepOSStatus");
        map.put("com.meizu.settings.coloradjust.MzBreakerSeekbar",
                "com.stepos.settings.coloradjust.StepOSBreakerSeekbar");

        // Camera
        map.put("com.meizu.camera.customtag.MeizuTag",
                "com.stepos.camera.customtag.StepTag");
        map.put("com.meizu.media.camera.MzCamModule",
                "com.stepos.media.camera.SteposCamModule");
        map.put("com.meizu.media.camera.MzUIController",
                "com.stepos.media.camera.SteposUIController");
        map.put("com.meizu.media.camera.impl.MzCamControllerImpl",
                "com.stepos.media.camera.impl.SteposCamControllerImpl");
        map.put("com.meizu.media.camera.ui.MzCommonUI",
                "com.stepos.media.camera.ui.SteposCommonUI");
        map.put("com.meizu.media.camera.ui.MzCamUI",
                "com.stepos.media.camera.ui.SteposCamUI");
        map.put("com.meizu.media.camera.ui.MzFilterUI",
                "com.stepos.media.camera.ui.SteposFilterUI");
        map.put("com.meizu.media.camera.ui.MzSettingUI",
                "com.stepos.media.camera.ui.SteposSettingUI");
        map.put("com.meizu.media.camera.ui.MzZoomUI",
                "com.stepos.media.camera.ui.SteposZoomUI");
        map.put("com.meizu.media.camera.MzFacebeautyManager",
                "com.stepos.media.camera.SteposFacebeautyManager");
        map.put("com.meizu.media.camera.livephoto.MzLivePhotoHandler",
                "com.stepos.media.camera.livephoto.LivePhotoHandler");
        map.put("com.meizu.media.camera.views.MzSmartbarContainer",
                "com.stepos.media.camera.views.SteposSmartbarContainer");
        map.put("com.meizu.media.camera.Contants",
                "com.stepos.media.camera.util.Contants");

        // PackageInstaller
        map.put("com.android.packageinstaller.FlymePackageInstallerActivity",
                "com.android.packageinstaller.StepOSPackageInstallerActivity");
        map.put("com.meizu.flyme.openidsdk.com.meizu.mzstore.MzStoreAppInfo",
                "com.stepos.appstore.StepStoreAppInfo");

        // Weather
        map.put("com.meizu.flyme.weather.common.IWeatherInformationService",
                "com.stepos.weather.common.IWeatherInformationService");

        EXACT_CLASS_MAP = Collections.unmodifiableMap(map);
    }

    private static final String[][] PREFIX_MAP = {
            {"com.flyme.systemui.", "com.stepos.systemui."},
            {"com.meizu.systemui.", "com.stepos.systemui."},
            {"com.flyme.systemuieditor.", "com.stepos.systemuieditor."},
            {"com.flyme.systemuitools.", "com.stepos.systemuitools."},
            {"com.flyme.systemuiex.", "com.stepos.systemuiex."},
            {"com.flyme.aod.", "com.stepos.aod."},
            {"com.flyme.keyguard.", "com.stepos.keyguard."},
            {"com.flyme.notification.", "com.stepos.notification."},
            {"com.flyme.qs.", "com.stepos.qs."},
            {"com.flyme.statusbar.", "com.stepos.statusbar."},
            {"com.meizu.common.", "com.stepos.common."},
            {"com.meizu.flyme.launcher.", "com.stepos.launcher."},
            {"com.meizu.settings.", "com.stepos.settings."},
            {"com.meizu.safe.", "com.stepos.safe."},
            {"com.meizu.media.camera.", "com.stepos.media.camera."},
            {"com.meizu.camera.", "com.stepos.camera."},
            {"com.meizu.media.toolkit.", "com.stepos.media.toolkit."},
            {"com.meizu.media.gallery.", "com.stepos.media.gallery."},
            {"com.meizu.mstore.", "com.stepos.stepstore."},
            {"com.meizu.flyme.appcenter.", "com.stepos.appcenter."},
            {"com.meizu.cloud.", "com.stepos.cloud."},
            {"com.meizu.advertise.", "com.stepos.advertise."},
            {"com.hy.weather.mz.", "com.hy.weather.stepos."},
            {"com.meizu.flyme.sdkstage.", "com.stepos.sdkstage."},
            {"flyme.support.", "stepos.support."},
    };

    private StepOsCompat() {}

    static boolean isSystemUiEditorPackage(String packageName) {
        return "com.flyme.systemuieditor".equals(packageName)
                || "com.stepos.systemuieditor".equals(packageName);
    }

    static boolean isSystemUiExPackage(String packageName) {
        return "com.flyme.systemuiex".equals(packageName)
                || "com.stepos.systemuiex".equals(packageName);
    }

    static boolean isSystemUiToolsPackage(String packageName) {
        return "com.flyme.systemuitools".equals(packageName)
                || "com.stepos.systemuitools".equals(packageName);
    }

    static boolean isLauncherPackageName(String packageName) {
        return "com.meizu.flyme.launcher".equals(packageName)
                || "com.android.launcher3".equals(packageName);
    }

    static boolean isLauncherPackage(String packageName, ClassLoader loader) {
        if ("com.meizu.flyme.launcher".equals(packageName)) return true;
        return "com.android.launcher3".equals(packageName) && hasClass(loader, STEPOS_LAUNCHER_MARKER);
    }

    static boolean isCameraPackage(String packageName) {
        return "com.meizu.media.camera".equals(packageName)
                || "com.stepos.media.camera".equals(packageName);
    }

    static boolean isGalleryPackage(String packageName) {
        return "com.meizu.media.gallery".equals(packageName)
                || "com.stepos.media.gallery".equals(packageName);
    }

    static boolean isStorePackage(String packageName) {
        return "com.meizu.mstore".equals(packageName)
                || "com.stepos.appstore".equals(packageName);
    }

    static boolean isWeatherPackage(String packageName) {
        return "com.meizu.flyme.weather".equals(packageName)
                || "com.stepos.weather".equals(packageName);
    }

    static boolean isSdkStagePackage(String packageName) {
        return "com.meizu.flyme.sdkstage".equals(packageName)
                || "com.stepos.sdkstage".equals(packageName);
    }

    static boolean isSafePackage(String packageName) {
        return "com.meizu.safe".equals(packageName)
                || "com.stepos.safe".equals(packageName);
    }

    static boolean isBatteryPackage(String packageName) {
        return "com.meizu.battery".equals(packageName)
                || "com.stepos.battery".equals(packageName);
    }

    static boolean isConnectivityPackage(String packageName) {
        return "com.meizu.connectivitysettings".equals(packageName)
                || "com.stepos.connectivitysettings".equals(packageName);
    }

    static boolean isStepOsPackage(String packageName) {
        return packageName != null && packageName.startsWith("com.stepos.");
    }

    static boolean isFirstPartyPackage(String packageName) {
        return packageName != null
                && (packageName.startsWith("com.meizu.")
                || packageName.startsWith("com.flyme.")
                || packageName.startsWith("com.stepos."));
    }

    private static volatile Boolean cachedStepOsSystemUiInstalled;

    /**
     * Checks from any app/UI process whether the active SystemUI on the device is StepAOS SystemUI.
     */
    static boolean isStepOsSystemUiInstalled(android.content.Context context) {
        Boolean cached = cachedStepOsSystemUiInstalled;
        if (cached != null) return cached;
        if (context == null) return false;
        boolean found = false;
        try {
            android.content.pm.PackageManager pm = context.getPackageManager();
            android.content.res.Resources sysuiRes = pm.getResourcesForApplication("com.android.systemui");
            if (sysuiRes != null && sysuiRes.getIdentifier("stepos_qs_root", "id", "com.android.systemui") != 0) {
                found = true;
            }
        } catch (Throwable ignored) {}
        if (!found) {
            try {
                context.getPackageManager().getPackageInfo("com.stepos.systemuiex", 0);
                found = true;
            } catch (Throwable ignored) {}
        }
        cachedStepOsSystemUiInstalled = found;
        return found;
    }

    private static boolean hasClass(ClassLoader loader, String className) {
        if (loader == null) return false;
        try {
            Class.forName(className, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    static boolean isStepOsSystemUi(ClassLoader loader) {
        if (loader == null) return false;
        if (loader instanceof StepOsClassLoader) return true;
        return hasClass(loader, STEPOS_SYSUI_MARKER);
    }

    static boolean isStepOsSystemServer(ClassLoader loader) {
        return hasClass(loader, STEPOS_SERVER_MARKER);
    }

    static ClassLoader wrapClassLoader(String packageName, ClassLoader delegate) {
        if (delegate == null || delegate instanceof StepOsClassLoader) return delegate;
        boolean stepOs = isStepOsPackage(packageName)
                || ("com.android.systemui".equals(packageName) && hasClass(delegate, STEPOS_SYSUI_MARKER))
                || ("android".equals(packageName) && hasClass(delegate, STEPOS_SERVER_MARKER))
                || ("com.android.launcher3".equals(packageName) && hasClass(delegate, STEPOS_LAUNCHER_MARKER))
                || ("com.android.settings".equals(packageName) && hasClass(delegate, STEPOS_SETTINGS_MARKER))
                || ("com.android.packageinstaller".equals(packageName) && hasClass(delegate, STEPOS_INSTALLER_MARKER));
        return stepOs ? new StepOsClassLoader(delegate) : delegate;
    }

    static String mapClassName(String name) {
        if (name == null || name.isEmpty()) return name;
        int dollar = name.indexOf('$');
        String outer = dollar >= 0 ? name.substring(0, dollar) : name;
        String suffix = dollar >= 0 ? name.substring(dollar) : "";
        String exact = EXACT_CLASS_MAP.get(outer);
        if (exact != null) return exact + suffix;
        for (String[] pair : PREFIX_MAP) {
            if (outer.startsWith(pair[0])) {
                return pair[1] + outer.substring(pair[0].length()) + suffix;
            }
        }
        return name;
    }

    static boolean matchesClass(Object instance, String flymeClassName) {
        if (instance == null || flymeClassName == null) return false;
        String actual = instance.getClass().getName();
        return flymeClassName.equals(actual) || mapClassName(flymeClassName).equals(actual);
    }

    static boolean matchesClassName(String actualName, String flymeClassName) {
        if (actualName == null || flymeClassName == null) return false;
        return flymeClassName.equals(actualName) || mapClassName(flymeClassName).equals(actualName);
    }

    static int resolveId(Resources resources, String name, String defType, String defPackage) {
        if (resources == null || name == null) return 0;
        int id = resources.getIdentifier(name, defType, defPackage);
        if (id != 0) return id;
        if (name.startsWith("mz_")) {
            id = resources.getIdentifier("stepos_" + name.substring(3), defType, defPackage);
        } else if (name.startsWith("flyme_")) {
            id = resources.getIdentifier("stepos_" + name.substring(6), defType, defPackage);
        }
        return id;
    }

    static Class<?> tryLoadClass(ClassLoader loader, String name) {
        if (loader == null || name == null) return null;
        try {
            return loader.loadClass(name);
        } catch (ClassNotFoundException | LinkageError ignored) {
            return null;
        }
    }

    static Field field(Class<?> type, String primary, String fallback) throws NoSuchFieldException {
        try {
            return type.getField(primary);
        } catch (NoSuchFieldException ignored) {
            return type.getField(fallback);
        }
    }

    static Field declaredField(Class<?> type, String primary, String fallback) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field f = current.getDeclaredField(primary);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
            if (fallback != null) {
                try {
                    Field f = current.getDeclaredField(fallback);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException ignored) {}
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + primary + " (fallback: " + fallback + ")");
    }

    static Method method(Class<?> type, String primary, String fallback, Class<?>... params)
            throws NoSuchMethodException {
        try {
            return type.getMethod(primary, params);
        } catch (NoSuchMethodException ignored) {
            return type.getMethod(fallback, params);
        }
    }

    static Method declaredMethod(Class<?> type, String primary, String fallback, Class<?>... params)
            throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Method m = current.getDeclaredMethod(primary, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
            if (fallback != null) {
                try {
                    Method m = current.getDeclaredMethod(fallback, params);
                    m.setAccessible(true);
                    return m;
                } catch (NoSuchMethodException ignored) {}
            }
        }
        throw new NoSuchMethodException(type.getName() + "#" + primary + " (fallback: " + fallback + ")");
    }

    static final class StepOsClassLoader extends ClassLoader {
        private static final Class<?> MISS = Void.class;
        private final ClassLoader delegate;
        private final ConcurrentHashMap<String, Class<?>> cache = new ConcurrentHashMap<>();

        StepOsClassLoader(ClassLoader delegate) {
            super(delegate);
            this.delegate = delegate;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            Class<?> cached = cache.get(name);
            if (cached != null) {
                if (cached == MISS) throw new ClassNotFoundException(name);
                return cached;
            }
            try {
                Class<?> found = delegate.loadClass(name);
                cache.put(name, found);
                return found;
            } catch (ClassNotFoundException first) {
                String mapped = mapClassName(name);
                if (!mapped.equals(name)) {
                    try {
                        Class<?> found = delegate.loadClass(mapped);
                        cache.put(name, found);
                        return found;
                    } catch (ClassNotFoundException ignored) {}
                }
                cache.put(name, MISS);
                throw first;
            }
        }
    }
}
