package dev.rikumi.flymemod;

import io.github.libxposed.api.XposedModule;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.ApplicationInfo;
import android.app.Notification;
import android.graphics.drawable.Icon;
import android.service.notification.StatusBarNotification;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.database.Cursor;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.Log;
import android.provider.Settings;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Button;
import android.view.ViewGroup;
import java.lang.reflect.Method;
import java.util.Map;
import java.lang.reflect.Field;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import io.github.libxposed.api.XposedInterface;

public final class XposedInit extends XposedModule {
    private static final String PHONE = "com.flyme.systemui.controlcenter.phone.";
    private static final int DARK_BACKGROUND = 0x73000000;
    private static final float OPERATION_SCALE = 1.06f;
    private final Map<View, Integer> scaledNotificationWidths = new WeakHashMap<>();
    private final Map<View, OperationArea> operationAreas = new WeakHashMap<>();
    private final Set<View> notificationWidthStacks = Collections.newSetFromMap(new WeakHashMap<>());
    private static final int ACTIVE_FOREGROUND = 0x99000000;
    // ColorOS QsColorfulConfigUtil's native radiant palette; keep its opaque tints.
    private static final int ACTIVE_BLUE_COLOR = 0xFF0066FF;
    private static final int ACTIVE_MOBILE_COLOR = 0xFF00990F;
    private static final int ACTIVE_YELLOW_COLOR = 0xFFEBAB22;
    private static final int ACTIVE_PURPLE_COLOR = 0xFF5A47FF;
    private static final int ACTIVE_RED_COLOR = 0xFFDB382C;
    private static final int ACTIVE_VOLUME_COLOR = 0xFF333333;
    private volatile boolean settingsLoaded;
    private boolean scaleEnabled;
    private boolean lightEnabled;
    private Context backgroundThemeContext;
    private boolean tileBackgroundColorEnabled;
    private boolean notificationBackgroundColorEnabled;
    private int notificationBackgroundSaturation = ModuleSettings.TILE_BACKGROUND_SATURATION_DEFAULT;
    private int tileBackgroundSaturation = ModuleSettings.TILE_BACKGROUND_SATURATION_DEFAULT;
    private TileCornerHooks activeTileCornerHooks;
    private boolean tileCornersEnabled;
    private int tileCornerPercent = ModuleSettings.TILE_CORNER_PERCENT_DEFAULT;
    private TileBackdropHooks activeTileBackdropHooks;
    private int lightBackgroundOpacity = ModuleSettings.LIGHT_OPACITY_DEFAULT;
    private final Map<View, Object[]> lightBackgroundWrappers = new WeakHashMap<>();
    private final Set<View> lightBackgroundTiles = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<GradientDrawable, android.content.res.ColorStateList> lightSliderBackgrounds = new WeakHashMap<>();
    private boolean darkenEnabled;
    private ControlCenterForegroundHooks activeControlCenterForegroundHooks;
    private TileForegroundBrightness tileForegroundBrightness;
    private boolean tileForegroundBrightnessEnabled;
    private int tileForegroundBrightnessPercent = ModuleSettings.TILE_FOREGROUND_BRIGHTNESS_DEFAULT;
    private final Map<Object,Integer> nativeHeaderColors = new WeakHashMap<>();
    private final Map<View,boolean[]> nativePrivacyChips = new WeakHashMap<>();
    private final Set<View> controlCenterDialogRoots = Collections.newSetFromMap(new WeakHashMap<>());
    private final ThreadLocal<Object> blurDimOwner = new ThreadLocal<>();
    private boolean surfaceDarkBackground;
    private StatusBarIconHooks activeStatusBarIconHooks;
    private int statusBarIconStyle;
    private boolean wifiActivityEnabled, wifiVersionEnabled;
    private int networkIconOrder;
    private NetworkIconOrderHooks activeNetworkIconOrderHooks;
    private RowRevealHooks activeRowRevealHooks;
    private SecondaryExpansionHooks activeSecondaryExpansionHooks;
    private SeparateShadeSwipeHooks activeSeparateShadeSwipeHooks;
    private volatile FocusModeTileHooks focusModeTiles;
    private boolean whiteActiveEnabled;
    private volatile boolean addPanelNames;
    private int controlCenterStyle;
    private int customActiveColor = ModuleSettings.CONTROL_CENTER_ACTIVE_COLOR_DEFAULT;
    private int whiteActiveOpacity = ModuleSettings.RADIANT_ACTIVE_OPACITY;
    private final Set<View> whiteActiveTileViews = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<ImageView> whiteActiveTintedIcons = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<View> whiteActiveCircleViews = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<GradientDrawable> whiteActiveProgress = Collections.newSetFromMap(new WeakHashMap<>());
    private boolean sliderActiveCornersEnabled;
    private boolean notificationLightEnabled, notificationDarkEnabled, notificationCustomCornersEnabled;
    private int notificationLightOpacity = ModuleSettings.NOTIFICATION_LIGHT_OPACITY_LIGHT_DEFAULT;
    private int notificationDarkOpacity = ModuleSettings.NOTIFICATION_LIGHT_OPACITY_DARK_DEFAULT;
    private int notificationCornerPercent = ModuleSettings.TILE_CORNER_PERCENT_DEFAULT;
    private NotificationAppearanceHooks activeNotificationAppearanceHooks;
    private NotificationRemovalLayerHooks activeNotificationRemovalLayerHooks;
    private boolean notificationReadLayerFixEnabled;
    private StepOsMBackHooks activeStepOsMBackHooks;
    private StepOsRuntimeHooks activeStepOsRuntimeHooks;
    private boolean nativeStepOsSystemUi;
    private boolean lockscreenDisableStepOsLighting, stepOsMBackSupportEnabled;
    private boolean nativeNotificationExpansionEnabled;
    private boolean headsUpWidthEnabled;
    private HeadsUpWidthHooks activeHeadsUpWidthHooks;
    private boolean originalNotificationIconsEnabled;
    private volatile boolean earphoneNoiseControlEnabled;
    private volatile boolean heyMelodyNoiseControlEnabled;
    private EarphoneNoiseHooks activeEarphoneNoiseHooks;
    private volatile boolean brightnessIconAutoToggleEnabled;
    private BrightnessAutoToggleHooks activeBrightnessAutoToggleHooks;
    private volatile int trueToneMode;
    private PseudoTrueToneHooks activePseudoTrueToneHooks;
    private boolean monochromeNotificationActionsEnabled;
    private volatile boolean disableGoogleNotificationSuggestionsEnabled;
    private volatile boolean limitAodMovementEnabled;
    private volatile int limitAodMovementRangeDp = ModuleSettings.LIMIT_AOD_MOVEMENT_RANGE_DEFAULT;
    private volatile boolean lockDateSinkEnabled;
    private volatile int lockDateSinkDp = ModuleSettings.LOCK_DATE_SINK_DEFAULT;
    private volatile boolean lockDateTextSizeEnabled;
    private volatile int lockDateTextSizeSp = ModuleSettings.LOCK_DATE_TEXT_SIZE_DEFAULT;
    private volatile boolean lockDateWeatherEnabled;
    private LockscreenDateHooks activeLockscreenDateHooks;
    private int lockClockFont, aodClockFont, statusBarClockFont, controlCenterClockFont;
    private int statusBarClockWeight, controlCenterClockWeight;
    private boolean lockClockMonospace, aodClockMonospace, statusBarClockMonospace, controlCenterClockMonospace;
    private int clockFontWeight, lockClockSpacing, aodClockSpacing, statusBarClockSpacing;
    private boolean lockClockSpacingEnabled, aodClockSpacingEnabled;
    private boolean statusBarClockSpacingEnabled;
    private boolean controlCenterSingleLineEnabled;
    private int controlCenterSingleLineSize = ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE_DEFAULT;
    private boolean controlCenterClockDateUpEnabled;
    private int controlCenterClockDateUpDistance = ModuleSettings.CONTROL_CENTER_CLOCK_DATE_UP_DISTANCE_DEFAULT;
    private boolean controlCenterButtonsUpEnabled;
    private boolean controlCenterButtonBackgroundEnabled;
    private int controlCenterButtonsUpDistance = 8;
    private int volumeFirstFourMode;
    private boolean combinedCollapseFixEnabled;
    private boolean combinedPullAnimationEnabled;
    private boolean qsTranslationOriginEnabled;
    private boolean secondaryExpansionEnabled;
    private boolean separateShadeSwipeEnabled;
    private boolean combinedEmptyShadeKeepOpenEnabled;
    private boolean combinedEmptyShadeAlwaysCollapsedEnabled;
    private boolean combinedExpandSinkEnabled;
    private int combinedExpandSinkDp = ModuleSettings.COMBINED_EXPAND_SINK_DEFAULT;
    private CombinedExpandSinkHooks activeCombinedExpandSinkHooks;
    private boolean emptyShadeShrinkFadeEnabled;
    private int emptyShadeShrinkFadePercent = ModuleSettings.EMPTY_SHADE_SHRINK_FADE_DEFAULT;
    private EmptyShadeTextHooks activeEmptyShadeTextHooks;
    private boolean combinedFilterSettingsEnabled;
    private boolean combinedNotificationWidthEnabled;
    private CombinedNotificationWidthHooks activeCombinedNotificationWidthHooks;
    private boolean homeIconMinimumSizeEnabled;
    private int homeIconMinimumSizeScale = ModuleSettings.HOME_ICON_MINIMUM_SIZE_SCALE_DEFAULT;
    private CombinedSettingsButtonHooks activeCombinedSettingsButtonHooks;
    private boolean restoreCollapsedCardHeightEnabled;
    private boolean combinedCollapsedTileRowEnabled;
    private CollapsedTileRowHooks activeCollapsedTileRowHooks;
    private boolean mergeDualSignalEnabled;
    private boolean separateNetworkTypeEnabled;
    private final Map<Object, Map<String, Boolean>> requestedStatusIconVisibility =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<String, String> STATUS_ICON_SETTINGS = createStatusIconSettings();
    private boolean hideLunarEnabled;
    private boolean wifiLabelEnabled;
    private boolean optimize2x1TextEnabled;
    private boolean splitNetworkCardEnabled;
    private int networkSplitStyle;
    private boolean animatedMuteSlashEnabled;
    private MuteSlashHooks activeMuteSlashHooks;
    private CardIconLayoutHooks activeCardIconLayoutHooks;
    private int networkCardFoldMode;
    private boolean fixMediaSwipeEnabled;
    private MediaSwipeHooks activeMediaSwipeHooks;
    private boolean notificationSwipeSegmentsEnabled;
    private NotificationSwipeHooks activeNotificationSwipeHooks;
    private FoldIdleMediaHooks activeFoldIdleMediaHooks;
    private PlaybackNetworkCardHooks activePlaybackNetworkCardHooks;
    private boolean circleSmallTilesEnabled;
    private boolean outsideSmallTileLabelsEnabled;
    private final Map<Notification, Icon> originalNotificationIcons = java.util.Collections.synchronizedMap(new WeakHashMap<>());
    private boolean blurRadiusEnabled;
    private boolean notificationBlurRadiusEnabled;
    private int notificationBlurRadius = ModuleSettings.NOTIFICATION_BLUR_DEFAULT;
    private volatile boolean shadeBackdropShrunk;
    private volatile boolean separateNotificationBlurActive;
    private volatile float controlCenterExpandedFraction;
    private boolean backgroundScaleEnabled;
    private int backgroundScale = ModuleSettings.BACKGROUND_SCALE_DEFAULT;
    private boolean wallpaperStartupFixEnabled;
    private boolean wallpaperStartupReadLogged;
    private Object wallpaperStartupMonitor;
    private boolean wallpaperStartupApplied;
    private boolean wallpaperStartupRetryPending;
    private volatile Set<String> hiddenLauncherPackages = Collections.emptySet();
    private volatile Set<ComponentName> fullyHiddenLauncherComponents = Collections.emptySet();
    private volatile Set<String> privacySpacePackages = Collections.emptySet();
    private volatile boolean privacySpaceRunning;
    private Set<String> appliedLauncherHiddenPackages = Collections.emptySet();
    private Set<ComponentName> appliedFullyHiddenComponents = Collections.emptySet();
    private volatile boolean stackedRecentsEnabled;
    private volatile boolean recentsScrollTapInterruptEnabled;
    private volatile boolean recentsCornerEnabled;
    private volatile int recentsCornerDp = RecentsCornerGeometry.MIN_DP;
    private RecentsCornerHooks activeRecentsCornerHooks;
    private volatile boolean recentsHideNotRunningEnabled, recentsSwipeUpKillEnabled;
    private volatile boolean folderPagingEnabled;
    private volatile boolean folderCenterEnabled;
    private volatile boolean folderCloseTargetEnabled;
    private volatile boolean editAppIconNameEnabled;
    private volatile boolean launcherHideAppMenuEnabled, launcherSpreadHiddenAppsEnabled;
    private volatile boolean lockWidgetStartupFixEnabled;
    private volatile boolean blockLockscreenLongPressEditEnabled;
    private volatile boolean folderRestoreColorEnabled;
    private volatile boolean widgetContourEnabled, menuContourEnabled;
    private volatile boolean iconContourEnabled, folderMenuAlignmentEnabled;
    private volatile boolean fixIconPackPreview = true;
    private volatile boolean folderRadiusEnabled;
    private volatile int folderRadiusDp = ModuleSettings.FOLDER_RADIUS_DEFAULT;
    private volatile boolean launcherIconLabelGapEnabled;
    private volatile int launcherIconLabelGapDp = ModuleSettings.LAUNCHER_ICON_LABEL_GAP_DEFAULT;
    private LauncherIconLabelGapHooks activeLauncherIconLabelGapHooks;
    private volatile Context launcherContext;
    private ContentObserver launcherSettingsObserver;
    private ContentObserver privacySpaceObserver;
    private ContentObserver moduleSettingsObserver;
    private SettingsHooks activeSettingsHooks;
    private StoreLayoutHooks activeStoreLayoutHooks;
    private WeatherRecommendationHooks activeWeatherRecommendationHooks;
    private WeatherBackgroundHooks activeWeatherBackgroundHooks;
    private ClockFontHooks activeClockFontHooks;
    private HeaderDateHooks activeHeaderDateHooks;
    private StatusBarLyricHooks activeStatusBarLyricHooks;
    private StatusBarLyricIconHooks activeStatusBarLyricIconHooks;
    private boolean hideStatusBarLyricIcon;
    private TickerLyricHooks activeTickerLyricHooks;
    private boolean tickerLyricAvoid;
    private int tickerDisplayMode;
    private boolean tickerLeftOfCutout;
    private boolean statusBarLyricAvoidEnabled = ModuleSettings.STATUS_BAR_LYRIC_AVOID_DEFAULT;
    private ChargingInfoHooks activeChargingInfoHooks;
    private int statusBarChargingInfoMode = ModuleSettings.STATUS_BAR_CHARGING_INFO_DEFAULT;
    private CarrierVisibilityHooks activeCarrierVisibilityHooks;
    private boolean hideCarrierEnabled;
    private SimpleQsTextHooks activeSimpleQsTextHooks;
    private SplitNetworkCardHooks activeSplitNetworkCardHooks;
    private CircleTileHooks activeCircleTileHooks;
    private OutsideSmallTileLabelHooks activeOutsideSmallTileLabelHooks;
    private NetworkTileHooks activeNetworkTileHooks;
    private boolean colorOsContourEnabled;
    private volatile boolean experimentalLiquidGlassEnabled;
    private volatile boolean notificationLiquidGlassEnabled;
    private ColorOsMaterialHooks activeColorOsMaterialHooks;
    private LauncherContourHooks activeLauncherContourHooks;
    private FolderAppearanceHooks activeFolderAppearanceHooks;
    private boolean notificationContourEnabled, mbackSystemTimeoutEnabled, mbackMissingAssistantHomeEnabled;
    private MBackRippleHooks activeMBackRippleHooks;
    private GestureBarWidthHooks activeGestureBarWidthHooks;
    private boolean gestureBarWidthEnabled = true;
    private int gestureBarWidthDp=ModuleSettings.GESTURE_BAR_WIDTH_DEFAULT;
    private boolean backGestureArrowEnabled;
    private boolean backGestureDarkBackgroundEnabled = true;
    private int backGestureDarkOpacity = ModuleSettings.BACK_GESTURE_DARK_OPACITY_DEFAULT;
    private BackGestureBackgroundHooks activeBackGestureBackgroundHooks;
    private boolean backGestureWidthEnabled;
    private boolean backGestureBlockIme;
    private boolean backGestureRemoveSmart = true;
    private BackGestureSmartHooks activeBackGestureSmartHooks;
    private BackGestureWidthHooks activeBackGestureWidthHooks;
    private int backGestureWidthDp = ModuleSettings.BACK_GESTURE_WIDTH_DEFAULT;
    private int blurRadius = ModuleSettings.BLUR_DEFAULT;
    private boolean settingsErrorLogged;
    private final Map<View, Drawable> originalCenterBackgrounds = new WeakHashMap<>();
    private final Map<ImageView, Integer> sliderIconColors = new WeakHashMap<>();
    private final Set<ImageView> volumeSliderIcons = Collections.newSetFromMap(new WeakHashMap<>());
    private volatile boolean hasVolumeSliderIcons;
    private final Map<View, int[]> notificationContentInsets = new WeakHashMap<>();
    private final Map<View, int[]> conversationExpandButtonMargins = new WeakHashMap<>();
    private final Set<View> notificationPaddingHeightChanges = Collections.newSetFromMap(new WeakHashMap<>());
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int cachedCenterBehindId = -1;
    private int cachedRootContainerId = -1;
    private int cachedMediaMaskBgId = -1;
    private int cachedQsContainerId = -1;
    private int cachedMiniPanelId = -1;
    private int cachedPagerId = -1;
    private int cachedStatusBarIconSize = -1;
    private ColorStateList cachedMonochromeDarkColors, cachedMonochromeLightColors;
    private Class<?> clsNotificationStack, clsNotificationRow, clsLandscapeHeadsUp, clsControlCenterPanel, clsQsStatusBar, clsQsContainer;
    private Class<?> clsToggleSeekBar, clsBrightnessSlider, clsQsIconView, clsConnectivityCard, clsDeviceCenterCard, clsSmartReplyLp, clsNotificationShadeWindow;
    private Field fldSliderIconView, fldSliderSeekBar, fldQsIconState, fldQsCircleIconBg, fldTileStateInt, fldTileStateSpec;
    private Field fldSmartReplyButtonType, fldNotificationShowingPublic;
    private Method mthSeekBarProgress, mthSeekBarMax, mthLottieAddCallback, mthTileGetIcon;
    private java.lang.reflect.Constructor<?> ctorLottieCallback;
    private Object sharedLottieKeyPath, sharedLottieColorFilterProp;
    private Field fldTileSpec;
    private Method mthNotificationShowingLayout, mthNotificationWrapper, mthNotificationIsLive, mthNotificationLivePublic, mthNotificationBasePublic;
    private Method mthScrimGetDrawable, mthScrimSetDrawable;
    private volatile Boolean cachedWallpaperDarkAdjust;
    private ContentObserver wallpaperDarkObserver;

    private ThemeColorHooks themeColorHooks;
    private final ImageDrawHookChain imageDrawHooks = new ImageDrawHookChain();

    private boolean nightBlacklistInstalled;
    private boolean iconPackHooksInstalled;
    private String hookPackageName;
    private ClassLoader hookClassLoader;
    private SharedPreferences cameraPrefs;
    private SharedPreferences fontPrefs;
    private boolean hookSettingsWatched;
    private final SharedPreferences.OnSharedPreferenceChangeListener hookSettingsChanges = (prefs, key) -> {
        if (key == null || ModuleSettings.SYSTEM_ICON_PACK.equals(key)
                || ModuleSettings.DARK_APP_SPECIAL_PACKAGES.equals(key)
                || ModuleSettings.DARK_APP_WHITELIST_MODE.equals(key)) requestInstallEnabledHooks();
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener fontSettingsChanges =
            (prefs, key) -> requestInstallEnabledHooks();

    @Override public void onPackageReady(PackageReadyParam param) {
        String packageName = param.getPackageName();
        if (HookSafety.isProtected(packageName)) return;
        ClassLoader loader = StepOsCompat.wrapClassLoader(packageName, param.getClassLoader());
        hookPackageName = packageName;
        hookClassLoader = loader;
        installEnabledHooks();
        watchHookSettings();
        if (themeColorHooks == null && DarkBackgroundTargets.contains(packageName)) {
            try {
                themeColorHooks = new ThemeColorHooks(packageName, cameraPreferences(),
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
                themeColorHooks.install(loader, this::installDrawingHook, this::deoptimize);
            } catch (RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot initialize appearance background hooks", error);
            }
        }
        installPackageHooks(packageName, loader);
        if ("com.meizu.assistant".equals(packageName)) {
            try {
                new AssistantWidgetCloneHooks((message, error) -> log(error == null ? Log.INFO : Log.ERROR,
                        "FlymeMod", message, error)).install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot install Assistant widget configuration copy", error);
            }
        }
    }

    private SharedPreferences cameraPreferences() {
        if (cameraPrefs == null) cameraPrefs = getRemotePreferences(CameraSettingsBridge.REMOTE_FILE);
        return cameraPrefs;
    }

    private SharedPreferences fontPreferences() {
        if (fontPrefs == null) fontPrefs = getRemotePreferences(SystemFontHooks.PREFS);
        return fontPrefs;
    }

    private void watchHookSettings() {
        if (hookSettingsWatched) return;
        hookSettingsWatched = true;
        cameraPreferences().registerOnSharedPreferenceChangeListener(hookSettingsChanges);
        fontPreferences().registerOnSharedPreferenceChangeListener(fontSettingsChanges);
    }

    private void requestInstallEnabledHooks() {
        if (Looper.myLooper() == Looper.getMainLooper()) installEnabledHooks();
        else new Handler(Looper.getMainLooper()).post(this::installEnabledHooks);
    }

    /**
     * Installs process-wide hooks only for features that are enabled. Hooks that are installed
     * while disabled still occupy every scoped process, so "off" must mean "not installed".
     */
    private void installEnabledHooks() {
        String packageName = hookPackageName;
        ClassLoader loader = hookClassLoader;
        if (packageName == null || loader == null) return;
        if (SystemFontHooks.isActive(fontPreferences())) {
            if (!"android".equals(packageName)) NativeFontHooks.hook(this);
            FlymeFontProtection.install(this, loader);
        }
        if (!nightBlacklistInstalled
                && (cameraPreferences().getBoolean(ModuleSettings.DARK_APP_SPECIAL_PACKAGES, false)
                || cameraPreferences().getBoolean(ModuleSettings.DARK_APP_WHITELIST_MODE, false))) {
            try {
                new NightModeBlacklistHooks(cameraPreferences()).install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize, (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
                nightBlacklistInstalled = true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot install native dark blacklist listener", error);
            }
        }
        installIconPackHooks(packageName, loader);
    }

    private void installIconPackHooks(String packageName, ClassLoader loader) {
        if (iconPackHooksInstalled || !cameraPreferences().getBoolean(ModuleSettings.SYSTEM_ICON_PACK, false)) return;
        try {
            SystemIconPackHooks icons = new SystemIconPackHooks(cameraPreferences(),
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            SignalHooks.Installer iconInstaller = (name, method, hooker, parameters) ->
                    install(loader, name, method, hooker, parameters);
            icons.install(loader, iconInstaller, this::deoptimize);
            if ("com.android.systemui".equals(packageName))
                icons.installSystemUi(loader, iconInstaller);
            if ("com.android.settings".equals(packageName))
                icons.installSettings(loader, iconInstaller, this::deoptimize);
            if (StepOsCompat.isLauncherPackage(packageName, loader))
                new SystemIconPackLauncherHooks(cameraPreferences(),
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error))
                        .install(loader, iconInstaller, this::deoptimize);
            iconPackHooksInstalled = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot initialize scoped system application icon pack", error);
        }
    }

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        ClassLoader loader = StepOsCompat.wrapClassLoader("android", param.getClassLoader());
        if (SystemFontHooks.isActive(getRemotePreferences(SystemFontHooks.PREFS))) {
            SystemFontHooks.hook(this, loader);
        } else {
            log(Log.INFO, "FlymeMod", "System font hooks skipped: no custom font selected", null);
        }
        try {
            new HeyMelodyNoiseBridge(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                    .install(loader, (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot initialize HeyMelody system broker", error);
        }
        try {
            ZygoteRestartBootHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    () -> getRemotePreferences(CameraSettingsBridge.REMOTE_FILE)
                            .getBoolean(ModuleSettings.FIX_ZYGOTE_RESTART_UNLOCK, false),
                    () -> getRemotePreferences(CameraSettingsBridge.REMOTE_FILE)
                            .getBoolean(ModuleSettings.FIX_ZYGOTE_RESTART_PASSWORD, false),
                    this::deoptimize,
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Zygote restart boot hooks", error);
        }
        try {
            RootEnvironmentHideHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    () -> getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    this::deoptimize,
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve root environment package visibility filter", error);
        }
        try {
            CorePatchHooks.install(this, loader,
                    () -> getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
        } catch (RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot initialize CorePatch hooks", error);
        }
        try {
            DeviceRightsHooks.installSystemServer(this, loader,
                    () -> getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
        } catch (RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot initialize device rights hooks", error);
        }
        try {
            new AnrDialogHooks((message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                    .install(loader, this::installDrawingHook);
        } catch (RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot initialize native ANR theme hooks", error);
        }
        try {
            new StatusBarOverlayServiceHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                    .install(loader, (name, method, hooker, parameters) ->
                            install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve status-bar overlay lifecycle", error);
        }
        try {
            FingerprintSuccessHapticHooks.install(loader, getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters), this::deoptimize,
                    (message,error) -> log(error==null?Log.INFO:Log.ERROR,"FlymeMod",message,error));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR,"FlymeMod","Cannot resolve fingerprint success feedback",error);
        }
        try {
            BackGestureServiceHooks.install(loader, getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize,
                    (message,error) -> log(error==null?Log.INFO:Log.ERROR,"FlymeMod",message,error));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme side gesture width", error);
        }
        try {
            new SmallWindowLimitHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                    .install(loader, (name, method, hooker, parameters) ->
                            install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme small-window limit hooks", error);
        }
        try {
            new SmallWindowInputHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                    .install(loader, (name, method, hooker, parameters) ->
                            install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme small-window input hooks", error);
        }
        try {
            new GameWidthHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                    .install(loader, (name, method, hooker, parameters) ->
                            install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme landscape game width hooks", error);
        }
        try {
            StepOsSystemServerCompatHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize,
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve StepAOS system_server compatibility hooks", error);
        }
    }

    private void installPackageHooks(String packageName, ClassLoader loader) {
        if (MediaProviderDuplicateHooks.PACKAGE_NAME.equals(packageName)) {
            try {
                SharedPreferences prefs = cameraPreferences();
                MediaProviderDuplicateHooks.install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize,
                        () -> prefs.getBoolean(ModuleSettings.FIX_THIRD_PARTY_FILE_MANAGER_DUPLICATES, false),
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve MediaProvider duplicate entry hooks", error);
            }
            return;
        }
        if (StepOsCompat.isSystemUiExPackage(packageName) || "com.android.systemui".equals(packageName)) {
            try {
                DeviceRightsHooks.installAppProcess(this, loader, packageName,
                        () -> getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
            } catch (RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot initialize device rights app hooks for " + packageName, error);
            }
            if (StepOsCompat.isSystemUiExPackage(packageName)) return;
        }
        if (StepOsCompat.isSystemUiToolsPackage(packageName)) {
            try {
                new WeltWindowHandles(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                        (message,error) -> log(error == null ? Log.INFO : Log.ERROR,"FlymeMod",message,error))
                        .install(loader,(name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR,"FlymeMod","Cannot resolve native welt handles",error);
            }
        }
        if ("com.android.settings".equals(packageName)) {
            new DeviceInfoExtrasHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error))
                    .install(loader, this::installDrawingHook);
        }
        if ("com.android.settings".equals(packageName)) {
            try {
                FingerprintAnimationHooks.installSettings(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize,
                        () -> getRemotePreferences(CameraSettingsBridge.REMOTE_FILE)
                                .getBoolean(ModuleSettings.REMOVE_FINGERPRINT_ANIMATION, false));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve fingerprint animation settings", error);
            }
        }
        if (StepOsCompat.isSdkStagePackage(packageName)) {
            try {
                new NightModeAppHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                        .install(loader, (name, method, hooker, parameters) ->
                                install(loader, name, method, hooker, parameters), this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve SDKStage dark app manager", error);
            }
            return;
        }
        if (StepOsCompat.isGalleryPackage(packageName)) {
            try {
                new GalleryPreviewHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                        .install(loader, (name, method, hooker, parameters) ->
                                install(loader, name, method, hooker, parameters));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve camera gallery preview hooks", error);
            }
            return;
        }
        if (StepOsCompat.isCameraPackage(packageName)) {
            try {
                CameraHooks hooks = new CameraHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE), (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
                SignalHooks.Installer installer = (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters);
                hooks.installCamera(loader, installer, this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme camera hooks", error);
            }
            return;
        }
        if ("com.android.packageinstaller".equals(packageName)) {
            try {
                new InstallerHooks((message, error) -> log(Log.ERROR, "FlymeMod", message, error)).install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            } catch (ReflectiveOperationException e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme installer classes", e);
            }
            return;
        }
        if (StepOsCompat.isWeatherPackage(packageName)) {
            try {
                activeWeatherRecommendationHooks = new WeatherRecommendationHooks((message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                activeWeatherRecommendationHooks.install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            } catch (ReflectiveOperationException e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve weather recommendation classes", e);
            }
            try {
                activeWeatherBackgroundHooks = new WeatherBackgroundHooks((message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                activeWeatherBackgroundHooks.install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            } catch (ReflectiveOperationException e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve weather background classes", e);
            }
            return;
        }
        if (StepOsCompat.isStorePackage(packageName)) {
            try {
                activeStoreLayoutHooks = new StoreLayoutHooks((message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                activeStoreLayoutHooks.install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            } catch (ReflectiveOperationException e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve store layout classes", e);
            }
            try {
                new StoreAdHooks((message, error) -> log(Log.ERROR, "FlymeMod", message, error)).install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            } catch (ReflectiveOperationException e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve store splash classes", e);
            }
            return;
        }
        if ("com.android.settings".equals(packageName)) {
            try {
                activeSettingsHooks = new SettingsHooks((message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                activeSettingsHooks.install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            } catch (ReflectiveOperationException e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme Settings classes", e);
            }
            return;
        }
        if (StepOsCompat.isLauncherPackage(packageName, loader)) {
            initializeAsyncLauncherSettings();
            try {
                LauncherPullDownOffsetHooks.installLauncher(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot install launcher pull-down offset hooks", error);
            }
            try {
                new LauncherExtraRowHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                        .install(loader, this::installDrawingHook);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot install isolated extra-row launcher layout", error);
            }
            installLauncherIconHiding(loader);
            try {
                new RecentsGestureJankHooks(loader, () -> stackedRecentsEnabled).install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve stacked-recents data loading fix", error);
            }
            try {
                new LauncherDeadlockFixHooks(
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                        .install(loader, (name, method, hooker, parameters) ->
                                install(loader, name, method, hooker, parameters), this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve launcher cold-start deadlock fix", error);
            }
            try {
                new HomeIconMinimumSizeHooks(loader, this::loadSettings,
                        () -> homeIconMinimumSizeEnabled, () -> homeIconMinimumSizeScale).install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve home-animation minimum icon size", error);
            }
            try {
                new LauncherHiddenAppsHooks(this::loadSettings, () -> launcherHideAppMenuEnabled,
                        () -> launcherSpreadHiddenAppsEnabled,
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                        .install(loader, (name, method, hooker, parameters) ->
                                install(loader, name, method, hooker, parameters), this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve launcher hidden application shortcuts and gesture", error);
            }
            try {
                new LauncherIconEditHooks(loader, this::loadSettings, () -> editAppIconNameEnabled,
                        () -> iconContourEnabled, () -> menuContourEnabled,
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error)).install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve launcher icon editing", error);
            }
            try {
                new FolderCloseTargetHooks(loader, this::loadSettings, () -> folderCloseTargetEnabled,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error)).install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve folder app-close animation target", error);
            }
            try {
                new StackedRecentsHooks(loader, this::loadSettings, () -> stackedRecentsEnabled,
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error)).install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        loader, this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme stacked recent-task classes", error);
            }
            try {
                new RecentsScrollTapInterruptHooks(loader, this::loadSettings, () -> recentsScrollTapInterruptEnabled,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error)).install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme recents scroll-tap interrupt classes", error);
            }
            try {
                new RecentsHooks(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        () -> recentsHideNotRunningEnabled, () -> recentsSwipeUpKillEnabled, () -> stackedRecentsEnabled,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error)).install(loader, this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme recent-task classes", e);
            }
            try {
                activeRecentsCornerHooks = new RecentsCornerHooks(loader, this::loadSettings,
                        () -> recentsCornerEnabled, () -> recentsCornerDp,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                activeRecentsCornerHooks.install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme recent-task corner geometry", error);
            }
            try {
                new RecentsThumbnailBorderHooks(loader,getRemotePreferences(CameraSettingsBridge.REMOTE_FILE)).install(
                        (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
            } catch(ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR,"FlymeMod","Cannot resolve recent-task thumbnail border",error);
            }
            try {
                new FolderHooks(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        () -> folderPagingEnabled, () -> folderCenterEnabled, this::deoptimize).install();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme folder classes", e);
            }
            try {
                new LauncherIconPackPreviewHooks(loader, this::loadSettings, () -> fixIconPackPreview,
                        (message,error) -> log(error==null?Log.INFO:Log.ERROR,"FlymeMod",message,error)).install(
                        (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
            } catch(ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR,"FlymeMod","Cannot resolve launcher icon pack previews",error);
            }
            try {
                new LauncherPreviewContourHooks(loader, this::loadSettings, () -> iconContourEnabled,
                        (message,error) -> log(error==null?Log.INFO:Log.ERROR,"FlymeMod",message,error)).install(
                        (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
                new LauncherEditContourHooks(loader,this::loadSettings,() -> iconContourEnabled,
                        (message,error) -> log(error==null?Log.INFO:Log.ERROR,"FlymeMod",message,error)).install(
                        (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
                new LauncherSettingsDialogHooks(loader).install(
                        (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
            } catch(ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR,"FlymeMod","Cannot resolve launcher icon previews or accent controls",error);
            }
            try {
                activeLauncherContourHooks = new LauncherContourHooks(loader, this::loadSettings, () -> iconContourEnabled,
                        () -> widgetContourEnabled, () -> menuContourEnabled, () -> folderRadiusEnabled,
                        () -> iconContourEnabled, () -> folderMenuAlignmentEnabled, () -> folderRadiusDp, (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                activeLauncherContourHooks.install(loader, (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve launcher background contours", error);
            }
            try {
                activeLauncherIconLabelGapHooks = new LauncherIconLabelGapHooks(loader, this::loadSettings,
                        () -> launcherIconLabelGapEnabled, () -> launcherIconLabelGapDp,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                activeLauncherIconLabelGapHooks.install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve launcher icon label gap", error);
            }
            try {
                activeFolderAppearanceHooks = new FolderAppearanceHooks(loader, this::loadSettings,
                        () -> folderRestoreColorEnabled, () -> folderRadiusEnabled, () -> folderRadiusDp,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                activeFolderAppearanceHooks.install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme folder appearance", e);
            }
            return;
        }
        if (StepOsCompat.isSystemUiEditorPackage(packageName)) {
            if (StepOsCompat.isStepOsPackage(packageName)) return;
            android.content.SharedPreferences editorPrefs = getRemotePreferences(CameraSettingsBridge.REMOTE_FILE);
            try {
                new ClockPreviewFontHooks(loader, editorPrefs,
                        (message,error) -> log(Log.ERROR,"FlymeMod",message,error)).install(
                        (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
            } catch(ReflectiveOperationException | RuntimeException | LinkageError error) {
                log(Log.ERROR,"FlymeMod","Cannot resolve clock editor preview classes",error);
            }
            try {
                new LockscreenEditorDateHooks(loader, editorPrefs,
                        (message,error) -> log(Log.ERROR,"FlymeMod",message,error)).install(
                        (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
            } catch(RuntimeException | LinkageError error) {
                log(Log.ERROR,"FlymeMod","Cannot resolve lockscreen editor date preview hooks",error);
            }
        }
        if (!"com.android.systemui".equals(packageName)) return;
        initializeAsyncSystemUiSettings();
        initSystemUiCaches(loader);
        try {
            new MediaStartupHooks(this).install(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot install media startup query guards", error);
        }
        try {
            new FlymeMediaStartupHooks(this).install(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot install Flyme QS direct-session media guard", error);
        }
        try {
            new AddPanelHooks(this::loadSettings, () -> addPanelNames && !outsideSmallTileLabelsEnabled,
                    (message,error) -> log(Log.ERROR,"FlymeMod",message,error))
                    .install(loader,(name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
        } catch (ReflectiveOperationException error) { log(Log.ERROR,"FlymeMod","Cannot install add-panel hooks",error); }

        try {
            new DndTileHooks().install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve native module DND tile", error);
        }
        try {
            FocusModeTileHooks focus = new FocusModeTileHooks(loader,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            focus.install((name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            focusModeTiles = focus;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve focus mode tile bridge", error);
        }
        try {
            NetworkTileHooks networkTiles = new NetworkTileHooks(loader,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            networkTiles.setOutsideLabels(() -> outsideSmallTileLabelsEnabled);
            activeNetworkTileHooks = networkTiles;
            Class<?> controller = loader.loadClass("com.flyme.systemui.statusbar.policy.MobileDataControllerImpl");
            for (java.lang.reflect.Constructor<?> constructor : controller.getDeclaredConstructors()) {
                hook(constructor).intercept(chain -> {
                    Object result = chain.proceed();
                    networkTiles.capture(chain.getThisObject());
                    return result;
                });
            }
            networkTiles.install((name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve network tile bridge", error);
        }
        try {
            new HomeControlsTileHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error))
                    .install(loader, (name, method, hooker, parameters) ->
                            install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve home controls tile bridge", error);
        }
        try {
            new GoogleServiceTileHooks((message, error) -> log(Log.ERROR, "FlymeMod", message, error))
                    .install(loader, (name, method, hooker, parameters) ->
                            install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Google services tile bridge", error);
        }
        try {
            new SplashScreenBlackHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE)).install(loader,
                    (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
        } catch(ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR,"FlymeMod","Cannot resolve system splash background classes",error);
        }
        try {
            new AppNavigationHooks(getRemotePreferences(CameraSettingsBridge.REMOTE_FILE),
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error))
                    .install(loader, (name, method, hooker, parameters) ->
                            install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve SystemUI application navigation hooks", error);
        }

        try {
            new LockWidgetStartupHooks(loader, this::loadSettings, () -> lockWidgetStartupFixEnabled).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve lockscreen widget startup hooks", error);
        }

        try {
            new LockscreenLongPressHooks(loader, this::loadSettings, () -> blockLockscreenLongPressEditEnabled).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve lockscreen long press edit hooks", error);
        }
        try {
            FingerprintAnimationHooks.installSystemUi(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize,
                    () -> cameraPreferences().getBoolean(ModuleSettings.REMOVE_FINGERPRINT_ANIMATION, false));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve fingerprint animation effects", error);
        }

        try {
            Field iconControllerContext = loader.loadClass("com.android.systemui.statusbar.phone.ui.StatusBarIconControllerImpl").getField("mContext");
            install(loader, "com.android.systemui.statusbar.phone.ui.StatusBarIconControllerImpl",
                    "setIconVisibility", chain -> {
                        Object controller = chain.getThisObject();
                        List<Object> args = chain.getArgs();
                        if (args == null || args.size() < 2 || !(args.get(0) instanceof String slot)
                                || !(args.get(1) instanceof Boolean requested)) return chain.proceed();
                        try {
                            Context context = (Context) iconControllerContext.get(controller);
                            loadSettings(context);
                        } catch (ReflectiveOperationException ignored) { }
                        requestedStatusIconVisibility.computeIfAbsent(controller, ignored -> new java.util.HashMap<>())
                                .put(slot, requested);
                        String key = STATUS_ICON_SETTINGS.get(slot);
                        boolean visible = key != null && isStatusIconHidden(key) ? false : requested;
                        if (visible == requested) return chain.proceed();
                        return chain.proceed(new Object[]{slot, visible});
                    }, String.class, boolean.class);
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve StatusBarIconControllerImpl#mContext", error);
        }

        try {
            activeTickerLyricHooks = new TickerLyricHooks(this::loadSettings, () -> tickerLyricAvoid, () -> tickerDisplayMode, () -> tickerLeftOfCutout,
                    (source, copy) -> {
                        Icon icon = originalNotificationIcons.get(source);
                        if (icon != null) originalNotificationIcons.put(copy, icon);
                    });
            activeTickerLyricHooks.install(loader, (name, method, hooker, parameters) ->
                    install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve notification ticker hooks", error);
        }
        try {
            activeStatusBarLyricIconHooks = new StatusBarLyricIconHooks(this::loadSettings, () -> hideStatusBarLyricIcon);
            activeStatusBarLyricIconHooks.install(loader, (name, method, hooker, parameters) ->
                    install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve status-bar lyric icon hooks", error);
        }
        try {
            activeStatusBarLyricHooks = new StatusBarLyricHooks(this::loadSettings, () -> statusBarLyricAvoidEnabled);
            activeStatusBarLyricHooks.install(loader, (name, method, hooker, parameters) ->
                    install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve status-bar lyric clock hooks", error);
        }
        try {
            activeClockFontHooks = new ClockFontHooks(loader, this::loadSettings,
                    () -> nativeStepOsSystemUi ? 0 : lockClockFont,
                    () -> nativeStepOsSystemUi ? 0 : lockClockFont,
                    () -> statusBarClockFont, () -> controlCenterClockFont,
                    () -> statusBarClockWeight, () -> controlCenterClockWeight,
                    () -> !nativeStepOsSystemUi && lockClockMonospace,
                    () -> !nativeStepOsSystemUi && lockClockMonospace,
                    () -> statusBarClockMonospace, () -> controlCenterClockMonospace,
                    () -> nativeStepOsSystemUi ? 0 : clockFontWeight,
                    () -> nativeStepOsSystemUi ? 0 : lockClockSpacing,
                    () -> nativeStepOsSystemUi ? 0 : lockClockSpacing,
                    () -> statusBarClockSpacing,
                    () -> !nativeStepOsSystemUi && lockClockSpacingEnabled,
                    () -> !nativeStepOsSystemUi && lockClockSpacingEnabled,
                    () -> statusBarClockSpacingEnabled,
                    () -> controlCenterClockDateUpEnabled,
                    () -> controlCenterClockDateUpDistance, () -> controlCenterButtonsUpEnabled && !nativeStepOsSystemUi,
                    () -> controlCenterButtonsUpDistance, () -> hideLunarEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeClockFontHooks.setSingleLineHeader(() -> controlCenterSingleLineEnabled);
            activeClockFontHooks.setHeaderButtonBackground(() -> controlCenterButtonBackgroundEnabled, () -> combinedFilterSettingsEnabled,
                    () -> lightEnabled ? lightBackgroundColor() : 0x33000000);
            activeClockFontHooks.setHeaderRightAlignEdge(this::scaledHeaderRightEdge);
            activeClockFontHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme clock font classes", error);
        }
        try {
            new CombinedShadeRefreshRateHooks(loader,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error)).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve merged shade refresh rate policy", error);
        }
        try {
            activeCarrierVisibilityHooks = new CarrierVisibilityHooks(this::loadSettings, () -> hideCarrierEnabled);
            activeCarrierVisibilityHooks.install(loader, (name, method, hooker, parameters) ->
                    install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve carrier label visibility hooks", error);
        }
        activeHeaderDateHooks = new HeaderDateHooks(this::loadSettings, () -> hideLunarEnabled,
                () -> controlCenterSingleLineEnabled, () -> controlCenterSingleLineSize,
                (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
        activeHeaderDateHooks.install(
                (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        try {
            for (Method method : loader.loadClass("com.flyme.systemui.statusbar.phone.StatusBarHeaderView").getDeclaredMethods())
                if (method.getName().equals("updateResources") || method.getName().equals("updateDateLocation")
                        || method.getName().equals("updateConfigurationChange") || method.getName().equals("updateEverything")
                        || method.getName().equals("onFinishInflate") || method.getName().equals("refreshFont")) deoptimize(method);
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot deoptimize control center header updates", error);
        }
        try {
            activeCombinedSettingsButtonHooks = new CombinedSettingsButtonHooks(loader, this::loadSettings,
                    () -> combinedFilterSettingsEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeCombinedSettingsButtonHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve combined shade Settings button hooks", error);
        }
        try {
            activeSimpleQsTextHooks = new SimpleQsTextHooks(loader, this::loadSettings,
                    () -> optimize2x1TextEnabled, () -> networkSplitStyle,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeSimpleQsTextHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve simplified control center text", error);
        }
        try {
            BluetoothConnectionLabelHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize, this::loadSettings, () -> optimize2x1TextEnabled);
            BluetoothDeviceCountHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize);
            ConnectivitySubtitleHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Bluetooth device count labels", error);
        }
        try {
            new AodMovementHooks(loader, this::loadSettings, () -> limitAodMovementEnabled,
                    () -> limitAodMovementRangeDp,
                    message -> log(Log.INFO, "FlymeMod", message)).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    loader, this::deoptimize);
        } catch (RuntimeException | LinkageError e) {
            log(Log.ERROR, "FlymeMod", "Cannot install Flyme AOD movement hooks", e);
        }
        try {
            activePseudoTrueToneHooks = new PseudoTrueToneHooks(loader, this::loadSettings,
                    () -> trueToneMode,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activePseudoTrueToneHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (RuntimeException | LinkageError e) {
            log(Log.ERROR, "FlymeMod", "Cannot install True Tone hooks", e);
        }
        try {
            activeLockscreenDateHooks = new LockscreenDateHooks(loader, this::loadSettings,
                    () -> lockDateSinkEnabled, () -> lockDateSinkDp,
                    () -> lockDateTextSizeEnabled, () -> lockDateTextSizeSp,
                    () -> lockDateWeatherEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeLockscreenDateHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize);
        } catch (RuntimeException | LinkageError e) {
            log(Log.ERROR, "FlymeMod", "Cannot install lockscreen date hooks", e);
        }
        try {
            new VolumeStepHooks(loader, this::loadSettings, () -> volumeFirstFourMode).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme physical volume key classes", e);
        }
        installWallpaperStartupFix(loader);
        installNotificationAppearanceLayout(loader);
        try {
            activeCombinedNotificationWidthHooks = new CombinedNotificationWidthHooks(loader,this::loadSettings,
                    () -> combinedNotificationWidthEnabled,
                    (message,error) -> log(Log.ERROR,"FlymeMod",message,error));
            activeCombinedNotificationWidthHooks.install(
                    (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters));
        } catch (ReflectiveOperationException|RuntimeException error) {
            log(Log.ERROR,"FlymeMod","Cannot resolve merged notification width",error);
        }
        try {
            activeNotificationRemovalLayerHooks = new NotificationRemovalLayerHooks(loader, this::loadSettings,
                    () -> notificationReadLayerFixEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeNotificationRemovalLayerHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve notification removal layers", error);
        }
        try {
            new NotificationSuggestionHooks(loader, this::loadSettings,
                    () -> disableGoogleNotificationSuggestionsEnabled).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve notification assistant suggestion hooks", error);
        }
        try {
            activeBackGestureBackgroundHooks = new BackGestureBackgroundHooks(loader, this::loadSettings,
                    () -> backGestureDarkBackgroundEnabled, () -> backGestureDarkOpacity, () -> backGestureArrowEnabled);
            activeBackGestureBackgroundHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve back gesture background", error);
        }
        try {
            activeBackGestureWidthHooks = new BackGestureWidthHooks(loader, this::loadSettings,
                    () -> backGestureWidthEnabled, () -> backGestureWidthDp, () -> backGestureRemoveSmart,
                    (message,error) -> log(error==null?Log.INFO:Log.ERROR,"FlymeMod",message,error));
            activeBackGestureWidthHooks.install(
                    (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters), this::deoptimize);
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR,"FlymeMod","Cannot resolve back gesture width",error);
        }
        try {
            BackGestureImeHooks.install(loader, this::loadSettings, () -> backGestureBlockIme,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error),
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve keyboard back gesture exclusion", error);
        }
        try {
            activeBackGestureSmartHooks = new BackGestureSmartHooks(loader, this::loadSettings, () -> backGestureRemoveSmart,
                    (message,error) -> log(error==null?Log.INFO:Log.ERROR,"FlymeMod",message,error));
            activeBackGestureSmartHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve back gesture direction", error);
        }
        try {
            activeMBackRippleHooks=new MBackRippleHooks(loader, () -> gestureBarWidthEnabled, () -> gestureBarWidthDp,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeMBackRippleHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),this::deoptimize);
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve mBack pressed ripple bounds", error);
        }
        try {
            activeGestureBarWidthHooks=new GestureBarWidthHooks(loader,this::loadSettings,
                    () -> gestureBarWidthEnabled, () -> gestureBarWidthDp);
            activeGestureBarWidthHooks.install(
                    (name, method, hooker, parameters) -> install(loader,name,method,hooker,parameters));
        } catch(ReflectiveOperationException error) {
            log(Log.ERROR,"FlymeMod","Cannot resolve gesture bar width",error);
        }
        try {
            new MBackAssistantHooks(loader, this::loadSettings, () -> mbackMissingAssistantHomeEnabled).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve mBack assistant fallback", error);
        }
        nativeStepOsSystemUi = StepOsCompat.isStepOsSystemUi(loader);
        if (nativeStepOsSystemUi) {
            try {
                activeStepOsMBackHooks = new StepOsMBackHooks(loader, this::loadSettings,
                        () -> stepOsMBackSupportEnabled,
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
                activeStepOsMBackHooks.install(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        (ctor, hooker) -> hook(ctor).intercept(hooker),
                        this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve StepAOS mBack hooks", error);
            }
        }
        try {
            new MBackTimeoutHooks(loader, this::loadSettings, () -> mbackSystemTimeoutEnabled,
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error)).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve non-pressure mBack timeout", error);
        }
        try {
            new NotificationExpansionHooks(loader, this::loadSettings, () -> nativeNotificationExpansionEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error)).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve native notification expansion hooks", error);
        }
        try {
            activeHeadsUpWidthHooks = new HeadsUpWidthHooks(loader, this::loadSettings, () -> headsUpWidthEnabled);
            activeHeadsUpWidthHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve heads-up width classes", e);
        }
        try {
            activeTileCornerHooks = new TileCornerHooks(loader, this::loadSettings,
                    () -> tileCornersEnabled, () -> tileCornerPercent, () -> networkSplitStyle, () -> circleSmallTilesEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeTileCornerHooks.installSmoothCustomCards(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve tile corner shapes", error);
        }
        try {
            new EditModeInsetsHooks(loader, (message, error) -> log(Log.ERROR, "FlymeMod", message, error))
                    .install(loader, (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                            this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve control center edit mode bottom insets", error);
        }
        try {
            if (activeTileCornerHooks != null) {
                activeNotificationAppearanceHooks = new NotificationAppearanceHooks(loader, this::loadSettings,
                        () -> notificationLightEnabled, () -> notificationDarkEnabled, () -> notificationLightOpacity, () -> notificationDarkOpacity,
                        () -> notificationLightEnabled || notificationContourEnabled, () -> notificationCustomCornersEnabled, () -> notificationCornerPercent,
                        () -> notificationBlurRadiusEnabled, () -> notificationBlurRadius, () -> shadeBackdropShrunk, activeTileCornerHooks,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                deoptimize(loader.loadClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow")
                        .getDeclaredMethod("dispatchDraw",Canvas.class));
                deoptimize(loader.loadClass("com.android.systemui.statusbar.notification.row.ExpandableOutlineView")
                        .getDeclaredMethod("getClipPath",boolean.class));
                activeNotificationAppearanceHooks.install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve notification appearance classes", error);
        }
        try {
            activeColorOsMaterialHooks = new ColorOsMaterialHooks(loader, this::loadSettings,
                    () -> colorOsContourEnabled && !isControlCenterStepOsActive(), () -> networkSplitStyle != 0, () -> notificationContourEnabled,
                    () -> notificationLightOpacity, () -> notificationDarkOpacity, activeTileCornerHooks,
                    view -> notificationCustomCornersEnabled && activeNotificationAppearanceHooks != null
                            ? activeNotificationAppearanceHooks.radius(view) : Double.NaN,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeColorOsMaterialHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve ColorOS control center materials", error);
        }
        installOriginalNotificationIcons(loader);
        installMonochromeNotificationActions(loader);
        try {
            new NotificationBackgroundFadeHooks(loader).install(
                    (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters));
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR,"FlymeMod","Cannot resolve merged notification background fade",error);
        }
        try {
            activeChargingInfoHooks = new ChargingInfoHooks(loader, this::loadSettings,
                    () -> statusBarChargingInfoMode, (view, reference) -> {
                        if (activeClockFontHooks != null) activeClockFontHooks.applyStatusBarFont(view, reference);
                        else {
                            view.setTypeface(reference.getTypeface());
                            view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, reference.getTextSize());
                            view.setIncludeFontPadding(reference.getIncludeFontPadding());
                        }
                    }, (message, error) -> log(Log.ERROR, "FlymeMod", message, error),
                    message -> log(Log.INFO, "FlymeMod", message));
            activeChargingInfoHooks.install((name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme charging information view", error);
        }
        try {
            activeNetworkIconOrderHooks = new NetworkIconOrderHooks(this::loadSettings, () -> networkIconOrder, () -> statusBarIconStyle);
            activeNetworkIconOrderHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve native network icon ordering", error);
        }
        try {
            activeStatusBarIconHooks = new StatusBarIconHooks(loader, this::loadSettings, () -> statusBarIconStyle);
            activeStatusBarIconHooks.setWifiDetails(() -> wifiActivityEnabled, () -> wifiVersionEnabled);
            activeStatusBarIconHooks.setBatteryVisibleListener(view -> {
                if (activeChargingInfoHooks != null) activeChargingInfoHooks.onBatteryDrawn(view);
            });
            activeStatusBarIconHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
            new SignalHooks(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::loadSettings, view -> {
                        if (activeClockFontHooks != null) activeClockFontHooks.applyStatusBarFont(view);
                    },
                    () -> mergeDualSignalEnabled, () -> separateNetworkTypeEnabled, () -> statusBarIconStyle,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error)).install();
        } catch (ReflectiveOperationException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve Flyme mobile signal classes", e);
        }
        try {
            activeEmptyShadeTextHooks = new EmptyShadeTextHooks(loader, this::loadSettings,
                    () -> emptyShadeShrinkFadeEnabled, () -> emptyShadeShrinkFadePercent,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeEmptyShadeTextHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve empty shade text hooks", e);
        }
        try {
            new CombinedEmptyShadeHooks(loader, this::loadSettings, () -> combinedEmptyShadeKeepOpenEnabled,
                    () -> combinedEmptyShadeAlwaysCollapsedEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error)).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            try {
                Class<?> qsClass = loader.loadClass("com.android.systemui.shade.QuickSettingsControllerImpl");
                for (Method m : qsClass.getDeclaredMethods()) {
                    if (m.getName().equals("shouldQuickSettingsIntercept") || m.getName().equals("onIntercept")
                            || m.getName().equals("handleTouch")) {
                        deoptimize(m);
                    }
                }
            } catch (ReflectiveOperationException ignored) {}
        } catch (ReflectiveOperationException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve combined empty-shade hooks", e);
        }
        ReboundTimingHooks rebound = null;
        try {
            activeRowRevealHooks = new RowRevealHooks(loader, this::loadSettings, () -> combinedPullAnimationEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeRowRevealHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
            rebound = new ReboundTimingHooks(() -> combinedPullAnimationEnabled || qsTranslationOriginEnabled);
            rebound.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            try {
                new ShadeCloseTouchReleaseHooks(loader,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error))
                        .install(loader,
                                (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                                this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve shade close touch release hooks", error);
            }
            try {
                new ShadeExpansionRateHooks(loader, this::loadSettings,
                        () -> combinedPullAnimationEnabled || qsTranslationOriginEnabled,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error))
                        .install((name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                                this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve shade expansion rate hooks", error);
            }
            BlurRevealTimingHooks blurTiming = new BlurRevealTimingHooks(loader, () -> combinedPullAnimationEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeRowRevealHooks.addVisibilityListener(blurTiming::onVisibilityChanged);
            activeRowRevealHooks.addProgressListener(blurTiming::onRevealProgress);
            blurTiming.deoptimizeWriters(loader, this::deoptimize);
            blurTiming.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            CombinedShadeAnimationHooks animations = new CombinedShadeAnimationHooks(loader, this::loadSettings,
                    () -> combinedPullAnimationEnabled, () -> combinedCollapseFixEnabled,
                    () -> qsTranslationOriginEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeRowRevealHooks.addVisibilityListener(animations::onVisibilityChanged);
            activeRowRevealHooks.addProgressListener(animations::onRevealProgress);
            animations.setVisibleContent(activeRowRevealHooks::hasVisibleContent);
            SecondaryExpansionHooks secondary = new SecondaryExpansionHooks(loader, this::loadSettings,
                    () -> secondaryExpansionEnabled, (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeSecondaryExpansionHooks = secondary;
            animations.setSecondaryOwner(secondary::ownsGesture);
            activeRowRevealHooks.setSecondaryOwner(secondary::ownsPanel);
            secondary.setVisualOwner(animations::releaseForSecondary);
            secondary.install((name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            for (String className : new String[]{"com.android.systemui.shade.QuickSettingsControllerImpl",
                    "com.flyme.systemui.qs.MzQSImpl", "com.flyme.systemui.controlcenter.qs.UnifiedTileLayout"})
                for (Method method : loader.loadClass(className).getDeclaredMethods())
                    if (method.getName().equals("setExpansionHeight") || method.getName().equals("setQsExpansion")
                            || method.getName().equals("closeQs") || method.getName().contains("flingQs")
                            || method.getName().equals("calculateCellSize") || method.getName().equals("measureChild") || method.getName().equals("onMeasure")
                            || method.getName().equals("onTouch") || method.getName().equals("onIntercept")
                            || method.getName().equals("handleTouch") || method.getName().equals("updateExpansion")
                            || method.getName().equals("updateResourceInternal")) deoptimize(method);
            animations.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            try {
                activeCombinedExpandSinkHooks = new CombinedExpandSinkHooks(loader, this::loadSettings,
                        () -> combinedExpandSinkEnabled, () -> combinedExpandSinkDp,
                        (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
                animations.setSinkProvider(activeCombinedExpandSinkHooks);
                activeCombinedExpandSinkHooks.install(
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                        this::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException e) {
                log(Log.ERROR, "FlymeMod", "Cannot resolve combined expand sink classes", e);
            }
        } catch (ReflectiveOperationException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve combined shade animation classes", e);
        }
        try {
            SeparateShadeOriginHooks separate = new SeparateShadeOriginHooks(loader, this::loadSettings, () -> qsTranslationOriginEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            separate.setSlowRebound(() -> combinedPullAnimationEnabled);
            if (activeRowRevealHooks != null) activeRowRevealHooks.addVisibilityListener(separate::onVisibilityChanged);
            separate.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            if (rebound != null) {
                // Install CenterController translation rate-limiting inside SeparateShadeOriginHooks
                // so suppressed native writes never pollute the smoother.
                rebound.installRowStretch(loader,
                        (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            }
        } catch (ReflectiveOperationException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve separate QS translation origin classes", e);
        }
        try {
            // Install inside RowRevealHooks / CombinedShadeAnimationHooks / SeparateShadeOriginHooks
            // so their ThreadLocal MotionEvent remains active during compensated ACTION_DOWN updates.
            LauncherPullDownOffsetHooks.installSystemUi(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot install systemui launcher pull-down offset hooks", error);
        }
        try {
            CollapsedCardHeightHooks heights = new CollapsedCardHeightHooks(loader, this::loadSettings,
                    () -> restoreCollapsedCardHeightEnabled, (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            heights.setGeometryEnabled(() -> secondaryExpansionEnabled);
            heights.install((name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve collapsed QS card height classes", e);
        }
        try {
            activeCollapsedTileRowHooks = new CollapsedTileRowHooks(loader,this::loadSettings,
                    () -> combinedCollapsedTileRowEnabled, () -> combinedPullAnimationEnabled,
                    (message,error) -> log(Log.ERROR,"FlymeMod",message,error));
            activeCollapsedTileRowHooks.setGridGeometry(mini -> activeSecondaryExpansionHooks == null ? null : activeSecondaryExpansionHooks.expandedGeometry(mini));
            activeCollapsedTileRowHooks.install(
                    (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters),this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR,"FlymeMod","Cannot resolve collapsed switch row",error);
        }
        try {
            new WifiLabelHooks(loader, this::loadSettings, () -> wifiLabelEnabled).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve control center Wi-Fi labels", error);
        }
        installDarkBackground(loader);
        installBlurAndScale(loader);
        try {
            SeparateShadeSwipeHooks swipe = new SeparateShadeSwipeHooks(loader, this::loadSettings, () -> separateShadeSwipeEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeSeparateShadeSwipeHooks = swipe;
            swipe.setBlurRadiusOverride(() -> blurRadiusEnabled ? blurRadius * ModuleSettings.BLUR_SCALE : -1);
            if (activeRowRevealHooks != null) swipe.setContentPose(activeRowRevealHooks::setHorizontalPose);
            swipe.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve separate shade swipe classes", error);
        }
        try {
            activeMediaSwipeHooks = new MediaSwipeHooks(loader, this::loadSettings, () -> fixMediaSwipeEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            MediaSwipeHooks mediaSwipe = activeMediaSwipeHooks;
            for (java.lang.reflect.Constructor<?> constructor : loader.loadClass(
                    "com.android.systemui.media.controls.ui.view.MediaCarouselScrollHandler").getDeclaredConstructors()) {
                hook(constructor).intercept(chain -> {
                    Object result = chain.proceed();
                    mediaSwipe.onCreated(chain.getThisObject());
                    return result;
                });
            }
            activeMediaSwipeHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve media swipe behavior", error);
        }
        try {
            activeNotificationSwipeHooks = new NotificationSwipeHooks(loader, this::loadSettings,
                    () -> notificationSwipeSegmentsEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeNotificationSwipeHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve notification swipe segments", error);
        }
        try {
            activeCircleTileHooks = new CircleTileHooks(loader, this::loadSettings, () -> circleSmallTilesEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeCircleTileHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve circular small tiles", error);
        }
        try {
            activeOutsideSmallTileLabelHooks = new OutsideSmallTileLabelHooks(loader, this::loadSettings,
                    () -> outsideSmallTileLabelsEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            if (activeNetworkTileHooks != null) {
                activeOutsideSmallTileLabelHooks.setDataSimLabelSupplier(activeNetworkTileHooks::currentDataSimLabel);
            }
            if (activeRowRevealHooks != null) {
                activeRowRevealHooks.setOnRenderListener(() -> {
                    if (activeOutsideSmallTileLabelHooks != null) {
                        activeOutsideSmallTileLabelHooks.invalidateVisibleOverlays();
                    }
                    if (activeStepOsRuntimeHooks != null) {
                        activeStepOsRuntimeHooks.invalidateAnimatedOverlayHosts();
                    }
                });
            }
            if (activeSecondaryExpansionHooks != null) {
                activeSecondaryExpansionHooks.setOnRenderListener(() -> {
                    if (activeOutsideSmallTileLabelHooks != null) {
                        activeOutsideSmallTileLabelHooks.invalidateVisibleOverlays();
                    }
                    if (activeStepOsRuntimeHooks != null) {
                        activeStepOsRuntimeHooks.invalidateAnimatedOverlayHosts();
                    }
                });
            }
            activeOutsideSmallTileLabelHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve outside 1x1 tile labels", error);
        }
        try {
            activeSplitNetworkCardHooks = new SplitNetworkCardHooks(loader, this::loadSettings,
                    () -> networkSplitStyle, () -> optimize2x1TextEnabled, this::applyIconColor,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeSplitNetworkCardHooks.setContourListener(card -> {
                if (activeColorOsMaterialHooks != null) activeColorOsMaterialHooks.updateNetworkRows(card);
                if (activeTileCornerHooks != null) activeTileCornerHooks.observeNetwork(card);
                if (activeTileBackdropHooks != null) activeTileBackdropHooks.observe(card);
                if (activeStepOsRuntimeHooks != null) activeStepOsRuntimeHooks.syncSplitNetworkCard(card, networkSplitStyle != 0);
            });
            activeSplitNetworkCardHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            activeFoldIdleMediaHooks = new FoldIdleMediaHooks(loader, this::loadSettings,
                    () -> splitNetworkCardEnabled && networkCardFoldMode==1, activeSplitNetworkCardHooks,
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
            activeFoldIdleMediaHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
            activePlaybackNetworkCardHooks = new PlaybackNetworkCardHooks(loader, this::loadSettings,
                    () -> splitNetworkCardEnabled ? networkCardFoldMode : 0, activeSplitNetworkCardHooks,
                    activeFoldIdleMediaHooks, (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activePlaybackNetworkCardHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve split network card", error);
        }
        try {
            activeCardIconLayoutHooks = new CardIconLayoutHooks(loader, this::loadSettings, () -> optimize2x1TextEnabled,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeCardIconLayoutHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve 2x1 card icon layout", error);
        }
        try {
            activeMuteSlashHooks = new MuteSlashHooks(loader, this::loadSettings, () -> animatedMuteSlashEnabled,
                    icon -> whiteActiveEnabled ? sliderIconColors.getOrDefault(icon, Color.WHITE) | 0xFF000000
                            : icon.getImageTintList() == null ? Color.WHITE
                            : icon.getImageTintList().getColorForState(icon.getDrawableState(), Color.WHITE),
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
            activeMuteSlashHooks.install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve animated mute slash", error);
        }
        try {
            new NetworkCardAnimationHooks(loader, this::loadSettings, () -> scaleEnabled).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve network card animation geometry", error);
        }
        try {
            new ShadeRestPositionHooks(loader, this::loadSettings,
                    () -> combinedPullAnimationEnabled || qsTranslationOriginEnabled).install(
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve control-center resting alignment", error);
        }
        Field panelQsContainer = null, stackInteractor = null, stackSidePaddings = null, qsCtrlQs = null, qsCtrlInteractor = null;
        Method interactorClassics = null, flowValue = null, qsGetContainer = null;
        try {
            panelQsContainer = loader.loadClass(PHONE + "ControlCenterPanelView").getField("mQSContainer");
            Class<?> stackCls = loader.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
            stackInteractor = stackCls.getField("mShadeInteractor");
            stackSidePaddings = stackCls.getField("mSidePaddings");
            Class<?> qsCtrlCls = loader.loadClass("com.android.systemui.shade.QuickSettingsControllerImpl");
            qsCtrlQs = qsCtrlCls.getField("mQs");
            qsCtrlInteractor = qsCtrlCls.getField("mShadeInteractor");
            interactorClassics = stackInteractor.getType().getMethod("isClassicsMode");
            flowValue = loader.loadClass("kotlinx.coroutines.flow.StateFlow").getMethod("getValue");
            qsGetContainer = loader.loadClass("com.android.systemui.plugins.qs.QS").getMethod("getContainer");
        } catch (ReflectiveOperationException ignored) {}
        Field fPanelQsContainer = panelQsContainer, fStackInteractor = stackInteractor, fStackSidePaddings = stackSidePaddings;
        Field fQsCtrlQs = qsCtrlQs, fQsCtrlInteractor = qsCtrlInteractor;
        Method mInteractorClassics = interactorClassics, mFlowValue = flowValue, mQsGetContainer = qsGetContainer;
        install(loader, PHONE + "ControlCenterPanelView", "onLayout", chain -> {
            Object result = chain.proceed();
            View root = (View) chain.getThisObject();
            loadSettings(root.getContext());
            if (scaleEnabled) {
                View container = (View) (fPanelQsContainer != null ? fPanelQsContainer.get(root) : root.getClass().getField("mQSContainer").get(root));
                applyScale(container);
            }
            return result;
        }, boolean.class, int.class, int.class, int.class, int.class);
        install(loader, PHONE + "MzQSContainerImpl", "setPadding", chain -> {
            Object result = chain.proceed();
            View container = (View) chain.getThisObject();
            loadSettings(container.getContext());
            if (scaleEnabled) applyScale(container);
            return result;
        }, int.class);
        install(loader, PHONE + "MzQSContainerImpl", "onFinishInflate", chain -> {
            Object result = chain.proceed();
            View container = (View) chain.getThisObject();

            container.addOnLayoutChangeListener((view, left, top, right, bottom,
                    oldLeft, oldTop, oldRight, oldBottom) -> {
                if (left == oldLeft && top == oldTop && right == oldRight && bottom == oldBottom) return;
                loadSettings(view.getContext());
                if (scaleEnabled) applyScale(view);
            });
            return result;
        });
        install(loader, "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
                "updateSidePadding", chain -> {
                    Object result = chain.proceed();
                    View stack = (View) chain.getThisObject();
                    loadSettings(stack.getContext());
                    notificationWidthStacks.add(stack);
                    if (activeCombinedNotificationWidthHooks != null
                            && activeCombinedNotificationWidthHooks.applyWidth(stack,(Integer)chain.getArg(0))) return result;
                    if (!scaleEnabled) return result;
                    Object interactor = fStackInteractor != null ? fStackInteractor.get(stack) : stack.getClass().getField("mShadeInteractor").get(stack);
                    Object mode = mInteractorClassics != null ? mInteractorClassics.invoke(interactor) : interactor.getClass().getMethod("isClassicsMode").invoke(interactor);
                    boolean combined = Boolean.TRUE.equals(mFlowValue != null ? mFlowValue.invoke(mode) : mode.getClass().getMethod("getValue").invoke(mode));
                    int width = (Integer) chain.getArg(0);
                    if (combined && width > 0) {
                        notificationWidthStacks.add(stack);
                        View container = findQsContainer(stack);
                        if (container != null) {
                            int target = notificationTargetWidth(container);
                            if (target > 0) {

                                target = Math.min(width, target);
                                int pad = Math.max(0, Math.round((width - target) / 2f));
                                if (fStackSidePaddings != null) fStackSidePaddings.setInt(stack, pad);
                                else stack.getClass().getField("mSidePaddings").setInt(stack, pad);
                            }
                        }
                    }
                    return result;
                }, int.class);
        install(loader, "com.android.systemui.shade.QuickSettingsControllerImpl",
                "calculateNotificationsTopPadding", chain -> {
                    float original = (Float) chain.proceed();
                    Object controller = chain.getThisObject();

                    if (activeCombinedNotificationWidthHooks != null) activeCombinedNotificationWidthHooks.reset(controller);
                    if (settingsLoaded && !scaleEnabled && !combinedNotificationWidthEnabled) return original;
                    Object qs = fQsCtrlQs != null ? fQsCtrlQs.get(controller) : controller.getClass().getField("mQs").get(controller);
                    if (qs == null) return original;
                    View container = (View) (mQsGetContainer != null ? mQsGetContainer.invoke(qs) : qs.getClass().getMethod("getContainer").invoke(qs));
                    if (container == null || !(clsQsContainer != null ? clsQsContainer.isInstance(container)
                            : StepOsCompat.matchesClass(container, PHONE + "MzQSContainerImpl"))) return original;
                    loadSettings(container.getContext());
                    if (!scaleEnabled && !combinedNotificationWidthEnabled) return original;
                    if (container.getResources().getConfiguration().orientation
                            != Configuration.ORIENTATION_PORTRAIT) return original;
                    Object interactor = fQsCtrlInteractor != null ? fQsCtrlInteractor.get(controller) : controller.getClass().getField("mShadeInteractor").get(controller);
                    Object mode = mInteractorClassics != null ? mInteractorClassics.invoke(interactor) : interactor.getClass().getMethod("isClassicsMode").invoke(interactor);
                    if (!Boolean.TRUE.equals(mFlowValue != null ? mFlowValue.invoke(mode) : mode.getClass().getMethod("getValue").invoke(mode))) return original;

                    float operatingHeight = Math.max(0f,
                            original - container.getY() - container.getPaddingTop());
                    float adjusted = scaleEnabled ? original + operatingHeight * (operationScale(container) - 1f) : original;
                    return activeCombinedNotificationWidthHooks == null ? adjusted
                            : activeCombinedNotificationWidthHooks.padding(controller,container,adjusted);
                }, boolean.class, int.class, float.class);

        try {
            ShadeMotionBudget.install((name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot install shade motion frame budget", error);
        }
        try {
            activeTileBackdropHooks = new TileBackdropHooks(loader, () -> tileBackgroundColorEnabled,
                    () -> experimentalLiquidGlassEnabled,
                    () -> tileBackgroundSaturation / 100.0, () -> notificationBackgroundColorEnabled,
                    () -> notificationLiquidGlassEnabled,
                    () -> notificationBackgroundSaturation / 100.0, () -> networkSplitStyle, activeTileCornerHooks,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error),
                    message -> log(Log.INFO, "FlymeMod", message));
            activeTileBackdropHooks.install((name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve live tile backdrop shader", error);
        }
        try {
            new TileDialogHooks(loader, () -> lightEnabled, this::lightBackgroundColor, this::loadSettings,
                    view -> { if (activeColorOsMaterialHooks != null) activeColorOsMaterialHooks.observeDialog(view); },
                    view -> { controlCenterDialogRoots.add(view); if (activeTileBackdropHooks != null) activeTileBackdropHooks.observeDialog(view); },
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error), () -> darkenEnabled)
                    .install((name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters));
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve control center detail dialog surfaces", error);
        }
        try {
            MediaOutputSurfaceHooks.install(loader,
                    (name, method, hooker, parameters) -> install(loader, name, method, hooker, parameters),
                    this::loadSettings, () -> lightEnabled, () -> tileBackgroundColorEnabled,
                    this::lightBackgroundColor,
                    view -> { if (activeColorOsMaterialHooks != null) activeColorOsMaterialHooks.observeDialog(view); },
                    view -> { controlCenterDialogRoots.add(view); if (activeTileBackdropHooks != null) activeTileBackdropHooks.observeDialog(view); },
                    () -> darkenEnabled, () -> DARK_BACKGROUND);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve media output dialog surface", error);
        }
        XposedInterface.Hooker background = chain -> {
            View tile = (View) chain.getThisObject();
            lightBackgroundTiles.add(tile);
            loadSettings(tile.getContext());
            if (activeTileBackdropHooks != null) activeTileBackdropHooks.observe(tile);
            boolean policyDisabled = chain.getArgs().size() > 1 && Boolean.TRUE.equals(chain.getArg(1));
            // Connectivity activation belongs to its icon circles, not the card surface.
            if (hasActiveTileSurface(tile, (Integer) chain.getArg(0), policyDisabled)) {
                whiteActiveTileViews.add((View) chain.getThisObject());
                return activeTileBackgroundColor();
            }
            return lightEnabled ? lightBackgroundColor() : chain.proceed();
        };
        install(loader, "com.android.systemui.qs.tileimpl.QSTileViewImpl",
                "getBackgroundColorForState", background, int.class, boolean.class);
        // Connectivity, media, device controls and other large cards inherit this method.
        install(loader, "com.flyme.systemui.qs.tileimpl.FlymeCustomQSTileView",
                "getBackgroundColorForState", background, int.class);
        install(loader, PHONE + "MzQQSPanel", "initialize", chain -> {
            Object result = chain.proceed();
            if (activeTileBackdropHooks != null) activeTileBackdropHooks.observePanel((View) chain.getThisObject());
            return result;
        });
        install(loader, PHONE + "MzQSPanel", "setWrapperForUiModel", chain -> {
            View panel = (View) chain.getThisObject();
            lightBackgroundWrappers.put(panel, chain.getArgs().toArray());
            loadSettings(panel.getContext());
            Object result;
            if (!lightEnabled) result = chain.proceed();
            else {
                Object[] args = chain.getArgs().toArray();
                args[0] = args[1] = args[2] = lightBackgroundColor();
                result = chain.proceed(args);
            }
            if (activeTileBackdropHooks != null) activeTileBackdropHooks.observePanel(panel);
            return result;
        }, int.class, int.class, int.class, int.class, int.class);
        // Slider state/theme changes have a separate background setter.
        install(loader, "com.android.systemui.settings.brightness.BrightnessSliderView",
                "changeSliderBgColor", chain -> {
                    Object result = chain.proceed();
                    View view = (View) chain.getThisObject();
                    loadSettings(view.getContext());
                    if (activeBrightnessAutoToggleHooks != null) activeBrightnessAutoToggleHooks.observeOwner(view);
                    if (lightEnabled || whiteActiveEnabled) {
                        Object slider = view.getClass().getField("mSlider").get(view);
                        if (slider != null) tintSliderDrawable((Drawable) slider.getClass()
                                .getMethod("getProgressDrawable").invoke(slider));
                    }
                    return result;
                }, int.class);

        install(loader, "com.meizu.common.widget.ProgressBar", "setProgressDrawable", chain -> {
            View slider = (View) chain.getThisObject();
            if (slider.getClass().getName().equals("com.android.systemui.settings.brightness.ToggleSeekBar")) {
                loadSettings(slider.getContext());
                Drawable drawable = (Drawable) chain.getArg(0);
                if (sliderActiveCornersEnabled && drawable instanceof LayerDrawable layers) {
                    layers.mutate();
                    Drawable progress = layers.findDrawableByLayerId(android.R.id.progress);
                    if (progress instanceof android.graphics.drawable.ClipDrawable clip
                            && !(progress instanceof RoundedSliderProgress)) {
                        RoundedSliderProgress rounded = new RoundedSliderProgress(clip.getDrawable(),
                                2f * slider.getResources().getDisplayMetrics().density);
                        rounded.setBounds(clip.getBounds());
                        rounded.setState(clip.getState());
                        rounded.setLevel(clip.getLevel());
                        rounded.setVisible(clip.isVisible(), false);
                        rounded.setLayoutDirection(clip.getLayoutDirection());
                        layers.setDrawableByLayerId(android.R.id.progress, rounded);
                    }
                }
                if (lightEnabled || whiteActiveEnabled) tintSliderDrawable(drawable);
            }
            Object result = chain.proceed();
            if (activeTileBackdropHooks != null && isToggleSlider(slider)) activeTileBackdropHooks.observe(slider);
            if ((whiteActiveEnabled || brightnessIconAutoToggleEnabled) && isToggleSlider(slider)) {
                updateSliderIcon(slider, false);
            }
            return result;
        }, Drawable.class);
        installWhiteActive(loader);
        installStepOsCompatFixes(loader);
        if (nativeStepOsSystemUi) {
            try {
                activeStepOsRuntimeHooks = new StepOsRuntimeHooks(loader,
                        () -> colorOsContourEnabled,
                        () -> lockscreenDisableStepOsLighting,
                        () -> lightEnabled || tileBackgroundColorEnabled || whiteActiveEnabled,
                        activeTileCornerHooks,
                        (method, hooker) -> hook(method).intercept(hooker),
                        this::deoptimize,
                        (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
                activeStepOsRuntimeHooks.install();
            } catch (RuntimeException | LinkageError error) {
                log(Log.ERROR, "FlymeMod", "Cannot initialize StepAOS runtime hooks", error);
            }
        }
        try {
            activeEarphoneNoiseHooks=new EarphoneNoiseHooks(loader,()->earphoneNoiseControlEnabled,()->heyMelodyNoiseControlEnabled,
                    (message,error)->log(error==null?Log.INFO:Log.ERROR,"FlymeMod",message,error));
            activeEarphoneNoiseHooks.install((className, methodName, interceptor, parameterTypes) ->
                    install(loader, className, methodName, interceptor, parameterTypes),loader,this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR,"FlymeMod","Cannot hook earphone noise controls",error);
        }
        try {
            activeBrightnessAutoToggleHooks = new BrightnessAutoToggleHooks(
                    loader,
                    () -> brightnessIconAutoToggleEnabled,
                    volumeSliderIcons::contains,
                    slider -> {
                        try {
                            updateSliderIcon(slider, true);
                        } catch (ReflectiveOperationException | RuntimeException ignored) {}
                    },
                    (message, error) -> log(error == null ? Log.INFO : Log.ERROR, "FlymeMod", message, error));
            activeBrightnessAutoToggleHooks.install((className, methodName, interceptor, parameterTypes) ->
                    install(loader, className, methodName, interceptor, parameterTypes), this::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot hook brightness auto toggle", error);
        }
    }

    private void tintSliderDrawable(Drawable drawable) {
        if (lightEnabled && drawable instanceof LayerDrawable layers
                && layers.findDrawableByLayerId(android.R.id.background) instanceof GradientDrawable bg) {
            bg.mutate();
            if (!lightSliderBackgrounds.containsKey(bg)) lightSliderBackgrounds.put(bg, bg.getColor());
            bg.setColor(lightBackgroundColor());
        }
        if (whiteActiveEnabled && drawable instanceof LayerDrawable layers) {
            tintProgress(layers.findDrawableByLayerId(android.R.id.progress));
        }
    }

    @android.annotation.SuppressLint("BlockedPrivateApi")
    private void installNotificationAppearanceLayout(ClassLoader loader) {
        String row = "com.android.systemui.statusbar.notification.row.";
        Class<?> contentClass = null;
        Class<?> conversationLayoutClass = null, callLayoutClass = null, conversationWrapperClass = null;
        Field fContaining = null, fMaxHeight = null, fHeadsHeight = null, fExpanded = null, fContracted = null,
                fHeadsUp = null, fMinContracted = null, fIsHeadsUp = null, fRootContainer = null, fWrapperView = null,
                fActionsContainer = null, fContentHeight = null, fMinHeightHint = null, fMediaHolder = null;
        Method mNotifyHeight = null, mSetMeasured = null, mGetHeaderTrans = null, mGetViewMask = null;
        try {
            Class<?> rowCls = loader.loadClass(row + "ExpandableNotificationRow");
            mNotifyHeight = rowCls.getMethod("notifyHeightChanged", boolean.class);
            fldNotificationShowingPublic = rowCls.getField("mShowingPublic");
            mthNotificationShowingLayout = rowCls.getMethod("getShowingLayout");
            mthNotificationIsLive = rowCls.getMethod("isLiveNotification");
            contentClass = loader.loadClass(row + "NotificationContentView");
            fContaining = contentClass.getField("mContainingNotification");
            fMaxHeight = contentClass.getField("mNotificationMaxHeight");
            fHeadsHeight = contentClass.getField("mHeadsUpHeight");
            fExpanded = contentClass.getField("mExpandedChild");
            fContracted = contentClass.getField("mContractedChild");
            fMinContracted = contentClass.getField("mMinContractedHeight");
            fIsHeadsUp = contentClass.getField("mIsHeadsUp");
            mthNotificationWrapper = contentClass.getMethod("getNotificationViewWrapper");
            mSetMeasured = View.class.getDeclaredMethod("setMeasuredDimension", int.class, int.class);
            mSetMeasured.setAccessible(true);
            Class<?> groupCls = loader.loadClass("com.flyme.notification.view.NotificationGroupCollapseContainer");
            fRootContainer = groupCls.getField("mRootContainer");
            Class<?> tmplCls = loader.loadClass(row + "wrapper.NotificationTemplateViewWrapper");
            fWrapperView = tmplCls.getField("mView");
            fActionsContainer = tmplCls.getField("mActionsContainer");
            fContentHeight = tmplCls.getField("mContentHeight");
            fMinHeightHint = tmplCls.getField("mMinHeightHint");
            mGetHeaderTrans = tmplCls.getMethod("getHeaderTranslation", boolean.class);
            Class<?> panelCls = loader.loadClass("com.android.systemui.media.controls.ui.controller.MediaControlPanel");
            fMediaHolder = panelCls.getField("mMediaViewHolder");
            mGetViewMask = fMediaHolder.getType().getMethod("getViewMask");
        } catch (ReflectiveOperationException ignored) {}
        Field fConversationCollapsed = null, fExpandButtonExpanded = null;
        if (contentClass != null) {
            try { fHeadsUp = contentClass.getField("mHeadsUpChild"); } catch (ReflectiveOperationException ignored) {}
        }
        try {
            conversationLayoutClass = loader.loadClass("com.android.internal.widget.ConversationLayout");
            fConversationCollapsed = conversationLayoutClass.getDeclaredField("mIsCollapsed");
            fConversationCollapsed.setAccessible(true);
        } catch (ReflectiveOperationException ignored) {}
        try { callLayoutClass = loader.loadClass("com.android.internal.widget.CallLayout"); } catch (ReflectiveOperationException ignored) {}
        try { conversationWrapperClass = loader.loadClass(row + "wrapper.NotificationConversationTemplateViewWrapper"); } catch (ReflectiveOperationException ignored) {}
        try {
            Class<?> expandButtonClass = loader.loadClass("com.android.internal.widget.NotificationExpandButton");
            fExpandButtonExpanded = expandButtonClass.getDeclaredField("mExpanded");
            fExpandButtonExpanded.setAccessible(true);
        } catch (ReflectiveOperationException ignored) {}
        Resources systemResources = Resources.getSystem();
        int conversationIconContainerId = systemResources.getIdentifier("conversation_icon_container", "id", "android");
        int expandButtonContainerId = systemResources.getIdentifier("expand_button_container", "id", "android");
        int expandButtonId = systemResources.getIdentifier("expand_button", "id", "android");
        Class<?> cContent = contentClass, cConversationLayout = conversationLayoutClass,
                cCallLayout = callLayoutClass, cConversationWrapper = conversationWrapperClass;
        Field cContaining = fContaining, cMaxHeight = fMaxHeight, cHeadsHeight = fHeadsHeight,
                cExpanded = fExpanded, cContracted = fContracted, cHeadsUp = fHeadsUp, cMinContracted = fMinContracted,
                cIsHeadsUp = fIsHeadsUp, cRootContainer = fRootContainer, cWrapperView = fWrapperView,
                cActionsContainer = fActionsContainer, cContentHeight = fContentHeight,
                cMinHeightHint = fMinHeightHint, cMediaHolder = fMediaHolder,
                cConversationCollapsed = fConversationCollapsed, cExpandButtonExpanded = fExpandButtonExpanded;
        Method cNotifyHeight = mNotifyHeight, cSetMeasured = mSetMeasured,
                cGetHeaderTrans = mGetHeaderTrans, cGetViewMask = mGetViewMask;

        install(loader, row + "ExpandableNotificationRow", "getMinHeight", chain -> {
            int nativeHeight = (Integer) chain.proceed();
            if (notificationContentInsets.isEmpty()) return nativeHeight;
            return notificationPublicHeight((View) chain.getThisObject(), nativeHeight);
        });
        install(loader, row + "ExpandableNotificationRow", "onLayout", chain -> {
            Object result = chain.proceed();
            if (notificationPaddingHeightChanges.isEmpty()) return result;
            View notification = (View) chain.getThisObject();

            if (notificationPaddingHeightChanges.remove(notification)) {
                if (cNotifyHeight != null) cNotifyHeight.invoke(notification, false);
                else notification.getClass().getMethod("notifyHeightChanged", boolean.class).invoke(notification, false);
            }
            return result;
        }, boolean.class, int.class, int.class, int.class, int.class);

        install(loader, row + "NotificationContentView", "onMeasure", chain -> {
            View content = (View) chain.getThisObject();
            loadSettings(content.getContext());
            if (!notificationCustomCornersEnabled && notificationContentInsets.isEmpty()
                    && conversationExpandButtonMargins.isEmpty()) return chain.proceed();
            int cornerPadding = notificationCustomCornersEnabled && activeNotificationAppearanceHooks != null
                    ? Math.round(activeNotificationAppearanceHooks.radius(content) * .25f) : 0;
            boolean conversation = (cornerPadding > 0 || !conversationExpandButtonMargins.isEmpty())
                    && isConversationNotificationContent(content, cContracted, cExpanded, cHeadsUp,
                            cConversationLayout, cCallLayout, cConversationWrapper, conversationIconContainerId);
            if (conversation) {
                applyConversationExpandButtonMargins(content, cornerPadding, cContracted, cExpanded, cHeadsUp,
                        cConversationLayout, cCallLayout, conversationIconContainerId,
                        expandButtonContainerId, expandButtonId, cConversationCollapsed, cExpandButtonExpanded);
            }
            int requestedPadding = conversation ? 0 : cornerPadding;
            int previousExtra = notificationAddedVerticalPadding(content);
            applyNotificationContentPadding(content, requestedPadding);
            int extra = notificationAddedVerticalPadding(content);
            if (previousExtra != extra) {
                View notification = (View) (cContaining != null ? cContaining.get(content) : content.getClass().getField("mContainingNotification").get(content));
                if (notification != null) notificationPaddingHeightChanges.add(notification);
            }
            if (extra <= 0) return chain.proceed();

            java.lang.reflect.Field maxHeight = cMaxHeight != null ? cMaxHeight : content.getClass().getField("mNotificationMaxHeight");
            java.lang.reflect.Field headsHeight = cHeadsHeight != null ? cHeadsHeight : content.getClass().getField("mHeadsUpHeight");
            int originalMaxHeight = maxHeight.getInt(content);
            int originalHeadsHeight = headsHeight.getInt(content);
            maxHeight.setInt(content, originalMaxHeight + extra);
            headsHeight.setInt(content, originalHeadsHeight + extra);
            try {
                Object result = chain.proceed();
                View expanded = (View) (cExpanded != null ? cExpanded.get(content) : content.getClass().getField("mExpandedChild").get(content));
                View contracted = (View) (cContracted != null ? cContracted.get(content) : content.getClass().getField("mContractedChild").get(content));

                int nativePadding = content.getPaddingTop() + content.getPaddingBottom() - extra;
                int minimum = (cMinContracted != null ? cMinContracted.getInt(content) : content.getClass().getField("mMinContractedHeight").getInt(content)) - nativePadding;
                if (contracted != null) {
                    android.view.ViewGroup.MarginLayoutParams margins =
                            (android.view.ViewGroup.MarginLayoutParams) contracted.getLayoutParams();
                    minimum -= margins.topMargin + margins.bottomMargin;
                }
                if (contracted != null && contracted.getLayoutParams().height < 0
                        && contracted.getMeasuredHeight() < minimum)
                    contracted.measure(View.MeasureSpec.makeMeasureSpec(contracted.getMeasuredWidth(), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(Math.max(0, minimum),
                                    contracted.getLayoutParams().height == android.view.ViewGroup.LayoutParams.MATCH_PARENT
                                            ? View.MeasureSpec.EXACTLY : View.MeasureSpec.AT_MOST));

                if (expanded != null && expanded.getLayoutParams().height < 0 && contracted != null) {
                    android.view.ViewGroup.MarginLayoutParams margins =
                            (android.view.ViewGroup.MarginLayoutParams) expanded.getLayoutParams();
                    int height = contracted.getMeasuredHeight() - nativePadding - margins.topMargin - margins.bottomMargin;
                    if (expanded.getMeasuredHeight() < height)
                        expanded.measure(View.MeasureSpec.makeMeasureSpec(expanded.getMeasuredWidth(), View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(Math.max(0, height),
                                        expanded.getLayoutParams().height == android.view.ViewGroup.LayoutParams.MATCH_PARENT
                                                ? View.MeasureSpec.EXACTLY : View.MeasureSpec.AT_MOST));
                }

                int childHeight = 0;
                if (contracted != null) childHeight = Math.max(childHeight, contracted.getMeasuredHeight()
                        + 2 * ((android.view.ViewGroup.MarginLayoutParams) contracted.getLayoutParams()).topMargin);
                if (expanded != null) childHeight = Math.max(childHeight, expanded.getMeasuredHeight()
                        + 2 * ((android.view.ViewGroup.MarginLayoutParams) expanded.getLayoutParams()).topMargin);
                int heightSpec = (Integer) chain.getArg(1);
                if (View.MeasureSpec.getMode(heightSpec) != View.MeasureSpec.UNSPECIFIED)
                    childHeight = Math.min(childHeight, View.MeasureSpec.getSize(heightSpec));
                int measuredHeight = childHeight + content.getPaddingTop() + content.getPaddingBottom();
                if (measuredHeight > content.getMeasuredHeight()) {
                    if (cSetMeasured != null) cSetMeasured.invoke(content, content.getMeasuredWidth(), measuredHeight);
                    else {
                        java.lang.reflect.Method setSize = View.class.getDeclaredMethod("setMeasuredDimension", int.class, int.class);
                        setSize.setAccessible(true);
                        setSize.invoke(content, content.getMeasuredWidth(), measuredHeight);
                    }
                }
                return result;
            } finally {
                maxHeight.setInt(content, originalMaxHeight);
                headsHeight.setInt(content, originalHeadsHeight);
            }
        }, int.class, int.class);

        install(loader, "com.flyme.notification.view.NotificationGroupCollapseContainer", "onMeasure", chain -> {
            View group = (View) chain.getThisObject();
            loadSettings(group.getContext());
            if (!notificationCustomCornersEnabled && notificationContentInsets.isEmpty()) return chain.proceed();
            View content = (View) (cRootContainer != null ? cRootContainer.get(group) : group.getClass().getField("mRootContainer").get(group));
            if (content != null) {
                int requestedPadding = notificationCustomCornersEnabled && activeNotificationAppearanceHooks != null
                        && !isConversationNotificationView(content, cConversationLayout, cCallLayout, conversationIconContainerId)
                        ? Math.round(activeNotificationAppearanceHooks.radius(group) * .25f) : 0;
                applyNotificationContentPadding(content, requestedPadding);
            }
            return chain.proceed();
        }, int.class, int.class);
        install(loader, row + "wrapper.NotificationTemplateViewWrapper", "updateActionOffset", chain -> {
            Object result = chain.proceed();
            if (!notificationCustomCornersEnabled) return result;
            Object wrapper = chain.getThisObject();
            View template = (View) (cWrapperView != null ? cWrapperView.get(wrapper) : wrapper.getClass().getField("mView").get(wrapper));
            loadSettings(template.getContext());
            if (!notificationCustomCornersEnabled || !(template.getParent() instanceof View content)
                    || !(cContent != null ? cContent.isInstance(content) : content.getClass().getName().equals(row + "NotificationContentView"))) return result;
            if ((cIsHeadsUp != null ? cIsHeadsUp.getBoolean(content) : content.getClass().getField("mIsHeadsUp").getBoolean(content))
                    || (cExpanded != null ? cExpanded.get(content) : content.getClass().getField("mExpandedChild").get(content)) != template) return result;
            View actions = (View) (cActionsContainer != null ? cActionsContainer.get(wrapper) : wrapper.getClass().getField("mActionsContainer").get(wrapper));
            if (actions != null) {
                int height = cContentHeight != null ? cContentHeight.getInt(wrapper) : wrapper.getClass().getField("mContentHeight").getInt(wrapper);
                int hint = cMinHeightHint != null ? cMinHeightHint.getInt(wrapper) : wrapper.getClass().getField("mMinHeightHint").getInt(wrapper);
                int header = (Integer) (cGetHeaderTrans != null ? cGetHeaderTrans.invoke(wrapper, false) : wrapper.getClass().getMethod("getHeaderTranslation", boolean.class).invoke(wrapper, false));
                float offset = Math.max(0, Math.max(height, hint) - template.getHeight() - header
                        - notificationAddedVerticalPadding(content));
                actions.setTranslationY(offset);
            }
            return result;
        });
        install(loader, row + "wrapper.NotificationHeaderViewWrapper", "resolveHeaderViews", chain -> {
            Object result = chain.proceed();
            Object wrapper = chain.getThisObject();
            View content = (View) (cWrapperView != null ? cWrapperView.get(wrapper) : wrapper.getClass().getField("mView").get(wrapper));
            loadSettings(content.getContext());
            if (activeNotificationAppearanceHooks != null) activeNotificationAppearanceHooks.configureHeader(wrapper,content);
            return result;
        });
        install(loader, "androidx.constraintlayout.utils.widget.ImageFilterView", "setRound", chain -> {
            View image = (View) chain.getThisObject();
            loadSettings(image.getContext());
            int id = cachedMediaMaskBgId;
            if (id < 0) {
                id = image.getResources().getIdentifier("media_mask_bg", "id", "com.android.systemui");
                cachedMediaMaskBgId = id;
            }
            if (id != 0 && image.getId() == id) {
                if (activeNotificationAppearanceHooks != null)
                    return chain.proceed(new Object[]{activeNotificationAppearanceHooks.imageRadius(image,(Float)chain.getArg(0))});
            }
            return chain.proceed();
        }, float.class);
        install(loader, "com.android.systemui.media.controls.ui.controller.MediaControlPanel",
                "setMaskDrawable", chain -> {
            Object result = chain.proceed();
            Object panel = chain.getThisObject();
            Object holder = cMediaHolder != null ? cMediaHolder.get(panel) : panel.getClass().getField("mMediaViewHolder").get(panel);
            if (holder != null) {
                View mask = (View) (cGetViewMask != null ? cGetViewMask.invoke(holder) : holder.getClass().getMethod("getViewMask").invoke(holder));
                loadSettings(mask.getContext());
                if (activeNotificationAppearanceHooks != null) activeNotificationAppearanceHooks.configureMediaMask(mask);
            }
            return result;
        }, int.class);
    }

    private void tintProgress(Drawable drawable) {
        if (drawable instanceof DrawableWrapper wrapper) tintProgress(wrapper.getDrawable());
        else if (drawable instanceof GradientDrawable gradient) {
            gradient.mutate();
            whiteActiveProgress.add(gradient);
            gradient.setColor(activeBackgroundColor());
        } else if (drawable instanceof LayerDrawable layers) {
            for (int i = 0; i < layers.getNumberOfLayers(); i++) tintProgress(layers.getDrawable(i));
        }
    }

    private int lightBackgroundColor() {
        boolean night = backgroundThemeContext != null
                && (backgroundThemeContext.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        return Color.argb(Math.round(LightBackgroundOpacity.effective(lightBackgroundOpacity, night) * 255f / 100f), 255, 255, 255);
    }

    private void refreshLightBackgroundOpacity() {
        for (View panel : new ArrayList<>(lightBackgroundWrappers.keySet())) {
            if (panel == null) continue;
            Object[] original = lightBackgroundWrappers.get(panel);
            if (original == null) continue;
            try { panel.getClass().getMethod("setWrapperForUiModel", int.class, int.class, int.class,
                    int.class, int.class).invoke(panel, original); }
            catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot refresh light card wrapper", error);
            }
        }
        for (View tile : new ArrayList<>(lightBackgroundTiles)) {
            if (tile == null) continue;
            try { tile.getClass().getMethod("updateResources").invoke(tile); }
            catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot refresh light tile background", error);
            }
        }
        for (Map.Entry<GradientDrawable, android.content.res.ColorStateList> entry : new ArrayList<>(lightSliderBackgrounds.entrySet())) {
            if (lightEnabled) entry.getKey().setColor(lightBackgroundColor());
            else entry.getKey().setColor(entry.getValue());
        }
        if (!lightEnabled) lightSliderBackgrounds.clear();
    }

    private int activeTileBackgroundColor() {
        return controlCenterStyle == 2 ? customActiveColor : activeBackgroundColor();
    }

    private int activeTileForegroundColor() {
        return controlCenterStyle == 2 ? Color.WHITE : ACTIVE_FOREGROUND;
    }

    private int activeBackgroundColor() {
        return Color.argb(Math.round(whiteActiveOpacity * 255f / 100f), 255, 255, 255);
    }

    private void refreshWhiteActiveOpacity() {
        java.util.Set<View> tiles = new java.util.HashSet<>(lightBackgroundTiles);
        tiles.addAll(whiteActiveTileViews);
        for (View tile : new ArrayList<>(tiles)) {
            if (tile == null) continue;
            try { tile.getClass().getMethod("updateResources").invoke(tile); }
            catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot refresh active tile opacity", error);
            }
        }
        for (View icon : new ArrayList<>(whiteActiveCircleViews)) {
            if (icon == null) continue;
            try {
                Object state = icon.getClass().getField("mIconState").get(icon);
                if (state != null && state.getClass().getField("state").getInt(state) == 2) {
                    icon.getClass().getMethod("setCircleIconBg", int.class).invoke(icon, icon.getClass().getMethod("getCircleIconBgColor", String.class, int.class)
                                    .invoke(icon, state.getClass().getField("spec").get(state), 2));
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot refresh active circle opacity", error);
            }
        }
        if (whiteActiveEnabled) for (GradientDrawable progress : new ArrayList<>(whiteActiveProgress)) {
            if (progress != null) progress.setColor(activeBackgroundColor());
        }
    }

    private boolean isToggleSlider(View view) {
        return clsToggleSeekBar != null ? clsToggleSeekBar.isInstance(view)
                : view.getClass().getName().equals("com.android.systemui.settings.brightness.ToggleSeekBar");
    }

    private View sliderOwner(View view) {
        Class<?> ownerCls = clsBrightnessSlider;
        for (View current = view; current != null;
                current = current.getParent() instanceof View parent ? parent : null) {
            if (ownerCls != null ? ownerCls.isInstance(current)
                    : current.getClass().getName().equals("com.android.systemui.settings.brightness.BrightnessSliderView")) return current;
        }
        return null;
    }

    private static int volumeSliderIconColor(boolean whiteActive, boolean night, int value, int max) {
        boolean aboveThreshold = max > 0 && (long) value * 100 > (long) max * 15;
        if (!night && !aboveThreshold) return 0xCC555555;
        if (!whiteActive) return Color.WHITE;
        return aboveThreshold ? 0xCC555555 : 0xCCDADADA;
    }

    private void updateSliderIcon(View slider, boolean force) throws ReflectiveOperationException {
        View owner = sliderOwner(slider);
        if (owner == null) return;
        if (activeBrightnessAutoToggleHooks != null) activeBrightnessAutoToggleHooks.observeOwner(owner);
        ImageView icon = (ImageView) (fldSliderIconView != null ? fldSliderIconView.get(owner) : owner.getClass().getField("mIconView").get(owner));
        if (icon == null) return;
        boolean isVolume = volumeSliderIcons.contains(icon);
        if (!isVolume && !whiteActiveEnabled && !brightnessIconAutoToggleEnabled) {
            if (sliderIconColors.remove(icon) != null) {
                clearLottieTint(icon);
                icon.setImageTintList(null);
                icon.setLayerType(View.LAYER_TYPE_NONE, null);
                icon.setAlpha(1f);
                icon.invalidate();
            }
            return;
        }
        int value = (Integer) (mthSeekBarProgress != null ? mthSeekBarProgress.invoke(slider) : slider.getClass().getMethod("getProgress").invoke(slider));
        int max = (Integer) (mthSeekBarMax != null ? mthSeekBarMax.invoke(slider) : slider.getClass().getMethod("getMax").invoke(slider));
        // Low-volume contrast follows the actual theme, independently of shade dimming.
        int color;
        if (isVolume) {
            color = volumeSliderIconColor(whiteActiveEnabled,
                    (icon.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                            == Configuration.UI_MODE_NIGHT_YES, value, max);
        } else if (brightnessIconAutoToggleEnabled && activeBrightnessAutoToggleHooks != null) {
            color = activeBrightnessAutoToggleHooks.iconColor(icon, whiteActiveEnabled, lightEnabled);
        } else {
            color = max > 0 && (long) value * 100 > (long) max * 15
                    ? activeTileIconColor("brightness") : Color.WHITE;
        }
        if (!force && Integer.valueOf(color).equals(sliderIconColors.get(icon))) return;

        applyIconColor(icon, color | 0xFF000000);
        icon.setLayerType(Color.alpha(color) < 255 ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE, null);
        icon.setAlpha(Color.alpha(color) / 255f);
        sliderIconColors.put(icon, color);
    }

    private void ensureLottieReflection(ImageView icon) throws ReflectiveOperationException {
        if (mthLottieAddCallback != null && ctorLottieCallback != null && sharedLottieKeyPath != null && sharedLottieColorFilterProp != null) return;
        ClassLoader loader = icon.getClass().getClassLoader();
        Class<?> keyPath = Class.forName("com.airbnb.lottie.model.KeyPath", false, loader);
        Class<?> callback = Class.forName("com.airbnb.lottie.value.LottieValueCallback", false, loader);
        sharedLottieKeyPath = keyPath.getConstructor(String[].class).newInstance((Object) new String[]{"**"});
        sharedLottieColorFilterProp = Class.forName("com.airbnb.lottie.LottieProperty", false, loader)
                .getField("COLOR_FILTER").get(null);
        ctorLottieCallback = callback.getConstructor(Object.class);
        mthLottieAddCallback = Class.forName("com.airbnb.lottie.LottieAnimationView", false, loader)
                .getMethod("addValueCallback", keyPath, Object.class, callback);
    }

    private void applyIconColor(ImageView icon, int color) throws ReflectiveOperationException {
        // LottieDrawable ignores ImageView's ordinary color filter, so tint its paths.
        ensureLottieReflection(icon);
        Object filter = ctorLottieCallback.newInstance(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        mthLottieAddCallback.invoke(icon, sharedLottieKeyPath, sharedLottieColorFilterProp, filter);
        if (icon.getDrawable() != null && !icon.getDrawable().getClass().getName().equals("com.airbnb.lottie.LottieDrawable")) {
            icon.setImageTintList(ColorStateList.valueOf(color));
        }
        icon.invalidate();
    }

    private void clearLottieTint(ImageView icon) throws ReflectiveOperationException {
        ensureLottieReflection(icon);
        mthLottieAddCallback.invoke(icon, sharedLottieKeyPath, sharedLottieColorFilterProp, null);
    }

    private void refreshActiveIconTheme() {
        for (View icon : new ArrayList<>(whiteActiveCircleViews)) {
            if (icon == null) continue;
            try {
                icon.getClass().getMethod("setIconForUiModelChange").invoke(icon);
                Object state = icon.getClass().getField("mIconState").get(icon);
                if (state == null) continue;
                int value = state.getClass().getField("state").getInt(state);
                String spec = (String) state.getClass().getField("spec").get(state);
                int color = (Integer) icon.getClass().getMethod("getCircleIconBgColor", String.class, int.class)
                        .invoke(icon, spec, value);
                icon.getClass().getMethod("setCircleIconBg", int.class).invoke(icon, color);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, "FlymeMod", "Cannot restore active icon theme", error);
            }
        }
    }

    private void installWhiteActive(ClassLoader loader) {
        Field volumeIconField = null;
        try { volumeIconField = loader.loadClass("com.flyme.systemui.volume.QSVolumeControllerImpl").getField("mIcon"); }
        catch (ReflectiveOperationException ignored) {}
        Field fVolumeIcon = volumeIconField;
        install(loader,"com.flyme.systemui.volume.QSVolumeControllerImpl","changeIconResource",chain -> {
            Object result=chain.proceed();
            ImageView icon=(ImageView)(fVolumeIcon != null ? fVolumeIcon.get(chain.getThisObject()) : chain.getThisObject().getClass().getField("mIcon").get(chain.getThisObject()));
            if(icon!=null) {
                volumeSliderIcons.add(icon);
                hasVolumeSliderIcons = true;
                sliderIconColors.remove(icon);
                if (activeBrightnessAutoToggleHooks != null) activeBrightnessAutoToggleHooks.onVolumeIconMarked(icon);
            }
            return result;
        },int.class);
        install(loader, "android.widget.ImageView", "onDraw", chain -> {
            if (!hasVolumeSliderIcons) return chain.proceed();
            ImageView icon = (ImageView) chain.getThisObject();
            if (volumeSliderIcons.contains(icon)) {
                View owner = sliderOwner(icon);
                if (owner != null) {
                    View slider = (View) (fldSliderSeekBar != null ? fldSliderSeekBar.get(owner) : owner.getClass().getField("mSlider").get(owner));
                    if (slider != null) {
                        loadSettings(icon.getContext());
                        updateSliderIcon(slider, false);
                    }
                }
            }
            return chain.proceed();
        }, Canvas.class);
        Class<?> tileStateClass;
        try {
            tileStateClass = Class.forName("com.android.systemui.plugins.qs.QSTile$State", false, loader);
        } catch (ClassNotFoundException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve active tile state", e);
            return;
        }
        try {
            String helperName = "com.meizu.common.animator.MzPressAnimationHelper";
            Class<?> helper = loader.loadClass(helperName);
            Class<?> spring = loader.loadClass("androidx.dynamicanimation.animation.SpringAnimation");
            java.lang.reflect.Field hardware = helper.getField("mUseHardwareLayer");
            install(loader, helperName, "useHardwareLayer", chain -> {
                View target = (View) chain.getArg(0);
                return isColorOsCircleIcon(target) ? false : chain.proceed();
            }, View.class);

            install(loader, helperName, "doScale", chain -> {
                View target = (View) chain.getArg(0);
                if (!isColorOsCircleIcon(target)) return chain.proceed();
                Object owner = chain.getThisObject();
                boolean previous = hardware.getBoolean(owner);
                hardware.setBoolean(owner, false);
                try { return chain.proceed(); }
                finally { hardware.setBoolean(owner, previous); }
            }, View.class, android.view.MotionEvent.class, spring);
            deoptimize(helper.getDeclaredMethod("addTargetView", View.class, boolean.class));
            deoptimize(helper.getDeclaredMethod("handleCustomTouch", View.class, android.view.MotionEvent.class));
            deoptimize(loader.loadClass(helperName + "$1").getDeclaredMethod("onTouch", View.class, android.view.MotionEvent.class));
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve circular icon press layers", error);
        }
        install(loader, "com.android.systemui.qs.tileimpl.QSIconViewImpl", "setIcon", chain -> {
            Object result = chain.proceed();
            ImageView icon = (ImageView) chain.getArg(0);
            Object tileState = chain.getArg(1);
            loadSettings(icon.getContext());
            if (whiteActiveEnabled && tileState.getClass().getField("state").getInt(tileState) == 2) {
                String spec = (String) tileState.getClass().getField("spec").get(tileState);
                whiteActiveTintedIcons.add(icon);
                applyIconColor(icon, activeTileIconColor(icon, tileState, spec));
            }
            return result;
        }, ImageView.class, tileStateClass, boolean.class);
        install(loader, "com.android.systemui.qs.tileimpl.QSIconViewImpl", "getCircleIconBgColor", chain -> {
            loadSettings(((View) chain.getThisObject()).getContext());
            whiteActiveCircleViews.add((View) chain.getThisObject());
            if (whiteActiveEnabled && (Integer) chain.getArg(1) == 2) {
                return activeTileBackgroundColor();
            }
            return chain.proceed();
        }, String.class, int.class);
        install(loader, "com.android.systemui.qs.tileimpl.QSIconViewImpl", "getIconColorForState", chain -> {
            View icon = (View) chain.getThisObject();
            loadSettings(icon.getContext());
            whiteActiveCircleViews.add(icon);
            if (!whiteActiveEnabled || (Integer) chain.getArg(0) != 2) return chain.proceed();
            Object state = icon.getClass().getField("mIconState").get(icon);
            String spec = state == null ? null : (String) state.getClass().getField("spec").get(state);
            return activeTileIconColor(icon, state, spec);
        }, int.class);
        install(loader, "com.meizu.common.widget.AbsSeekBar", "onProgressRefresh", chain -> {
            Object result = chain.proceed();
            View slider = (View) chain.getThisObject();
            if (isToggleSlider(slider)) {
                loadSettings(slider.getContext());
                if (whiteActiveEnabled || brightnessIconAutoToggleEnabled) updateSliderIcon(slider, false);
            }
            return result;
        }, float.class, boolean.class);
        install(loader, "com.android.systemui.settings.brightness.BrightnessSliderView", "initBrightnessViewComponents", chain -> {
            Object result = chain.proceed();
            View owner = (View) chain.getThisObject();
            loadSettings(owner.getContext());
            if (activeBrightnessAutoToggleHooks != null) activeBrightnessAutoToggleHooks.observeOwner(owner);
            if (whiteActiveEnabled || brightnessIconAutoToggleEnabled) {
                View slider = (View) owner.getClass().getField("mSlider").get(owner);
                if (slider != null) updateSliderIcon(slider, true);
            }
            return result;
        });
        try {
            Class<?> composition = Class.forName("com.airbnb.lottie.LottieComposition", false, loader);
            install(loader, "com.airbnb.lottie.LottieAnimationView", "setComposition", chain -> {
                Object result = chain.proceed();
                View icon = (View) chain.getThisObject();
                View owner = sliderOwner(icon);
                if (owner != null) {
                    loadSettings(icon.getContext());
                    if (whiteActiveEnabled || brightnessIconAutoToggleEnabled || volumeSliderIcons.contains(icon)) {
                        View slider = (View) owner.getClass().getField("mSlider").get(owner);
                        if (slider != null) updateSliderIcon(slider, true);
                    }
                }
                return result;
            }, composition);
            Class<?> animationView = Class.forName("com.airbnb.lottie.LottieAnimationView", false, loader);
            install(loader, animationView.getName(), "setAnimation", chain -> {
                Object result = chain.proceed();
                if ("volume.json".equals(chain.getArg(0))) {
                    ImageView icon = (ImageView) chain.getThisObject();
                    volumeSliderIcons.add(icon);
                    hasVolumeSliderIcons = true;
                    sliderIconColors.remove(icon);
                    if (activeBrightnessAutoToggleHooks != null) activeBrightnessAutoToggleHooks.onVolumeIconMarked(icon);
                    loadSettings(icon.getContext());
                    if (whiteActiveEnabled) {
                        int color = ACTIVE_FOREGROUND;
                        applyIconColor(icon, color | 0xFF000000);
                        icon.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                        icon.setAlpha(Color.alpha(color) / 255f);
                        sliderIconColors.put(icon, color);
                    }
                }
                return result;
            }, String.class);
            install(loader, "com.android.systemui.qs.tileimpl.QSIconViewImpl", "tintLottie", chain -> {
                View owner = (View) chain.getThisObject();
                ImageView glyph = (ImageView) chain.getArg(1);
                loadSettings(owner.getContext());
                boolean active = whiteActiveEnabled
                        && chain.getArg(0).getClass().getField("state").getInt(chain.getArg(0)) == 2;

                if (!active && whiteActiveTintedIcons.remove(glyph)) clearLottieTint(glyph);
                Object result = chain.proceed();
                if (active) {
                    Object tileState = chain.getArg(0);
                    String spec = (String) tileState.getClass().getField("spec").get(tileState);
                    whiteActiveTintedIcons.add(glyph);
                    applyIconColor(glyph, activeTileIconColor(owner, tileState, spec));
                }
                return result;
            }, tileStateClass, animationView, int.class);
        } catch (ClassNotFoundException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve active icon classes", e);
        }
    }

    private boolean isColorOsCircleIcon(View view) throws ReflectiveOperationException {
        if (!(clsQsIconView != null ? clsQsIconView.isInstance(view)
                : view.getClass().getName().equals("com.android.systemui.qs.tileimpl.QSIconViewImpl"))) return false;
        loadSettings(view.getContext());
        return whiteActiveEnabled && (fldQsCircleIconBg != null ? fldQsCircleIconBg.getBoolean(view)
                : view.getClass().getField("mAddCircleIconBg").getBoolean(view));
    }

    private int activeTileIconColor(View icon, Object tileState, String spec) {
        if (controlCenterStyle != 2 && isFocusOrDndSpec(spec)) {
            return resolveFocusRadiantColor(icon, tileState);
        }
        return activeTileIconColor(spec);
    }

    private static boolean isFocusOrDndSpec(String spec) {
        if (spec == null) return false;
        return "dnd".equalsIgnoreCase(spec)
                || DndTileService.SPEC.equals(spec)
                || DndTileService.FULL_SPEC.equals(spec)
                || FocusDndTileService.SPEC.equals(spec)
                || FocusDndTileService.FULL_SPEC.equals(spec);
    }

    private int resolveFocusRadiantColor(View icon, Object tileState) {
        FocusModeSupport.FocusKind kind = null;
        FocusModeTileHooks hooks = focusModeTiles;
        if (hooks != null && icon != null) {
            kind = hooks.currentFocusKind(icon.getContext());
        }
        if (kind == null && tileState != null) {
            try {
                Object rawLabel = tileState.getClass().getField("label").get(tileState);
                String label = rawLabel == null ? null : rawLabel.toString();
                if (label != null && !label.isBlank()) {
                    kind = FocusModeSupport.classify(null, label, null, false);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
        return FocusModeSupport.radiantColor(kind != null ? kind : FocusModeSupport.FocusKind.DND);
    }

    private static boolean isMobileOrDataSimSpec(String spec) {
        if (spec == null) return false;
        String normalized = spec.toLowerCase(java.util.Locale.ROOT);
        if (normalized.equals("mobile") || normalized.equals("mobile_data")
                || normalized.equals("cellular") || normalized.equals("cell")) {
            return true;
        }
        return normalized.contains("networktileservice$mobile")
                || normalized.contains("networktileservice$datasim");
    }

    private int activeTileIconColor(String spec) {
        if (controlCenterStyle == 2 && !("brightness".equals(spec) || "volume".equals(spec) || "sound".equals(spec)))
            return Color.WHITE;
        if (spec == null) return ACTIVE_BLUE_COLOR;
        if (isMobileOrDataSimSpec(spec)) {
            return ACTIVE_MOBILE_COLOR;
        }
        String normalized = spec.toLowerCase(java.util.Locale.ROOT);
        if (normalized.equals("brightness") || normalized.equals("battery")
                || normalized.equals("battery_saver") || normalized.equals("flashlight")) {
            return ACTIVE_YELLOW_COLOR;
        }
        if (normalized.equals("screenrecord") || normalized.equals("screen_record")) {
            return ACTIVE_RED_COLOR;
        }
        if (normalized.equals("dnd")) return ACTIVE_BLUE_COLOR;
        if (normalized.equals("volume") || normalized.equals("sound")) return ACTIVE_VOLUME_COLOR;
        return ACTIVE_BLUE_COLOR;
    }

    private boolean shouldDarken(Context context) {
        loadSettings(context);
        return darkenEnabled;
    }

    private void installBlurAndScale(ClassLoader loader) {
        ThreadLocal<Float> shrinkRatio = new ThreadLocal<>();
        ThreadLocal<Boolean> inShadeApplyBlur = new ThreadLocal<>();
        try {
            install(loader, "com.flyme.systemui.controlcenter.phone.CenterController", "setExpandedFraction", chain -> {
                controlCenterExpandedFraction = ((Number) chain.getArg(0)).floatValue();
                return chain.proceed();
            }, float.class);
        } catch (RuntimeException | LinkageError ignored) {}
        try {
            Class<?> depthClass = Class.forName("com.android.systemui.statusbar.NotificationShadeDepthController", false, loader);
            Field depthInteractor = depthClass.getDeclaredField("shadeInteractor");
            depthInteractor.setAccessible(true);
            Field depthCenterInteractor = depthClass.getDeclaredField("controlCenterInteractor");
            depthCenterInteractor.setAccessible(true);
            Method classicsMethod = depthInteractor.getType().getMethod("isClassicsMode");
            Method centerExpMethod = depthCenterInteractor.getType().getMethod("getExpandedFraction");
            Method stateFlowValue = Class.forName("kotlinx.coroutines.flow.StateFlow", false, loader).getMethod("getValue");
            Class<?> cbClass = Class.forName(depthClass.getName() + "$updateBlurCallback$1", false, loader);
            Field ownerField = cbClass.getDeclaredField("this$0");
            ownerField.setAccessible(true);
            install(loader, cbClass.getName(), "doFrame", chain -> {
                try {
                    Object depth = ownerField.get(chain.getThisObject());
                    boolean classics = Boolean.TRUE.equals(stateFlowValue.invoke(classicsMethod.invoke(depthInteractor.get(depth))));
                    float centerExp = ((Number) stateFlowValue.invoke(centerExpMethod.invoke(depthCenterInteractor.get(depth)))).floatValue();
                    separateNotificationBlurActive = !classics && centerExp <= 0.001f && controlCenterExpandedFraction <= 0.001f;
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
                return chain.proceed();
            }, long.class);
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        try {
            Class<?> viewRoot = Class.forName("android.view.ViewRootImpl", false, loader);
            Method getView = viewRoot.getMethod("getView");
            Class<?> blurUtils = Class.forName("com.android.systemui.statusbar.BlurUtils", false, loader);
            Field maxBlurField = blurUtils.getField("maxBlurRadius");
            install(loader, "android.view.SyncRtSurfaceTransactionApplier$SurfaceParams$Builder",
                    "withBackgroundBlur", chain -> {
                        int blur = (Integer) chain.getArg(0);
                        int inset = (Integer) chain.getArg(1);
                        boolean scaleModified = false;
                        if (backgroundScaleEnabled) {
                            Float ratio = shrinkRatio.get();
                            if (ratio != null && ratio != 1f) {
                                inset = Math.round(inset * ratio);
                                scaleModified = true;
                            }
                        }
                        if (Boolean.TRUE.equals(inShadeApplyBlur.get())) {
                            boolean shrunk = inset > 0;
                            if (shrunk != shadeBackdropShrunk) {
                                shadeBackdropShrunk = shrunk;
                                NotificationAppearanceHooks notifHooks = activeNotificationAppearanceHooks;
                                if (notifHooks != null) mainHandler.post(notifHooks::refresh);
                            }
                        }
                        if (!scaleModified) return chain.proceed();
                        Object[] args = chain.getArgs().toArray();
                        args[1] = inset;
                        return chain.proceed(args);
                    }, int.class, int.class);
            install(loader, "com.android.systemui.statusbar.BlurUtils", "applyBlurMZ", chain -> {
                Object root = chain.getArg(0);
                if (root == null) return chain.proceed();
                View view = (View) getView.invoke(root);
                if (view == null || !(clsNotificationShadeWindow != null ? clsNotificationShadeWindow.isInstance(view)
                        : view.getClass().getName().equals("com.android.systemui.shade.NotificationShadeWindowView")))
                    return chain.proceed();
                loadSettings(view.getContext());
                boolean useNotificationBlur = separateNotificationBlurActive;
                boolean customBlur = useNotificationBlur ? notificationBlurRadiusEnabled : blurRadiusEnabled;
                int targetBlurRadius = useNotificationBlur ? notificationBlurRadius : blurRadius;
                boolean customScale = backgroundScaleEnabled;
                Object[] replacementArgs = null;
                if (customBlur) {
                    int original = (Integer) chain.getArg(1);
                    float max = maxBlurField.getFloat(chain.getThisObject());
                    if (max > 0 && original > 0) {
                        float progress = Math.max(0f, Math.min(1f, original / max));
                        replacementArgs = chain.getArgs().toArray();
                        replacementArgs[1] = Math.round(progress * targetBlurRadius * ModuleSettings.BLUR_SCALE);
                        if ((Float) replacementArgs[3] <= 0f) replacementArgs[3] = progress;
                    }
                }
                Boolean previousInShade = inShadeApplyBlur.get();
                inShadeApplyBlur.set(Boolean.TRUE);
                Float previous = shrinkRatio.get();
                if (customScale) shrinkRatio.set(backgroundScale / 100f);
                try {
                    return replacementArgs == null ? chain.proceed() : chain.proceed(replacementArgs);
                } finally {
                    if (previousInShade == null) inShadeApplyBlur.remove();
                    else inShadeApplyBlur.set(previousInShade);
                    if (customScale) {
                        if (previous == null) shrinkRatio.remove();
                        else shrinkRatio.set(previous);
                    }
                }
            }, viewRoot, int.class, boolean.class, float.class);
            deoptimize(blurUtils.getDeclaredMethod("applyBlurMZ", viewRoot, int.class, boolean.class, float.class));
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve blur/scale methods", error);
        }
        // The root wallpaper render effect is a second, independent blur path.
        String blurEffectMethod = "setFlymeBlurEffect";
        try {
            Class<?> blurCls = loader.loadClass("com.flyme.systemui.utils.MzBlurUtils");
            blurEffectMethod = StepOsCompat.declaredMethod(blurCls, "setFlymeBlurEffect",
                    "setStepOSBlurEffect", View.class, boolean.class, float.class).getName();
        } catch (ReflectiveOperationException ignored) {}
        install(loader, "com.flyme.systemui.utils.MzBlurUtils", blurEffectMethod, chain -> {
            View view = (View) chain.getArg(0);
            loadSettings(view.getContext());
            boolean useNotificationBlur = separateNotificationBlurActive;
            boolean customBlur = useNotificationBlur ? notificationBlurRadiusEnabled : blurRadiusEnabled;
            int targetBlurRadius = useNotificationBlur ? notificationBlurRadius : blurRadius;
            if (!customBlur || !Boolean.TRUE.equals(chain.getArg(1))) return chain.proceed();
            int id = cachedRootContainerId;
            if (id < 0) {
                id = StepOsCompat.resolveId(view.getResources(), "mz_root_container", "id", "com.android.systemui");
                cachedRootContainerId = id;
            }
            if (id == 0 || view.getId() != id) return chain.proceed();
            Object[] args = chain.getArgs().toArray();
            // ControlCenterBlurInteractor.createBlurState uses 300 as its maximum.
            args[2] = Math.max(0f, Math.min(1f, (Float) args[2] / 300f))
                    * targetBlurRadius * ModuleSettings.BLUR_SCALE;
            if (targetBlurRadius == 0) args[1] = false;
            return chain.proceed(args);
        }, View.class, boolean.class, float.class);
    }

    private void installDarkBackground(ClassLoader loader) {
        try {
            tileForegroundBrightness = new TileForegroundBrightness(loader, () -> tileForegroundBrightnessEnabled,
                    () -> tileForegroundBrightnessPercent, () -> optimize2x1TextEnabled, () -> networkSplitStyle != 0,
                    (message, error) -> log(Log.ERROR, "FlymeMod", message, error));
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve tile foreground brightness", error);
        }
        try {
            Class<?> tile = loader.loadClass("com.android.systemui.qs.tileimpl.QSTileViewImpl");
            Class<?> custom = loader.loadClass("com.flyme.systemui.qs.tileimpl.FlymeCustomQSTileView");
            activeControlCenterForegroundHooks = new ControlCenterForegroundHooks(this::shouldDarken,
                    this::isControlCenterView, view -> {

                for (View current = view; current != null;
                        current = current.getParent() instanceof View parent ? parent : null) {
                    if (tile.isInstance(current) || custom.isInstance(current)) return true;
                }
                return false;
            });
            activeControlCenterForegroundHooks.install(
                    (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters));
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR,"FlymeMod","Cannot resolve native control center foreground palette",error);
        }
        try {
            new NotificationForegroundHooks(loader,this::loadSettings,() -> notificationLightEnabled,
                    this::shouldDarken,this::isControlCenterView).install(
                    (name,method,hooker,parameters) -> install(loader,name,method,hooker,parameters));
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR,"FlymeMod","Cannot resolve dark shade notification foreground",error);
        }
        Map<Object, ShadeDimFrame> dimFrames = new WeakHashMap<>();
        Field npvcView = null, npvcKeyguard = null, npvcDimColor = null, npvcSurface = null;
        Method npvcUpdateDim = null, npvcBarState = null, keyguardIsShowing = null;
        Field centerCtx = null, centerBehind = null, qsStatusView = null;
        try {
            Class<?> npvc = Class.forName("com.android.systemui.shade.NotificationPanelViewController", false, loader);
            npvcView = npvc.getField("mView");
            npvcUpdateDim = npvc.getMethod("updateDimColor");
            npvcKeyguard = npvc.getField("mKeyguardStateController");
            npvcBarState = npvc.getMethod("getBarState");
            npvcDimColor = npvc.getField("mDimColor");
            npvcSurface = npvc.getField("mBackgroundSurface");
            keyguardIsShowing = Class.forName("com.android.systemui.statusbar.policy.KeyguardStateController", false, loader).getMethod("isShowing");
            Class<?> centerCls = loader.loadClass(PHONE + "CenterController");
            centerCtx = centerCls.getField("mContext");
            centerBehind = centerCls.getField("mBehindView");
            qsStatusView = loader.loadClass("com.flyme.systemui.controlcenter.qs.QSStatusBarController").getField("mView");
        } catch (ReflectiveOperationException ignored) {}
        Field fNpvcView = npvcView, fNpvcKeyguard = npvcKeyguard, fNpvcDimColor = npvcDimColor, fNpvcSurface = npvcSurface;
        Method mNpvcUpdateDim = npvcUpdateDim, mNpvcBarState = npvcBarState, mKeyguardIsShowing = keyguardIsShowing;
        Field fCenterCtx = centerCtx, fCenterBehind = centerBehind, fQsStatusView = qsStatusView;

        install(loader, "com.android.systemui.shade.NotificationPanelViewController", "allowSetShadeBlur", chain ->
                blurDimOwner.get() == chain.getThisObject() ? true : chain.proceed());
        install(loader, "com.android.systemui.shade.NotificationPanelViewController", "showBackgroundBlurDimLayer", chain -> {
            Object controller = chain.getThisObject();
            View view = (View) (fNpvcView != null ? fNpvcView.get(controller) : controller.getClass().getField("mView").get(controller));
            boolean wantDark = shouldDarken(view.getContext());
            if (!wantDark && !surfaceDarkBackground) return chain.proceed();
            // Re-read the theme's native color before applying the optional black backdrop.
            if (mNpvcUpdateDim != null) mNpvcUpdateDim.invoke(controller);
            else controller.getClass().getMethod("updateDimColor").invoke(controller);
            Object keyguard = fNpvcKeyguard != null ? fNpvcKeyguard.get(controller) : controller.getClass().getField("mKeyguardStateController").get(controller);
            boolean locked = (Boolean) (mKeyguardIsShowing != null ? mKeyguardIsShowing.invoke(keyguard)
                    : Class.forName("com.android.systemui.statusbar.policy.KeyguardStateController", false, loader).getMethod("isShowing").invoke(keyguard))
                    || ((Integer) (mNpvcBarState != null ? mNpvcBarState.invoke(controller) : controller.getClass().getMethod("getBarState").invoke(controller))) != 0;
            boolean active = wantDark && !locked;
            if (active) {
                if (fNpvcDimColor != null) fNpvcDimColor.setInt(controller, DARK_BACKGROUND);
                else controller.getClass().getField("mDimColor").setInt(controller, DARK_BACKGROUND);
            }
            Object previous = blurDimOwner.get();
            if (active) blurDimOwner.set(controller); else blurDimOwner.remove();
            try {
                Field surfaceField = fNpvcSurface != null ? fNpvcSurface : controller.getClass().getField("mBackgroundSurface");
                Object surface = surfaceField.get(controller);
                float fraction = locked ? 0f : (Float) chain.getArg(0);
                if (active) fraction = ShadeDimFrame.effectiveFraction(fraction);
                int color = fNpvcDimColor != null ? fNpvcDimColor.getInt(controller) : controller.getClass().getField("mDimColor").getInt(controller);
                ShadeDimFrame frame = dimFrames.computeIfAbsent(controller, ignored -> new ShadeDimFrame());
                Object result = null;
                if (!active || !frame.matches(surface, fraction, color)) {
                    if (fraction <= 0f && (active || locked || surfaceDarkBackground)) {
                        ShadeDimFrame.removeImmediately(controller, surfaceField);
                    } else {
                        result = chain.proceed(new Object[]{fraction});
                    }
                    surface = surfaceField.get(controller);
                    frame.record(active ? surface : null, fraction, color);
                }
                surfaceDarkBackground = active
                        && view.isAttachedToWindow()
                        && (surfaceDarkBackground
                            || surface != null);
                return result;
            } finally {
                if (previous == null) blurDimOwner.remove(); else blurDimOwner.set(previous);
            }
        }, float.class);
        try {
            // Its small eligibility getter may have been inlined by the ROM compiler.
            deoptimize(Class.forName("com.android.systemui.shade.NotificationPanelViewController", false, loader)
                    .getDeclaredMethod("showBackgroundBlurDimLayer", float.class));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot deoptimize control center blur dim layer", error);
        }
        install(loader, "com.android.systemui.scrim.ScrimView", "onDraw", chain -> {
            if (!surfaceDarkBackground || !darkenEnabled) return chain.proceed();
            View scrim = (View) chain.getThisObject();
            int id = cachedCenterBehindId;
            if (id < 0) {
                id = scrim.getResources().getIdentifier("center_behind", "id", "com.android.systemui");
                cachedCenterBehindId = id;
            }
            if (id != 0 && scrim.getId() == id
                    && shouldDarken(scrim.getContext())
                    && (activeSeparateShadeSwipeHooks == null || !activeSeparateShadeSwipeHooks.drawsCenterBackdrop(scrim))) return null;
            return chain.proceed();
        }, Canvas.class);

        install(loader, PHONE + "CenterController", "setBehindViewColor", chain -> {
            Object result = chain.proceed();
            Object controller = chain.getThisObject();
            Context context = (Context) (fCenterCtx != null ? fCenterCtx.get(controller) : controller.getClass().getField("mContext").get(controller));
            View scrim = (View) (fCenterBehind != null ? fCenterBehind.get(controller) : controller.getClass().getField("mBehindView").get(controller));
            // The original method has just installed the current theme's drawable.
            if (scrim != null) originalCenterBackgrounds.remove(scrim);
            if (shouldDarken(context)) {
                updateCenterBackground(scrim, true);
            }
            return result;
        });
        // Ui-mode animation also writes a tint on every frame; keep the black scrim.
        install(loader, PHONE + "CenterController", "setBehindViewColor", chain -> {
            Object controller = chain.getThisObject();
            Context context = (Context) (fCenterCtx != null ? fCenterCtx.get(controller) : controller.getClass().getField("mContext").get(controller));
            boolean active = shouldDarken(context);
            View scrim = (View) (fCenterBehind != null ? fCenterBehind.get(controller) : controller.getClass().getField("mBehindView").get(controller));
            updateCenterBackground(scrim, active);
            return active ? null : chain.proceed();
        }, Integer.class);

        // Header callbacks propagate the same color to footer/edit/device-center text.
        try {
            deoptimize(loader.loadClass("com.flyme.systemui.statusbar.phone.StatusBarHeaderView")
                    .getDeclaredMethod("updateViewColor",int.class));
            deoptimize(loader.loadClass("com.flyme.systemui.controlcenter.qs.QSStatusBarController")
                    .getDeclaredMethod("updateViewColor",int.class));
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR,"FlymeMod","Cannot deoptimize dark control center header colors",error);
        }
        install(loader, "com.flyme.systemui.statusbar.phone.StatusBarHeaderView", "updateViewColor", chain -> {
            View header = (View) chain.getThisObject();
            nativeHeaderColors.put(header,(Integer)chain.getArg(0));
            return shouldDarken(header.getContext())
                    ? chain.proceed(new Object[]{Color.WHITE}) : chain.proceed();
        }, int.class);
        install(loader, "com.flyme.systemui.controlcenter.qs.QSStatusBarController", "updateViewColor", chain -> {
            Object controller = chain.getThisObject();
            View view = (View) (fQsStatusView != null ? fQsStatusView.get(controller) : controller.getClass().getField("mView").get(controller));
            nativeHeaderColors.put(controller,(Integer)chain.getArg(0));
            return shouldDarken(view.getContext())
                    ? chain.proceed(new Object[]{Color.WHITE}) : chain.proceed();
        }, int.class);
        try {
            Class<?> privacyChip = loader.loadClass("com.flyme.systemui.privacy.FlymeOngoingPrivacyChip");
            for (Method m : privacyChip.getDeclaredMethods()) {
                String mName = m.getName();
                if ("updateColors".equals(mName) || "updateColors$default".equals(mName)
                        || "onShadeModeChanged".equals(mName) || "onDarkChanged".equals(mName)) {
                    deoptimize(m);
                }
            }
            Field privacyTextField = privacyChip.getDeclaredField("text");
            privacyTextField.setAccessible(true);
            install(loader, privacyChip.getName(), "onFinishInflate", chain -> {
                Object result = chain.proceed();
                View chip = (View) chain.getThisObject();
                nativePrivacyChips.putIfAbsent(chip, new boolean[]{false, false});
                if (shouldDarken(chip.getContext())) {
                    Object tv = privacyTextField.get(chip);
                    if (tv instanceof TextView) ((TextView) tv).setTextColor(Color.WHITE);
                }
                return result;
            });
            install(loader, privacyChip.getName(), "updateColors", chain -> {
                View chip = (View) chain.getThisObject();
                boolean z = Boolean.TRUE.equals(chain.getArg(0));
                boolean z2 = Boolean.TRUE.equals(chain.getArg(1));
                nativePrivacyChips.put(chip, new boolean[]{z, z2});
                if (shouldDarken(chip.getContext())) {
                    Object result = chain.proceed(new Object[]{true, false});
                    Object tv = privacyTextField.get(chip);
                    if (tv instanceof TextView) ((TextView) tv).setTextColor(Color.WHITE);
                    return result;
                }
                return chain.proceed();
            }, boolean.class, boolean.class);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot hook dark control center privacy chip color", error);
        }

        ThreadLocal<Boolean> nightForeground = new ThreadLocal<>();
        install(loader,"com.flyme.systemui.utils.SystemUICommonUtils","isNightModel",chain ->
                Boolean.TRUE.equals(nightForeground.get()) ? true : chain.proceed(),Context.class);
        XposedInterface.Hooker nativeForeground = chain -> {
            View view = (View) chain.getThisObject();
            if (!shouldDarken(view.getContext()) || !isControlCenterView(view)) return chain.proceed();
            Boolean previous = nightForeground.get();
            nightForeground.set(true);
            try { return chain.proceed(); }
            finally { if (previous == null) nightForeground.remove(); else nightForeground.set(previous); }
        };
        XposedInterface.Hooker foreground = chain -> {
            View view = (View) chain.getThisObject();
            loadSettings(view.getContext());
            if (hasActiveTileSurface(view, (Integer) chain.getArg(0),
                    chain.getArgs().size() > 1 && Boolean.TRUE.equals(chain.getArg(1)))) return activeTileForegroundColor();
            return chain.proceed();
        };
        XposedInterface.Hooker secondaryForeground = chain -> {
            View owner = (View) chain.getThisObject();
            int color = (Integer) foreground.intercept(chain);
            return tileForegroundBrightness == null ? color : tileForegroundBrightness.subtitle(owner, color);
        };
        for (String method : new String[]{"getLabelColorForState", "getSecondaryLabelColorForState"}) {
            XposedInterface.Hooker labelHook = method.equals("getSecondaryLabelColorForState")
                    ? secondaryForeground : foreground;
            install(loader, "com.android.systemui.qs.tileimpl.QSTileViewImpl", method,
                    labelHook, int.class, boolean.class);
            install(loader, "com.flyme.systemui.qs.tileimpl.FlymeCustomQSTileView", method,
                    labelHook, int.class);
        }
        install(loader,"com.android.systemui.qs.tileimpl.QSIconViewImpl","getIconColorForState",
                chain -> {
                    View owner = (View) chain.getThisObject();
                    loadSettings(owner.getContext());
                    int color = (Integer) nativeForeground.intercept(chain);
                    return tileForegroundBrightness == null ? color
                            : tileForegroundBrightness.icon(owner, (Integer) chain.getArg(0), color);
                },int.class);
        try {
            for (String name : new String[]{"com.android.systemui.qs.tileimpl.QSTileViewImpl",
                    "com.flyme.systemui.qs.tileimpl.FlymeCustomQSTileView"}) {
                Class<?> type = loader.loadClass(name);
                Class<?>[] args = name.endsWith("QSTileViewImpl")
                        ? new Class<?>[]{int.class,boolean.class} : new Class<?>[]{int.class};
                for (String method : new String[]{"getLabelColorForState","getSecondaryLabelColorForState"})
                    deoptimize(type.getDeclaredMethod(method,args));
            }
            deoptimize(loader.loadClass("com.android.systemui.qs.tileimpl.QSIconViewImpl")
                    .getDeclaredMethod("getIconColorForState",int.class));
        } catch (ReflectiveOperationException error) {
            log(Log.ERROR,"FlymeMod","Cannot deoptimize native control center foreground colors",error);
        }
        try {
            Class<?> state = Class.forName("com.android.systemui.plugins.qs.QSTile$State", false, loader);
            install(loader, "com.android.systemui.qs.tileimpl.QSIconViewImpl", "getColor", chain -> {
                View view = (View) chain.getThisObject();
                loadSettings(view.getContext());
                int tileState = chain.getArg(0).getClass().getField("state").getInt(chain.getArg(0));
                if (whiteActiveEnabled && tileState == 2) return activeTileForegroundColor();
                return chain.proceed();
            }, state);
        } catch (ClassNotFoundException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve QSTile.State", e);
        }
    }

    private boolean hasActiveTileSurface(View view, int state, boolean disabledByPolicy) {
        return whiteActiveEnabled && state == 2 && !disabledByPolicy && !hasCircularCardActivation(view);
    }

    private boolean hasCircularCardActivation(View view) {
        if (isConnectivityCard(view)) return true;
        if (clsDeviceCenterCard != null ? clsDeviceCenterCard.isInstance(view)
                : StepOsCompat.matchesClass(view, "com.flyme.systemui.qs.tileimpl.DeviceCenterQSTileViewImpl")) return true;
        try {
            String spec = (String) (fldTileSpec != null ? fldTileSpec.get(view) : view.getClass().getField("tileSpec").get(view));
            // The first state update sets tileSpec only after choosing colors.
            Object icon = mthTileGetIcon != null ? mthTileGetIcon.invoke(view) : view.getClass().getMethod("getIcon").invoke(view);
            Object state = fldQsIconState != null ? fldQsIconState.get(icon) : icon.getClass().getField("mIconState").get(icon);
            if (state != null) spec = (String) (fldTileStateSpec != null ? fldTileStateSpec.get(state) : state.getClass().getField("spec").get(state));
            if ("dnd".equals(spec) || "controls".equals(spec)
                    || "wifi".equals(spec) || "bt".equals(spec) || "bluetooth".equals(spec)
                    || DndTileService.SPEC.equals(spec) || DndTileService.FULL_SPEC.equals(spec)) {
                return true;
            }
            // On StepAOS expanded QS, standalone wide cards (e.g. Wi-Fi/BT) carry a circular icon
            // background (mAddCircleIconBg == true) so activation tints the icon circle, not the card.
            if (nativeStepOsSystemUi && icon != null
                    && !StepOsCompat.matchesClass(view, "com.flyme.systemui.qs.tileimpl.SquareQSTileViewImpl")) {
                boolean hasCircle = fldQsCircleIconBg != null ? fldQsCircleIconBg.getBoolean(icon)
                        : icon.getClass().getField("mAddCircleIconBg").getBoolean(icon);
                if (hasCircle) return true;
            }
            return false;
        } catch (ReflectiveOperationException | RuntimeException ignored) { return false; }
    }

    private boolean isConnectivityCard(View view) {
        return clsConnectivityCard != null ? clsConnectivityCard.isInstance(view)
                : StepOsCompat.matchesClass(view, "com.flyme.systemui.qs.tileimpl.ConnectivityQSTileViewImpl");
    }

    private void updateCenterBackground(View scrim, boolean active) throws ReflectiveOperationException {
        if (scrim == null) return;
        if (active && !originalCenterBackgrounds.containsKey(scrim)) {
            Drawable original = (Drawable) (mthScrimGetDrawable != null ? mthScrimGetDrawable.invoke(scrim)
                    : scrim.getClass().getMethod("getDrawableMZ").invoke(scrim));
            originalCenterBackgrounds.put(scrim, original);
            if (mthScrimSetDrawable != null) mthScrimSetDrawable.invoke(scrim, new ColorDrawable(DARK_BACKGROUND));
            else StepOsCompat.method(scrim.getClass(), "setDrawableMz", "setDrawableStepOS", Drawable.class)
                    .invoke(scrim, new ColorDrawable(DARK_BACKGROUND));
        } else if (!active && originalCenterBackgrounds.containsKey(scrim)) {
            // Restore before letting the original day-mode tint animation proceed.
            Drawable original = originalCenterBackgrounds.remove(scrim);
            if (original != null) {
                if (mthScrimSetDrawable != null) mthScrimSetDrawable.invoke(scrim, original);
                else StepOsCompat.method(scrim.getClass(), "setDrawableMz", "setDrawableStepOS", Drawable.class)
                        .invoke(scrim, original);
            }
        }
    }

    private boolean isControlCenterView(View view) {
        Class<?> stack = clsNotificationStack, row = clsNotificationRow, land = clsLandscapeHeadsUp;
        Class<?> panel = clsControlCenterPanel, statusBar = clsQsStatusBar, container = clsQsContainer;
        boolean hasDialogs = !controlCenterDialogRoots.isEmpty();
        for (View current = view; current != null;
                current = current.getParent() instanceof View parent ? parent : null) {
            if (stack != null && stack.isInstance(current)) return false;
            if (row != null && row.isInstance(current)) return false;
            if (land != null && land.isInstance(current)) return false;
            if (panel != null && panel.isInstance(current)) return true;
            if (statusBar != null && statusBar.isInstance(current)) return true;
            if (container != null && container.isInstance(current)) return true;
            if (hasDialogs && controlCenterDialogRoots.contains(current)) return true;
        }
        return false;
    }

    private void applyScale(View container) {
        if (container == null || container.getWidth() == 0) return;
        container.setPivotX(container.getWidth() / 2f);
        // The full-screen container reserves the header space as top padding.
        container.setPivotY(container.getPaddingTop());
        float scale = computeOperationScale(container);
        container.setScaleX(scale);
        container.setScaleY(scale);
        int target = notificationTargetWidth(container);
        Integer previous = scaledNotificationWidths.put(container, target);
        if ((previous == null || previous != target) && !combinedNotificationWidthEnabled) {
            // The stack may have measured before QS; refresh once after QS dimensions settle.
            for (View stack : new ArrayList<>(notificationWidthStacks)) {
                if (stack != null && stack.getRootView() == container.getRootView()) stack.requestLayout();
            }
        }
    }

    private View findQsContainer(View view) {
        if (clsQsContainer != null ? clsQsContainer.isInstance(view) : StepOsCompat.matchesClass(view, PHONE + "MzQSContainerImpl")) return view;
        int id = cachedQsContainerId;
        if (id < 0) {
            id = StepOsCompat.resolveId(view.getResources(), "mz_quick_settings_container", "id", "com.android.systemui");
            cachedQsContainerId = id;
        }
        return id == 0 ? null : view.getRootView().findViewById(id);
    }

    private OperationArea operationArea(View container) {
        OperationArea area = operationAreas.get(container);
        if (area != null && area.mini.get() != null && area.pager.get() != null) return area;
        int miniId = cachedMiniPanelId;
        if (miniId < 0) {
            miniId = StepOsCompat.resolveId(container.getResources(), "mz_quick_settings_panel_mini", "id", "com.android.systemui");
            cachedMiniPanelId = miniId;
        }
        int pagerId = cachedPagerId;
        if (pagerId < 0) {
            pagerId = container.getResources().getIdentifier("paged_unified_tile_layout", "id", "com.android.systemui");
            cachedPagerId = pagerId;
        }
        View mini = miniId == 0 ? null : container.findViewById(miniId);
        View pager = pagerId == 0 ? null : container.findViewById(pagerId);
        area = new OperationArea(mini, pager);
        if (mini != null && pager != null) {
            operationAreas.put(container, area);
            java.lang.ref.WeakReference<View> owner = new java.lang.ref.WeakReference<>(container);
            View.OnLayoutChangeListener layout = (view, l, t, r, b, ol, ot, or, ob) -> {
                View target = owner.get();
                if (target != null && scaleEnabled) applyScale(target);
            };
            mini.addOnLayoutChangeListener(layout);
            pager.addOnLayoutChangeListener(layout);
        }
        return area;
    }

    private int miniPanelContentWidth(View container) {
        View mini = operationArea(container).mini.get();
        return mini == null ? 0 : Math.max(0, mini.getMeasuredWidth() - mini.getPaddingLeft() - mini.getPaddingRight());
    }

    private int expandedPanelContentWidth(View container) {
        OperationArea area = operationArea(container);
        View pager = area.pager.get();
        if (pager == null || area.contentWidth == null) return 0;
        try { return ((Number) area.contentWidth.invoke(pager)).intValue(); }
        catch (ReflectiveOperationException | RuntimeException error) { return 0; }
    }

    private static final class OperationArea {
        final java.lang.ref.WeakReference<View> mini, pager;
        final java.lang.reflect.Method contentWidth;
        OperationArea(View mini, View pager) {
            this.mini = new java.lang.ref.WeakReference<>(mini);
            this.pager = new java.lang.ref.WeakReference<>(pager);
            java.lang.reflect.Method method = null;
            try { if (pager != null) method = pager.getClass().getMethod("getContentWidth"); }
            catch (ReflectiveOperationException ignored) { }
            contentWidth = method;
        }
    }

    private float operationScale(View container) {
        // Height compensation runs per animation frame; width is resolved on layout.
        return scaledNotificationWidths.containsKey(container) ? container.getScaleX() : computeOperationScale(container);
    }

    private float computeOperationScale(View container) {
        int contentWidth = Math.max(miniPanelContentWidth(container), expandedPanelContentWidth(container));
        if (contentWidth <= 0) return 1f;
        int screenWidth = container.getRootView().getMeasuredWidth();
        if (screenWidth <= 0) screenWidth = container.getResources().getDisplayMetrics().widthPixels;
        float maximum = Math.max(1f, screenWidth - 40f * container.getResources().getDisplayMetrics().density);
        return Math.min(OPERATION_SCALE, maximum / contentWidth);
    }

    private int notificationTargetWidth(View container) {
        int contentWidth = miniPanelContentWidth(container);
        return contentWidth > 0 ? Math.round(contentWidth * operationScale(container)) : 0;
    }

    private boolean isControlCenterStepOsActive() {
        return nativeStepOsSystemUi;
    }

    private float scaledHeaderRightEdge(View header) {
        if (!scaleEnabled || header == null || header.getWidth() <= 0) return -1f;
        View container = findQsContainer(header);
        if (container == null || container.getWidth() <= 0) return -1f;
        int contentWidth = Math.max(miniPanelContentWidth(container), expandedPanelContentWidth(container));
        if (contentWidth <= 0) return -1f;
        float scale = operationScale(container);
        if (scale <= 1.001f) return -1f;
        float center = header.getWidth() / 2f;
        float edge = center + (contentWidth * scale) / 2f;
        return Math.min(header.getWidth(), edge);
    }

    private void installStepOsCompatFixes(ClassLoader loader) {
        if (!nativeStepOsSystemUi) return;

        // 1. Align StepAOS BrightnessSliderView (brightness & volume sliders) corners, inset and track background with Flyme Mod.
        Class<?> sliderViewCls = StepOsCompat.tryLoadClass(loader, "com.android.systemui.settings.brightness.BrightnessSliderView");
        if (sliderViewCls != null) {
            Field sliderField = null;
            Method applyRoundOutline = null;
            Method smoothOutlineM = null;
            try { sliderField = sliderViewCls.getField("mSlider"); } catch (NoSuchFieldException ignored) {}
            try {
                applyRoundOutline = sliderViewCls.getDeclaredMethod("applyRoundOutline", View.class, float.class);
                applyRoundOutline.setAccessible(true);
            } catch (NoSuchMethodException ignored) {}
            try {
                smoothOutlineM = loader.loadClass("com.flyme.systemui.utils.SystemUICommonUtils")
                        .getMethod("setViewSmoothCorner", View.class, float.class);
            } catch (ReflectiveOperationException ignored) {}

            // Deoptimize callers that may inline final methods like getSliderCornerRadius().
            for (Method m : sliderViewCls.getDeclaredMethods()) {
                String n = m.getName();
                if ("applyStepOSSliderStyle".equals(n) || "changeSliderBgColor".equals(n)
                        || "applyGlassSliderTrack".equals(n) || "refreshSliderClip".equals(n)
                        || "applyCapsuleClip".equals(n) || "onAttachedToWindow".equals(n)) {
                    try { deoptimize(m); } catch (Throwable ignored) {}
                }
            }

            final Field fSlider = sliderField;
            final Method mRoundOutline = applyRoundOutline;
            final Method mSmoothOutline = smoothOutlineM;

            try {
                Method getCorner = sliderViewCls.getDeclaredMethod("getSliderCornerRadius");
                hook(getCorner).intercept(chain -> {
                    View view = (View) chain.getThisObject();
                    loadSettings(view.getContext());
                    if (activeTileCornerHooks != null && activeTileCornerHooks.isActive()) {
                        int w = view.getWidth(), h = view.getHeight();
                        if ((w <= 0 || h <= 0) && fSlider != null && fSlider.get(view) instanceof View sv) {
                            w = sv.getWidth();
                            h = sv.getHeight();
                        }
                        if (w > 0 && h > 0) {
                            return activeTileCornerHooks.radius(view, w, h);
                        }
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}

            try {
                Method getProgCorner = sliderViewCls.getDeclaredMethod("getProgressCornerRadius", float.class);
                hook(getProgCorner).intercept(chain -> {
                    View view = (View) chain.getThisObject();
                    loadSettings(view.getContext());
                    if (lightEnabled || tileBackgroundColorEnabled || tileCornersEnabled) {
                        return chain.getArg(0);
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}

            try {
                Method applyHostInset = sliderViewCls.getDeclaredMethod("applyGlassProgressHostInset", boolean.class);
                hook(applyHostInset).intercept(chain -> {
                    View view = (View) chain.getThisObject();
                    loadSettings(view.getContext());
                    if ((lightEnabled || tileBackgroundColorEnabled || tileCornersEnabled)
                            && Boolean.TRUE.equals(chain.getArg(0))) {
                        return chain.proceed(new Object[]{Boolean.FALSE});
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}

            try {
                Method applyInsetDrawable = sliderViewCls.getDeclaredMethod("applyGlassProgressInsetDrawable", Drawable.class);
                hook(applyInsetDrawable).intercept(chain -> {
                    View view = (View) chain.getThisObject();
                    loadSettings(view.getContext());
                    if (lightEnabled || tileBackgroundColorEnabled || tileCornersEnabled) {
                        return null;
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}

            try {
                Method applyCapsule = sliderViewCls.getDeclaredMethod("applyCapsuleClip", float.class);
                hook(applyCapsule).intercept(chain -> {
                    View view = (View) chain.getThisObject();
                    loadSettings(view.getContext());
                    if (activeTileCornerHooks != null && activeTileCornerHooks.isActive()) {
                        int w = view.getWidth(), h = view.getHeight();
                        if (w > 0 && h > 0) {
                            float r = activeTileCornerHooks.radius(view, w, h);
                            if (mSmoothOutline != null) {
                                try { mSmoothOutline.invoke(null, view, r); } catch (ReflectiveOperationException ignored) {}
                            }
                            view.setClipToOutline(true);
                            if (fSlider != null && fSlider.get(view) instanceof View sv) {
                                sv.setClipToOutline(true);
                                if (mRoundOutline != null) {
                                    try { mRoundOutline.invoke(null, sv, r); } catch (ReflectiveOperationException ignored) {}
                                }
                            }
                            int wrapId = view.getResources().getIdentifier("slider_wrapper", "id", "com.android.systemui");
                            View wrapper = wrapId != 0 ? view.findViewById(wrapId) : null;
                            if (wrapper instanceof android.view.ViewGroup wg) {
                                wg.setClipChildren(true);
                                wg.setClipToOutline(true);
                                if (mRoundOutline != null) {
                                    try { mRoundOutline.invoke(null, wg, r); } catch (ReflectiveOperationException ignored) {}
                                }
                            }
                            activeTileCornerHooks.observe(view);
                            return null;
                        }
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}

            try {
                Method applyTrack = sliderViewCls.getDeclaredMethod("applyGlassSliderTrack");
                hook(applyTrack).intercept(chain -> {
                    View view = (View) chain.getThisObject();
                    loadSettings(view.getContext());
                    if (lightEnabled || tileBackgroundColorEnabled || whiteActiveEnabled) {
                        if (fSlider != null && fSlider.get(view) instanceof View sv) {
                            Drawable pd = (Drawable) sv.getClass().getMethod("getProgressDrawable").invoke(sv);
                            if (pd != null) tintSliderDrawable(pd);
                            if (activeTileBackdropHooks != null) activeTileBackdropHooks.observe(sv);
                        }
                        if (activeTileCornerHooks != null) activeTileCornerHooks.observe(view);
                        return null;
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}

            try {
                Method applyStyle = sliderViewCls.getDeclaredMethod("applyStepOSSliderStyle", boolean.class);
                hook(applyStyle).intercept(chain -> {
                    Object res = chain.proceed();
                    View view = (View) chain.getThisObject();
                    loadSettings(view.getContext());
                    if (lightEnabled || tileBackgroundColorEnabled || whiteActiveEnabled || tileCornersEnabled) {
                        if (fSlider != null && fSlider.get(view) instanceof View sv) {
                            Drawable pd = (Drawable) sv.getClass().getMethod("getProgressDrawable").invoke(sv);
                            if (pd != null && (lightEnabled || whiteActiveEnabled)) tintSliderDrawable(pd);
                            if (activeTileBackdropHooks != null) activeTileBackdropHooks.observe(sv);
                        }
                        if (activeTileCornerHooks != null) activeTileCornerHooks.observe(view);
                    }
                    return res;
                });
            } catch (NoSuchMethodException ignored) {}
        }

        // 2. Restore Flyme / FlymeMod circle icon backgrounds & active icon colors on StepAOS wide GlassQSTileViewImpl.
        Class<?> iconCls = StepOsCompat.tryLoadClass(loader, "com.android.systemui.qs.tileimpl.QSIconViewImpl");
        Method iconSetForcedBg = null, iconSetForcedColor = null, iconGetCircleBg = null, iconSetCircleBg = null;
        if (iconCls != null) {
            try {
                iconSetForcedBg = iconCls.getDeclaredMethod("setForcedCircleIconBg", Integer.class, Integer.class);
                hook(iconSetForcedBg).intercept(chain -> {
                    loadSettings(((View) chain.getThisObject()).getContext());
                    return chain.proceed(new Object[]{null, null});
                });
            } catch (NoSuchMethodException ignored) {}
            try {
                iconSetForcedColor = iconCls.getDeclaredMethod("setForcedIconColor", Integer.class);
                hook(iconSetForcedColor).intercept(chain -> {
                    loadSettings(((View) chain.getThisObject()).getContext());
                    return chain.proceed(new Object[]{null});
                });
            } catch (NoSuchMethodException ignored) {}
            try {
                Method setActiveOverride = iconCls.getDeclaredMethod("setActiveColorOverride", Integer.class);
                hook(setActiveOverride).intercept(chain -> {
                    loadSettings(((View) chain.getThisObject()).getContext());
                    if (whiteActiveEnabled) {
                        return chain.proceed(new Object[]{null});
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}
            try { iconGetCircleBg = iconCls.getMethod("getCircleIconBgColor", String.class, int.class); } catch (NoSuchMethodException ignored) {}
            try { iconSetCircleBg = iconCls.getMethod("setCircleIconBg", int.class); } catch (NoSuchMethodException ignored) {}
        }

        Class<?> glassTileCls = StepOsCompat.tryLoadClass(loader, "com.stepos.systemui.qs.tileimpl.GlassQSTileViewImpl");
        if (glassTileCls != null) {
            final Method mSetForcedBg = iconSetForcedBg;
            final Method mSetForcedColor = iconSetForcedColor;
            final Method mGetCircleBg = iconGetCircleBg;
            final Method mSetCircleBg = iconSetCircleBg;
            try {
                Method getIconM = glassTileCls.getMethod("getIcon");
                Method applyCircleM = glassTileCls.getDeclaredMethod("applyGlassIconCircle", String.class, int.class);
                hook(applyCircleM).intercept(chain -> {
                    View tile = (View) chain.getThisObject();
                    loadSettings(tile.getContext());
                    Object icon = getIconM.invoke(tile);
                    if (icon != null && iconCls != null && iconCls.isInstance(icon)) {
                        if (mSetForcedBg != null) mSetForcedBg.invoke(icon, null, null);
                        if (mGetCircleBg != null && mSetCircleBg != null) {
                            String spec = (String) chain.getArg(0);
                            int st = (Integer) chain.getArg(1);
                            int col = (Integer) mGetCircleBg.invoke(icon, spec, st);
                            mSetCircleBg.invoke(icon, col);
                        }
                    }
                    return null;
                });
            } catch (ReflectiveOperationException ignored) {}
            try {
                Method getIconM = glassTileCls.getMethod("getIcon");
                Method applyAccentM = glassTileCls.getDeclaredMethod("applyWideTileAccent", String.class);
                hook(applyAccentM).intercept(chain -> {
                    View tile = (View) chain.getThisObject();
                    loadSettings(tile.getContext());
                    Object icon = getIconM.invoke(tile);
                    if (icon != null && iconCls != null && iconCls.isInstance(icon) && mSetForcedColor != null) {
                        mSetForcedColor.invoke(icon, new Object[]{null});
                    }
                    return null;
                });
            } catch (ReflectiveOperationException ignored) {}
        }

        // 3. Keep native Flyme/FlymeMod tile background fill intact when light or dynamic backdrop is enabled.
        Class<?> tileGlassHostKt = StepOsCompat.tryLoadClass(loader, "com.stepos.systemui.qs.tileimpl.TileGlassHostKt");
        if (tileGlassHostKt != null) {
            try {
                Method shouldClear = tileGlassHostKt.getDeclaredMethod("shouldClearTileBgForGlass", View.class);
                hook(shouldClear).intercept(chain -> {
                    View v = (View) chain.getArg(0);
                    if (v != null) loadSettings(v.getContext());
                    if (lightEnabled || tileBackgroundColorEnabled || whiteActiveEnabled) {
                        return Boolean.FALSE;
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}
        }

        // 4. Sync StepAOS MotionGlass corner radius with TileCornerHooks (eliminates double corners)
        //    and prevent outer split ConnectivityQSTileViewImpl shell from receiving a glass overlay.
        Class<?> motionGlassCls = StepOsCompat.tryLoadClass(loader, "com.stepos.motionglass.MotionGlass");
        Class<?> glassParamsCls = StepOsCompat.tryLoadClass(loader, "com.stepos.motionglass.config.GlassParams");
        Class<?> qsTileViewCls = StepOsCompat.tryLoadClass(loader, "com.android.systemui.plugins.qs.QSTileView");
        Class<?> qsMediaViewCls = StepOsCompat.tryLoadClass(loader, "com.stepos.systemui.qs.media.QsMediaView");
        Class<?> connectivityCls = StepOsCompat.tryLoadClass(loader, "com.stepos.systemui.qs.tileimpl.ConnectivityQSTileViewImpl");
        if (motionGlassCls != null && glassParamsCls != null) {
            try {
                Method applyClear2 = motionGlassCls.getDeclaredMethod("applyClear2", View.class, glassParamsCls, float.class);
                hook(applyClear2).intercept(chain -> {
                    View host = (View) chain.getArg(0);
                    if (host == null) return chain.proceed();
                    loadSettings(host.getContext());
                    boolean isSplitRow = activeStepOsRuntimeHooks != null && activeStepOsRuntimeHooks.isSplitNetworkRow(host);
                    View target = isSplitRow ? host
                            : StepOsRuntimeHooks.findQsCardTarget(host, qsTileViewCls, qsMediaViewCls, sliderViewCls, connectivityCls);
                    if (target == null) return chain.proceed();
                    if (!isSplitRow && networkSplitStyle != 0 && isConnectivityCard(target)) {
                        return null;
                    }
                    if (activeTileCornerHooks != null && activeTileCornerHooks.isActive()) {
                        int w = host.getWidth() > 0 ? host.getWidth() : target.getWidth();
                        int h = host.getHeight() > 0 ? host.getHeight() : target.getHeight();
                        if (w > 0 && h > 0) {
                            activeTileCornerHooks.observe(target);
                            float r = activeTileCornerHooks.radius(target, w, h);
                            Object[] args = chain.getArgs().toArray();
                            args[2] = r;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
            } catch (NoSuchMethodException ignored) {}
        }

        // 5. Override StepAOS UnifiedQSTileView capsule corner enforcement on expanded control center
        //    so 2x1 cards (Wi-Fi/Bluetooth) and sliders match TileCornerHooks radius instead of pill radius.
        Class<?> unifiedTileCls = StepOsCompat.tryLoadClass(loader, "com.stepos.systemui.controlcenter.qs.UnifiedQSTileView");
        if (unifiedTileCls != null) {
            try {
                Field contentContainerF = StepOsCompat.declaredField(unifiedTileCls, "mContentContainer", null);
                for (Method m : unifiedTileCls.getDeclaredMethods()) {
                    String n = m.getName();
                    if ("onSizeChanged".equals(n) || "applyCapsuleCornerIfPossible".equals(n)
                            || "setContentCornerRadius".equals(n) || "currentContentCornerRadiusPx".equals(n)) {
                        try { deoptimize(m); } catch (Throwable ignored) {}
                    }
                }
                Method setContentRadiusM = unifiedTileCls.getDeclaredMethod("setContentCornerRadius", float.class);
                setContentRadiusM.setAccessible(true);
                Method currentCornerM = unifiedTileCls.getDeclaredMethod("currentContentCornerRadiusPx");
                hook(currentCornerM).intercept(chain -> {
                    View unified = (View) chain.getThisObject();
                    loadSettings(unified.getContext());
                    if (activeTileCornerHooks != null && activeTileCornerHooks.isActive()) {
                        int w = unified.getWidth(), h = unified.getHeight();
                        View child = firstChildOfContainer(contentContainerF, unified);
                        if (w > 0 && h > 0 && child != null) {
                            activeTileCornerHooks.observe(child);
                            return activeTileCornerHooks.radius(child, w, h);
                        }
                    }
                    return chain.proceed();
                });
                hook(setContentRadiusM).intercept(chain -> {
                    View unified = (View) chain.getThisObject();
                    loadSettings(unified.getContext());
                    if (activeTileCornerHooks != null && activeTileCornerHooks.isActive()) {
                        int w = unified.getWidth(), h = unified.getHeight();
                        View child = firstChildOfContainer(contentContainerF, unified);
                        if (w > 0 && h > 0 && child != null) {
                            activeTileCornerHooks.observe(child);
                            if (activeTileBackdropHooks != null) activeTileBackdropHooks.observe(child);
                            float r = activeTileCornerHooks.radius(child, w, h);
                            return chain.proceed(new Object[]{r});
                        }
                    }
                    return chain.proceed();
                });
                Method applyCapsuleM = unifiedTileCls.getDeclaredMethod("applyCapsuleCornerIfPossible");
                hook(applyCapsuleM).intercept(chain -> {
                    View unified = (View) chain.getThisObject();
                    loadSettings(unified.getContext());
                    if (activeTileCornerHooks != null && activeTileCornerHooks.isActive()) {
                        int w = unified.getWidth(), h = unified.getHeight();
                        View child = firstChildOfContainer(contentContainerF, unified);
                        if (w > 0 && h > 0 && child != null) {
                            activeTileCornerHooks.observe(child);
                            if (activeTileBackdropHooks != null) activeTileBackdropHooks.observe(child);
                            float r = activeTileCornerHooks.radius(child, w, h);
                            setContentRadiusM.invoke(unified, r);
                            return null;
                        }
                    }
                    return chain.proceed();
                });
            } catch (ReflectiveOperationException ignored) {}
        }

        // 6. Deoptimize QSTileViewImpl and StepAOS tile color callers so getBackgroundColorForState
        //    and shouldClearTileBgForGlass hooks are never inlined away by ART.
        Class<?> tileImplCls = StepOsCompat.tryLoadClass(loader, "com.android.systemui.qs.tileimpl.QSTileViewImpl");
        if (tileImplCls != null) {
            for (Method m : tileImplCls.getDeclaredMethods()) {
                String n = m.getName();
                if ("handleStateChanged".equals(n) || "updateTileColor".equals(n)
                        || "updateResources".equals(n) || "getBackgroundColorForState$default".equals(n)) {
                    try { deoptimize(m); } catch (Throwable ignored) {}
                }
            }
        }
        for (String clsName : new String[]{
                "com.stepos.systemui.qs.tileimpl.SquareQSTileViewImpl",
                "com.stepos.systemui.qs.tileimpl.GlassQSTileViewImpl",
                "com.stepos.systemui.qs.tileimpl.StepOSCustomQSTileView"}) {
            Class<?> subCls = StepOsCompat.tryLoadClass(loader, clsName);
            if (subCls == null) continue;
            for (Method m : subCls.getDeclaredMethods()) {
                String n = m.getName();
                if (n.startsWith("getActiveColor") || n.startsWith("getInactiveColor")
                        || n.startsWith("getUnavailableColor") || "resolveBackgroundColorForGlass".equals(n)) {
                    try { deoptimize(m); } catch (Throwable ignored) {}
                }
            }
        }

        // 7. Fix StepAOS QSStatusBar topMargin mismatch: QSAlgorithm subtracts R.dimen.status_bar_header_height_keyguard
        //    (92px) while QSStatusBar sets its own height to Utils.getStatusBarHeaderHeightKeyguard (124px cutout height),
        //    causing the top-right status icon cluster to sink 32px lower and overlap the Flyme settings button.
        Class<?> qsAlgoCompCls = StepOsCompat.tryLoadClass(loader,
                "com.stepos.systemui.controlcenter.qs.QSAlgorithm$Companion");
        Class<?> qsStatusBarCls = StepOsCompat.tryLoadClass(loader,
                "com.stepos.systemui.controlcenter.qs.QSStatusBar");
        Class<?> utilsCls = StepOsCompat.tryLoadClass(loader, "com.android.systemui.util.Utils");
        if (qsStatusBarCls != null) {
            try { deoptimize(qsStatusBarCls.getDeclaredMethod("updateResources")); } catch (Throwable ignored) {}
        }
        if (qsAlgoCompCls != null && utilsCls != null) {
            try {
                Method getActualHeightM = utilsCls.getMethod("getStatusBarHeaderHeightKeyguard", Context.class);
                Method calcMarginM = qsAlgoCompCls.getDeclaredMethod("calculateQSStatusBarTopMargin", Context.class);
                hook(calcMarginM).intercept(chain -> {
                    int orig = (Integer) chain.proceed();
                    Context ctx = (Context) chain.getArg(0);
                    if (ctx == null) return orig;
                    try {
                        int dimenId = ctx.getResources().getIdentifier(
                                "status_bar_header_height_keyguard", "dimen", "com.android.systemui");
                        if (dimenId == 0) return orig;
                        int dimenH = ctx.getResources().getDimensionPixelSize(dimenId);
                        int actualH = (Integer) getActualHeightM.invoke(null, ctx);
                        if (actualH > dimenH) {
                            return Math.max(0, orig - (actualH - dimenH));
                        }
                    } catch (Throwable ignored) {}
                    return orig;
                });
            } catch (NoSuchMethodException ignored) {}
        }

        // 7. Fix StepAOS StepOSDateView locale date format (StepAOS zh-rCN resources wrongly used "EEE,%s"
        //    producing "周五,1月1日" instead of Flyme's locale-proper "1月1日 周五").
        Class<?> stepDateCls = StepOsCompat.tryLoadClass(loader, "com.stepos.keyguard.clock.StepOSDateView");
        if (stepDateCls != null) {
            try {
                Field fmtF = StepOsCompat.declaredField(stepDateCls, "mDateFormat", null);
                Field locF = StepOsCompat.declaredField(stepDateCls, "mCurrentLocale", null);
                Field force24F = StepOsCompat.declaredField(stepDateCls, "mForceToUse24", null);
                Method updateClockM = stepDateCls.getDeclaredMethod("updateClock");
                hook(updateClockM).intercept(chain -> {
                    android.widget.TextView tv = (android.widget.TextView) chain.getThisObject();
                    java.util.Locale locale = java.util.Locale.getDefault();
                    Object curFmt = fmtF.get(tv);
                    Object curLoc = locF.get(tv);
                    if (curFmt == null || !locale.equals(curLoc)) {
                        boolean is24 = android.text.format.DateFormat.is24HourFormat(tv.getContext())
                                || force24F.getBoolean(tv);
                        String pattern;
                        if ("zh".equals(locale.getLanguage())) {
                            String md = android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd");
                            String country = locale.getCountry();
                            boolean compact = "HK".equalsIgnoreCase(country) || "TW".equalsIgnoreCase(country);
                            String main = compact ? (is24 ? "%sEEE" : "%sEEE a") : (is24 ? "%s EEE" : "%s EEE a");
                            pattern = String.format(locale, main, md);
                        } else {
                            pattern = android.text.format.DateFormat.getBestDateTimePattern(
                                    locale, is24 ? "EEEMMMd" : "EEEMMMda");
                        }
                        locF.set(tv, locale);
                        fmtF.set(tv, new java.text.SimpleDateFormat(pattern, locale));
                    }
                    return chain.proceed();
                });
            } catch (ReflectiveOperationException ignored) {}
        }

        Class<?> tileGlassCls = StepOsCompat.tryLoadClass(loader, "com.stepos.motionglass.TileGlass");
        if (tileGlassCls != null) {
            try {
                Field tileViewRefF = StepOsCompat.declaredField(tileGlassCls, "tileViewRef", null);
                Method syncM = tileGlassCls.getDeclaredMethod("sync");
                hook(syncM).intercept(chain -> {
                    Object tg = chain.getThisObject();
                    Object ref = tileViewRefF.get(tg);
                    if (ref instanceof java.lang.ref.WeakReference<?> w && w.get() instanceof View v) {
                        loadSettings(v.getContext());
                        if (networkSplitStyle != 0 && isConnectivityCard(v)) {
                            return null;
                        }
                    }
                    return chain.proceed();
                });
            } catch (ReflectiveOperationException ignored) {}
        }
    }

    private static View firstChildOfContainer(Field containerField, View unified) {
        try {
            Object container = containerField.get(unified);
            if (container instanceof ViewGroup vg && vg.getChildCount() > 0) {
                return vg.getChildAt(0);
            }
        } catch (ReflectiveOperationException ignored) {}
        return null;
    }

    private static void suspendTileGlass(View view, Field glassField, Method suspend, Method release) {
        if (view == null || glassField == null) return;
        try {
            Object g = glassField.get(view);
            if (g == null) return;
            // releaseNow() resets suspended=false, so invoke releaseNow() first and suspendEffect() second.
            if (release != null) release.invoke(g);
            if (suspend != null) suspend.invoke(g);
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private void refreshPrivacySpaceCache(Context context) {
        if (context == null) return;
        privacySpacePackages = PrivacySpaceStore.readPrimaryPackageSet(context);
        privacySpaceRunning = PrivacySpaceStore.isPrivacyModeRunning(context);
    }

    private Set<String> effectiveHiddenLauncherPackages() {
        Set<String> legacy = hiddenLauncherPackages;
        if (privacySpaceRunning) return legacy;
        Set<String> privacy = privacySpacePackages;
        if (legacy.isEmpty()) return privacy;
        if (privacy.isEmpty()) return legacy;
        Set<String> merged = new java.util.HashSet<>(privacy.size() + legacy.size());
        merged.addAll(privacy);
        merged.addAll(legacy);
        return merged;
    }

    private void installLauncherIconHiding(ClassLoader loader) {
        install(loader, "com.meizu.flyme.launcher.LauncherApplication", "onCreate", chain -> {
            launcherContext = ((Context) chain.getThisObject()).getApplicationContext();

            loadSettings(launcherContext);
            refreshPrivacySpaceCache(launcherContext);
            if (launcherSettingsObserver == null) {
                appliedLauncherHiddenPackages = effectiveHiddenLauncherPackages();
                appliedFullyHiddenComponents = fullyHiddenLauncherComponents;
                launcherSettingsObserver = new ContentObserver(mainHandler) {
                    @Override public void onChange(boolean selfChange) {
                        if (asyncSystemUiSettings) {
                            systemUiSettings.invalidate();
                            return;
                        }
                        synchronized (XposedInit.this) {
                            settingsLoaded = false;
                            loadSettings(launcherContext);
                        }
                        notifyLauncherHiddenAppsIfChanged();
                    }
                };
                launcherContext.getContentResolver().registerContentObserver(
                        ModuleSettings.URI, false, launcherSettingsObserver);
            }
            if (privacySpaceObserver == null) {
                privacySpaceObserver = new ContentObserver(mainHandler) {
                    @Override public void onChange(boolean selfChange) {
                        refreshPrivacySpaceCache(launcherContext);
                        notifyLauncherHiddenAppsIfChanged();
                    }
                };
                launcherContext.getContentResolver().registerContentObserver(
                        PrivacySpaceStore.URI_PRIVATE_PKG_LIST, false, privacySpaceObserver);
                launcherContext.getContentResolver().registerContentObserver(
                        PrivacySpaceStore.URI_PRIVATE_MODE, false, privacySpaceObserver);
                launcherContext.getContentResolver().registerContentObserver(
                        PrivacySpaceStore.URI_PRIVATE_MODE_RUNNING, false, privacySpaceObserver);
            }
            return chain.proceed();
        });
        install(loader, "android.content.pm.LauncherApps", "getActivityList", chain -> {
            boolean bypassPrivacy = Boolean.TRUE.equals(LauncherHiddenAppsFolder.BYPASS_HIDDEN_FILTER.get());
            if (launcherContext != null) loadSettings(launcherContext);
            Object result = chain.proceed();
            Set<ComponentName> fullyHidden = fullyHiddenLauncherComponents;
            Set<String> effective = bypassPrivacy ? Collections.emptySet() : effectiveHiddenLauncherPackages();
            if ((effective.isEmpty() && fullyHidden.isEmpty()) || !(result instanceof List<?> activities)) return result;
            List<Object> visible = new ArrayList<>(activities.size());
            for (Object activity : activities) {
                if (!(activity instanceof LauncherActivityInfo info)) {
                    visible.add(activity);
                    continue;
                }
                ComponentName cn = info.getComponentName();
                if (cn == null || (!effective.contains(cn.getPackageName()) && !fullyHidden.contains(cn))) {
                    visible.add(activity);
                }
            }
            return visible;
        }, String.class, UserHandle.class);
        install(loader, "com.android.launcher3.AppFilter", "shouldShowApp", chain -> {
            if (launcherContext != null) loadSettings(launcherContext);
            ComponentName component = (ComponentName) chain.getArg(0);
            if (component != null && (effectiveHiddenLauncherPackages().contains(component.getPackageName())
                    || fullyHiddenLauncherComponents.contains(component))) {
                return false;
            }
            return chain.proceed();
        }, ComponentName.class);
        install(loader, "com.android.launcher3.model.WorkspaceItemProcessor", "processItem", chain -> {
            if (launcherContext != null) loadSettings(launcherContext);
            Set<String> effective = effectiveHiddenLauncherPackages();
            Set<ComponentName> fullyHidden = fullyHiddenLauncherComponents;
            if (!effective.isEmpty() || !fullyHidden.isEmpty()) {
                var cursorField = chain.getThisObject().getClass().getDeclaredField("c");
                cursorField.setAccessible(true);
                Object cursor = cursorField.get(chain.getThisObject());
                if (cursor.getClass().getField("itemType").getInt(cursor) == 0) {
                    Intent intent = (Intent) cursor.getClass().getMethod("parseIntent").invoke(cursor);
                    ComponentName cn = intent == null ? null : intent.getComponent();
                    if (cn != null && (effective.contains(cn.getPackageName()) || fullyHidden.contains(cn))) {
                        return null;
                    }
                }
            }
            return chain.proceed();
        });
    }

    private void installWallpaperStartupFix(ClassLoader loader) {
        Field monitorContext = null, monitorAdjust = null, monitorHandler = null;
        boolean hasAdjustGetter = false;
        try {
            Class<?> cls = loader.loadClass("com.flyme.keyguard.settings.SettingsUpdateMonitor");
            monitorContext = cls.getField("mContext");
            monitorAdjust = cls.getField("mAdjustWallpaperEnable");
            monitorHandler = cls.getField("mHandler");
            try {
                cls.getDeclaredMethod("isAdjustWallpaperDarkEnabled");
                hasAdjustGetter = true;
            } catch (NoSuchMethodException ignored) {}
        } catch (ReflectiveOperationException ignored) {}
        Field fContext = monitorContext, fAdjust = monitorAdjust, fHandler = monitorHandler;
        install(loader, "com.flyme.keyguard.settings.SettingsUpdateMonitor", "init", chain -> {
            Object result = chain.proceed();
            wallpaperStartupMonitor = chain.getThisObject();
            wallpaperStartupApplied = false;
            requestWallpaperStartupSettings();
            return result;
        });
        if (!hasAdjustGetter) return;
        install(loader, "com.flyme.keyguard.settings.SettingsUpdateMonitor",
                "isAdjustWallpaperDarkEnabled", chain -> {
            Object monitor = chain.getThisObject();
            wallpaperStartupMonitor = monitor;
            Context context = (Context) (fContext != null ? fContext.get(monitor) : monitor.getClass().getField("mContext").get(monitor));
            loadSettings(context);
            if (!wallpaperStartupApplied) requestWallpaperStartupSettings();
            if (!wallpaperStartupFixEnabled) return chain.proceed();

            boolean actual = readWallpaperDarkAdjust(context);
            if (!wallpaperStartupReadLogged) {
                wallpaperStartupReadLogged = true;
                boolean cached = fAdjust != null ? fAdjust.getBoolean(monitor) : monitor.getClass().getField("mAdjustWallpaperEnable").getBoolean(monitor);
                log(Log.INFO, "FlymeMod", "Wallpaper startup preference: cached=" + cached
                        + ", persisted=" + actual);
            }
            return actual;
        });
    }

    private boolean readWallpaperDarkAdjust(Context context) {
        Boolean cached = cachedWallpaperDarkAdjust;
        if (cached != null) return cached;
        Context app = context.getApplicationContext();
        Context target = app == null ? context : app;
        if (wallpaperDarkObserver == null) {
            wallpaperDarkObserver = new ContentObserver(mainHandler) {
                @Override public void onChange(boolean selfChange) {
                    cachedWallpaperDarkAdjust = null;
                }
            };
            target.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor("flyme_dark_mode_adjust_wallpaper"), false, wallpaperDarkObserver);
        }
        boolean actual = Settings.Global.getInt(target.getContentResolver(),
                "flyme_dark_mode_adjust_wallpaper", 1) == 1;
        cachedWallpaperDarkAdjust = actual;
        return actual;
    }

    private void requestWallpaperStartupSettings() {
        if (wallpaperStartupApplied || wallpaperStartupRetryPending) return;
        wallpaperStartupRetryPending = true;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                try {
                    Context context = (Context) wallpaperStartupMonitor.getClass()
                            .getField("mContext").get(wallpaperStartupMonitor);
                    loadSettings(context);
                    if (!settingsLoaded) {
                        // The module provider can be unavailable during a warm Zygote restart.
                        mainHandler.postDelayed(this, 1000);
                        return;
                    }
                    refreshWallpaperStartupFix();
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log(Log.ERROR, "FlymeMod", "Cannot refresh startup wallpaper settings", error);
                }
                wallpaperStartupRetryPending = false;
            }
        });
    }

    private void refreshWallpaperStartupFix() {
        if (!wallpaperStartupFixEnabled || wallpaperStartupMonitor == null || wallpaperStartupApplied) return;
        try {
            Object monitor = wallpaperStartupMonitor;
            Context context = (Context) monitor.getClass().getField("mContext").get(monitor);
            boolean actual = Settings.Global.getInt(context.getContentResolver(),
                    "flyme_dark_mode_adjust_wallpaper", 1) == 1;
            monitor.getClass().getField("mAdjustWallpaperEnable").setBoolean(monitor, actual);
            Handler handler = (Handler) monitor.getClass().getField("mHandler").get(monitor);
            // CanvasEngine caches the getter result; correcting the getter alone cannot redraw it.
            handler.removeMessages(2);
            wallpaperStartupApplied = handler.sendEmptyMessage(2);
            log(Log.INFO, "FlymeMod", "Wallpaper startup refresh: persisted=" + actual);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, "FlymeMod", "Cannot apply startup wallpaper preference", error);
        }
    }

    private boolean isConversationNotificationContent(View content, Field contractedField, Field expandedField,
            Field headsUpField, Class<?> conversationLayoutClass, Class<?> callLayoutClass,
            Class<?> conversationWrapperClass, int conversationIconContainerId) {
        View contracted = readNotificationChild(content, contractedField, "mContractedChild");
        if (isConversationNotificationView(contracted, conversationLayoutClass, callLayoutClass, conversationIconContainerId)) {
            return true;
        }
        View expanded = readNotificationChild(content, expandedField, "mExpandedChild");
        if (isConversationNotificationView(expanded, conversationLayoutClass, callLayoutClass, conversationIconContainerId)) {
            return true;
        }
        View headsUp = readNotificationChild(content, headsUpField, "mHeadsUpChild");
        if (isConversationNotificationView(headsUp, conversationLayoutClass, callLayoutClass, conversationIconContainerId)) {
            return true;
        }
        if (conversationWrapperClass != null) {
            try {
                Object wrapper = mthNotificationWrapper != null
                        ? mthNotificationWrapper.invoke(content)
                        : content.getClass().getMethod("getNotificationViewWrapper").invoke(content);
                if (conversationWrapperClass.isInstance(wrapper)) return true;
            } catch (ReflectiveOperationException ignored) {}
        }
        return false;
    }

    private static View readNotificationChild(View content, Field field, String fieldName) {
        try {
            Object value = field != null ? field.get(content) : content.getClass().getField(fieldName).get(content);
            return value instanceof View view ? view : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static boolean isConversationNotificationView(View view, Class<?> conversationLayoutClass,
            Class<?> callLayoutClass, int conversationIconContainerId) {
        if (view == null) return false;
        if (conversationLayoutClass != null && conversationLayoutClass.isInstance(view)) return true;
        Object tag = view.getTag();
        if ("conversation".equals(tag)) return true;
        if ((callLayoutClass != null && callLayoutClass.isInstance(view)) || "call".equals(tag)) return false;
        if (conversationIconContainerId > 0) {
            View iconContainer = view.findViewById(conversationIconContainerId);
            if (iconContainer != null && iconContainer.getVisibility() == View.VISIBLE) return true;
        }
        return false;
    }

    private void applyConversationExpandButtonMargins(View content, int offset, Field contractedField,
            Field expandedField, Field headsUpField, Class<?> conversationLayoutClass,
            Class<?> callLayoutClass, int conversationIconContainerId, int expandButtonContainerId,
            int expandButtonId, Field conversationCollapsedField, Field expandButtonExpandedField) {
        applyConversationExpandButtonMarginForView(readNotificationChild(content, contractedField, "mContractedChild"),
                offset, Boolean.FALSE, conversationLayoutClass, callLayoutClass, conversationIconContainerId,
                expandButtonContainerId, expandButtonId, conversationCollapsedField, expandButtonExpandedField);
        applyConversationExpandButtonMarginForView(readNotificationChild(content, expandedField, "mExpandedChild"),
                offset, Boolean.TRUE, conversationLayoutClass, callLayoutClass, conversationIconContainerId,
                expandButtonContainerId, expandButtonId, conversationCollapsedField, expandButtonExpandedField);
        applyConversationExpandButtonMarginForView(readNotificationChild(content, headsUpField, "mHeadsUpChild"),
                offset, null, conversationLayoutClass, callLayoutClass, conversationIconContainerId,
                expandButtonContainerId, expandButtonId, conversationCollapsedField, expandButtonExpandedField);
    }

    private void applyConversationExpandButtonMarginForView(View child, int offset, Boolean forcedExpanded,
            Class<?> conversationLayoutClass, Class<?> callLayoutClass, int conversationIconContainerId,
            int expandButtonContainerId, int expandButtonId, Field conversationCollapsedField,
            Field expandButtonExpandedField) {
        if (!isConversationNotificationView(child, conversationLayoutClass, callLayoutClass, conversationIconContainerId)) {
            return;
        }
        View button = expandButtonId > 0 ? child.findViewById(expandButtonId) : null;
        View container = expandButtonContainerId > 0 ? child.findViewById(expandButtonContainerId) : null;
        View target = null;
        if (container != null && container.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp
                && lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
            target = container;
        } else if (button != null && button.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            target = button;
        }
        if (target == null) return;
        boolean expanded = forcedExpanded != null ? forcedExpanded
                : isExpandedConversationView(child, button, conversationCollapsedField, expandButtonExpandedField);
        applyConversationExpandButtonMargin(target, offset, expanded ? offset : 0);
    }

    private static boolean isExpandedConversationView(View child, View expandButton,
            Field conversationCollapsedField, Field expandButtonExpandedField) {
        if (expandButton != null && expandButtonExpandedField != null
                && expandButtonExpandedField.getDeclaringClass().isInstance(expandButton)) {
            try {
                return expandButtonExpandedField.getBoolean(expandButton);
            } catch (ReflectiveOperationException ignored) {}
        }
        if (child != null && conversationCollapsedField != null
                && conversationCollapsedField.getDeclaringClass().isInstance(child)) {
            try {
                return !conversationCollapsedField.getBoolean(child);
            } catch (ReflectiveOperationException ignored) {}
        }
        return false;
    }

    private void applyConversationExpandButtonMargin(View target, int requestedEnd, int requestedTop) {
        if (!(target.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp)) return;
        int[] last = conversationExpandButtonMargins.get(target);
        if (requestedEnd <= 0 && requestedTop <= 0 && last == null) return;
        int end = lp.getMarginEnd();
        int top = lp.topMargin;
        if (last != null && end == last[0]) end -= last[2];
        if (last != null && top == last[1]) top -= last[3];
        int nextEnd = end + requestedEnd;
        int nextTop = top + requestedTop;
        if (nextEnd != lp.getMarginEnd() || nextTop != lp.topMargin) {
            lp.setMarginEnd(nextEnd);
            lp.topMargin = nextTop;
            lp.resolveLayoutDirection(target.getLayoutDirection());
        }
        if (requestedEnd <= 0 && requestedTop <= 0) {
            conversationExpandButtonMargins.remove(target);
        } else {
            conversationExpandButtonMargins.put(target, new int[]{nextEnd, nextTop, requestedEnd, requestedTop});
        }
    }

    private void applyNotificationContentPadding(View content, int requestedPadding) {
        int[] last = notificationContentInsets.get(content);
        if (requestedPadding > 0 || last != null) {
            int[] padding = {content.getPaddingStart(), content.getPaddingTop(), content.getPaddingEnd(), content.getPaddingBottom()};
            for (int index=0; index<4; index++) {
                // Remove our previous addition only while native code has retained it.
                if (last != null && padding[index] == last[index]) padding[index] -= last[4];
                padding[index] += requestedPadding;
            }
            if (padding[0] != content.getPaddingStart() || padding[1] != content.getPaddingTop()
                    || padding[2] != content.getPaddingEnd() || padding[3] != content.getPaddingBottom())
                content.setPaddingRelative(padding[0], padding[1], padding[2], padding[3]);
            if (requestedPadding == 0) notificationContentInsets.remove(content);
            else notificationContentInsets.put(content, new int[]{padding[0],padding[1],padding[2],padding[3],requestedPadding});
        }
    }

    private int notificationAddedVerticalPadding(View content) {
        int[] insets = notificationContentInsets.get(content);
        return insets == null ? 0 : 2 * insets[4];
    }

    private int notificationPublicHeight(View notification, int nativeHeight) throws ReflectiveOperationException {
        boolean showingPublic = fldNotificationShowingPublic != null
                ? fldNotificationShowingPublic.getBoolean(notification)
                : notification.getClass().getField("mShowingPublic").getBoolean(notification);
        if (!showingPublic) return nativeHeight;
        View content = (View) (mthNotificationShowingLayout != null
                ? mthNotificationShowingLayout.invoke(notification)
                : notification.getClass().getMethod("getShowingLayout").invoke(notification));
        if (content == null) return nativeHeight;
        int extra = notificationAddedVerticalPadding(content);
        if (extra == 0) return nativeHeight;
        Object wrapper = mthNotificationWrapper != null
                ? mthNotificationWrapper.invoke(content)
                : content.getClass().getMethod("getNotificationViewWrapper").invoke(content);
        if (wrapper == null) return nativeHeight;

        boolean live = (Boolean) (mthNotificationIsLive != null
                ? mthNotificationIsLive.invoke(notification)
                : notification.getClass().getMethod("isLiveNotification").invoke(notification));
        View publicView = null;
        if (live) {
            if (mthNotificationLivePublic == null) mthNotificationLivePublic = wrapper.getClass().getMethod("getLivePublicView");
            publicView = (View) mthNotificationLivePublic.invoke(wrapper);
        }
        if (publicView == null) {
            if (mthNotificationBasePublic == null) mthNotificationBasePublic = wrapper.getClass().getMethod("getBasePublicView");
            publicView = (View) mthNotificationBasePublic.invoke(wrapper);
        }
        return publicView == null ? nativeHeight : nativeHeight + extra;
    }

    private void installMonochromeNotificationActions(ClassLoader loader) {
        String row = "com.android.systemui.statusbar.notification.row.";
        try {
            Class<?> entry = Class.forName("com.android.systemui.statusbar.notification.collection.NotificationEntry", false, loader);
            install(loader, row + "NotificationContentView", "onNotificationUpdated", chain -> {
                Object result = chain.proceed();
                recolorNotificationActions((View) chain.getThisObject(), false);
                return result;
            }, entry);
            Class<?> notificationRow = Class.forName(row + "ExpandableNotificationRow", false, loader);
            install(loader, row + "wrapper.NotificationTemplateViewWrapper", "onContentUpdated", chain -> {
                Object result = chain.proceed();
                recolorNotificationActions((View) chain.getArg(0), false);
                return result;
            }, notificationRow);
        } catch (ClassNotFoundException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve notification action classes", e);
        }
        install(loader, row + "ExpandableNotificationRow", "onConfigurationChanged", chain -> {
            Object result = chain.proceed();
            recolorNotificationActions((View) chain.getThisObject(), false);
            return result;
        }, Configuration.class);
        install(loader, row + "wrapper.NotificationTemplateViewWrapper", "disableActionView", chain -> {
            Object result = chain.proceed();
            setNotificationActionColor((TextView) chain.getArg(0));
            return result;
        }, Button.class);
        install(loader, "com.android.systemui.statusbar.policy.SmartReplyView", "setButtonColors", chain -> {
            Object result = chain.proceed();
            TextView button = (TextView) chain.getArg(0);
            if (isSmartAction(button)) setNotificationActionColor(button);
            return result;
        }, Button.class);
    }

    private boolean isSmartAction(View view) throws ReflectiveOperationException {
        Object params = view.getLayoutParams();
        if (params == null) return false;
        if (clsSmartReplyLp != null ? !clsSmartReplyLp.isInstance(params)
                : !params.getClass().getName().equals("com.android.systemui.statusbar.policy.SmartReplyView$LayoutParams")) return false;
        Field field = fldSmartReplyButtonType;
        if (field == null) {
            field = params.getClass().getDeclaredField("mButtonType");
            field.setAccessible(true);
            fldSmartReplyButtonType = field;
        }
        return "ACTION".equals(String.valueOf(field.get(params)));
    }

    private void recolorNotificationActions(View view, boolean inActions) throws ReflectiveOperationException {
        loadSettings(view.getContext());
        if (!monochromeNotificationActionsEnabled) return;
        recolorNotificationActionsInner(view, inActions);
    }

    private void recolorNotificationActionsInner(View view, boolean inActions) throws ReflectiveOperationException {
        boolean actions = inActions || view.getClass().getName().equals("com.android.internal.widget.NotificationActionListLayout");
        if (view instanceof TextView text && (actions || isSmartAction(view))) setNotificationActionColor(text);
        if (view instanceof ViewGroup group) {
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) recolorNotificationActionsInner(group.getChildAt(i), actions);
        }
    }

    private void setNotificationActionColor(TextView button) {
        loadSettings(button.getContext());
        if (!monochromeNotificationActionsEnabled) return;
        boolean dark = (button.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        ColorStateList cached = dark ? cachedMonochromeDarkColors : cachedMonochromeLightColors;
        if (cached == null) {
            int color = dark ? Color.WHITE : Color.BLACK;
            int id = button.getResources().getIdentifier("notification_action_disabled_alpha", "dimen", "android");
            float disabledAlpha = id != 0 ? button.getResources().getFloat(id) : 0.5f;
            int disabled = (Math.round(255 * disabledAlpha) << 24) | (color & 0x00FFFFFF);
            cached = new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[0]},
                    new int[]{disabled, color});
            if (dark) cachedMonochromeDarkColors = cached; else cachedMonochromeLightColors = cached;
        }
        button.setTextColor(cached);
    }

    private void installOriginalNotificationIcons(ClassLoader loader) {
        install(loader, "com.flyme.notification.utils.FlymeNotificationIconUtils", "resetNotificationSmallIconIfNeed", chain -> {
            Context context = (Context) chain.getThisObject().getClass().getField("mContext").get(chain.getThisObject());
            loadSettings(context);
            StatusBarNotification sbn = (StatusBarNotification) chain.getArg(0);
            if (originalNotificationIconsEnabled && sbn != null) {
                Notification notification = sbn.getNotification();
                Icon icon = notification.getSmallIcon();
                // Capture before Flyme replaces the Notification's icon in place.
                if (icon != null && !originalNotificationIcons.containsKey(notification)) {
                    try {
                        Context packageContext = (Context) sbn.getClass().getMethod("getPackageContext", Context.class)
                                .invoke(sbn, context);
                        ApplicationInfo info = packageContext != null ? packageContext.getApplicationInfo() : null;
                        if (info != null && (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) {
                            originalNotificationIcons.put(notification, icon);
                        }
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        log(Log.ERROR, "FlymeMod", "Cannot identify notification source " + sbn.getPackageName(), e);
                    }
                }
            }
            return chain.proceed();
        }, StatusBarNotification.class);
        try {
            Class<?> controller = loader.loadClass("com.flyme.aod.presenter.AODNotificationController");
            Class<?> entry = loader.loadClass("com.android.systemui.statusbar.notification.collection.NotificationEntry");
            controller.getDeclaredMethod("insertNotificationData", entry);
            java.lang.reflect.Field contextField = controller.getField("mContext");
            java.lang.reflect.Method getSbn = entry.getMethod("getSbn");
            java.lang.reflect.Field iconField = loader.loadClass("com.flyme.aod.presenter.AODNotificationController$NotificationData")
                    .getField("notificationDrawable");
            java.lang.reflect.Field[] maps = new java.lang.reflect.Field[4];
            String[] names = {"mNotificationData", "mThirdAppNotificationData", "mOngoingNotificationData", "mFilterNotificationData"};
            for (int i = 0; i < names.length; i++) maps[i] = controller.getField(names[i]);
            install(loader, controller.getName(), "insertNotificationData", chain -> {
                Object result = chain.proceed();
                Context context = (Context) contextField.get(chain.getThisObject());
                loadSettings(context);
                if (!originalNotificationIconsEnabled) return result;
                StatusBarNotification sbn = (StatusBarNotification) getSbn.invoke(chain.getArg(0));
                Icon original = originalNotificationIcons.get(sbn.getNotification());
                if (original == null) return result;
                try {
                    Drawable drawable = original.loadDrawable(context);
                    if (drawable == null) return result;
                    String packageName = (String) sbn.getClass().getMethod("getOrigPackageName").invoke(sbn);
                    for (java.lang.reflect.Field mapField : maps) {
                        Object data = ((Map<?, ?>) mapField.get(chain.getThisObject())).get(packageName);
                        if (data != null) iconField.set(data, new OriginalNotificationIcon(drawable));
                    }
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log(Log.ERROR, "FlymeMod", "Cannot load original lockscreen notification icon " + sbn.getPackageName(), error);
                }
                return result;
            }, entry);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot hook original lockscreen notification icons", error);
        }
        try {
            Class<?> ticker = loader.loadClass("com.flyme.systemui.statusbar.ticker.MarqueeTicker");
            Class<?> segment = loader.loadClass("com.flyme.systemui.statusbar.ticker.MarqueeTicker$Segment");
            java.lang.reflect.Field contextField = ticker.getField("mContext");
            // Ensure queued segments reach the constructor hook even on optimized ROM builds.
            deoptimize(ticker.getDeclaredMethod("addEntry", StatusBarNotification.class));
            hook(segment.getDeclaredConstructor(ticker, StatusBarNotification.class, Drawable.class, CharSequence.class))
                    .intercept(chain -> {
                        Context context = (Context) contextField.get(chain.getArg(0));
                        loadSettings(context);
                        StatusBarNotification sbn = (StatusBarNotification) chain.getArg(1);
                        Icon original = !originalNotificationIconsEnabled || sbn == null ? null
                                : originalNotificationIcons.get(sbn.getNotification());
                        Drawable drawable = (Drawable) chain.getArg(2);
                        float scale = 1f;
                        if (original != null) try {
                            Drawable loaded = original.loadDrawable(context);
                            if (loaded != null) { drawable = loaded; scale = .65f; }
                        } catch (RuntimeException error) {
                            log(Log.ERROR, "FlymeMod", "Cannot load original ticker icon " + sbn.getPackageName(), error);
                        }
                        if (drawable == null) return chain.proceed();
                        int sizeId = context.getResources().getIdentifier("status_bar_icon_size", "dimen", "com.android.systemui");
                        int size = context.getResources().getDimensionPixelSize(sizeId);

                        return chain.proceed(new Object[]{chain.getArg(0), sbn,
                                new TickerNotificationIcon(drawable, size, scale), chain.getArg(3)});
                    });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.ERROR, "FlymeMod", "Cannot hook original ticker notification icons", error);
        }
        try {
            Class<?> statusBarIcon = Class.forName("com.android.internal.statusbar.StatusBarIcon", false, loader);
            Method cloneIcon = statusBarIcon.getMethod("clone");
            Field iconField = statusBarIcon.getField("icon");
            Field preloadedField = statusBarIcon.getField("preloadedIcon");
            Class<?> iconViewCls = Class.forName("com.android.systemui.statusbar.StatusBarIconView", false, loader);
            Field notifField = iconViewCls.getField("mNotification");
            Field scaleField = iconViewCls.getField("mIconScale");
            install(loader, "com.android.systemui.statusbar.StatusBarIconView", "set", chain -> {
                View view = (View) chain.getThisObject();
                loadSettings(view.getContext());
                if (!originalNotificationIconsEnabled || originalNotificationIcons.isEmpty()) return chain.proceed();
                StatusBarNotification sbn = (StatusBarNotification) notifField.get(view);
                Icon original = sbn == null ? null : originalNotificationIcons.get(sbn.getNotification());
                if (original == null) return chain.proceed();
                // Do not mutate shared descriptors used by the notification pipeline.
                Object descriptor = cloneIcon.invoke(chain.getArg(0));
                iconField.set(descriptor, original);
                preloadedField.set(descriptor, null);
                return chain.proceed(new Object[]{descriptor});
            }, statusBarIcon);
            install(loader, "com.android.systemui.statusbar.StatusBarIconView", "onDraw", chain -> {
                if (!originalNotificationIconsEnabled || originalNotificationIcons.isEmpty()) return chain.proceed();
                View view = (View) chain.getThisObject();
                StatusBarNotification sbn = (StatusBarNotification) notifField.get(view);
                if (sbn == null || !originalNotificationIcons.containsKey(sbn.getNotification())) return chain.proceed();

                float originalScale = scaleField.getFloat(view);
                scaleField.setFloat(view, originalScale * 0.65f);
                try {
                    return chain.proceed();
                } finally {
                    scaleField.setFloat(view, originalScale);
                }
            }, Canvas.class);
        } catch (ReflectiveOperationException e) {
            log(Log.ERROR, "FlymeMod", "Cannot resolve notification icon descriptor", e);
        }
    }

    private static final class TickerNotificationIcon extends DrawableWrapper {
        private final int size;
        private final float scale;
        private final int sourceWidth, sourceHeight;
        TickerNotificationIcon(Drawable drawable, int size, float scale) {
            super(drawable);
            this.size = size; this.scale = scale;
            sourceWidth = drawable.getIntrinsicWidth(); sourceHeight = drawable.getIntrinsicHeight();
        }
        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override protected void onBoundsChange(android.graphics.Rect bounds) {
            int width = bounds.width(), height = bounds.height();
            float fit = sourceWidth > 0 && sourceHeight > 0
                    ? Math.min(width / (float) sourceWidth, height / (float) sourceHeight) : 1f;
            int w = sourceWidth > 0 && sourceHeight > 0 ? Math.round(sourceWidth * fit) : width;
            int h = sourceWidth > 0 && sourceHeight > 0 ? Math.round(sourceHeight * fit) : height;
            int left = bounds.left + (width - w) / 2, top = bounds.top + (height - h) / 2;
            getDrawable().setBounds(left, top, left + w, top + h);
        }
        @Override public void draw(Canvas canvas) {
            int saved = canvas.save();
            try {
                canvas.scale(scale, scale, getBounds().exactCenterX(), getBounds().exactCenterY());
                super.draw(canvas);
            } finally { canvas.restoreToCount(saved); }
        }
    }

    private static final class OriginalNotificationIcon extends DrawableWrapper {
        private final float scale;

        OriginalNotificationIcon(Drawable drawable) {
            this(drawable, .65f);
        }

        OriginalNotificationIcon(Drawable drawable, float scale) {
            super(drawable);
            this.scale = scale;
        }

        @Override public void draw(Canvas canvas) {
            int saved = canvas.save();
            try {
                // Scale only the artwork; preserve native layout, intrinsic size and tinting.
                canvas.scale(scale, scale, getBounds().exactCenterX(), getBounds().exactCenterY());
                super.draw(canvas);
            } finally {
                canvas.restoreToCount(saved);
            }
        }
    }

    private void initSystemUiCaches(ClassLoader loader) {
        clsNotificationStack = tryLoadClass(loader, "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
        clsNotificationRow = tryLoadClass(loader, "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow");
        clsLandscapeHeadsUp = tryLoadClass(loader, "com.flyme.notification.view.LandscapeHeadsUpNotificationView");
        clsControlCenterPanel = tryLoadClass(loader, PHONE + "ControlCenterPanelView");
        clsQsStatusBar = tryLoadClass(loader, "com.flyme.systemui.controlcenter.qs.QSStatusBar");
        clsQsContainer = tryLoadClass(loader, PHONE + "MzQSContainerImpl");
        clsToggleSeekBar = tryLoadClass(loader, "com.android.systemui.settings.brightness.ToggleSeekBar");
        clsBrightnessSlider = tryLoadClass(loader, "com.android.systemui.settings.brightness.BrightnessSliderView");
        clsQsIconView = tryLoadClass(loader, "com.android.systemui.qs.tileimpl.QSIconViewImpl");
        clsConnectivityCard = tryLoadClass(loader, "com.flyme.systemui.qs.tileimpl.ConnectivityQSTileViewImpl");
        clsDeviceCenterCard = tryLoadClass(loader, "com.flyme.systemui.qs.tileimpl.DeviceCenterQSTileViewImpl");
        clsSmartReplyLp = tryLoadClass(loader, "com.android.systemui.statusbar.policy.SmartReplyView$LayoutParams");
        clsNotificationShadeWindow = tryLoadClass(loader, "com.android.systemui.shade.NotificationShadeWindowView");
        try {
            if (clsBrightnessSlider != null) {
                fldSliderIconView = clsBrightnessSlider.getField("mIconView");
                fldSliderSeekBar = clsBrightnessSlider.getField("mSlider");
            }
            if (clsToggleSeekBar != null) {
                mthSeekBarProgress = clsToggleSeekBar.getMethod("getProgress");
                mthSeekBarMax = clsToggleSeekBar.getMethod("getMax");
            }
            if (clsQsIconView != null) {
                fldQsIconState = clsQsIconView.getField("mIconState");
                fldQsCircleIconBg = clsQsIconView.getField("mAddCircleIconBg");
            }
            Class<?> tileState = tryLoadClass(loader, "com.android.systemui.plugins.qs.QSTile$State");
            if (tileState != null) {
                fldTileStateInt = tileState.getField("state");
                fldTileStateSpec = tileState.getField("spec");
            }
            Class<?> tileView = tryLoadClass(loader, "com.android.systemui.qs.tileimpl.QSTileViewImpl");
            if (tileView != null) {
                fldTileSpec = tileView.getField("tileSpec");
                mthTileGetIcon = tileView.getMethod("getIcon");
            }
            Class<?> scrimCls = tryLoadClass(loader, "com.android.systemui.scrim.ScrimView");
            if (scrimCls != null) {
                mthScrimGetDrawable = scrimCls.getMethod("getDrawableMZ");
                mthScrimSetDrawable = StepOsCompat.method(scrimCls, "setDrawableMz", "setDrawableStepOS", Drawable.class);
            }
        } catch (ReflectiveOperationException ignored) {}
    }

    private static Class<?> tryLoadClass(ClassLoader loader, String name) {
        try { return loader.loadClass(name); }
        catch (ClassNotFoundException | LinkageError ignored) { return null; }
    }

    private boolean asyncSystemUiSettings;
    private volatile Context settingsContext;
    private AsyncSettingsSnapshot<android.database.MatrixCursor> systemUiSettings;

    private void initializeAsyncSystemUiSettings() {
        systemUiSettings = new AsyncSettingsSnapshot<>(java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "FlymeMod-settings");
                thread.setDaemon(true);
                return thread;
            }), mainHandler::post, this::readSettingsSnapshot,
                    snapshot -> refreshSettings(settingsContext, snapshot),
                    error -> log(Log.ERROR, "FlymeMod", "Cannot load control center settings asynchronously", error),
                    android.os.SystemClock::uptimeMillis, mainHandler::postDelayed);
        asyncSystemUiSettings = true;
    }

    private void initializeAsyncLauncherSettings() {
        systemUiSettings = new AsyncSettingsSnapshot<>(java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "FlymeMod-launcher-settings");
                thread.setDaemon(true);
                return thread;
            }), mainHandler::post, this::readSettingsSnapshot,
                    snapshot -> {
                        refreshSettings(settingsContext, snapshot);
                        notifyLauncherHiddenAppsIfChanged();
                    },
                    error -> log(Log.ERROR, "FlymeMod", "Cannot load launcher settings asynchronously", error),
                    android.os.SystemClock::uptimeMillis, mainHandler::postDelayed);
        asyncSystemUiSettings = true;
    }

    private void notifyLauncherHiddenAppsIfChanged() {
        Context ctx = launcherContext;
        ClassLoader loader = hookClassLoader;
        if (ctx == null || loader == null) return;
        Set<String> current = effectiveHiddenLauncherPackages();
        Set<ComponentName> currentFully = fullyHiddenLauncherComponents;
        Set<String> previous;
        Set<ComponentName> previousFully;
        synchronized (this) {
            previous = appliedLauncherHiddenPackages;
            previousFully = appliedFullyHiddenComponents;
            appliedLauncherHiddenPackages = current;
            appliedFullyHiddenComponents = currentFully;
        }
        if (previous.equals(current) && previousFully.equals(currentFully)) return;
        try {
            Object appState = Class.forName("com.android.launcher3.LauncherAppState", false, loader)
                    .getMethod("getInstance", Context.class).invoke(null, ctx);
            Object model = appState.getClass().getMethod("getModel").invoke(appState);
            model.getClass().getMethod("forceReload").invoke(model);
        } catch (ReflectiveOperationException e) {
            log(Log.ERROR, "FlymeMod", "Cannot refresh launcher hidden icons", e);
        }
    }

    private android.database.MatrixCursor readSettingsSnapshot() {
        Context context = settingsContext;
        if (context == null) return null;
        try (Cursor source = context.getContentResolver().query(ModuleSettings.URI, null, null, null, null)) {
            if (source == null || !source.moveToFirst()) return null;
            // Fully detach from the remote cursor before publishing it to the UI thread.
            android.database.MatrixCursor result = new android.database.MatrixCursor(source.getColumnNames(), 1);
            Object[] row = new Object[source.getColumnCount()];
            for (int i = 0; i < row.length; i++) row[i] = source.getString(i);
            result.addRow(row);
            return result;
        }
    }

    private void loadSettings(Context context) {
        if (settingsLoaded) return;
        if (asyncSystemUiSettings) {
            if (settingsContext == null && context != null) {
                Context app = context.getApplicationContext();
                settingsContext = app == null ? context : app;
            }
            if (settingsContext != null) ensureModuleSettingsObserver(settingsContext);
            systemUiSettings.request();
            return;
        }
        loadSettingsNow(context, null);
    }

    private void refreshSettings(Context context, Cursor snapshot) {
        boolean previousBackSmart = backGestureRemoveSmart;
        boolean previousWhiteActive = whiteActiveEnabled;
        boolean previousDarken = darkenEnabled;
        int previousOpacity = whiteActiveOpacity;
        int previousStyle = controlCenterStyle;
        int previousActiveColor = customActiveColor;
        int previousLightOpacity = lightBackgroundOpacity;
        boolean previousLight = lightEnabled;
        settingsLoaded = false;
        loadSettingsNow(context, snapshot);
        refreshWallpaperStartupFix();
        if (activeBackGestureSmartHooks != null && previousBackSmart != backGestureRemoveSmart)
            activeBackGestureSmartHooks.refresh();
        if(activeMBackRippleHooks!=null)activeMBackRippleHooks.refresh();
        if(activeGestureBarWidthHooks!=null)activeGestureBarWidthHooks.refresh();
        if (activeBackGestureWidthHooks != null) activeBackGestureWidthHooks.refresh();
        if (activeBackGestureBackgroundHooks != null) activeBackGestureBackgroundHooks.refresh();
        reapplyStatusIconVisibility();
        if (activeHeadsUpWidthHooks != null) activeHeadsUpWidthHooks.refresh();
        if (activeHeaderDateHooks != null) activeHeaderDateHooks.refresh();
        if (activeClockFontHooks != null) activeClockFontHooks.refresh();
        if (activeStatusBarIconHooks != null) activeStatusBarIconHooks.refresh();
        if (activeNetworkIconOrderHooks != null) activeNetworkIconOrderHooks.refresh();
        if (activeChargingInfoHooks != null) activeChargingInfoHooks.refresh();
        if (activeStatusBarLyricHooks != null) activeStatusBarLyricHooks.refresh();
        if (activeStatusBarLyricIconHooks != null) activeStatusBarLyricIconHooks.refresh();
        if (activeTickerLyricHooks != null) activeTickerLyricHooks.refresh();
        if (activeRecentsCornerHooks != null) activeRecentsCornerHooks.refresh();
        if (activeLauncherIconLabelGapHooks != null) activeLauncherIconLabelGapHooks.refresh();
        if (activeCarrierVisibilityHooks != null) activeCarrierVisibilityHooks.refresh();
        if (activeSimpleQsTextHooks != null) activeSimpleQsTextHooks.refresh();
        if (activeCombinedSettingsButtonHooks != null) activeCombinedSettingsButtonHooks.refresh();
        if (activeCombinedNotificationWidthHooks != null) activeCombinedNotificationWidthHooks.refresh();
        for (View stack : new ArrayList<>(notificationWidthStacks)) if (stack != null) stack.requestLayout();
        if (activeEarphoneNoiseHooks != null) activeEarphoneNoiseHooks.refresh();
        if (activeBrightnessAutoToggleHooks != null) activeBrightnessAutoToggleHooks.refresh();
        if (activeSplitNetworkCardHooks != null) activeSplitNetworkCardHooks.refresh();
        if (activeCardIconLayoutHooks != null) activeCardIconLayoutHooks.refresh();
        if (activeMuteSlashHooks != null) activeMuteSlashHooks.refresh();
        if (activeFoldIdleMediaHooks != null) activeFoldIdleMediaHooks.refresh();
        if (activeCollapsedTileRowHooks != null) activeCollapsedTileRowHooks.refresh();
        if (activePlaybackNetworkCardHooks != null) activePlaybackNetworkCardHooks.refresh();
        if (activeMediaSwipeHooks != null) activeMediaSwipeHooks.refresh();
        if (activeNotificationSwipeHooks != null) activeNotificationSwipeHooks.refresh();
        // Restore custom square corners before forcing circles; restore circles before applying custom corners.
        if (activeTileCornerHooks != null && circleSmallTilesEnabled) activeTileCornerHooks.refresh();
        if (activeCircleTileHooks != null) activeCircleTileHooks.refresh();
        if (activeOutsideSmallTileLabelHooks != null) activeOutsideSmallTileLabelHooks.refresh();
        if (activeTileCornerHooks != null && !circleSmallTilesEnabled) activeTileCornerHooks.refresh();
        if (activeNotificationAppearanceHooks != null) activeNotificationAppearanceHooks.refresh();
        if (activeNotificationRemovalLayerHooks != null) activeNotificationRemovalLayerHooks.refresh();
        for (View content : new ArrayList<>(notificationContentInsets.keySet()))
            if (content != null) content.requestLayout();
        for (View button : new ArrayList<>(conversationExpandButtonMargins.keySet()))
            if (button != null) button.requestLayout();
        if (activeColorOsMaterialHooks != null) activeColorOsMaterialHooks.refresh();
        if (activeStepOsMBackHooks != null) activeStepOsMBackHooks.refresh();
        if (activeStepOsRuntimeHooks != null) activeStepOsRuntimeHooks.refresh();
        if (activeLauncherContourHooks != null) activeLauncherContourHooks.refresh();
        if (activeFolderAppearanceHooks != null) activeFolderAppearanceHooks.refresh();
        boolean activeThemeChanged = previousWhiteActive != whiteActiveEnabled
                || previousStyle != controlCenterStyle || previousActiveColor != customActiveColor
                || previousDarken != darkenEnabled;
        if (activeThemeChanged) refreshActiveIconTheme();
        if (activeThemeChanged || (whiteActiveEnabled && previousOpacity != whiteActiveOpacity))
            refreshWhiteActiveOpacity();
        if (previousLight != lightEnabled || (lightEnabled && previousLightOpacity != lightBackgroundOpacity)) refreshLightBackgroundOpacity();
        if (activeTileBackdropHooks != null) activeTileBackdropHooks.refresh();
        if (activeControlCenterForegroundHooks != null) activeControlCenterForegroundHooks.refresh();
        if (tileForegroundBrightness != null) tileForegroundBrightness.refresh();
        if (activeLockscreenDateHooks != null) activeLockscreenDateHooks.refreshAll();
        if (activeEmptyShadeTextHooks != null) activeEmptyShadeTextHooks.refresh();
        if (activeCombinedExpandSinkHooks != null) activeCombinedExpandSinkHooks.refresh();
        if (activePseudoTrueToneHooks != null) {
            if (backgroundThemeContext != null) activePseudoTrueToneHooks.attachContext(backgroundThemeContext);
            activePseudoTrueToneHooks.onSettingsChanged();
        }
        if (previousDarken != darkenEnabled) {
            for (Map.Entry<Object,Integer> entry : new ArrayList<>(nativeHeaderColors.entrySet())) {
                try {
                    Method update = entry.getKey().getClass().getDeclaredMethod("updateViewColor",int.class);
                    update.setAccessible(true);
                    update.invoke(entry.getKey(),entry.getValue());
                } catch (ReflectiveOperationException error) {
                    log(Log.ERROR,"FlymeMod","Cannot refresh control center header foreground",error);
                }
            }
            for (Map.Entry<View,boolean[]> entry : new ArrayList<>(nativePrivacyChips.entrySet())) {
                try {
                    View chip = entry.getKey();
                    boolean[] args = entry.getValue();
                    Method update = chip.getClass().getDeclaredMethod("updateColors", boolean.class, boolean.class);
                    update.setAccessible(true);
                    update.invoke(chip, args[0], args[1]);
                } catch (ReflectiveOperationException error) {
                    log(Log.ERROR, "FlymeMod", "Cannot refresh control center privacy chip foreground", error);
                }
            }
        }
    }

    private synchronized void ensureModuleSettingsObserver(Context context) {
        if (moduleSettingsObserver != null || context == null) return;
        Context appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        moduleSettingsObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) {
                if (asyncSystemUiSettings) systemUiSettings.invalidate();
                else refreshSettings(appContext, null);
            }
        };
        appContext.getContentResolver().registerContentObserver(
                ModuleSettings.URI, false, moduleSettingsObserver);
        appContext.registerComponentCallbacks(new android.content.ComponentCallbacks() {
            private int nightMode = appContext.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            @Override public void onConfigurationChanged(Configuration configuration) {
                int next = configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK;
                if (next == nightMode) return;
                nightMode = next;
                new Handler(Looper.getMainLooper()).post(() -> {
                    moduleSettingsObserver.onChange(false);
                    refreshLightBackgroundOpacity();
                    if (activeControlCenterForegroundHooks != null) activeControlCenterForegroundHooks.refresh();
                });
            }
            @Override public void onLowMemory() {}
        });
    }

    private synchronized void loadSettingsNow(Context context, Cursor snapshot) {
        backgroundThemeContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        ensureModuleSettingsObserver(context);
        if (settingsLoaded) return;
        try (Cursor cursor = snapshot != null ? snapshot
                : context.getContentResolver().query(ModuleSettings.URI, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                hiddenStatusIcons.clear();
                for (String key : ModuleSettings.HIDE_STATUS_ICON_KEYS) {
                    int column = cursor.getColumnIndex(key);
                    if (column >= 0 && cursor.getInt(column) != 0) hiddenStatusIcons.add(key);
                }
                scaleEnabled = cursor.getInt(0) != 0;
                lightEnabled = cursor.getInt(1) != 0;
                int tileBrightnessEnabledColumn = cursor.getColumnIndex(ModuleSettings.TILE_FOREGROUND_BRIGHTNESS_ENABLED);
                tileForegroundBrightnessEnabled = tileBrightnessEnabledColumn >= 0 && cursor.getInt(tileBrightnessEnabledColumn) != 0;
                int tileBrightnessColumn = cursor.getColumnIndex(ModuleSettings.TILE_FOREGROUND_BRIGHTNESS);
                tileForegroundBrightnessPercent = ModuleSettings.tileForegroundBrightness(tileBrightnessColumn < 0
                        ? ModuleSettings.TILE_FOREGROUND_BRIGHTNESS_DEFAULT : cursor.getInt(tileBrightnessColumn));
                int tileCornersColumn = cursor.getColumnIndex(ModuleSettings.TILE_CORNERS);
                tileCornersEnabled = tileCornersColumn >= 0 && cursor.getInt(tileCornersColumn) != 0;
                int tileCornerPercentColumn = cursor.getColumnIndex(ModuleSettings.TILE_CORNER_PERCENT);
                tileCornerPercent = tileCornerPercentColumn < 0 ? ModuleSettings.TILE_CORNER_PERCENT_DEFAULT
                        : Math.max(ModuleSettings.TILE_CORNER_PERCENT_MIN, Math.min(ModuleSettings.TILE_CORNER_PERCENT_MAX, cursor.getInt(tileCornerPercentColumn)));
                int tileColorColumn = cursor.getColumnIndex(ModuleSettings.TILE_BACKGROUND_COLOR);
                tileBackgroundColorEnabled = tileColorColumn >= 0 && cursor.getInt(tileColorColumn) != 0;
                int tileSaturationColumn = cursor.getColumnIndex(ModuleSettings.TILE_BACKGROUND_SATURATION);
                tileBackgroundSaturation = tileSaturationColumn < 0 ? ModuleSettings.TILE_BACKGROUND_SATURATION_DEFAULT
                        : Math.max(ModuleSettings.TILE_BACKGROUND_SATURATION_MIN,
                                Math.min(ModuleSettings.TILE_BACKGROUND_SATURATION_MAX, cursor.getInt(tileSaturationColumn)));
                int notificationContourColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_CONTOUR);
                int notificationColorColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_BACKGROUND_COLOR);
                notificationBackgroundColorEnabled = notificationColorColumn >= 0 && cursor.getInt(notificationColorColumn) != 0;
                int notificationSaturationColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_BACKGROUND_SATURATION);
                notificationBackgroundSaturation = notificationSaturationColumn < 0 ? ModuleSettings.TILE_BACKGROUND_SATURATION_DEFAULT
                        : Math.max(ModuleSettings.TILE_BACKGROUND_SATURATION_MIN,
                                Math.min(ModuleSettings.TILE_BACKGROUND_SATURATION_MAX, cursor.getInt(notificationSaturationColumn)));
                notificationContourEnabled = notificationContourColumn >= 0 && cursor.getInt(notificationContourColumn) != 0;
                int backArrowColumn = cursor.getColumnIndex(ModuleSettings.BACK_GESTURE_ARROW);
                backGestureArrowEnabled = backArrowColumn >= 0 && cursor.getInt(backArrowColumn) != 0;
                int backDarkColumn = cursor.getColumnIndex(ModuleSettings.BACK_GESTURE_DARK_BACKGROUND);
                backGestureDarkBackgroundEnabled = backDarkColumn < 0 || cursor.getInt(backDarkColumn) != 0;
                int backDarkOpacityColumn = cursor.getColumnIndex(ModuleSettings.BACK_GESTURE_DARK_OPACITY);
                backGestureDarkOpacity = ModuleSettings.backGestureDarkOpacity(backDarkOpacityColumn < 0
                        ? ModuleSettings.BACK_GESTURE_DARK_OPACITY_DEFAULT : cursor.getInt(backDarkOpacityColumn));
                int backImeColumn = cursor.getColumnIndex(ModuleSettings.BACK_GESTURE_BLOCK_IME);
                backGestureBlockIme = backImeColumn >= 0 && cursor.getInt(backImeColumn) != 0;
                int backSmartColumn = cursor.getColumnIndex(ModuleSettings.BACK_GESTURE_REMOVE_SMART);
                backGestureRemoveSmart = backSmartColumn < 0 || cursor.getInt(backSmartColumn) != 0;
                int backWidthColumn = cursor.getColumnIndex(ModuleSettings.BACK_GESTURE_WIDTH_ENABLED);
                backGestureWidthEnabled = backWidthColumn >= 0 && cursor.getInt(backWidthColumn) != 0;
                int backDpColumn = cursor.getColumnIndex(ModuleSettings.BACK_GESTURE_WIDTH_DP);
                backGestureWidthDp = backDpColumn < 0 ? ModuleSettings.BACK_GESTURE_WIDTH_DEFAULT
                        : Math.max(0, cursor.getInt(backDpColumn));
                int mbackColumn = cursor.getColumnIndex(ModuleSettings.MBACK_SYSTEM_TIMEOUT);
                int gestureBarColumn=cursor.getColumnIndex(ModuleSettings.GESTURE_BAR_WIDTH_ENABLED);
                gestureBarWidthEnabled=gestureBarColumn<0 || cursor.getInt(gestureBarColumn)!=0;
                int gestureBarDpColumn=cursor.getColumnIndex(ModuleSettings.GESTURE_BAR_WIDTH_DP);
                gestureBarWidthDp=ModuleSettings.gestureBarWidth(gestureBarDpColumn<0?
                        ModuleSettings.GESTURE_BAR_WIDTH_DEFAULT:cursor.getInt(gestureBarDpColumn));
                mbackSystemTimeoutEnabled = mbackColumn >= 0 && cursor.getInt(mbackColumn) != 0;
                int mbackAssistantColumn = cursor.getColumnIndex(ModuleSettings.MBACK_MISSING_ASSISTANT_HOME);
                mbackMissingAssistantHomeEnabled = mbackAssistantColumn >= 0 && cursor.getInt(mbackAssistantColumn) != 0;
                int contourColumn = cursor.getColumnIndex(ModuleSettings.TILES_CONTOUR);
                colorOsContourEnabled = contourColumn >= 0 && cursor.getInt(contourColumn) != 0;
                int lockLightCol = cursor.getColumnIndex(ModuleSettings.LOCKSCREEN_DISABLE_STEPOS_LIGHTING);
                lockscreenDisableStepOsLighting = lockLightCol >= 0 && cursor.getInt(lockLightCol) != 0;
                int stepMBackCol = cursor.getColumnIndex(ModuleSettings.STEPOS_MBACK_SUPPORT);
                stepOsMBackSupportEnabled = stepMBackCol >= 0 && cursor.getInt(stepMBackCol) != 0;
                int liquidGlassColumn = cursor.getColumnIndex(ModuleSettings.EXPERIMENTAL_LIQUID_GLASS);
                experimentalLiquidGlassEnabled = liquidGlassColumn >= 0 && cursor.getInt(liquidGlassColumn) != 0;
                int notifLiquidGlassColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_EXPERIMENTAL_LIQUID_GLASS);
                notificationLiquidGlassEnabled = notifLiquidGlassColumn >= 0 && cursor.getInt(notifLiquidGlassColumn) != 0;
                ContourInnerLight.setControlCenterLiquidGlass(experimentalLiquidGlassEnabled);
                ContourInnerLight.setNotificationLiquidGlass(notificationLiquidGlassEnabled);
                int lightOpacityColumn = cursor.getColumnIndex(ModuleSettings.LIGHT_OPACITY);
                lightBackgroundOpacity = lightOpacityColumn < 0 ? ModuleSettings.LIGHT_OPACITY_DEFAULT
                        : Math.max(0, Math.min(ModuleSettings.LIGHT_OPACITY_MAX, cursor.getInt(lightOpacityColumn)));
                int darkenColumn = cursor.getColumnIndex(ModuleSettings.DARKEN);
                darkenEnabled = darkenColumn >= 0 && cursor.getInt(darkenColumn) != 0;
                int wifiActivityColumn = cursor.getColumnIndex(ModuleSettings.WIFI_ACTIVITY);
                wifiActivityEnabled = wifiActivityColumn >= 0 && cursor.getInt(wifiActivityColumn) != 0;
                int wifiVersionColumn = cursor.getColumnIndex(ModuleSettings.WIFI_VERSION);
                wifiVersionEnabled = wifiVersionColumn >= 0 && cursor.getInt(wifiVersionColumn) != 0;
                int iconStyleColumn = cursor.getColumnIndex(ModuleSettings.STATUS_BAR_ICON_STYLE);
                statusBarIconStyle = iconStyleColumn < 0 ? 0 : StatusBarIconStyle.clamp(cursor.getInt(iconStyleColumn));
                int orderColumn = cursor.getColumnIndex(ModuleSettings.NETWORK_ICON_ORDER);
                networkIconOrder = orderColumn < 0 ? 0 : Math.max(0, Math.min(2, cursor.getInt(orderColumn)));
                int activeColumn = cursor.getColumnIndex(ModuleSettings.WHITE_ACTIVE);
                int styleColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_STYLE);
                controlCenterStyle = styleColumn >= 0 ? Math.max(0, Math.min(2, cursor.getInt(styleColumn)))
                        : activeColumn >= 0 && cursor.getInt(activeColumn) != 0 ? 1 : 0;
                whiteActiveEnabled = controlCenterStyle != 0;
                int activeColorColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_ACTIVE_COLOR);
                customActiveColor = activeColorColumn >= 0 ? cursor.getInt(activeColorColumn)
                        : ModuleSettings.CONTROL_CENTER_ACTIVE_COLOR_DEFAULT;
                int opacityColumn = cursor.getColumnIndex(ModuleSettings.WHITE_ACTIVE_OPACITY);
                whiteActiveOpacity = opacityColumn < 0 ? ModuleSettings.RADIANT_ACTIVE_OPACITY : Math.max(50, Math.min(100, cursor.getInt(opacityColumn)));
                int sliderCornersColumn = cursor.getColumnIndex(ModuleSettings.SLIDER_ACTIVE_CORNERS);
                sliderActiveCornersEnabled = sliderCornersColumn >= 0 && cursor.getInt(sliderCornersColumn) != 0;
                int recentsCornerColumn = cursor.getColumnIndex(ModuleSettings.RECENTS_CORNER_ENABLED);
                recentsCornerEnabled = recentsCornerColumn >= 0 && cursor.getInt(recentsCornerColumn) != 0;
                int recentsCornerDpColumn = cursor.getColumnIndex(ModuleSettings.RECENTS_CORNER_DP);
                recentsCornerDp = recentsCornerDpColumn < 0 ? RecentsCornerGeometry.MIN_DP
                        : RecentsCornerGeometry.clamp(cursor.getInt(recentsCornerDpColumn));
                int stackedRecentsColumn = cursor.getColumnIndex(ModuleSettings.STACKED_RECENTS);
                stackedRecentsEnabled = stackedRecentsColumn >= 0 && cursor.getInt(stackedRecentsColumn) != 0;
                int recentsScrollTapInterruptColumn = cursor.getColumnIndex(ModuleSettings.RECENTS_SCROLL_TAP_INTERRUPT);
                recentsScrollTapInterruptEnabled = recentsScrollTapInterruptColumn >= 0 && cursor.getInt(recentsScrollTapInterruptColumn) != 0;

                int recentsHideColumn = cursor.getColumnIndex(ModuleSettings.RECENTS_HIDE_NOT_RUNNING);
                recentsHideNotRunningEnabled = recentsHideColumn >= 0 && cursor.getInt(recentsHideColumn) != 0;
                int recentsKillColumn = cursor.getColumnIndex(ModuleSettings.RECENTS_SWIPE_UP_KILL);
                recentsSwipeUpKillEnabled = recentsKillColumn >= 0 && cursor.getInt(recentsKillColumn) != 0;
                int headsUpWidthColumn = cursor.getColumnIndex(ModuleSettings.HEADS_UP_WIDTH);
                int combinedWidthColumn = cursor.getColumnIndex(ModuleSettings.COMBINED_NOTIFICATION_WIDTH);
                combinedNotificationWidthEnabled = combinedWidthColumn >= 0 && cursor.getInt(combinedWidthColumn) != 0;
                headsUpWidthEnabled = headsUpWidthColumn >= 0 && cursor.getInt(headsUpWidthColumn) != 0;
                int notificationLightColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_LIGHT);
                boolean legacyNotificationLightEnabled = notificationLightColumn >= 0 && cursor.getInt(notificationLightColumn) != 0;
                int notificationLightEnabledColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_LIGHT_MODE_ENABLED);
                int notificationDarkEnabledColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_DARK_MODE_ENABLED);
                notificationLightEnabled = notificationLightEnabledColumn < 0 ? legacyNotificationLightEnabled
                        : cursor.getInt(notificationLightEnabledColumn) != 0;
                notificationDarkEnabled = notificationDarkEnabledColumn < 0 ? legacyNotificationLightEnabled
                        : cursor.getInt(notificationDarkEnabledColumn) != 0;
                int notificationLightOpacityColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_LIGHT_OPACITY);
                int legacyNotificationOpacity = notificationLightOpacityColumn < 0 ? ModuleSettings.LIGHT_OPACITY_DEFAULT
                        : cursor.getInt(notificationLightOpacityColumn);
                int notificationLightModeColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_LIGHT_OPACITY_LIGHT);
                int notificationDarkModeColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_LIGHT_OPACITY_DARK);
                notificationLightOpacity = notificationLightModeColumn < 0 ? LightBackgroundOpacity.effective(legacyNotificationOpacity, false)
                        : NotificationBackgroundOpacity.clamp(cursor.getInt(notificationLightModeColumn));
                notificationDarkOpacity = notificationDarkModeColumn < 0 ? LightBackgroundOpacity.effective(legacyNotificationOpacity, true)
                        : NotificationBackgroundOpacity.clamp(cursor.getInt(notificationDarkModeColumn));
                int notificationCustomCornersColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_CUSTOM_CORNERS);
                int notificationReadLayerFixColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_READ_LAYER_FIX);
                notificationReadLayerFixEnabled = notificationReadLayerFixColumn >= 0 && cursor.getInt(notificationReadLayerFixColumn) != 0;
                notificationCustomCornersEnabled = notificationCustomCornersColumn >= 0 && cursor.getInt(notificationCustomCornersColumn) != 0;
                int notificationCornerPercentColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_CORNER_PERCENT);
                notificationCornerPercent = notificationCornerPercentColumn < 0 ? ModuleSettings.TILE_CORNER_PERCENT_DEFAULT
                        : Math.max(ModuleSettings.TILE_CORNER_PERCENT_MIN, Math.min(ModuleSettings.TILE_CORNER_PERCENT_MAX, cursor.getInt(notificationCornerPercentColumn)));
                int nativeExpansionColumn = cursor.getColumnIndex(ModuleSettings.NATIVE_NOTIFICATION_EXPANSION);
                nativeNotificationExpansionEnabled = nativeExpansionColumn >= 0 && cursor.getInt(nativeExpansionColumn) != 0;
                int originalIconsColumn = cursor.getColumnIndex(ModuleSettings.ORIGINAL_NOTIFICATION_ICONS);
                originalNotificationIconsEnabled = originalIconsColumn >= 0 && cursor.getInt(originalIconsColumn) != 0;
                int actionColorsColumn = cursor.getColumnIndex(ModuleSettings.MONOCHROME_NOTIFICATION_ACTIONS);
                monochromeNotificationActionsEnabled = actionColorsColumn >= 0 && cursor.getInt(actionColorsColumn) != 0;
                int suggestionsColumn = cursor.getColumnIndex(ModuleSettings.DISABLE_GOOGLE_NOTIFICATION_SUGGESTIONS);
                disableGoogleNotificationSuggestionsEnabled = suggestionsColumn >= 0 && cursor.getInt(suggestionsColumn) != 0;
                int collapsedHeightColumn = cursor.getColumnIndex(ModuleSettings.RESTORE_COLLAPSED_CARD_HEIGHT);
                restoreCollapsedCardHeightEnabled = collapsedHeightColumn >= 0 && cursor.getInt(collapsedHeightColumn) != 0;
                int collapsedTileRowColumn = cursor.getColumnIndex(ModuleSettings.COMBINED_COLLAPSED_TILE_ROW);
                combinedCollapsedTileRowEnabled = collapsedTileRowColumn >= 0 && cursor.getInt(collapsedTileRowColumn) != 0;
                int noiseColumn=cursor.getColumnIndex(ModuleSettings.EARPHONE_NOISE_CONTROL);
                earphoneNoiseControlEnabled=noiseColumn>=0&&cursor.getInt(noiseColumn)!=0;
                int melodyColumn=cursor.getColumnIndex(ModuleSettings.HEYMELODY_NOISE_CONTROL);
                heyMelodyNoiseControlEnabled=melodyColumn>=0&&cursor.getInt(melodyColumn)!=0;
                int brightnessAutoToggleColumn = cursor.getColumnIndex(ModuleSettings.BRIGHTNESS_ICON_AUTO_TOGGLE);
                brightnessIconAutoToggleEnabled = brightnessAutoToggleColumn >= 0 && cursor.getInt(brightnessAutoToggleColumn) != 0;
                int trueToneModeColumn = cursor.getColumnIndex(ModuleSettings.TRUE_TONE_MODE);
                if (trueToneModeColumn >= 0) {
                    trueToneMode = Math.max(ModuleSettings.TRUE_TONE_OFF,
                            Math.min(ModuleSettings.TRUE_TONE_SENSOR, cursor.getInt(trueToneModeColumn)));
                } else {
                    int pseudoTrueToneColumn = cursor.getColumnIndex(ModuleSettings.PSEUDO_TRUE_TONE);
                    trueToneMode = (pseudoTrueToneColumn >= 0 && cursor.getInt(pseudoTrueToneColumn) != 0)
                            ? ModuleSettings.TRUE_TONE_BRIGHTNESS
                            : ModuleSettings.TRUE_TONE_OFF;
                }
                int volumeStepsColumn = cursor.getColumnIndex(ModuleSettings.VOLUME_FIRST_FOUR);
                volumeFirstFourMode = volumeStepsColumn < 0 ? 0 : Math.max(0, Math.min(2, cursor.getInt(volumeStepsColumn)));
                int aodMovementColumn = cursor.getColumnIndex(ModuleSettings.LIMIT_AOD_MOVEMENT);
                limitAodMovementEnabled = aodMovementColumn >= 0 && cursor.getInt(aodMovementColumn) != 0;
                int aodMovementRangeColumn = cursor.getColumnIndex(ModuleSettings.LIMIT_AOD_MOVEMENT_RANGE_DP);
                limitAodMovementRangeDp = aodMovementRangeColumn < 0
                        ? ModuleSettings.LIMIT_AOD_MOVEMENT_RANGE_DEFAULT
                        : ModuleSettings.limitAodMovementRangeDp(cursor.getInt(aodMovementRangeColumn));
                int lockDateSinkCol = cursor.getColumnIndex(ModuleSettings.LOCK_DATE_SINK_ENABLED);
                lockDateSinkEnabled = lockDateSinkCol >= 0 && cursor.getInt(lockDateSinkCol) != 0;
                int lockDateSinkDpCol = cursor.getColumnIndex(ModuleSettings.LOCK_DATE_SINK_DP);
                lockDateSinkDp = lockDateSinkDpCol < 0
                        ? ModuleSettings.LOCK_DATE_SINK_DEFAULT
                        : ModuleSettings.lockDateSinkDp(cursor.getInt(lockDateSinkDpCol));
                int lockDateSizeCol = cursor.getColumnIndex(ModuleSettings.LOCK_DATE_TEXT_SIZE_ENABLED);
                lockDateTextSizeEnabled = lockDateSizeCol >= 0 && cursor.getInt(lockDateSizeCol) != 0;
                int lockDateSizeSpCol = cursor.getColumnIndex(ModuleSettings.LOCK_DATE_TEXT_SIZE_SP);
                lockDateTextSizeSp = lockDateSizeSpCol < 0
                        ? ModuleSettings.LOCK_DATE_TEXT_SIZE_DEFAULT
                        : ModuleSettings.lockDateTextSizeSp(cursor.getInt(lockDateSizeSpCol));
                int lockDateWeatherCol = cursor.getColumnIndex(ModuleSettings.LOCK_DATE_WEATHER);
                lockDateWeatherEnabled = lockDateWeatherCol >= 0 && cursor.getInt(lockDateWeatherCol) != 0;
                int lockFontColumn = cursor.getColumnIndex(ModuleSettings.LOCK_CLOCK_FONT);
                lockClockFont = lockFontColumn < 0 ? 0 : Math.max(0, Math.min(ModuleSettings.CLOCK_FONT_NAMES.length - 1, cursor.getInt(lockFontColumn)));
                int aodFontColumn = cursor.getColumnIndex(ModuleSettings.AOD_CLOCK_FONT);
                aodClockFont = aodFontColumn < 0 ? 0 : Math.max(0, Math.min(ModuleSettings.CLOCK_FONT_NAMES.length - 1, cursor.getInt(aodFontColumn)));
                int statusFontColumn = cursor.getColumnIndex(ModuleSettings.STATUS_BAR_CLOCK_FONT);
                int tickerDisplayColumn = cursor.getColumnIndex(ModuleSettings.TICKER_DISPLAY_MODE);
                tickerDisplayMode = tickerDisplayColumn < 0 ? 0 : Math.max(0, Math.min(2, cursor.getInt(tickerDisplayColumn)));
                int tickerLeftColumn = cursor.getColumnIndex(ModuleSettings.TICKER_LEFT_OF_CUTOUT);
                tickerLeftOfCutout = tickerLeftColumn >= 0 && cursor.getInt(tickerLeftColumn) != 0;
                int tickerLyricColumn = cursor.getColumnIndex(ModuleSettings.TICKER_LYRIC_AVOID);
                tickerLyricAvoid = tickerLyricColumn >= 0 && cursor.getInt(tickerLyricColumn) != 0;
                int lyricIconColumn = cursor.getColumnIndex(ModuleSettings.HIDE_STATUS_BAR_LYRIC_ICON);
                hideStatusBarLyricIcon = lyricIconColumn >= 0 && cursor.getInt(lyricIconColumn) != 0;
                int lyricAvoidColumn = cursor.getColumnIndex(ModuleSettings.STATUS_BAR_LYRIC_AVOID);
                statusBarLyricAvoidEnabled = lyricAvoidColumn < 0 ? ModuleSettings.STATUS_BAR_LYRIC_AVOID_DEFAULT : cursor.getInt(lyricAvoidColumn) != 0;
                int chargingInfoColumn = cursor.getColumnIndex(ModuleSettings.STATUS_BAR_CHARGING_INFO);
                statusBarChargingInfoMode = chargingInfoColumn < 0 ? ModuleSettings.STATUS_BAR_CHARGING_INFO_DEFAULT : Math.max(0, Math.min(ChargingInfo.POWER_PROTOCOL, cursor.getInt(chargingInfoColumn)));
                statusBarClockFont = statusFontColumn < 0 ? 0 : Math.max(0, Math.min(ModuleSettings.CLOCK_FONT_NAMES.length - 1, cursor.getInt(statusFontColumn)));
                int controlCenterFontColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_CLOCK_FONT);
                controlCenterClockFont = controlCenterFontColumn < 0 ? 0 : Math.max(0, Math.min(ModuleSettings.CLOCK_FONT_NAMES.length - 1, cursor.getInt(controlCenterFontColumn)));
                int lockMonospaceColumn = cursor.getColumnIndex(ModuleSettings.LOCK_CLOCK_MONOSPACE);
                lockClockMonospace = lockMonospaceColumn >= 0 && cursor.getInt(lockMonospaceColumn) != 0;
                int aodMonospaceColumn = cursor.getColumnIndex(ModuleSettings.AOD_CLOCK_MONOSPACE);
                aodClockMonospace = aodMonospaceColumn >= 0 && cursor.getInt(aodMonospaceColumn) != 0;
                int statusMonospaceColumn = cursor.getColumnIndex(ModuleSettings.STATUS_BAR_CLOCK_MONOSPACE);
                statusBarClockMonospace = statusMonospaceColumn >= 0 && cursor.getInt(statusMonospaceColumn) != 0;
                int controlCenterMonospaceColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_CLOCK_MONOSPACE);
                controlCenterClockMonospace = controlCenterMonospaceColumn >= 0 && cursor.getInt(controlCenterMonospaceColumn) != 0;
                int fontWeightColumn = cursor.getColumnIndex(ModuleSettings.CLOCK_FONT_WEIGHT);
                clockFontWeight = fontWeightColumn < 0 ? 0 : cursor.getInt(fontWeightColumn);
                int statusFontWeightColumn = cursor.getColumnIndex(ModuleSettings.STATUS_BAR_CLOCK_WEIGHT);
                statusBarClockWeight = statusFontWeightColumn < 0 ? 0 : cursor.getInt(statusFontWeightColumn);
                int controlCenterFontWeightColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_CLOCK_WEIGHT);
                controlCenterClockWeight = controlCenterFontWeightColumn < 0 ? 0 : cursor.getInt(controlCenterFontWeightColumn);
                int singleLineColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_SINGLE_LINE);
                controlCenterSingleLineEnabled = singleLineColumn >= 0 && cursor.getInt(singleLineColumn) != 0;
                int singleLineSizeColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE);
                controlCenterSingleLineSize = singleLineSizeColumn < 0 ? ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE_DEFAULT
                        : Math.max(ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE_MIN, Math.min(ModuleSettings.CONTROL_CENTER_SINGLE_LINE_SIZE_MAX, cursor.getInt(singleLineSizeColumn)));
                int controlCenterDateUpColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_CLOCK_DATE_UP);
                controlCenterClockDateUpEnabled = controlCenterDateUpColumn >= 0 && cursor.getInt(controlCenterDateUpColumn) != 0;
                int controlCenterDateUpDistanceColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_CLOCK_DATE_UP_DISTANCE);
                controlCenterClockDateUpDistance = controlCenterDateUpDistanceColumn < 0 ? ModuleSettings.CONTROL_CENTER_CLOCK_DATE_UP_DISTANCE_DEFAULT
                        : Math.max(0, Math.min(40, cursor.getInt(controlCenterDateUpDistanceColumn)));
                int buttonBackgroundColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_BUTTON_BACKGROUND);
                controlCenterButtonBackgroundEnabled = buttonBackgroundColumn >= 0 && cursor.getInt(buttonBackgroundColumn) != 0;
                int buttonsUpColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_BUTTONS_UP);
                controlCenterButtonsUpEnabled = buttonsUpColumn >= 0 && cursor.getInt(buttonsUpColumn) != 0;
                int buttonsDistanceColumn = cursor.getColumnIndex(ModuleSettings.CONTROL_CENTER_BUTTONS_UP_DISTANCE);
                controlCenterButtonsUpDistance = buttonsDistanceColumn < 0 ? 8
                        : Math.max(0, Math.min(40, cursor.getInt(buttonsDistanceColumn)));
                int lockSpacingColumn = cursor.getColumnIndex(ModuleSettings.LOCK_CLOCK_SPACING);
                lockClockSpacing = lockSpacingColumn < 0 ? 0 : Math.max(-10, Math.min(10, cursor.getInt(lockSpacingColumn)));
                int aodSpacingColumn = cursor.getColumnIndex(ModuleSettings.AOD_CLOCK_SPACING);
                aodClockSpacing = aodSpacingColumn < 0 ? 0 : Math.max(-10, Math.min(10, cursor.getInt(aodSpacingColumn)));
                int statusSpacingColumn = cursor.getColumnIndex(ModuleSettings.STATUS_BAR_CLOCK_SPACING);
                statusBarClockSpacing = statusSpacingColumn < 0 ? 0 : Math.max(-10, Math.min(10, cursor.getInt(statusSpacingColumn)));
                int lockSpacingEnabledColumn = cursor.getColumnIndex(ModuleSettings.LOCK_CLOCK_SPACING_ENABLED);
                lockClockSpacingEnabled = lockSpacingEnabledColumn >= 0 && cursor.getInt(lockSpacingEnabledColumn) != 0;
                int aodSpacingEnabledColumn = cursor.getColumnIndex(ModuleSettings.AOD_CLOCK_SPACING_ENABLED);
                aodClockSpacingEnabled = aodSpacingEnabledColumn >= 0 && cursor.getInt(aodSpacingEnabledColumn) != 0;
                int statusSpacingEnabledColumn = cursor.getColumnIndex(ModuleSettings.STATUS_BAR_CLOCK_SPACING_ENABLED);
                statusBarClockSpacingEnabled = statusSpacingEnabledColumn >= 0 && cursor.getInt(statusSpacingEnabledColumn) != 0;
                int collapseFixColumn = cursor.getColumnIndex(ModuleSettings.COMBINED_COLLAPSE_FIX);
                combinedCollapseFixEnabled = collapseFixColumn >= 0 && cursor.getInt(collapseFixColumn) != 0;
                int namesColumn = cursor.getColumnIndex(ModuleSettings.ADD_PANEL_NAMES);
                addPanelNames = namesColumn >= 0 && cursor.getInt(namesColumn) != 0;
                int emptyKeepOpenColumn = cursor.getColumnIndex(ModuleSettings.COMBINED_EMPTY_SHADE_KEEP_OPEN);
                combinedEmptyShadeKeepOpenEnabled = emptyKeepOpenColumn >= 0 && cursor.getInt(emptyKeepOpenColumn) != 0;
                int emptyAlwaysCollapsedColumn = cursor.getColumnIndex(ModuleSettings.COMBINED_EMPTY_SHADE_ALWAYS_COLLAPSED);
                combinedEmptyShadeAlwaysCollapsedEnabled = emptyAlwaysCollapsedColumn >= 0 && cursor.getInt(emptyAlwaysCollapsedColumn) != 0;
                int emptyShrinkEnabledCol = cursor.getColumnIndex(ModuleSettings.EMPTY_SHADE_SHRINK_FADE_ENABLED);
                emptyShadeShrinkFadeEnabled = emptyShrinkEnabledCol >= 0 && cursor.getInt(emptyShrinkEnabledCol) != 0;
                int emptyShrinkPercentCol = cursor.getColumnIndex(ModuleSettings.EMPTY_SHADE_SHRINK_FADE_PERCENT);
                emptyShadeShrinkFadePercent = emptyShrinkPercentCol < 0
                        ? ModuleSettings.EMPTY_SHADE_SHRINK_FADE_DEFAULT
                        : ModuleSettings.emptyShadeShrinkFadePercent(cursor.getInt(emptyShrinkPercentCol));
                int expandSinkEnabledCol = cursor.getColumnIndex(ModuleSettings.COMBINED_EXPAND_SINK_ENABLED);
                combinedExpandSinkEnabled = expandSinkEnabledCol >= 0 && cursor.getInt(expandSinkEnabledCol) != 0;
                int expandSinkDpCol = cursor.getColumnIndex(ModuleSettings.COMBINED_EXPAND_SINK_DP);
                combinedExpandSinkDp = expandSinkDpCol < 0
                        ? ModuleSettings.COMBINED_EXPAND_SINK_DEFAULT
                        : ModuleSettings.combinedExpandSinkDp(cursor.getInt(expandSinkDpCol));
                int filterSettingsColumn = cursor.getColumnIndex(ModuleSettings.COMBINED_FILTER_SETTINGS);
                combinedFilterSettingsEnabled = filterSettingsColumn >= 0 && cursor.getInt(filterSettingsColumn) != 0;
                int homeIconMinimumColumn = cursor.getColumnIndex(ModuleSettings.HOME_ICON_MINIMUM_SIZE);
                homeIconMinimumSizeEnabled = homeIconMinimumColumn >= 0 && cursor.getInt(homeIconMinimumColumn) != 0;
                int homeIconMinimumScaleColumn = cursor.getColumnIndex(ModuleSettings.HOME_ICON_MINIMUM_SIZE_SCALE);
                homeIconMinimumSizeScale = homeIconMinimumScaleColumn >= 0
                        ? ModuleSettings.homeIconMinimumSizeScale(cursor.getInt(homeIconMinimumScaleColumn))
                        : ModuleSettings.HOME_ICON_MINIMUM_SIZE_SCALE_DEFAULT;
                int translationOriginColumn = cursor.getColumnIndex(ModuleSettings.QS_TRANSLATION_ORIGIN);
                qsTranslationOriginEnabled = translationOriginColumn >= 0 && cursor.getInt(translationOriginColumn) != 0;
                int secondaryColumn = cursor.getColumnIndex(ModuleSettings.SECONDARY_EXPANSION_FIX);
                secondaryExpansionEnabled = secondaryColumn >= 0 && cursor.getInt(secondaryColumn) != 0;
                int separateSwipeColumn = cursor.getColumnIndex(ModuleSettings.SEPARATE_SHADE_SWIPE);
                separateShadeSwipeEnabled = separateSwipeColumn >= 0 && cursor.getInt(separateSwipeColumn) != 0;
                int pullAnimationColumn = cursor.getColumnIndex(ModuleSettings.COMBINED_PULL_ANIMATION);
                combinedPullAnimationEnabled = pullAnimationColumn >= 0 && cursor.getInt(pullAnimationColumn) != 0;
                int mergeSignalColumn = cursor.getColumnIndex(ModuleSettings.MERGE_DUAL_SIGNAL);
                mergeDualSignalEnabled = mergeSignalColumn >= 0 && cursor.getInt(mergeSignalColumn) != 0;
                int lunarColumn = cursor.getColumnIndex(ModuleSettings.HIDE_LUNAR);
                hideLunarEnabled = lunarColumn >= 0 && cursor.getInt(lunarColumn) != 0;
                int carrierColumn = cursor.getColumnIndex(ModuleSettings.HIDE_CARRIER);
                hideCarrierEnabled = carrierColumn >= 0 && cursor.getInt(carrierColumn) != 0;
                int wifiLabelColumn = cursor.getColumnIndex(ModuleSettings.WIFI_LABEL);
                wifiLabelEnabled = wifiLabelColumn >= 0 && cursor.getInt(wifiLabelColumn) != 0;
                int optimizeTextColumn = cursor.getColumnIndex(ModuleSettings.OPTIMIZE_2X1_TEXT);
                optimize2x1TextEnabled = optimizeTextColumn >= 0 && cursor.getInt(optimizeTextColumn) != 0;
                int networkFoldColumn = cursor.getColumnIndex(ModuleSettings.NETWORK_CARD_FOLD_MODE);
                networkCardFoldMode = networkFoldColumn < 0 ? 0 : Math.max(0, Math.min(2,cursor.getInt(networkFoldColumn)));
                int fixMediaSwipeColumn = cursor.getColumnIndex(ModuleSettings.FIX_MEDIA_SWIPE);
                fixMediaSwipeEnabled = fixMediaSwipeColumn >= 0 && cursor.getInt(fixMediaSwipeColumn) != 0;
                int notificationSwipeColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_SWIPE_SEGMENTS);
                notificationSwipeSegmentsEnabled = notificationSwipeColumn >= 0 && cursor.getInt(notificationSwipeColumn) != 0;
                int splitNetworkCardColumn = cursor.getColumnIndex(ModuleSettings.SPLIT_NETWORK_CARD);
                int muteSlashColumn = cursor.getColumnIndex(ModuleSettings.ANIMATED_MUTE_SLASH);
                animatedMuteSlashEnabled = muteSlashColumn >= 0 && cursor.getInt(muteSlashColumn) != 0;
                int splitStyleColumn = cursor.getColumnIndex(ModuleSettings.NETWORK_SPLIT_STYLE);
                networkSplitStyle = splitStyleColumn >= 0 ? Math.max(0, Math.min(1, cursor.getInt(splitStyleColumn)))
                        : (splitNetworkCardColumn >= 0 && cursor.getInt(splitNetworkCardColumn) != 0 ? 1 : 0);
                splitNetworkCardEnabled = networkSplitStyle != 0;
                int circleTilesColumn = cursor.getColumnIndex(ModuleSettings.CIRCLE_SMALL_TILES);
                circleSmallTilesEnabled = circleTilesColumn >= 0 && cursor.getInt(circleTilesColumn) != 0;
                int outsideSmallLabelsColumn = cursor.getColumnIndex(ModuleSettings.OUTSIDE_SMALL_TILE_LABELS);
                outsideSmallTileLabelsEnabled = outsideSmallLabelsColumn >= 0 && cursor.getInt(outsideSmallLabelsColumn) != 0;
                int networkTypeColumn = cursor.getColumnIndex(ModuleSettings.SEPARATE_NETWORK_TYPE);
                separateNetworkTypeEnabled = networkTypeColumn >= 0 && cursor.getInt(networkTypeColumn) != 0;
                int blurEnabledColumn = cursor.getColumnIndex(ModuleSettings.BLUR_ENABLED);
                blurRadiusEnabled = blurEnabledColumn >= 0 && cursor.getInt(blurEnabledColumn) != 0;
                int blurColumn = cursor.getColumnIndex(ModuleSettings.BLUR_RADIUS);
                blurRadius = Math.max(0, Math.min(ModuleSettings.BLUR_MAX,
                        blurColumn >= 0 ? cursor.getInt(blurColumn) : ModuleSettings.BLUR_DEFAULT));
                int notifBlurEnabledColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_BLUR_ENABLED);
                notificationBlurRadiusEnabled = notifBlurEnabledColumn >= 0 && cursor.getInt(notifBlurEnabledColumn) != 0;
                int notifBlurColumn = cursor.getColumnIndex(ModuleSettings.NOTIFICATION_BLUR_RADIUS);
                notificationBlurRadius = Math.max(0, Math.min(ModuleSettings.BLUR_MAX,
                        notifBlurColumn >= 0 ? cursor.getInt(notifBlurColumn) : ModuleSettings.NOTIFICATION_BLUR_DEFAULT));
                int backgroundScaleEnabledColumn = cursor.getColumnIndex(ModuleSettings.BACKGROUND_SCALE_ENABLED);
                backgroundScaleEnabled = backgroundScaleEnabledColumn >= 0 && cursor.getInt(backgroundScaleEnabledColumn) != 0;
                int backgroundScaleColumn = cursor.getColumnIndex(ModuleSettings.BACKGROUND_SCALE);
                backgroundScale = Math.max(0, Math.min(ModuleSettings.BACKGROUND_SCALE_MAX,
                        backgroundScaleColumn >= 0 ? cursor.getInt(backgroundScaleColumn) : ModuleSettings.BACKGROUND_SCALE_DEFAULT));
                int wallpaperFixColumn = cursor.getColumnIndex(ModuleSettings.WALLPAPER_STARTUP_FIX);
                wallpaperStartupFixEnabled = wallpaperFixColumn >= 0 && cursor.getInt(wallpaperFixColumn) != 0;
                int hiddenColumn = cursor.getColumnIndex(ModuleSettings.HIDDEN_LAUNCHER_APPS);
                Set<String> hidden = new java.util.HashSet<>();
                if (hiddenColumn >= 0 && cursor.getString(hiddenColumn) != null) {
                    for (String pkg : cursor.getString(hiddenColumn).split("\n")) {
                        if (!pkg.isEmpty()) hidden.add(pkg);
                    }
                }
                hiddenLauncherPackages = Collections.unmodifiableSet(hidden);
                int fullyHiddenEnabledCol = cursor.getColumnIndex(ModuleSettings.FULLY_HIDDEN_APPS_ENABLED);
                int fullyHiddenCol = cursor.getColumnIndex(ModuleSettings.FULLY_HIDDEN_APP_COMPONENTS);
                Set<ComponentName> fullyHidden = new java.util.HashSet<>();
                if (fullyHiddenEnabledCol >= 0 && cursor.getInt(fullyHiddenEnabledCol) != 0
                        && fullyHiddenCol >= 0 && cursor.getString(fullyHiddenCol) != null) {
                    for (String line : cursor.getString(fullyHiddenCol).split("\n")) {
                        if (line.isEmpty()) continue;
                        ComponentName cn = ComponentName.unflattenFromString(line);
                        if (cn != null) fullyHidden.add(cn);
                    }
                }
                fullyHiddenLauncherComponents = Collections.unmodifiableSet(fullyHidden);
                int folderPagingColumn = cursor.getColumnIndex(ModuleSettings.FOLDER_PAGING);
                folderPagingEnabled = folderPagingColumn >= 0 && cursor.getInt(folderPagingColumn) != 0;
                int folderCenterColumn = cursor.getColumnIndex(ModuleSettings.FOLDER_CENTER);
                folderCenterEnabled = folderCenterColumn >= 0 && cursor.getInt(folderCenterColumn) != 0;
                int folderCloseTargetColumn = cursor.getColumnIndex(ModuleSettings.FOLDER_CLOSE_TARGET);
                folderCloseTargetEnabled = folderCloseTargetColumn >= 0 && cursor.getInt(folderCloseTargetColumn) != 0;
                int iconEditColumn = cursor.getColumnIndex(ModuleSettings.EDIT_APP_ICON_NAME);
                editAppIconNameEnabled = iconEditColumn >= 0 && cursor.getInt(iconEditColumn) != 0;
                int hideMenuColumn = cursor.getColumnIndex(ModuleSettings.LAUNCHER_HIDE_APP_MENU);
                launcherHideAppMenuEnabled = hideMenuColumn >= 0 && cursor.getInt(hideMenuColumn) != 0;
                int spreadHiddenColumn = cursor.getColumnIndex(ModuleSettings.LAUNCHER_SPREAD_HIDDEN_APPS);
                launcherSpreadHiddenAppsEnabled = spreadHiddenColumn >= 0 && cursor.getInt(spreadHiddenColumn) != 0;
                int lockWidgetColumn = cursor.getColumnIndex(ModuleSettings.LOCK_WIDGET_STARTUP_FIX);
                lockWidgetStartupFixEnabled = lockWidgetColumn >= 0 && cursor.getInt(lockWidgetColumn) != 0;
                int lockLongPressColumn = cursor.getColumnIndex(ModuleSettings.BLOCK_LOCKSCREEN_LONG_PRESS_EDIT);
                blockLockscreenLongPressEditEnabled = lockLongPressColumn >= 0 && cursor.getInt(lockLongPressColumn) != 0;
                int fixPackColumn = cursor.getColumnIndex(ModuleSettings.FIX_ICON_PACK_PREVIEW);
                fixIconPackPreview = fixPackColumn < 0 || cursor.getInt(fixPackColumn) != 0;
                int iconContourColumn = cursor.getColumnIndex(ModuleSettings.ICON_CONTOUR);
                iconContourEnabled = iconContourColumn >= 0 && cursor.getInt(iconContourColumn) != 0;
                int folderMenuAlignmentColumn = cursor.getColumnIndex(ModuleSettings.FOLDER_MENU_ALIGNMENT);
                folderMenuAlignmentEnabled = folderMenuAlignmentColumn >= 0 && cursor.getInt(folderMenuAlignmentColumn) != 0;
                int widgetContourColumn = cursor.getColumnIndex(ModuleSettings.WIDGET_CONTOUR);
                widgetContourEnabled = widgetContourColumn >= 0 && cursor.getInt(widgetContourColumn) != 0;
                int menuContourColumn = cursor.getColumnIndex(ModuleSettings.MENU_CONTOUR);
                menuContourEnabled = menuContourColumn >= 0 && cursor.getInt(menuContourColumn) != 0;
                int folderColorColumn = cursor.getColumnIndex(ModuleSettings.FOLDER_RESTORE_COLOR);
                folderRestoreColorEnabled = folderColorColumn >= 0 && cursor.getInt(folderColorColumn) != 0;
                int folderRadiusEnabledColumn = cursor.getColumnIndex(ModuleSettings.FOLDER_RADIUS_ENABLED);
                folderRadiusEnabled = folderRadiusEnabledColumn >= 0 && cursor.getInt(folderRadiusEnabledColumn) != 0;
                int folderRadiusColumn = cursor.getColumnIndex(ModuleSettings.FOLDER_RADIUS);
                folderRadiusDp = folderRadiusColumn < 0 ? ModuleSettings.FOLDER_RADIUS_DEFAULT
                        : Math.max(0, Math.min(ModuleSettings.FOLDER_RADIUS_MAX, cursor.getInt(folderRadiusColumn)));
                int launcherIconLabelGapEnabledColumn = cursor.getColumnIndex(ModuleSettings.LAUNCHER_ICON_LABEL_GAP_ENABLED);
                launcherIconLabelGapEnabled = launcherIconLabelGapEnabledColumn >= 0
                        && cursor.getInt(launcherIconLabelGapEnabledColumn) != 0;
                int launcherIconLabelGapDpColumn = cursor.getColumnIndex(ModuleSettings.LAUNCHER_ICON_LABEL_GAP_DP);
                launcherIconLabelGapDp = launcherIconLabelGapDpColumn < 0 ? ModuleSettings.LAUNCHER_ICON_LABEL_GAP_DEFAULT
                        : ModuleSettings.launcherIconLabelGapDp(cursor.getInt(launcherIconLabelGapDpColumn));
                settingsLoaded = true;
                if (activePseudoTrueToneHooks != null && backgroundThemeContext != null) {
                    activePseudoTrueToneHooks.attachContext(backgroundThemeContext);
                }
                log(Log.INFO, "FlymeMod", "Control center settings loaded: scale=" + scaleEnabled
                        + ", light=" + lightEnabled + ", darken=" + darkenEnabled
                        + ", headsUpWidth=" + headsUpWidthEnabled + ", whiteActive=" + whiteActiveEnabled + ", notificationCorners=" + notificationCustomCornersEnabled
                        + ", originalNotificationIcons=" + originalNotificationIconsEnabled
                        + ", statusBarChargingInfo=" + statusBarChargingInfoMode
                        + ", monochromeNotificationActions=" + monochromeNotificationActionsEnabled
                        + ", volumeFirstFour=" + volumeFirstFourMode
                        + ", earphoneNoiseControl=" + earphoneNoiseControlEnabled
                        + ", heyMelodyNoiseControl=" + heyMelodyNoiseControlEnabled
                        + ", brightnessIconAutoToggle=" + brightnessIconAutoToggleEnabled
                        + ", limitAodMovement=" + limitAodMovementEnabled + "(" + limitAodMovementRangeDp + "dp)"
                        + ", combinedCollapseFix=" + combinedCollapseFixEnabled
                        + ", combinedPullAnimation=" + combinedPullAnimationEnabled
                        + ", qsTranslationOrigin=" + qsTranslationOriginEnabled
                        + ", restoreCollapsedCardHeight=" + restoreCollapsedCardHeightEnabled
                        + ", combinedEmptyShadeKeepOpen=" + combinedEmptyShadeKeepOpenEnabled
                        + ", hideLunar=" + hideLunarEnabled
                        + ", mergeDualSignal=" + mergeDualSignalEnabled + ", separateNetworkType=" + separateNetworkTypeEnabled
                        + ", blurRadius=" + (blurRadiusEnabled ? blurRadius : "system")
                        + ", backgroundScale=" + (backgroundScaleEnabled ? backgroundScale : "system")
                        + ", wallpaperStartupFix=" + wallpaperStartupFixEnabled
                        + ", hiddenLauncherApps=" + hiddenLauncherPackages.size()
                        + ", folderPaging=" + folderPagingEnabled + ", folderCenter=" + folderCenterEnabled);
            }
        } catch (Exception e) {
                if (!settingsErrorLogged) {
                settingsErrorLogged = true;
                log(Log.ERROR, "FlymeMod", "Cannot read control center settings", e);
            }
        }
    }

    private static Map<String, String> createStatusIconSettings() {
        Map<String, String> settings = new java.util.HashMap<>();
        settings.put("zen", ModuleSettings.HIDE_STATUS_ICON_KEYS[0]);
        settings.put("sleep", ModuleSettings.HIDE_STATUS_ICON_KEYS[0]);
        settings.put("vpn", ModuleSettings.HIDE_STATUS_ICON_KEYS[1]);
        settings.put("location", ModuleSettings.HIDE_STATUS_ICON_KEYS[2]);
        settings.put("cast", ModuleSettings.HIDE_STATUS_ICON_KEYS[3]);
        settings.put("connected_display", ModuleSettings.HIDE_STATUS_ICON_KEYS[3]);
        settings.put("hotspot", ModuleSettings.HIDE_STATUS_ICON_KEYS[4]);
        settings.put("screen_record", ModuleSettings.HIDE_STATUS_ICON_KEYS[5]);
        settings.put("camera", ModuleSettings.HIDE_STATUS_ICON_KEYS[6]);
        settings.put("microphone", ModuleSettings.HIDE_STATUS_ICON_KEYS[7]);
        return settings;
    }

    private boolean isStatusIconHidden(String key) {
        try {
            if (settingsLoaded) {
                // Settings are represented in the loaded cursor-backed fields below.
                return hiddenStatusIcons.contains(key);
            }
        } catch (RuntimeException ignored) { }
        return false;
    }

    private final Set<String> hiddenStatusIcons = new java.util.HashSet<>();

    private void reapplyStatusIconVisibility() {
        synchronized (requestedStatusIconVisibility) {
            for (Map.Entry<Object, Map<String, Boolean>> controllerEntry : requestedStatusIconVisibility.entrySet()) {
                Object controller = controllerEntry.getKey();
                if (controller == null) continue;
                for (Map.Entry<String, Boolean> iconEntry : new java.util.HashMap<>(controllerEntry.getValue()).entrySet()) {
                    try {
                        controller.getClass().getMethod("setIconVisibility", String.class, boolean.class)
                                .invoke(controller, iconEntry.getKey(), iconEntry.getValue());
                    } catch (ReflectiveOperationException ignored) { }
                }
            }
        }
    }

    private void install(ClassLoader loader, String name, String method, XposedInterface.Hooker hooker,
                         Class<?>... parameters) {
        try {
            Method target = loader.loadClass(name).getDeclaredMethod(method, parameters);
            installDrawingHook(target, hooker);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            log(Log.ERROR, "FlymeMod", "Cannot hook " + name + "#" + method, e);
        }
    }

    private void installDrawingHook(java.lang.reflect.Executable target, XposedInterface.Hooker hooker) {
        if (target.getDeclaringClass() == ImageView.class && target.getName().equals("onDraw")
                && java.util.Arrays.equals(target.getParameterTypes(), new Class<?>[]{android.graphics.Canvas.class})) {
            if (imageDrawHooks.add(hooker)) hook(target).intercept(imageDrawHooks);
        } else hook(target).intercept(hooker);
    }
}
