package dev.rikumi.flymemod;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.animation.AnimationUtils;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class CameraUiLayoutHooks {
    private static final String KEY_MENU_BEAUTY = "flymemod_menu_beauty_key";
    private static final String KEY_MENU_WATERMARK = "flymemod_menu_watermark_key";
    private static final String KEY_SUPER_PORTRAIT = "mz_pref_super_portrait_key";

    private static final int ROLE_NONE = 0;
    private static final int ROLE_FLASH = 1;
    private static final int ROLE_HDR = 2;
    private static final int ROLE_LIVE_PHOTO = 3;
    private static final int ROLE_BEAUTY = 4;
    private static final int ROLE_FILTER = 5;
    private static final int ROLE_MENU = 6;

    private static final ColorFilter BLACK_TINT = new PorterDuffColorFilter(0xFF000000, PorterDuff.Mode.SRC_IN);

    private final SharedPreferences preferences;
    private final BiConsumer<String, Throwable> log;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile int cornerLeft = ModuleSettings.CAMERA_CORNER_LEFT_NONE;
    private volatile int cornerRight = ModuleSettings.CAMERA_CORNER_RIGHT_NONE;
    private volatile int beautyButtonMode = ModuleSettings.CAMERA_BEAUTY_BUTTON_DEFAULT;
    private volatile boolean hideWatermarkToMenu = false;
    private volatile boolean shutterScaleEnabled = false;
    private volatile int shutterScalePercent = ModuleSettings.CAMERA_SHUTTER_SCALE_DEFAULT;
    private volatile boolean activityPaused = false;
    private volatile boolean pendingUiRefresh = false;
    private boolean observing;

    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (prefs, key) -> {
        if (!isRelevantSettingKey(key)) return;
        if (!readSettings()) return;
        if (activityPaused) {
            pendingUiRefresh = true;
            return;
        }
        mainHandler.post(this::refreshAllUi);
    };

    private WeakReference<Object> smbClickRef = new WeakReference<>(null);
    private WeakReference<Object> commonUiRef = new WeakReference<>(null);
    private WeakReference<ViewGroup> smartbarRef = new WeakReference<>(null);
    private WeakReference<Object> settingUiRef = new WeakReference<>(null);
    private WeakReference<CornerOverlayController> overlayRef = new WeakReference<>(null);
    private final Map<ViewGroup, TopCapsuleState> topCapsuleStates = new WeakHashMap<>();
    private final Map<View, float[]> shutterNativeScales = new WeakHashMap<>();
    private final ThreadLocal<Boolean> applyingShutterScale = new ThreadLocal<>();
    private final Paint topCapsulePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // Cached resource IDs resolved dynamically from camera package
    private volatile boolean idsResolved;
    private int idFlashlightControl;
    private int idHdrControlLayout;
    private int idHdrControl;
    private int idHdrLottie;
    private int idLivePhotoLayout;
    private int idLivePhotoLottie;
    private int idSnapshotLivePhotoLayout;
    private int idSnapshotLivePhotoLottie;
    private int idFbControl;
    private int idFbVideoControl;
    private int idFilterControl;
    private int idMenuControl;
    private int idZoomIndicatorLayout;
    private int idOutZoomClickList;
    private int idZoomCircleBoardView;
    private int idMakeupControlView;
    private int idFrontFovImageView;
    private int idSatMacroImageView;
    private int idSatEdofImageView;
    private int idAsdImageView;

    private int idDrawableCircleItemBg;
    private int idDrawableFbOff;
    private int idDrawableFbLight;
    private int idDrawableFbSmart;
    private int idDrawableMarkOff;
    private int idDrawableMarkOn;
    private int idStringWatermarkStyle;
    private int idStringBeautyFallback;
    private int idDimenZoomClickWidth;
    private int idDimenItemViewPadding;

    // Reflection caches
    private Field fSmartbarWidth;
    private Field fSmartbarHeight;
    private Field fSmartbarItemWidth;
    private Field fSmartbarCurveMargin;
    private Field fSmartbarPosList;
    private Field fRotateLottieSpeed;
    private Field fRotateLottieCurrentDegree;
    private Field fRotateLottieStartDegree;
    private Field fRotateLottieTargetDegree;
    private Field fRotateLottieClockwise;
    private Field fRotateLottieStartTime;
    private Field fRotateLottieEndTime;
    private Field fRotateLottieIntrinsicWidth;
    private Method mLottieGetProgress;

    private static final float HDR_OFF_NORM_OFFSET_X = -8.0f / 110.0f;
    private static final float HDR_OFF_NORM_OFFSET_Y = 0.0f;
    private static final float HDR_ON_NORM_OFFSET_X = -1.5f / 110.0f;
    private static final float HDR_ON_NORM_OFFSET_Y = 4.0f / 68.0f;
    private static final float HDR_LANDSCAPE_SHRINK = 0.16f;

    private Class<?> clsDeviceHelper;
    private Class<?> clsQuickRecordImpl;
    private Class<?> clsY4a;
    private Class<?> clsLivePhotoHandler;
    private Class<?> clsVideoParamType;
    private Class<?> clsCommonUiHint;
    private Class<?> clsSmbButton;
    private Class<?> clsSettingItemBean;
    private Method mCameraModeIsType;
    private Object enumModeAuto;

    CameraUiLayoutHooks(SharedPreferences preferences, BiConsumer<String, Throwable> log) {
        this.preferences = preferences;
        this.log = log;
        this.topCapsulePaint.setStyle(Paint.Style.FILL);
        this.topCapsulePaint.setColor(0x1CFFFFFF);
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        readSettings();
        try {
            clsDeviceHelper = loadOptional(loader, "com.meizu.media.camera.util.DeviceHelper");
            clsQuickRecordImpl = loadOptional(loader, "com.meizu.media.camera.impl.QuickRecordImpl");
            clsY4a = loadOptional(loader, "y4.a");
            clsLivePhotoHandler = loadOptional(loader, "com.meizu.media.camera.livephoto.MzLivePhotoHandler");
            clsVideoParamType = loadOptional(loader, "com.meizu.media.camera.Contants$VideoParamType");
            clsCommonUiHint = loadOptional(loader, "com.meizu.media.camera.ui.MzCommonUI$Hint");
            clsSmbButton = loadOptional(loader, "com.meizu.media.camera.ui.MzCommonUI$SmbButton");
            clsSettingItemBean = loadOptional(loader, "com.meizu.media.camera.ui.MzSettingUI$SettingItemBean");
            Class<?> clsModeTypeHolder = loadOptional(loader, "com.meizu.media.camera.mode.CameraModeType");
            Class<?> clsModeType = loadOptional(loader, "com.meizu.media.camera.mode.CameraModeType$ModeType");
            if (clsModeTypeHolder != null && clsModeType != null) {
                enumModeAuto = getEnumConstant(clsModeType, "AUTO");
                try {
                    mCameraModeIsType = clsModeTypeHolder.getDeclaredMethod("B", clsModeType);
                    mCameraModeIsType.setAccessible(true);
                } catch (Throwable ignored) {
                }
            }

            hookLifecycle(loader, installer);
            hookSmartbar(loader, installer);
            hookZoomUi(loader, installer);
            hookCommonUiAndClick(loader, installer);
            hookSettingMenu(loader, installer);
            hookBeautyForceOff(loader, installer);
            hookShutterScale(loader, installer);
            log.accept("Camera UI layout hooks registered (left=" + cornerLeft
                    + ", right=" + cornerRight
                    + ", beautyMode=" + beautyButtonMode
                    + ", hideWatermark=" + hideWatermarkToMenu
                    + ", shutterScale=" + (shutterScaleEnabled ? shutterScalePercent : 100) + "%)", null);
        } catch (Throwable error) {
            log.accept("Cannot install camera UI layout hooks", error);
        }
    }

    private static boolean isRelevantSettingKey(String key) {
        return key == null
                || ModuleSettings.CAMERA_CORNER_BOTTOM_LEFT.equals(key)
                || ModuleSettings.CAMERA_CORNER_BOTTOM_RIGHT.equals(key)
                || ModuleSettings.CAMERA_BEAUTY_BUTTON_MODE.equals(key)
                || ModuleSettings.CAMERA_HIDE_WATERMARK_TO_MENU.equals(key)
                || ModuleSettings.CAMERA_SHUTTER_SCALE_ENABLED.equals(key)
                || ModuleSettings.CAMERA_SHUTTER_SCALE_PERCENT.equals(key);
    }

    private boolean readSettings() {
        try {
            int nextLeft = preferences.getInt(ModuleSettings.CAMERA_CORNER_BOTTOM_LEFT,
                    ModuleSettings.CAMERA_CORNER_LEFT_NONE);
            int nextRight = preferences.getInt(ModuleSettings.CAMERA_CORNER_BOTTOM_RIGHT,
                    ModuleSettings.CAMERA_CORNER_RIGHT_NONE);
            int nextBeauty = preferences.getInt(ModuleSettings.CAMERA_BEAUTY_BUTTON_MODE,
                    ModuleSettings.CAMERA_BEAUTY_BUTTON_DEFAULT);
            boolean nextWatermark = preferences.getBoolean(ModuleSettings.CAMERA_HIDE_WATERMARK_TO_MENU, false);
            boolean nextShutterEnabled = preferences.getBoolean(ModuleSettings.CAMERA_SHUTTER_SCALE_ENABLED, false);
            int nextShutterPercent = ModuleSettings.cameraShutterScalePercent(
                    preferences.getInt(ModuleSettings.CAMERA_SHUTTER_SCALE_PERCENT, ModuleSettings.CAMERA_SHUTTER_SCALE_DEFAULT));

            boolean changed = nextLeft != cornerLeft
                    || nextRight != cornerRight
                    || nextBeauty != beautyButtonMode
                    || nextWatermark != hideWatermarkToMenu
                    || nextShutterEnabled != shutterScaleEnabled
                    || nextShutterPercent != shutterScalePercent;

            cornerLeft = nextLeft;
            cornerRight = nextRight;
            beautyButtonMode = nextBeauty;
            hideWatermarkToMenu = nextWatermark;
            shutterScaleEnabled = nextShutterEnabled;
            shutterScalePercent = nextShutterPercent;
            return changed;
        } catch (RuntimeException error) {
            log.accept("Cannot read camera UI layout settings", error);
            return false;
        }
    }

    private void observePreferences() {
        readSettings();
        if (observing) return;
        try {
            preferences.registerOnSharedPreferenceChangeListener(prefListener);
            observing = true;
        } catch (RuntimeException error) {
            log.accept("Cannot observe camera UI layout settings", error);
        }
    }

    private void resolveIds(Context context) {
        if (idsResolved || context == null) return;
        Resources res = context.getResources();
        String pkg = context.getPackageName();
        idFlashlightControl = res.getIdentifier("flashlight_control", "id", pkg);
        idHdrControlLayout = res.getIdentifier("hdr_control_layout", "id", pkg);
        idHdrControl = res.getIdentifier("hdr_control", "id", pkg);
        idHdrLottie = res.getIdentifier("hdr_control_lottie_view", "id", pkg);
        idLivePhotoLayout = res.getIdentifier("live_photo_control_layout", "id", pkg);
        idLivePhotoLottie = res.getIdentifier("live_photo_control_lottie_view", "id", pkg);
        idSnapshotLivePhotoLayout = res.getIdentifier("snapshot_live_photo_control_layout", "id", pkg);
        idSnapshotLivePhotoLottie = res.getIdentifier("snapshot_live_photo_control_lottie_view", "id", pkg);
        idFbControl = res.getIdentifier("fb_control", "id", pkg);
        idFbVideoControl = res.getIdentifier("fb_video_control", "id", pkg);
        idFilterControl = res.getIdentifier("filter_control", "id", pkg);
        idMenuControl = res.getIdentifier("menu_control", "id", pkg);
        idZoomIndicatorLayout = res.getIdentifier("mz_zoom_indicator_layout", "id", pkg);
        idOutZoomClickList = res.getIdentifier("mz_out_zoom_click_list", "id", pkg);
        idZoomCircleBoardView = res.getIdentifier("mz_zoom_circle_board_view", "id", pkg);
        idMakeupControlView = res.getIdentifier("mz_makeup_control_view", "id", pkg);
        idFrontFovImageView = res.getIdentifier("mz_front_fov_image_view", "id", pkg);
        idSatMacroImageView = res.getIdentifier("mz_sat_macro_image_view", "id", pkg);
        idSatEdofImageView = res.getIdentifier("mz_sat_edof_image_view", "id", pkg);
        idAsdImageView = res.getIdentifier("mz_asd_image_view", "id", pkg);

        idDrawableCircleItemBg = res.getIdentifier("circle_item_bg", "drawable", pkg);
        idDrawableFbOff = res.getIdentifier("mz_ic_tab_fb_off", "drawable", pkg);
        idDrawableFbLight = res.getIdentifier("mz_ic_tab_fb_light", "drawable", pkg);
        idDrawableFbSmart = res.getIdentifier("mz_ic_tab_fb_smart", "drawable", pkg);
        idDrawableMarkOff = res.getIdentifier("mark_pro", "drawable", pkg);
        idDrawableMarkOn = res.getIdentifier("mark_pro_black", "drawable", pkg);
        if (idDrawableMarkOff == 0) {
            idDrawableMarkOff = res.getIdentifier("mz_ic_setting_fs_mark_off", "drawable", pkg);
        }
        if (idDrawableMarkOn == 0) {
            idDrawableMarkOn = res.getIdentifier("mz_ic_setting_fs_mark_on", "drawable", pkg);
        }
        idStringWatermarkStyle = res.getIdentifier("mz_setting_watermark_style", "string", pkg);
        idStringBeautyFallback = res.getIdentifier("mz_setting_light_fb_title", "string", pkg);
        if (idStringBeautyFallback == 0) {
            idStringBeautyFallback = res.getIdentifier("mz_setting_ai_super_portrait", "string", pkg);
        }
        idDimenZoomClickWidth = res.getIdentifier("mz_zoom_click_item_width", "dimen", pkg);
        idDimenItemViewPadding = res.getIdentifier("item_view_padding", "dimen", pkg);
        idsResolved = true;
    }

    private void hookLifecycle(ClassLoader loader, SignalHooks.Installer installer) {
        try {
            installer.hook("com.meizu.media.camera.app.CameraApp", "onCreate", chain -> {
                observePreferences();
                resolveIds((Context) chain.getThisObject());
                return chain.proceed();
            });
        } catch (Throwable error) {
            log.accept("Cannot hook CameraApp.onCreate for UI layout", error);
        }
        for (String activityName : new String[]{
                "com.meizu.media.camera.CameraActivity",
                "com.meizu.media.camera.simplify.CameraSimplifyActivity"
        }) {
            try {
                Class<?> actClass = loader.loadClass(activityName);
                try {
                    actClass.getDeclaredMethod("onPause");
                    installer.hook(activityName, "onPause", chain -> {
                        activityPaused = true;
                        CornerOverlayController controller = overlayRef.get();
                        if (controller != null) controller.setPaused(true);
                        return chain.proceed();
                    });
                } catch (NoSuchMethodException ignored) {
                }
                try {
                    actClass.getDeclaredMethod("onResume");
                    installer.hook(activityName, "onResume", chain -> {
                        activityPaused = false;
                        Object result = chain.proceed();
                        CornerOverlayController controller = overlayRef.get();
                        if (controller != null) controller.setPaused(false);
                        if (pendingUiRefresh) {
                            pendingUiRefresh = false;
                            mainHandler.post(this::refreshAllUi);
                        }
                        return result;
                    });
                } catch (NoSuchMethodException ignored) {
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void hookSmartbar(ClassLoader loader, SignalHooks.Installer installer) {
        String smartbarName = "com.meizu.media.camera.views.MzSmartbarContainer";
        try {
            Class<?> smartbarClass = loader.loadClass(smartbarName);
            fSmartbarWidth = findField(smartbarClass, "f12259a", "a");
            fSmartbarHeight = findField(smartbarClass, "f12260b", "b");
            fSmartbarItemWidth = findField(smartbarClass, "f12262d", "d");
            fSmartbarCurveMargin = findField(smartbarClass, "f12258q", "q");
            fSmartbarPosList = findField(smartbarClass, "f12270l", "l");

            installer.hook(smartbarName, "onLayout", chain -> {
                Object result = chain.proceed();
                ViewGroup smartbar = (ViewGroup) chain.getThisObject();
                resolveIds(smartbar.getContext());
                smartbarRef = new WeakReference<>(smartbar);
                relayoutSmartbarIfNeeded(smartbar,
                        (Integer) chain.getArg(1), (Integer) chain.getArg(2),
                        (Integer) chain.getArg(3), (Integer) chain.getArg(4));
                ensureOverlayAttached(smartbar);
                syncOverlayNow();
                return result;
            }, boolean.class, int.class, int.class, int.class, int.class);

            installer.hook("android.view.ViewGroup", "drawChild", chain -> {
                Object self = chain.getThisObject();
                if (self != null && self.getClass() == smartbarClass) {
                    View child = (View) chain.getArg(1);
                    if (child != null && shouldHideTopChild(child)) {
                        return false;
                    }
                }
                return chain.proceed();
            }, Canvas.class, View.class, long.class);

            installer.hook("android.view.ViewGroup", "dispatchDraw", chain -> {
                Object self = chain.getThisObject();
                if (self != null && self.getClass() == smartbarClass) {
                    TopCapsuleState state = topCapsuleStates.get(self);
                    if (state != null && !state.rect.isEmpty()) {
                        Canvas canvas = (Canvas) chain.getArg(0);
                        float r = state.rect.height() / 2f;
                        canvas.drawRoundRect(state.rect, r, r, topCapsulePaint);
                    }
                }
                return chain.proceed();
            }, Canvas.class);

            installer.hook("android.view.ViewGroup", "dispatchTouchEvent", chain -> {
                Object self = chain.getThisObject();
                if (self != null && self.getClass() == smartbarClass) {
                    TopCapsuleState state = topCapsuleStates.get(self);
                    if (state != null && !state.leftViews.isEmpty()) {
                        MotionEvent ev = (MotionEvent) chain.getArg(0);
                        Boolean handled = dispatchCapsuleTouch((ViewGroup) self, state, ev);
                        if (handled != null) return handled;
                    }
                }
                return chain.proceed();
            }, MotionEvent.class);

            installer.hook("android.view.ViewGroup", "onDescendantInvalidated", chain -> {
                Object result = chain.proceed();
                if (!activityPaused
                        && (cornerLeft != ModuleSettings.CAMERA_CORNER_LEFT_NONE
                        || cornerRight != ModuleSettings.CAMERA_CORNER_RIGHT_NONE)) {
                    Object self = chain.getThisObject();
                    if (self != null && self.getClass() == smartbarClass) {
                        View child = (View) chain.getArg(0);
                        if (child != null && isCornerHostedTopChild(child)) {
                            CornerOverlayController controller = overlayRef.get();
                            if (controller == null) {
                                ensureOverlayAttached((View) self);
                                controller = overlayRef.get();
                            }
                            if (controller != null) {
                                controller.invalidateIconForTopView(child);
                            }
                        }
                    }
                }
                return result;
            }, View.class, View.class);
        } catch (Throwable error) {
            log.accept("Cannot hook MzSmartbarContainer", error);
        }

        try {
            String rotateLottieName = "com.meizu.media.camera.views.RotateLottieAnimationView";
            Class<?> rotateLottieClass = loader.loadClass(rotateLottieName);
            fRotateLottieSpeed = findField(rotateLottieClass, "p", "f12306p");
            fRotateLottieCurrentDegree = findField(rotateLottieClass, "q", "f12307q");
            fRotateLottieStartDegree = findField(rotateLottieClass, "r", "f12308r");
            fRotateLottieTargetDegree = findField(rotateLottieClass, "s", "f12309s");
            fRotateLottieClockwise = findField(rotateLottieClass, "t", "f12310t");
            fRotateLottieStartTime = findField(rotateLottieClass, "u", "f12311u");
            fRotateLottieEndTime = findField(rotateLottieClass, "v", "f12312v");
            fRotateLottieIntrinsicWidth = findField(rotateLottieClass, "w", "f12313w");
            try {
                mLottieGetProgress = rotateLottieClass.getMethod("getProgress");
            } catch (NoSuchMethodException ignored) {
            }
            if (fRotateLottieCurrentDegree != null && fRotateLottieTargetDegree != null) {
                installer.hook(rotateLottieName, "onDraw", chain -> {
                    View self = (View) chain.getThisObject();
                    if (self instanceof ImageView && idHdrLottie != 0 && self.getId() == idHdrLottie) {
                        if (drawCalibratedHdrLottie((ImageView) self, (Canvas) chain.getArg(0))) {
                            return null;
                        }
                    }
                    return chain.proceed();
                }, Canvas.class);
            }
        } catch (Throwable error) {
            log.accept("Cannot hook RotateLottieAnimationView for HDR calibration", error);
        }
    }

    private void hookZoomUi(ClassLoader loader, SignalHooks.Installer installer) {
        String zoomUiName = "com.meizu.media.camera.ui.MzZoomUI";
        try {
            installer.hook(zoomUiName, "initZoomList", chain -> {
                Object result = chain.proceed();
                Object zoomUi = chain.getThisObject();
                Object zoomLayout = getFieldObject(zoomUi, "mZoomLayoutTwo");
                if (zoomLayout instanceof FrameLayout) {
                    FrameLayout fl = (FrameLayout) zoomLayout;
                    resolveIds(fl.getContext());
                    attachOverlayToZoomLayout(fl);
                    syncOverlayNow();
                }
                return result;
            }, boolean.class);
        } catch (Throwable error) {
            log.accept("Cannot hook MzZoomUI.initZoomList", error);
        }
    }

    private void hookCommonUiAndClick(ClassLoader loader, SignalHooks.Installer installer) {
        try {
            Class<?> commonUiClass = loader.loadClass("com.meizu.media.camera.ui.MzCommonUI");
            installer.hook("com.meizu.media.camera.impl.ComUISmbClickImpl", "setMCommonUI", chain -> {
                Object result = chain.proceed();
                smbClickRef = new WeakReference<>(chain.getThisObject());
                Object commonUi = chain.getArg(0);
                commonUiRef = new WeakReference<>(commonUi);
                observePreferences();
                mainHandler.post(this::refreshAllUi);
                return result;
            }, commonUiClass);
        } catch (Throwable error) {
            log.accept("Cannot hook ComUISmbClickImpl.setMCommonUI", error);
        }
    }

    private void hookSettingMenu(ClassLoader loader, SignalHooks.Installer installer) {
        String settingUiName = "com.meizu.media.camera.ui.MzSettingUI";
        String itemClickName = "com.meizu.media.camera.ui.MzSettingUI$mItemClickListener$1";
        String adapterName = "com.meizu.media.camera.adapter.SettingAdapter";

        try {
            installer.hook(settingUiName, "initLayout", chain -> {
                Object result = chain.proceed();
                Object settingUi = chain.getThisObject();
                settingUiRef = new WeakReference<>(settingUi);
                applyWatermarkSectionVisibility(settingUi);
                return result;
            });

            installer.hook(settingUiName, "initShowSettingItem", chain -> {
                Object result = chain.proceed();
                Object settingUi = chain.getThisObject();
                settingUiRef = new WeakReference<>(settingUi);
                applyWatermarkSectionVisibility(settingUi);
                injectCustomSettingMenuItems(settingUi);
                return result;
            });

            installer.hook(settingUiName, "setItemEnabled", chain -> {
                Object result = chain.proceed();
                Object settingUi = chain.getThisObject();
                settingUiRef = new WeakReference<>(settingUi);
                applyWatermarkSectionVisibility(settingUi);
                return result;
            }, String.class, boolean.class);

            installer.hook(settingUiName, "collapseMarkLayout", chain -> {
                Object result = chain.proceed();
                Object settingUi = chain.getThisObject();
                settingUiRef = new WeakReference<>(settingUi);
                refreshCustomMenuItemsState(settingUi);
                return result;
            });

            if (clsSettingItemBean != null) {
                installer.hook(itemClickName, "onItemClick", chain -> {
                    Object bean = chain.getArg(2);
                    String key = bean == null ? null : (String) invokeNoArg(bean, "getKey");
                    if (KEY_MENU_BEAUTY.equals(key)) {
                        Object settingUi = getFieldObject(chain.getThisObject(), "this$0");
                        handleMenuBeautyClick(settingUi, bean);
                        return null;
                    }
                    if (KEY_MENU_WATERMARK.equals(key)) {
                        Object settingUi = getFieldObject(chain.getThisObject(), "this$0");
                        handleMenuWatermarkClick(settingUi, bean);
                        return null;
                    }
                    return chain.proceed();
                }, View.class, int.class, clsSettingItemBean);
            }

            Class<?> vhClass = loader.loadClass("com.meizu.media.camera.adapter.SettingAdapter$SettingViewHolder");
            installer.hook(adapterName, "onBindViewHolder", chain -> {
                Object result = chain.proceed();
                Object adapter = chain.getThisObject();
                Object holder = chain.getArg(0);
                int position = (Integer) chain.getArg(1);
                customizeSettingViewHolder(adapter, holder, position);
                return result;
            }, vhClass, int.class);
        } catch (Throwable error) {
            log.accept("Cannot hook MzSettingUI / SettingAdapter", error);
        }
    }

    private void hookBeautyForceOff(ClassLoader loader, SignalHooks.Installer installer) {
        try {
            installer.hook("com.meizu.media.camera.impl.MzCamControllerImpl", "handleFbEffectState", chain -> {
                if (isBeautyForceHidden()) {
                    Object arg0 = chain.getArg(0);
                    if (arg0 instanceof Integer && ((Integer) arg0) != 0) {
                        return chain.proceed(new Object[]{0, chain.getArg(1)});
                    }
                }
                return chain.proceed();
            }, int.class, boolean[].class);
        } catch (Throwable error) {
            log.accept("Cannot hook MzCamControllerImpl.handleFbEffectState", error);
        }
        try {
            installer.hook("com.meizu.media.camera.MzFacebeautyManager", "handleFbState", chain -> {
                if (isBeautyForceHidden()) {
                    Object arg0 = chain.getArg(0);
                    if (arg0 instanceof Integer && ((Integer) arg0) != 0) {
                        return chain.proceed(new Object[]{0, chain.getArg(1)});
                    }
                }
                return chain.proceed();
            }, int.class, boolean.class);
        } catch (Throwable error) {
            log.accept("Cannot hook MzFacebeautyManager.handleFbState", error);
        }
        try {
            installer.hook("com.meizu.media.camera.ui.o6", "getValueIndex", chain -> {
                if (isBeautyForceHidden()) {
                    Object key = chain.getArg(0);
                    if ("mz_pref_fb_key".equals(key) || "mz_pref_fb_video_key".equals(key)) {
                        return 0;
                    }
                }
                return chain.proceed();
            }, String.class);
        } catch (Throwable error) {
            log.accept("Cannot hook o6.getValueIndex for beauty force-off", error);
        }
    }

    private float effectiveShutterScale() {
        return shutterScaleEnabled ? (shutterScalePercent / 100f) : 1.0f;
    }

    private void hookShutterScale(ClassLoader loader, SignalHooks.Installer installer) {
        String shutterLayoutName = "com.meizu.media.camera.views.ShutterLayout";
        try {
            Class<?> shutterLayoutClass = loader.loadClass(shutterLayoutName);

            installer.hook(shutterLayoutName, "onMeasure", chain -> {
                Object result = chain.proceed();
                View shutter = (View) chain.getThisObject();
                registerShutterLayout(shutter);
                return result;
            }, int.class, int.class);

            installer.hook("android.view.View", "setScaleX", chain -> {
                Object self = chain.getThisObject();
                if (shutterLayoutClass.isInstance(self) && !Boolean.TRUE.equals(applyingShutterScale.get())) {
                    View shutter = (View) self;
                    float nativeScale = (Float) chain.getArg(0);
                    float[] scales = shutterNativeScales.computeIfAbsent(shutter, k -> new float[]{1f, 1f});
                    scales[0] = nativeScale;
                    float target = nativeScale * effectiveShutterScale();
                    return chain.proceed(new Object[]{target});
                }
                return chain.proceed();
            }, float.class);

            installer.hook("android.view.View", "setScaleY", chain -> {
                Object self = chain.getThisObject();
                if (shutterLayoutClass.isInstance(self) && !Boolean.TRUE.equals(applyingShutterScale.get())) {
                    View shutter = (View) self;
                    float nativeScale = (Float) chain.getArg(0);
                    float[] scales = shutterNativeScales.computeIfAbsent(shutter, k -> new float[]{1f, 1f});
                    scales[1] = nativeScale;
                    float target = nativeScale * effectiveShutterScale();
                    return chain.proceed(new Object[]{target});
                }
                return chain.proceed();
            }, float.class);
        } catch (Throwable error) {
            log.accept("Cannot hook ShutterLayout scale", error);
        }
    }

    private void registerShutterLayout(View shutter) {
        if (shutter == null) return;
        boolean newlyRegistered = !shutterNativeScales.containsKey(shutter);
        float[] scales = shutterNativeScales.computeIfAbsent(shutter, k -> new float[]{1f, 1f});
        if (newlyRegistered || effectiveShutterScale() != 1.0f) {
            ViewParent parent = shutter.getParent();
            for (int depth = 0; depth < 2 && parent instanceof ViewGroup; depth++) {
                ViewGroup vg = (ViewGroup) parent;
                vg.setClipChildren(false);
                vg.setClipToPadding(false);
                parent = vg.getParent();
            }
        }
        applyShutterScale(shutter, scales);
    }

    private void applyShutterScale(View shutter, float[] nativeScales) {
        float factor = effectiveShutterScale();
        float sx = nativeScales[0] * factor;
        float sy = nativeScales[1] * factor;
        if (Math.abs(shutter.getScaleX() - sx) < 0.001f && Math.abs(shutter.getScaleY() - sy) < 0.001f) {
            return;
        }
        applyingShutterScale.set(Boolean.TRUE);
        try {
            shutter.setScaleX(sx);
            shutter.setScaleY(sy);
        } finally {
            applyingShutterScale.remove();
        }
    }

    private void refreshShutterScales() {
        for (Map.Entry<View, float[]> entry : new ArrayList<>(shutterNativeScales.entrySet())) {
            View shutter = entry.getKey();
            if (shutter != null) {
                registerShutterLayout(shutter);
            }
        }
    }

    private boolean isNormalPhotoMode() {
        if (mCameraModeIsType == null || enumModeAuto == null) return true;
        try {
            return Boolean.TRUE.equals(mCameraModeIsType.invoke(null, enumModeAuto));
        } catch (Throwable ignored) {
            return true;
        }
    }

    private boolean isBeautyMovedToMenu() {
        return beautyButtonMode == ModuleSettings.CAMERA_BEAUTY_BUTTON_MENU;
    }

    private boolean isBeautyForceHidden() {
        return beautyButtonMode == ModuleSettings.CAMERA_BEAUTY_BUTTON_HIDE;
    }

    private void forceDisableBeautyNow() {
        Object commonUi = commonUiRef.get();
        if (commonUi == null) return;
        try {
            Object settingItemUi = invokeNoArg(commonUi, "getMSettingItemUI");
            if (settingItemUi != null) {
                invoke(settingItemUi, "setValueIndex",
                        new Class<?>[]{String.class, int.class, boolean.class}, "mz_pref_fb_key", 0, true);
                invoke(settingItemUi, "setValueIndex",
                        new Class<?>[]{String.class, int.class, boolean.class}, "mz_pref_fb_video_key", 0, true);
            }
            invokeNoArg(commonUi, "changeFBImgIndex");
            invokeNoArg(commonUi, "changeFBVideoImgIndex");
            Object controller = invokeNoArg(commonUi, "getMController");
            if (controller != null) {
                invoke(controller, "handleFbEffectState",
                        new Class<?>[]{int.class, boolean[].class}, 0, new boolean[]{false});
            }
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // Top Smartbar suppression & clean relayout
    // =========================================================================

    private int roleOfTopChild(View view) {
        if (view == null) return ROLE_NONE;
        int id = view.getId();
        if (id == View.NO_ID) return ROLE_NONE;
        if (id == idFlashlightControl && idFlashlightControl != 0) return ROLE_FLASH;
        if ((id == idHdrControlLayout && idHdrControlLayout != 0)
                || (id == idHdrControl && idHdrControl != 0)) return ROLE_HDR;
        if ((id == idLivePhotoLayout && idLivePhotoLayout != 0)
                || (id == idSnapshotLivePhotoLayout && idSnapshotLivePhotoLayout != 0)) return ROLE_LIVE_PHOTO;
        if ((id == idFbControl && idFbControl != 0)
                || (id == idFbVideoControl && idFbVideoControl != 0)) return ROLE_BEAUTY;
        if (id == idFilterControl && idFilterControl != 0) return ROLE_FILTER;
        if (id == idMenuControl && idMenuControl != 0) return ROLE_MENU;
        return ROLE_NONE;
    }

    private int leftTargetRole() {
        switch (cornerLeft) {
            case ModuleSettings.CAMERA_CORNER_LEFT_FLASH: return ROLE_FLASH;
            case ModuleSettings.CAMERA_CORNER_LEFT_HDR: return ROLE_HDR;
            case ModuleSettings.CAMERA_CORNER_LEFT_LIVE_PHOTO: return ROLE_LIVE_PHOTO;
            case ModuleSettings.CAMERA_CORNER_LEFT_BEAUTY:
                return isBeautyForceHidden() ? ROLE_NONE : ROLE_BEAUTY;
            default: return ROLE_NONE;
        }
    }

    private int rightTargetRole() {
        switch (cornerRight) {
            case ModuleSettings.CAMERA_CORNER_RIGHT_FILTER: return ROLE_FILTER;
            case ModuleSettings.CAMERA_CORNER_RIGHT_MENU: return ROLE_MENU;
            default: return ROLE_NONE;
        }
    }

    private boolean isRoleHostedInCorner(int role) {
        return role != ROLE_NONE && (role == leftTargetRole() || role == rightTargetRole());
    }

    private boolean isCornerHostedTopChild(View child) {
        return isRoleHostedInCorner(roleOfTopChild(child));
    }

    private boolean shouldHideTopChild(View child) {
        if (!isNormalPhotoMode()) return false;
        int role = roleOfTopChild(child);
        if (role == ROLE_NONE) return false;
        if (isRoleHostedInCorner(role)) return true;
        return (isBeautyMovedToMenu() || isBeautyForceHidden()) && role == ROLE_BEAUTY;
    }

    @SuppressWarnings("unchecked")
    private void relayoutSmartbarIfNeeded(ViewGroup smartbar, int l, int t, int r, int b) {
        int childCount = smartbar.getChildCount();
        boolean anyHidden = false;
        List<View> visibleKept = new ArrayList<>();
        for (int i = 0; i < childCount; i++) {
            View child = smartbar.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            if (shouldHideTopChild(child)) {
                anyHidden = true;
            } else {
                visibleKept.add(child);
            }
        }
        if (!anyHidden) {
            if (topCapsuleStates.remove(smartbar) != null) {
                smartbar.invalidate();
            }
            return;
        }

        float density = smartbar.getResources().getDisplayMetrics().density;
        float curveMargin = 0f;
        int itemWidth = 0;
        int totalHeight = b - t;
        try {
            if (fSmartbarCurveMargin != null) curveMargin = fSmartbarCurveMargin.getFloat(null);
            if (fSmartbarItemWidth != null) itemWidth = fSmartbarItemWidth.getInt(smartbar);
        } catch (Throwable ignored) {
        }
        if (itemWidth <= 0) {
            itemWidth = Math.round(68f * density);
        }
        int effectiveWidth = (int) ((r - l) + curveMargin * 2f);

        // Move suppressed visible children offscreen while preserving measured size so Lottie/ImageView keep updating
        for (int i = 0; i < childCount; i++) {
            View child = smartbar.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && shouldHideTopChild(child)) {
                child.clearAnimation();
                int cw = child.getWidth() > 0 ? child.getWidth() : itemWidth;
                int ch = child.getHeight() > 0 ? child.getHeight() : totalHeight;
                child.layout(-10000, 0, -10000 + cw, ch);
            }
        }

        int keptCount = visibleKept.size();
        if (keptCount == 0) {
            topCapsuleStates.remove(smartbar);
            return;
        }

        ArrayList<Integer> posList = null;
        try {
            if (fSmartbarPosList != null) {
                Object obj = fSmartbarPosList.get(smartbar);
                if (obj instanceof ArrayList) posList = (ArrayList<Integer>) obj;
            }
        } catch (Throwable ignored) {
        }

        View menuView = null;
        if (keptCount == 3 || keptCount == 4) {
            for (View v : visibleKept) {
                if (v.getId() == idMenuControl && idMenuControl != 0) {
                    menuView = v;
                    break;
                }
            }
        }

        if (menuView != null) {
            List<View> leftViews = new ArrayList<>(keptCount - 1);
            for (View v : visibleKept) {
                if (v != menuView) leftViews.add(v);
            }

            // Pin menu button to the far right at its native slot
            menuView.clearAnimation();
            int menuLeft = (int) ((effectiveWidth - curveMargin) - itemWidth);
            menuView.layout(menuLeft, 0, menuLeft + itemWidth, totalHeight);
            updateSmartbarPos(smartbar, posList, menuView, menuLeft);

            // Pack remaining 2-3 buttons on the left inside a translucent gray pill capsule
            smartbar.setClipChildren(false);
            smartbar.setClipToPadding(false);
            ViewParent smartbarParent = smartbar.getParent();
            if (smartbarParent instanceof ViewGroup) {
                ((ViewGroup) smartbarParent).setClipChildren(false);
                ((ViewGroup) smartbarParent).setClipToPadding(false);
            }
            float capsuleLeft = 10f * density - l;
            float padH = 2f * density;
            float slotW = 42f * density;
            float capsuleH = 38f * density;
            float centerY = totalHeight / 2f;
            float capsuleW = padH * 2f + slotW * leftViews.size();

            float[] slotCenters = new float[leftViews.size()];
            for (int i = 0; i < leftViews.size(); i++) {
                View v = leftViews.get(i);
                v.clearAnimation();
                float slotCenterX = capsuleLeft + padH + slotW * (i + 0.5f);
                slotCenters[i] = slotCenterX;
                float visualCenterOffset = computeVisualCenterX(v, itemWidth);
                int childLeft = Math.round(slotCenterX - visualCenterOffset);
                v.layout(childLeft, 0, childLeft + itemWidth, totalHeight);
                updateSmartbarPos(smartbar, posList, v, childLeft);
            }

            TopCapsuleState state = topCapsuleStates.get(smartbar);
            if (state == null) {
                state = new TopCapsuleState();
                topCapsuleStates.put(smartbar, state);
            }
            state.rect.set(capsuleLeft, centerY - capsuleH / 2f, capsuleLeft + capsuleW, centerY + capsuleH / 2f);
            state.leftViews.clear();
            state.leftViews.addAll(leftViews);
            state.slotCenters = slotCenters;
            smartbar.invalidate();
            return;
        }

        topCapsuleStates.remove(smartbar);
        for (int idx = 0; idx < keptCount; idx++) {
            View child = visibleKept.get(idx);
            child.clearAnimation();
            int left;
            if (keptCount == 1) {
                int childIndex = smartbar.indexOfChild(child);
                int id = child.getId();
                if (childIndex == childCount - 1) {
                    left = (int) ((effectiveWidth - curveMargin) - itemWidth);
                } else if (id == idFlashlightControl && idFlashlightControl != 0) {
                    left = (int) (-curveMargin);
                } else {
                    left = (effectiveWidth - itemWidth) / 2;
                }
            } else {
                int base = (int) ((itemWidth * idx) - curveMargin);
                if (idx >= 1) {
                    left = base + (((effectiveWidth - (itemWidth * keptCount)) * idx) / (keptCount - 1));
                } else {
                    left = base;
                }
            }
            child.layout(left, 0, left + itemWidth, totalHeight);
            updateSmartbarPos(smartbar, posList, child, left);
        }
    }

    private void updateSmartbarPos(ViewGroup smartbar, ArrayList<Integer> posList, View child, int left) {
        if (posList == null) return;
        int childIndex = smartbar.indexOfChild(child);
        if (childIndex >= 0 && childIndex < posList.size()) {
            posList.set(childIndex, left);
        }
    }

    private float hdrOnFactor(View view) {
        float progress = -1f;
        if (mLottieGetProgress != null) {
            try {
                Object p = mLottieGetProgress.invoke(view);
                if (p instanceof Float) progress = (Float) p;
            } catch (Throwable ignored) {
            }
        }
        if (progress < 0f) {
            return view.isSelected() ? 1.0f : 0.0f;
        }
        // hdr_lottie_anim.json: 0.0 & 1.0 = OFF (slash), 0.5 = ON (HDR A)
        return Math.max(0f, 1.0f - Math.abs(progress - 0.5f) * 2.0f);
    }

    private float hdrLandscapeScale(float degree) {
        float sinAbs = Math.abs((float) Math.sin(Math.toRadians(degree)));
        return 1.0f - HDR_LANDSCAPE_SHRINK * sinAbs;
    }

    private boolean drawCalibratedHdrLottie(ImageView view, Canvas canvas) {
        if (canvas == null) return false;
        Drawable drawable = view.getDrawable();
        if (drawable == null) return true;
        Rect bounds = drawable.getBounds();
        int dw = bounds.right - bounds.left;
        int dh = bounds.bottom - bounds.top;
        try {
            if (fRotateLottieIntrinsicWidth != null) {
                fRotateLottieIntrinsicWidth.setInt(view, dw);
            }
        } catch (Throwable ignored) {
        }
        if (dw <= 0 || dh <= 0) return true;

        // Ensure square bounds & zero marginStart so the calibrated visual center aligns with the slot
        // and 90°/270° rotated graphics are never clipped by wrap_content height.
        ViewGroup.LayoutParams rawLp = view.getLayoutParams();
        if (rawLp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) rawLp;
            if (mlp.width > 0 && (mlp.height != mlp.width || mlp.getMarginStart() != 0 || mlp.leftMargin != 0)) {
                view.post(() -> {
                    ViewGroup.LayoutParams lpNow = view.getLayoutParams();
                    if (lpNow instanceof ViewGroup.MarginLayoutParams) {
                        ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lpNow;
                        if (m.width > 0 && (m.height != m.width || m.getMarginStart() != 0 || m.leftMargin != 0)) {
                            m.height = m.width;
                            m.setMarginStart(0);
                            m.leftMargin = 0;
                            view.setLayoutParams(m);
                        }
                    }
                    ViewParent p = view.getParent();
                    if (p instanceof ViewGroup) {
                        ((ViewGroup) p).setClipChildren(false);
                        ((ViewGroup) p).setClipToPadding(false);
                    }
                });
            }
        }

        int currentDeg;
        try {
            currentDeg = fRotateLottieCurrentDegree.getInt(view);
            int targetDeg = fRotateLottieTargetDegree.getInt(view);
            if (currentDeg != targetDeg) {
                long now = AnimationUtils.currentAnimationTimeMillis();
                long endTime = fRotateLottieEndTime != null ? fRotateLottieEndTime.getLong(view) : 0L;
                if (now < endTime && fRotateLottieStartTime != null && fRotateLottieStartDegree != null
                        && fRotateLottieSpeed != null && fRotateLottieClockwise != null) {
                    int delta = (int) (now - fRotateLottieStartTime.getLong(view));
                    int startDeg = fRotateLottieStartDegree.getInt(view);
                    int speed = fRotateLottieSpeed.getInt(view);
                    if (!fRotateLottieClockwise.getBoolean(view)) {
                        delta = -delta;
                    }
                    int deg = startDeg + ((speed * delta) / 1000);
                    currentDeg = deg >= 0 ? deg % 360 : (deg % 360) + 360;
                    fRotateLottieCurrentDegree.setInt(view, currentDeg);
                    view.invalidate();
                } else {
                    currentDeg = targetDeg;
                    fRotateLottieCurrentDegree.setInt(view, currentDeg);
                }
            }
        } catch (Throwable error) {
            return false;
        }

        int paddingLeft = view.getPaddingLeft();
        int paddingTop = view.getPaddingTop();
        int width = view.getWidth() - paddingLeft - view.getPaddingRight();
        int height = view.getHeight() - paddingTop - view.getPaddingBottom();
        if (width <= 0 || height <= 0) return true;

        float baseScale = 1.0f;
        if (view.getScaleType() == ImageView.ScaleType.FIT_CENTER && (width < dw || height < dh)) {
            baseScale = Math.min((float) width / dw, (float) height / dh);
        }
        float finalScale = baseScale * hdrLandscapeScale(currentDeg);

        float onFactor = hdrOnFactor(view);
        float normOffX = HDR_OFF_NORM_OFFSET_X + (HDR_ON_NORM_OFFSET_X - HDR_OFF_NORM_OFFSET_X) * onFactor;
        float normOffY = HDR_OFF_NORM_OFFSET_Y + (HDR_ON_NORM_OFFSET_Y - HDR_OFF_NORM_OFFSET_Y) * onFactor;

        int saveCount = canvas.save();
        canvas.translate(paddingLeft + width / 2.0f, paddingTop + height / 2.0f);
        canvas.scale(finalScale, finalScale);
        canvas.rotate(-currentDeg);
        canvas.translate(-(bounds.left + dw / 2.0f + normOffX * dw),
                -(bounds.top + dh / 2.0f + normOffY * dh));
        try {
            drawable.draw(canvas);
        } catch (Exception ignored) {
        }
        canvas.restoreToCount(saveCount);
        return true;
    }

    private float computeVisualCenterX(View child, int fallbackWidth) {
        if (child instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) child;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View inner = vg.getChildAt(i);
                if (inner.getVisibility() == View.VISIBLE && inner.getWidth() > 0) {
                    return (inner.getLeft() + inner.getRight()) / 2f;
                }
            }
        }
        int w = child.getWidth() > 0 ? child.getWidth() : fallbackWidth;
        return w / 2f;
    }

    private Boolean dispatchCapsuleTouch(ViewGroup smartbar, TopCapsuleState state, MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            state.activeTouchTarget = null;
            float x = ev.getX();
            float y = ev.getY();
            float slop = 14f * smartbar.getResources().getDisplayMetrics().density;
            if (x >= state.rect.left - slop && x <= state.rect.right + slop
                    && y >= state.rect.top - slop && y <= state.rect.bottom + slop) {
                View nearest = null;
                float bestDist = Float.MAX_VALUE;
                for (int i = 0; i < state.leftViews.size(); i++) {
                    View v = state.leftViews.get(i);
                    if (v.getVisibility() != View.VISIBLE) continue;
                    float dist = Math.abs(x - state.slotCenters[i]);
                    if (dist < bestDist) {
                        bestDist = dist;
                        nearest = v;
                    }
                }
                state.activeTouchTarget = nearest;
            }
        }
        View target = state.activeTouchTarget;
        if (target == null) return null;

        MotionEvent copy = MotionEvent.obtain(ev);
        copy.offsetLocation(smartbar.getScrollX() - target.getLeft(),
                smartbar.getScrollY() - target.getTop());
        boolean handled = target.dispatchTouchEvent(copy);
        copy.recycle();

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            state.activeTouchTarget = null;
        }
        return handled;
    }

    private static final class TopCapsuleState {
        final RectF rect = new RectF();
        final List<View> leftViews = new ArrayList<>();
        float[] slotCenters = new float[0];
        View activeTouchTarget;
    }

    private View findActiveTopViewForRole(int role) {
        if (role == ROLE_NONE) return null;
        ViewGroup smartbar = smartbarRef.get();
        if (smartbar == null) {
            Object commonUi = commonUiRef.get();
            if (commonUi != null) {
                Object sb = invokeNoArg(commonUi, "getMSmartbar");
                if (sb instanceof ViewGroup) {
                    smartbar = (ViewGroup) sb;
                    smartbarRef = new WeakReference<>(smartbar);
                }
            }
        }
        if (smartbar == null) return null;
        int count = smartbar.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = smartbar.getChildAt(i);
            if (roleOfTopChild(child) == role && child.getVisibility() == View.VISIBLE) {
                return child;
            }
        }
        return null;
    }

    private ImageView resolveIconImageView(View topView) {
        if (topView == null) return null;
        if (topView instanceof ImageView) return (ImageView) topView;
        int id = topView.getId();
        if (id == idHdrControlLayout && idHdrLottie != 0) {
            View v = topView.findViewById(idHdrLottie);
            if (v instanceof ImageView) return (ImageView) v;
        }
        if (id == idLivePhotoLayout && idLivePhotoLottie != 0) {
            View v = topView.findViewById(idLivePhotoLottie);
            if (v instanceof ImageView) return (ImageView) v;
        }
        if (id == idSnapshotLivePhotoLayout && idSnapshotLivePhotoLottie != 0) {
            View v = topView.findViewById(idSnapshotLivePhotoLottie);
            if (v instanceof ImageView) return (ImageView) v;
        }
        if (topView instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) topView;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c instanceof ImageView) return (ImageView) c;
            }
        }
        return null;
    }

    // =========================================================================
    // Corner shortcut overlay attached to mz_zoom_indicator_layout
    // =========================================================================

    private void ensureOverlayAttached(View anchor) {
        if (anchor == null || idZoomIndicatorLayout == 0) return;
        CornerOverlayController existing = overlayRef.get();
        if (existing != null && existing.isAttached()) return;

        View root = anchor.getRootView();
        if (root == null) return;
        View zoomLayout = root.findViewById(idZoomIndicatorLayout);
        if (!(zoomLayout instanceof FrameLayout)) return;
        attachOverlayToZoomLayout((FrameLayout) zoomLayout);
    }

    private void attachOverlayToZoomLayout(FrameLayout zoomLayout) {
        if (zoomLayout == null) return;
        CornerOverlayController existing = overlayRef.get();
        if (existing != null && existing.zoomContainer == zoomLayout && existing.isAttached()) return;
        CornerOverlayController controller = new CornerOverlayController(zoomLayout);
        overlayRef = new WeakReference<>(controller);
    }

    private void syncOverlayNow() {
        CornerOverlayController controller = overlayRef.get();
        if (controller != null) controller.sync();
    }

    private void invalidateCornerButtons() {
        CornerOverlayController controller = overlayRef.get();
        if (controller != null) {
            controller.invalidateIcons();
            controller.sync();
        }
    }

    private void refreshAllUi() {
        if (isBeautyForceHidden()) {
            forceDisableBeautyNow();
        }
        refreshShutterScales();
        ViewGroup smartbar = smartbarRef.get();
        if (smartbar != null) {
            smartbar.requestLayout();
            smartbar.invalidate();
            ensureOverlayAttached(smartbar);
        }
        syncOverlayNow();
        Object settingUi = settingUiRef.get();
        if (settingUi != null) {
            applyWatermarkSectionVisibility(settingUi);
            if (Boolean.TRUE.equals(invokeNoArg(settingUi, "isShowing"))) {
                invokeNoArg(settingUi, "initShowSettingItem");
            }
        }
    }

    private final class CornerOverlayController {
        private final FrameLayout zoomContainer;
        private final View zoomClickList;
        private final View zoomCircleBoard;
        private final View makeupControlView;
        private final View frontFovView;
        private final View satMacroView;
        private final View satEdofView;
        private final View asdView;
        private final CornerShortcutButton leftButton;
        private final CornerShortcutButton rightButton;
        private int lastKnownZoomTop = -1;
        private int lastKnownZoomHeight = -1;
        private final int buttonSizePx;
        private final int horizontalMarginPx;
        private final int stackGapPx;
        private boolean preDrawRegistered;
        private final ViewTreeObserver.OnPreDrawListener preDrawListener = () -> {
            if (!activityPaused) {
                sync();
            }
            return true;
        };

        CornerOverlayController(FrameLayout container) {
            this.zoomContainer = container;
            Context ctx = container.getContext();
            Resources res = ctx.getResources();
            float density = res.getDisplayMetrics().density;

            int size = idDimenZoomClickWidth != 0
                    ? res.getDimensionPixelSize(idDimenZoomClickWidth)
                    : Math.round(48f * density);
            int pad = idDimenItemViewPadding != 0
                    ? res.getDimensionPixelSize(idDimenItemViewPadding)
                    : Math.round(4.36f * density);
            this.buttonSizePx = size;
            this.horizontalMarginPx = Math.round(12f * density);
            this.stackGapPx = Math.round(6f * density);

            this.zoomClickList = idOutZoomClickList != 0 ? container.findViewById(idOutZoomClickList) : null;
            this.zoomCircleBoard = idZoomCircleBoardView != 0 ? container.findViewById(idZoomCircleBoardView) : null;
            View root = container.getRootView();
            this.makeupControlView = (root != null && idMakeupControlView != 0)
                    ? root.findViewById(idMakeupControlView) : null;
            this.frontFovView = idFrontFovImageView != 0 ? container.findViewById(idFrontFovImageView) : null;
            this.satMacroView = idSatMacroImageView != 0 ? container.findViewById(idSatMacroImageView) : null;
            this.satEdofView = idSatEdofImageView != 0 ? container.findViewById(idSatEdofImageView) : null;
            this.asdView = idAsdImageView != 0 ? container.findViewById(idAsdImageView) : null;

            this.leftButton = new CornerShortcutButton(ctx, pad, true);
            this.rightButton = new CornerShortcutButton(ctx, pad, false);

            FrameLayout.LayoutParams leftLp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
            leftLp.setMarginStart(horizontalMarginPx);
            leftButton.setLayoutParams(leftLp);
            leftButton.setVisibility(View.GONE);

            FrameLayout.LayoutParams rightLp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
            rightLp.setMarginEnd(horizontalMarginPx);
            rightButton.setLayoutParams(rightLp);
            rightButton.setVisibility(View.GONE);

            container.addView(leftButton);
            container.addView(rightButton);

            if (this.zoomClickList != null) {
                this.zoomClickList.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                    if (!activityPaused) sync();
                });
            }
            updatePreDrawRegistration();
            container.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {
                    updatePreDrawRegistration();
                    if (!activityPaused) sync();
                }
                @Override public void onViewDetachedFromWindow(View v) {
                    unregisterPreDraw();
                }
            });
            if (!activityPaused) sync();
        }

        private boolean needsPreDrawSync() {
            return !activityPaused
                    && zoomContainer.isAttachedToWindow()
                    && (cornerLeft != ModuleSettings.CAMERA_CORNER_LEFT_NONE
                    || cornerRight != ModuleSettings.CAMERA_CORNER_RIGHT_NONE);
        }

        private void updatePreDrawRegistration() {
            if (needsPreDrawSync()) {
                if (!preDrawRegistered) {
                    ViewTreeObserver vto = zoomContainer.getViewTreeObserver();
                    if (vto.isAlive()) {
                        vto.addOnPreDrawListener(preDrawListener);
                        preDrawRegistered = true;
                    }
                }
            } else {
                unregisterPreDraw();
            }
        }

        private void unregisterPreDraw() {
            if (!preDrawRegistered) return;
            ViewTreeObserver vto = zoomContainer.getViewTreeObserver();
            if (vto.isAlive()) {
                vto.removeOnPreDrawListener(preDrawListener);
            }
            preDrawRegistered = false;
        }

        void setPaused(boolean paused) {
            if (paused) {
                unregisterPreDraw();
            } else {
                updatePreDrawRegistration();
                sync();
                invalidateIcons();
            }
        }

        boolean isAttached() {
            return leftButton.getParent() == zoomContainer && rightButton.getParent() == zoomContainer;
        }

        void invalidateIcons() {
            leftButton.invalidateIcon();
            rightButton.invalidateIcon();
        }

        void invalidateIconForTopView(View topView) {
            if (leftButton.isBoundTo(topView)) {
                leftButton.invalidateIcon();
            }
            if (rightButton.isBoundTo(topView)) {
                rightButton.invalidateIcon();
            }
        }

        void sync() {
            if (!isAttached()) return;
            updatePreDrawRegistration();
            if (activityPaused) return;

            int leftRole = leftTargetRole();
            int rightRole = rightTargetRole();

            if (zoomClickList != null && zoomClickList.getHeight() > 0 && zoomClickList.getTop() > 0) {
                lastKnownZoomTop = zoomClickList.getTop();
                lastKnownZoomHeight = zoomClickList.getHeight();
            }

            boolean regularState = isRegularViewfinderState();
            int anchorTop = lastKnownZoomTop >= 0
                    ? lastKnownZoomTop + Math.max(0, (lastKnownZoomHeight - buttonSizePx) / 2)
                    : -1;

            syncOne(leftButton, leftRole, regularState, anchorTop);
            syncOne(rightButton, rightRole, regularState, anchorTop);
            repositionNativeCornerAutoButtons(anchorTop);
        }

        private boolean isRegularViewfinderState() {
            if (!isNormalPhotoMode()) {
                return false;
            }
            if (zoomContainer.getVisibility() != View.VISIBLE || zoomContainer.getAlpha() < 0.05f) {
                return false;
            }
            if (zoomCircleBoard != null && zoomCircleBoard.getVisibility() == View.VISIBLE) {
                return false;
            }
            if (makeupControlView != null && makeupControlView.getVisibility() == View.VISIBLE) {
                return false;
            }
            Object commonUi = commonUiRef.get();
            if (commonUi != null) {
                if (Boolean.TRUE.equals(invokeNoArg(commonUi, "isFilterShowing"))) return false;
                if (Boolean.TRUE.equals(invokeNoArg(commonUi, "isItemShowing"))) return false;
                if (Boolean.TRUE.equals(invokeNoArg(commonUi, "isModeControllerShow"))) return false;
                Object settingUi = invokeNoArg(commonUi, "getMSettingUI");
                if (settingUi != null && Boolean.TRUE.equals(invokeNoArg(settingUi, "isShowing"))) {
                    return false;
                }
            }
            ViewGroup smartbar = smartbarRef.get();
            if (smartbar == null || smartbar.getVisibility() != View.VISIBLE || smartbar.getAlpha() < 0.05f) {
                return false;
            }
            // Primary signal: zoom bar (0.6x / 1x / 2x / 3x / 10x) is visibly shown
            if (zoomClickList != null
                    && zoomClickList.getVisibility() == View.VISIBLE
                    && zoomClickList.isShown()
                    && zoomClickList.getAlpha() > 0.05f
                    && zoomClickList.getHeight() > 0) {
                return true;
            }
            // Fallback for front camera or single-lens modes that hide zoom bar even in regular viewfinder
            if (lastKnownZoomTop > 0 && commonUi != null) {
                boolean isFront = Boolean.TRUE.equals(invokeNoArg(commonUi, "getMIsFrontCamera"));
                boolean isRecording = Boolean.TRUE.equals(invokeNoArg(commonUi, "getMIsVideoRecording"));
                if (isFront && !isRecording) {
                    return true;
                }
            }
            return false;
        }

        private void syncOne(CornerShortcutButton btn, int role, boolean regularState, int anchorTop) {
            View sourceTop = (regularState && role != ROLE_NONE && anchorTop >= 0)
                    ? findActiveTopViewForRole(role)
                    : null;
            boolean show = sourceTop != null;
            btn.bindTarget(role, sourceTop);
            if (!show) {
                if (btn.getVisibility() != View.GONE) {
                    btn.setVisibility(View.GONE);
                }
                return;
            }
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) btn.getLayoutParams();
            if (lp.topMargin != anchorTop) {
                lp.topMargin = anchorTop;
                btn.setLayoutParams(lp);
            }
            float targetAlpha = sourceTop.getAlpha();
            if (Math.abs(btn.getAlpha() - targetAlpha) > 0.01f) {
                btn.setAlpha(targetAlpha);
            }
            if (btn.getVisibility() != View.VISIBLE) {
                btn.setVisibility(View.VISIBLE);
            }
            btn.invalidateIconIfChanged();
        }

        private void repositionNativeCornerAutoButtons(int anchorTop) {
            int containerW = zoomContainer.getWidth();
            boolean leftShown = leftButton.getVisibility() == View.VISIBLE && anchorTop >= 0;
            boolean rightShown = rightButton.getVisibility() == View.VISIBLE && anchorTop >= 0;
            float leftCenterX = horizontalMarginPx + buttonSizePx / 2f;
            float rightCenterX = containerW - horizontalMarginPx - buttonSizePx / 2f;

            View[] natives = {satMacroView, satEdofView, frontFovView, asdView};
            int leftStackBottom = anchorTop - stackGapPx;
            int rightStackBottom = anchorTop - stackGapPx;

            for (View nativeView : natives) {
                if (nativeView == null) continue;
                boolean visible = nativeView.getVisibility() == View.VISIBLE
                        && nativeView.getWidth() > 0 && nativeView.getHeight() > 0
                        && containerW > 0;
                if (!visible) {
                    resetNativeTranslation(nativeView);
                    continue;
                }
                float nativeCenterX = (nativeView.getLeft() + nativeView.getRight()) / 2f;
                boolean onLeft = nativeCenterX < containerW / 2f;
                boolean overlapY = nativeView.getBottom() > anchorTop - stackGapPx
                        && nativeView.getTop() < anchorTop + buttonSizePx;

                if (onLeft && leftShown && overlapY) {
                    float ty = leftStackBottom - nativeView.getBottom();
                    float tx = leftCenterX - nativeCenterX;
                    applyNativeTranslation(nativeView, tx, ty);
                    leftStackBottom -= nativeView.getHeight() + stackGapPx;
                } else if (!onLeft && rightShown && overlapY) {
                    float ty = rightStackBottom - nativeView.getBottom();
                    float tx = rightCenterX - nativeCenterX;
                    applyNativeTranslation(nativeView, tx, ty);
                    rightStackBottom -= nativeView.getHeight() + stackGapPx;
                } else {
                    resetNativeTranslation(nativeView);
                }
            }
        }

        private void applyNativeTranslation(View view, float tx, float ty) {
            if (Math.abs(view.getTranslationX() - tx) > 0.5f) view.setTranslationX(tx);
            if (Math.abs(view.getTranslationY() - ty) > 0.5f) view.setTranslationY(ty);
        }

        private void resetNativeTranslation(View view) {
            if (view.getTranslationX() != 0f) view.setTranslationX(0f);
            if (view.getTranslationY() != 0f) view.setTranslationY(0f);
        }
    }

    private final class CornerShortcutButton extends FrameLayout {
        final boolean isLeft;
        private final MirrorIconView iconView;
        private int role = ROLE_NONE;
        private WeakReference<View> targetTopRef = new WeakReference<>(null);

        CornerShortcutButton(Context context, int paddingPx, boolean isLeft) {
            super(context);
            this.isLeft = isLeft;
            setPadding(paddingPx, paddingPx, paddingPx, paddingPx);
            setClickable(true);
            setFocusable(false);

            FrameLayout circle = new FrameLayout(context);
            Drawable bg = resolveZoomCircleBackground(context);
            circle.setBackground(bg);
            circle.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            this.iconView = new MirrorIconView(context);
            circle.addView(iconView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            addView(circle);

            setOnTouchListener((v, event) -> {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(90).start();
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                }
                return false;
            });

            setOnClickListener(v -> {
                View target = targetTopRef.get();
                if (target != null && role != ROLE_NONE) {
                    handleCornerClick(role, target);
                    post(this::invalidateIcon);
                }
            });
        }

        private Drawable resolveZoomCircleBackground(Context ctx) {
            if (idDrawableCircleItemBg != 0) {
                try {
                    Drawable d = ctx.getDrawable(idDrawableCircleItemBg);
                    if (d != null) return d.mutate();
                } catch (Throwable ignored) {
                }
            }
            GradientDrawable fallback = new GradientDrawable();
            fallback.setShape(GradientDrawable.OVAL);
            fallback.setColor(0x1A000000);
            return fallback;
        }

        void bindTarget(int role, View topView) {
            this.role = role;
            this.targetTopRef = new WeakReference<>(topView);
            this.iconView.setSourceView(resolveIconImageView(topView));
            if (topView != null) {
                CharSequence desc = topView.getContentDescription();
                if (desc != null) setContentDescription(desc);
            }
        }

        boolean isBoundTo(View topView) {
            return topView != null && targetTopRef.get() == topView;
        }

        void invalidateIcon() {
            iconView.invalidate();
        }

        void invalidateIconIfChanged() {
            iconView.invalidateIfSourceVisualChanged();
        }
    }

    private final class MirrorIconView extends View {
        private WeakReference<ImageView> sourceRef = new WeakReference<>(null);
        private WeakReference<Drawable> lastDrawableRef = new WeakReference<>(null);
        private float lastVisualRotation = Float.NaN;
        private int lastVisualDegree = Integer.MIN_VALUE;
        private final Rect savedBounds = new Rect();
        private final float maxIconPx;

        MirrorIconView(Context context) {
            super(context);
            this.maxIconPx = 22f * context.getResources().getDisplayMetrics().density;
        }

        void setSourceView(ImageView source) {
            ImageView prev = sourceRef.get();
            if (prev != source) {
                sourceRef = new WeakReference<>(source);
                lastDrawableRef = new WeakReference<>(null);
                lastVisualRotation = Float.NaN;
                lastVisualDegree = Integer.MIN_VALUE;
                invalidate();
            }
        }

        void invalidateIfSourceVisualChanged() {
            ImageView source = sourceRef.get();
            if (source == null) return;
            Drawable d = source.getDrawable();
            if (d != lastDrawableRef.get()) {
                invalidate();
                return;
            }
            float rot = source.getRotation();
            if (rot != lastVisualRotation) {
                invalidate();
                return;
            }
            if (fRotateLottieCurrentDegree != null
                    && fRotateLottieCurrentDegree.getDeclaringClass().isInstance(source)) {
                try {
                    int deg = fRotateLottieCurrentDegree.getInt(source);
                    if (deg != lastVisualDegree) {
                        invalidate();
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            ImageView source = sourceRef.get();
            if (source == null) return;
            Drawable drawable = source.getDrawable();
            if (drawable == null) return;

            int vw = getWidth();
            int vh = getHeight();
            if (vw <= 0 || vh <= 0) return;

            Rect currentBounds = drawable.getBounds();
            int dw = currentBounds.width();
            int dh = currentBounds.height();
            if (dw <= 0 || dh <= 0) {
                dw = drawable.getIntrinsicWidth();
                dh = drawable.getIntrinsicHeight();
            }
            if (dw <= 0 || dh <= 0) return;

            float maxDim = Math.min(maxIconPx, Math.min(vw, vh) * 0.62f);
            float scale = Math.min(maxDim / dw, maxDim / dh);

            float rotation = source.getRotation();
            int currentLottieDeg = Integer.MIN_VALUE;
            if (fRotateLottieCurrentDegree != null
                    && fRotateLottieCurrentDegree.getDeclaringClass().isInstance(source)) {
                try {
                    currentLottieDeg = fRotateLottieCurrentDegree.getInt(source);
                    rotation = -currentLottieDeg;
                } catch (Throwable ignored) {
                }
            }
            lastDrawableRef = new WeakReference<>(drawable);
            lastVisualRotation = source.getRotation();
            lastVisualDegree = currentLottieDeg;

            boolean isHdrLottie = idHdrLottie != 0 && source.getId() == idHdrLottie;
            float normOffX = 0f;
            float normOffY = 0f;
            if (isHdrLottie) {
                float onFactor = hdrOnFactor(source);
                normOffX = HDR_OFF_NORM_OFFSET_X + (HDR_ON_NORM_OFFSET_X - HDR_OFF_NORM_OFFSET_X) * onFactor;
                normOffY = HDR_OFF_NORM_OFFSET_Y + (HDR_ON_NORM_OFFSET_Y - HDR_OFF_NORM_OFFSET_Y) * onFactor;
                scale *= hdrLandscapeScale(-rotation);
            }

            savedBounds.set(currentBounds);
            boolean needBounds = (currentBounds.width() <= 0 || currentBounds.height() <= 0);
            if (needBounds) {
                drawable.setBounds(0, 0, dw, dh);
            }

            int save = canvas.save();
            canvas.translate(vw / 2f, vh / 2f);
            if (rotation != 0f) {
                canvas.rotate(rotation);
            }
            canvas.scale(scale, scale);
            canvas.translate(-dw / 2f - currentBounds.left - normOffX * dw,
                    -dh / 2f - currentBounds.top - normOffY * dh);
            try {
                drawable.draw(canvas);
            } catch (Throwable ignored) {
            }
            canvas.restoreToCount(save);

            if (needBounds) {
                drawable.setBounds(savedBounds);
            }

            if (!activityPaused && isShown() && drawable instanceof Animatable && ((Animatable) drawable).isRunning()) {
                postInvalidateOnAnimation();
            }
        }
    }

    // =========================================================================
    // Corner click handling (direct toggle / cycle without top submenu bar)
    // =========================================================================

    private void handleCornerClick(int role, View sourceTopView) {
        Object smbClick = smbClickRef.get();
        Object commonUi = commonUiRef.get();
        if (smbClick == null || commonUi == null) {
            sourceTopView.performClick();
            return;
        }
        try {
            if (!canHandleTopBarClick(commonUi)) return;
            switch (role) {
                case ROLE_FLASH:
                    cycleFlash(commonUi, smbClick);
                    break;
                case ROLE_HDR:
                    cycleHdr(commonUi, smbClick);
                    break;
                case ROLE_LIVE_PHOTO:
                    toggleLivePhoto(smbClick, sourceTopView);
                    break;
                case ROLE_BEAUTY: {
                    boolean isVideo = (sourceTopView.getId() == idFbVideoControl && idFbVideoControl != 0);
                    cycleBeauty(commonUi, isVideo, true);
                    break;
                }
                case ROLE_FILTER:
                    invokeNoArg(smbClick, "doFilterClick");
                    break;
                case ROLE_MENU:
                    invokeNoArg(smbClick, "doMenuClick");
                    break;
                default:
                    break;
            }
        } catch (Throwable error) {
            log.accept("Corner click action failed for role " + role, error);
        }
        mainHandler.post(this::invalidateCornerButtons);
    }

    private boolean canHandleTopBarClick(Object commonUi) {
        if (Boolean.TRUE.equals(invokeNoArg(commonUi, "isLoadingViewVisible"))) return false;
        if (Boolean.TRUE.equals(invokeNoArg(commonUi, "isItemAnimating"))) return false;
        Object controller = invokeNoArg(commonUi, "getMController");
        if (controller != null) {
            if (Boolean.TRUE.equals(invokeNoArg(controller, "isImmersionMode"))) return false;
            if (Boolean.TRUE.equals(invokeNoArg(controller, "isSwitchingImmersionMode"))) return false;
        }
        Object stateObj = invokeNoArg(commonUi, "getMCameraState");
        if (stateObj instanceof Integer && ((Integer) stateObj) != 1) {
            return false;
        }
        return true;
    }

    private void cycleFlash(Object commonUi, Object smbClick) throws Throwable {
        if (Boolean.TRUE.equals(invokeNoArg(commonUi, "isModeControllerShow"))
                || Boolean.TRUE.equals(invokeNoArg(commonUi, "getMIsStartDragBurstView"))) {
            return;
        }
        if (Boolean.TRUE.equals(invokeNoArg(commonUi, "isFlashTorchForbid"))) {
            invokeNoArg(smbClick, "doFlashClick");
            return;
        }
        boolean isNotSupportAuto = Boolean.TRUE.equals(
                invokeStaticOrInstance(commonUi, "isModeNotSupportAuto", new Class<?>[]{boolean.class}, false));
        boolean isPortraitRecord = Boolean.TRUE.equals(invokeNoArg(commonUi, "getMIsPortraitRecordOn"));
        Object settingItemUi = invokeNoArg(commonUi, "getMSettingItemUI");
        if (settingItemUi == null) return;

        int curIndex = (Integer) invoke(settingItemUi, "x", new Class<?>[]{boolean.class}, isNotSupportAuto);
        if (!Boolean.TRUE.equals(invokeNoArg(commonUi, "getIsFlashSupported"))) {
            Object hint = getEnumConstant(clsCommonUiHint, "FLASH_3X_UNSUPPORTED");
            if (hint != null) invoke(commonUi, "showHint", new Class<?>[]{clsCommonUiHint, long.class}, hint, 3000L);
            return;
        }

        int count;
        if (isNotSupportAuto || isPortraitRecord) {
            count = 2;
        } else {
            String key = "pref_camera_flashmode_key";
            boolean flagE0 = getStaticBool(clsDeviceHelper, "f11657e0", false);
            boolean flagU = getFieldBool(settingItemUi, "f11145u", false);
            if (flagE0 && flagU) key = "pref_camera_flashmode_key_v1";
            CharSequence[] labels = (CharSequence[]) invoke(settingItemUi, "getLabels", new Class<?>[]{String.class}, key);
            count = (labels != null && labels.length > 0) ? labels.length : 4;
        }
        int nextIndex = (curIndex + 1) % count;

        invoke(smbClick, "handleFlashSelect",
                new Class<?>[]{int.class, boolean.class, boolean.class},
                nextIndex, isNotSupportAuto, false);
        invoke(commonUi, "handleAutoFlashDetection", new Class<?>[]{boolean.class}, false);
    }

    private void cycleHdr(Object commonUi, Object smbClick) throws Throwable {
        if (isQuickRecordingOrBurst(commonUi)) return;
        boolean threeStateHdr = getStaticBool(clsDeviceHelper, "H", false);
        if (!threeStateHdr) {
            invokeNoArg(smbClick, "doHDRClick");
            return;
        }
        Object settingItemUi = invokeNoArg(commonUi, "getMSettingItemUI");
        if (settingItemUi == null) return;
        int cur = (Integer) invoke(settingItemUi, "getValueIndex", new Class<?>[]{String.class}, "mz_pref_hdr_key");
        int next = (cur + 1) % 3;
        invoke(smbClick, "handleHdrSelect", new Class<?>[]{int.class}, next);
    }

    private void toggleLivePhoto(Object smbClick, View sourceTopView) throws Throwable {
        if (sourceTopView.getId() == idSnapshotLivePhotoLayout && idSnapshotLivePhotoLayout != 0) {
            invokeNoArg(smbClick, "doSnapshotLivePhotoClick");
        } else {
            invokeNoArg(smbClick, "doLivePhotoClick");
        }
    }

    private int cycleBeauty(Object commonUi, boolean isVideo, boolean showCommonUiHint) throws Throwable {
        if (!isVideo && Boolean.TRUE.equals(invokeNoArg(commonUi, "getMSMBFBButtonBlock"))) {
            return getBeautyLevel(commonUi, false);
        }
        if (isQuickRecordingOrBurst(commonUi)) {
            return getBeautyLevel(commonUi, isVideo);
        }
        Object settingItemUi = invokeNoArg(commonUi, "getMSettingItemUI");
        if (settingItemUi == null) return 0;

        String prefKey = isVideo ? "mz_pref_fb_video_key" : "mz_pref_fb_key";
        int cur = (Integer) invoke(settingItemUi, "getValueIndex", new Class<?>[]{String.class}, prefKey);
        int next = (cur + 1) % 3;

        invoke(settingItemUi, "setValueIndex", new Class<?>[]{String.class, int.class, boolean.class}, prefKey, next, true);
        if (isVideo) {
            invokeNoArg(commonUi, "changeFBVideoImgIndex");
        } else {
            invokeNoArg(commonUi, "changeFBImgIndex");
        }

        if (!isVideo && next != 0) {
            boolean allowCoexist = invokeStaticBool(clsY4a, "f", false);
            if (!allowCoexist) {
                int liveIdx = (Integer) invoke(settingItemUi, "getValueIndex",
                        new Class<?>[]{String.class}, "mz_pref_live_photo_switch_key");
                if (liveIdx == 1) {
                    invoke(settingItemUi, "setValue",
                            new Class<?>[]{String.class, boolean.class}, "mz_pref_live_photo_switch_key", false);
                    setLivePhotoOpened(false);
                    Object controller = invokeNoArg(commonUi, "getMController");
                    if (controller != null) invokeNoArg(controller, "upgradeTakeFrameStatus");
                    invoke(commonUi, "handleLottieLivePhotoButton",
                            new Class<?>[]{boolean.class, boolean.class}, false, false);
                }
                boolean hdrOn = Boolean.TRUE.equals(invokeNoArg(commonUi, "isHdrOn"));
                boolean isFront = Boolean.TRUE.equals(invokeNoArg(commonUi, "getMIsFrontCamera"));
                boolean e0 = getStaticBool(clsDeviceHelper, "E0", false);
                if (hdrOn && (!isFront || !e0)) {
                    invoke(settingItemUi, "setValueIndex",
                            new Class<?>[]{String.class, int.class, boolean.class}, "mz_pref_hdr_key", 0, false);
                    invokeNoArg(commonUi, "handleHdrAndFlash");
                }
            }
        }

        Object controller = invokeNoArg(commonUi, "getMController");
        if (controller != null) {
            invoke(controller, "handleFbEffectState", new Class<?>[]{int.class, boolean[].class}, next, new boolean[]{false});
            if (isVideo && clsVideoParamType != null) {
                Object typeVideoFb = getEnumConstant(clsVideoParamType, "TypeVideoFB");
                if (typeVideoFb != null) {
                    invoke(controller, "handleVideoParamChange",
                            new Class<?>[]{boolean.class, clsVideoParamType}, true, typeVideoFb);
                }
            }
        }

        updateSmbBeautyRecord(commonUi, isVideo, next);

        if (showCommonUiHint && clsCommonUiHint != null) {
            String hintName = next == 0 ? "FB_CLOSE" : (next == 1 ? "FB_MILD" : "FB_DEPTH");
            Object hint = getEnumConstant(clsCommonUiHint, hintName);
            if (hint != null) {
                invoke(commonUi, "showHint", new Class<?>[]{clsCommonUiHint, long.class}, hint, 3000L);
            }
        }
        return next;
    }

    @SuppressWarnings("unchecked")
    private void updateSmbBeautyRecord(Object commonUi, boolean isVideo, int level) {
        if (clsSmbButton == null) return;
        try {
            Object enumBtn = getEnumConstant(clsSmbButton, isVideo ? "SMB_FB_VIDEO" : "SMB_FB");
            if (enumBtn == null) return;
            if (level == 2) {
                Object mapObj = invokeNoArg(commonUi, "getMSMBButtonStatus");
                if (mapObj instanceof HashMap) {
                    ((HashMap<Object, Integer>) mapObj).put(enumBtn, 2);
                }
            } else {
                invoke(commonUi, "recordSMBButtonStatus", new Class<?>[]{clsSmbButton}, enumBtn);
            }
        } catch (Throwable ignored) {
        }
    }

    private int getBeautyLevel(Object commonUi, boolean isVideo) {
        if (commonUi == null) return 0;
        try {
            Object settingItemUi = invokeNoArg(commonUi, "getMSettingItemUI");
            if (settingItemUi == null) return 0;
            String key = isVideo ? "mz_pref_fb_video_key" : "mz_pref_fb_key";
            Object idx = invoke(settingItemUi, "getValueIndex", new Class<?>[]{String.class}, key);
            return idx instanceof Integer ? (Integer) idx : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private boolean isBeautyVideoMode() {
        View fbVideo = findActiveTopViewForRole(ROLE_BEAUTY);
        return fbVideo != null && fbVideo.getId() == idFbVideoControl && idFbVideoControl != 0;
    }

    private boolean isBeautySupportedInCurrentMode() {
        return findActiveTopViewForRole(ROLE_BEAUTY) != null;
    }

    private boolean isQuickRecordingOrBurst(Object commonUi) {
        if (Boolean.TRUE.equals(invokeNoArg(commonUi, "getMIsStartDragBurstView"))) return true;
        if (clsQuickRecordImpl != null) {
            try {
                Object instance = getStaticField(clsQuickRecordImpl, "INSTANCE");
                if (instance != null && Boolean.TRUE.equals(invokeNoArg(instance, "isEnterQuickRecord"))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private void setLivePhotoOpened(boolean opened) {
        if (clsLivePhotoHandler == null) return;
        try {
            Object instance = getStaticField(clsLivePhotoHandler, "INSTANCE");
            if (instance != null) {
                invoke(instance, "setLivePhotoOpened", new Class<?>[]{boolean.class}, opened);
            }
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // Top Menu ("MzSettingUI") Beauty & Watermark relocation
    // =========================================================================

    private void applyWatermarkSectionVisibility(Object settingUi) {
        if (settingUi == null) return;
        try {
            Object layoutObj = getFieldObject(settingUi, "mWaterMarkLayout");
            if (!(layoutObj instanceof View)) return;
            View wmLayout = (View) layoutObj;
            if (hideWatermarkToMenu) {
                wmLayout.setVisibility(View.GONE);
            } else {
                boolean show1 = getFieldBool(settingUi, "mWaterMarkLayoutShow", false);
                boolean show2 = getFieldBool(settingUi, "mMarkSwitchLayoutShow", false);
                wmLayout.setVisibility((show1 || show2) ? View.VISIBLE : View.GONE);
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private void injectCustomSettingMenuItems(Object settingUi) {
        if (settingUi == null || clsSettingItemBean == null) return;
        try {
            Object showItemsObj = getFieldObject(settingUi, "mShowItems");
            if (!(showItemsObj instanceof ArrayList)) return;
            ArrayList<Object> showItems = (ArrayList<Object>) showItemsObj;

            // Remove any previously injected custom entries before rebuilding
            Iterator<Object> it = showItems.iterator();
            while (it.hasNext()) {
                Object item = it.next();
                String key = (String) invokeNoArg(item, "getKey");
                if (KEY_MENU_BEAUTY.equals(key) || KEY_MENU_WATERMARK.equals(key)) {
                    it.remove();
                }
            }

            boolean needBeauty = isNormalPhotoMode() && isBeautyMovedToMenu() && isBeautySupportedInCurrentMode();
            boolean wmSupported = getFieldBool(settingUi, "mWaterMarkLayoutShow", false)
                    || getFieldBool(settingUi, "mMarkSwitchLayoutShow", false);
            boolean needWatermark = hideWatermarkToMenu && wmSupported;

            if (!needBeauty && !needWatermark) {
                syncSettingAdapter(settingUi, showItems);
                return;
            }

            int insertIdx = findKeyIndex(showItems, KEY_SUPER_PORTRAIT);
            if (insertIdx >= 0) {
                insertIdx = insertIdx + 1;
            } else {
                insertIdx = showItems.size();
            }

            if (needBeauty) {
                Object beautyBean = createBeautyMenuBean();
                if (beautyBean != null) {
                    showItems.add(insertIdx, beautyBean);
                    insertIdx++;
                }
            }

            if (needWatermark) {
                Object watermarkBean = createWatermarkMenuBean(settingUi);
                if (watermarkBean != null) {
                    showItems.add(insertIdx, watermarkBean);
                }
            }

            syncSettingAdapter(settingUi, showItems);
        } catch (Throwable error) {
            log.accept("Cannot inject custom setting menu items", error);
        }
    }

    private void syncSettingAdapter(Object settingUi, ArrayList<Object> showItems) {
        try {
            Object adapter = getFieldObject(settingUi, "mSettingAdapter");
            if (adapter != null) {
                invoke(adapter, "setData", new Class<?>[]{ArrayList.class}, showItems);
                invokeNoArg(adapter, "notifyDataSetChanged");
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private void refreshCustomMenuItemsState(Object settingUi) {
        if (settingUi == null) return;
        try {
            Object showItemsObj = getFieldObject(settingUi, "mShowItems");
            if (!(showItemsObj instanceof ArrayList)) return;
            ArrayList<Object> showItems = (ArrayList<Object>) showItemsObj;
            boolean changed = false;
            for (Object item : showItems) {
                String key = (String) invokeNoArg(item, "getKey");
                if (KEY_MENU_WATERMARK.equals(key)) {
                    boolean enabled = isWatermarkActive(settingUi);
                    invoke(item, "setSelected", new Class<?>[]{boolean.class}, enabled);
                    changed = true;
                } else if (KEY_MENU_BEAUTY.equals(key)) {
                    int level = getBeautyLevel(commonUiRef.get(), isBeautyVideoMode());
                    updateBeautyBeanVisuals(item, level);
                    changed = true;
                }
            }
            if (changed) {
                syncSettingAdapter(settingUi, showItems);
            }
        } catch (Throwable ignored) {
        }
    }

    private Object createBeautyMenuBean() throws Throwable {
        Object bean = clsSettingItemBean.getDeclaredConstructor().newInstance();
        int level = getBeautyLevel(commonUiRef.get(), isBeautyVideoMode());
        invoke(bean, "setKey", new Class<?>[]{String.class}, KEY_MENU_BEAUTY);
        if (idStringBeautyFallback != 0) {
            invoke(bean, "setTextId", new Class<?>[]{int.class}, idStringBeautyFallback);
        }
        invoke(bean, "setItemEnable", new Class<?>[]{boolean.class}, true);
        invoke(bean, "setItemShow", new Class<?>[]{boolean.class}, true);
        invoke(bean, "setItemSwitchEnable", new Class<?>[]{boolean.class}, true);
        updateBeautyBeanVisuals(bean, level);
        return bean;
    }

    private void updateBeautyBeanVisuals(Object bean, int level) throws Throwable {
        int offIcon = idDrawableFbOff != 0 ? idDrawableFbOff : idDrawableFbLight;
        int onIcon = level == 2 && idDrawableFbSmart != 0
                ? idDrawableFbSmart
                : (idDrawableFbLight != 0 ? idDrawableFbLight : offIcon);
        invoke(bean, "setIconNormalId", new Class<?>[]{int.class}, offIcon);
        invoke(bean, "setIconPressedId", new Class<?>[]{int.class}, onIcon);
        invoke(bean, "setSelected", new Class<?>[]{boolean.class}, level > 0);
        invoke(bean, "setTextString", new Class<?>[]{String.class}, beautyLabelForLevel(level));
    }

    private String beautyLabelForLevel(int level) {
        boolean zh = Locale.getDefault().getLanguage().startsWith("zh");
        if (level == 1) return zh ? "轻度美颜" : "Light Beauty";
        if (level == 2) return zh ? "深度美颜" : "Deep Beauty";
        return zh ? "美颜" : "Beauty";
    }

    private String beautyHintForLevel(int level) {
        boolean zh = Locale.getDefault().getLanguage().startsWith("zh");
        if (level == 1) return zh ? "已开启轻度美颜" : "Light beauty on";
        if (level == 2) return zh ? "已开启深度美颜" : "Deep beauty on";
        return zh ? "已关闭美颜" : "Beauty off";
    }

    private Object createWatermarkMenuBean(Object settingUi) throws Throwable {
        Object bean = clsSettingItemBean.getDeclaredConstructor().newInstance();
        invoke(bean, "setKey", new Class<?>[]{String.class}, KEY_MENU_WATERMARK);
        invoke(bean, "setIconNormalId", new Class<?>[]{int.class}, idDrawableMarkOff);
        invoke(bean, "setIconPressedId", new Class<?>[]{int.class}, idDrawableMarkOn);
        if (idStringWatermarkStyle != 0) {
            invoke(bean, "setTextId", new Class<?>[]{int.class}, idStringWatermarkStyle);
        }
        invoke(bean, "setSelected", new Class<?>[]{boolean.class}, isWatermarkActive(settingUi));
        invoke(bean, "setItemEnable", new Class<?>[]{boolean.class}, true);
        invoke(bean, "setItemShow", new Class<?>[]{boolean.class}, true);
        invoke(bean, "setItemSwitchEnable", new Class<?>[]{boolean.class}, true);
        return bean;
    }

    private boolean isWatermarkActive(Object settingUi) {
        if (settingUi == null) return false;
        try {
            if (getStaticBool(clsDeviceHelper, "x7", false)) {
                Object val = invoke(settingUi, "getStringValue",
                        new Class<?>[]{String.class}, "mz_pref_watermark_style_type");
                if (val instanceof String) {
                    String s = ((String) val).trim();
                    return !s.isEmpty() && !"0".equals(s);
                }
            }
            Object idx = invoke(settingUi, "getPreferenceValueIndex",
                    new Class<?>[]{String.class}, "mz_pref_water_mark_type");
            return idx instanceof Integer && ((Integer) idx) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void handleMenuBeautyClick(Object settingUi, Object bean) {
        Object commonUi = commonUiRef.get();
        if (commonUi == null) return;
        try {
            boolean isVideo = isBeautyVideoMode();
            int prev = getBeautyLevel(commonUi, isVideo);
            int next = cycleBeauty(commonUi, isVideo, false);
            updateBeautyBeanVisuals(bean, next);
            // Avoid reverse fade animation when transitioning 1 -> 2 (both selected)
            if (prev > 0 && next > 0 && settingUi != null) {
                Object adapter = getFieldObject(settingUi, "mSettingAdapter");
                if (adapter != null) setFieldBool(adapter, "mIsCheckWithAnim", false);
            }
            showSettingTopHint(settingUi, beautyHintForLevel(next));
            mainHandler.post(this::invalidateCornerButtons);
        } catch (Throwable error) {
            log.accept("Failed to cycle beauty from menu", error);
        }
    }

    private void handleMenuWatermarkClick(Object settingUi, Object bean) {
        if (settingUi == null) return;
        try {
            // Undo SettingAdapter's pre-toggle so the tile keeps reflecting actual watermark state
            invoke(bean, "setSelected", new Class<?>[]{boolean.class}, isWatermarkActive(settingUi));
            Object adapter = getFieldObject(settingUi, "mSettingAdapter");
            if (adapter != null) setFieldBool(adapter, "mIsCheckWithAnim", false);

            if (Boolean.TRUE.equals(invokeNoArg(settingUi, "isAnimating"))) return;
            invokeNoArg(settingUi, "showMarkPage");
        } catch (Throwable error) {
            log.accept("Failed to open watermark page from menu", error);
        }
    }

    private void showSettingTopHint(Object settingUi, String text) {
        if (settingUi == null || text == null) return;
        try {
            Object hintObj = invokeNoArg(settingUi, "getMTopHintView");
            Object hideRunnableObj = getFieldObject(settingUi, "mTopHintHideRunnable");
            if (hintObj instanceof TextView) {
                TextView tv = (TextView) hintObj;
                tv.setText(text);
                if (hideRunnableObj instanceof Runnable) {
                    tv.removeCallbacks((Runnable) hideRunnableObj);
                    tv.setVisibility(View.VISIBLE);
                    tv.postDelayed((Runnable) hideRunnableObj, 3000L);
                } else {
                    tv.setVisibility(View.VISIBLE);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private void customizeSettingViewHolder(Object adapter, Object holder, int position) {
        try {
            Object listObj = getFieldObject(adapter, "mSettingItems");
            if (!(listObj instanceof ArrayList)) return;
            ArrayList<Object> list = (ArrayList<Object>) listObj;
            if (position < 0 || position >= list.size()) return;
            Object bean = list.get(position);
            String key = (String) invokeNoArg(bean, "getKey");
            Object ivObj = invokeNoArg(holder, "getImageView");
            Object tvObj = invokeNoArg(holder, "getTextView");

            if (KEY_MENU_BEAUTY.equals(key)) {
                boolean selected = Boolean.TRUE.equals(invokeNoArg(bean, "isSelected"));
                if (ivObj instanceof ImageView) {
                    ((ImageView) ivObj).setColorFilter(selected ? BLACK_TINT : null);
                }
                if (tvObj instanceof TextView) {
                    String label = (String) invokeNoArg(bean, "getTextString");
                    if (label == null || label.isEmpty()) label = beautyLabelForLevel(0);
                    ((TextView) tvObj).setText(label);
                }
            } else {
                if (ivObj instanceof ImageView) {
                    ((ImageView) ivObj).clearColorFilter();
                }
                if (KEY_MENU_WATERMARK.equals(key) && tvObj instanceof TextView && idStringWatermarkStyle == 0) {
                    boolean zh = Locale.getDefault().getLanguage().startsWith("zh");
                    ((TextView) tvObj).setText(zh ? "水印风格" : "Watermark");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private int findKeyIndex(List<Object> items, String targetKey) {
        for (int i = 0; i < items.size(); i++) {
            Object key = invokeNoArg(items.get(i), "getKey");
            if (targetKey.equals(key)) return i;
        }
        return -1;
    }

    // =========================================================================
    // Reflection helpers
    // =========================================================================

    private static Class<?> loadOptional(ClassLoader loader, String name) {
        try {
            return loader.loadClass(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String... names) {
        for (String name : names) {
            Class<?> c = cls;
            while (c != null) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException ignored) {
                    c = c.getSuperclass();
                }
            }
        }
        return null;
    }

    private static Object getFieldObject(Object target, String name) {
        if (target == null) return null;
        Field f = findField(target.getClass(), name);
        if (f == null) return null;
        try {
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean getFieldBool(Object target, String name, boolean fallback) {
        if (target == null) return fallback;
        Field f = findField(target.getClass(), name);
        if (f == null) return fallback;
        try {
            return f.getBoolean(target);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static void setFieldBool(Object target, String name, boolean value) {
        if (target == null) return;
        Field f = findField(target.getClass(), name);
        if (f == null) return;
        try {
            f.setBoolean(target, value);
        } catch (Throwable ignored) {
        }
    }

    private static Object getStaticField(Class<?> cls, String name) {
        if (cls == null) return null;
        Field f = findField(cls, name);
        if (f == null) return null;
        try {
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean getStaticBool(Class<?> cls, String name, boolean fallback) {
        if (cls == null) return fallback;
        Field f = findField(cls, name);
        if (f == null) return fallback;
        try {
            return f.getBoolean(null);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static Object getEnumConstant(Class<?> enumClass, String name) {
        if (enumClass == null) return null;
        Object[] constants = enumClass.getEnumConstants();
        if (constants == null) return null;
        for (Object c : constants) {
            if (c instanceof Enum && ((Enum<?>) c).name().equals(name)) {
                return c;
            }
        }
        return null;
    }

    private static final Object NO_METHOD_SENTINEL = new Object();
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Object>> NO_ARG_METHOD_CACHE =
            new ConcurrentHashMap<>();

    private static Object invokeNoArg(Object target, String methodName) {
        if (target == null) return null;
        Class<?> cls = target.getClass();
        ConcurrentHashMap<String, Object> classCache = NO_ARG_METHOD_CACHE.computeIfAbsent(
                cls, k -> new ConcurrentHashMap<>());
        Object cached = classCache.get(methodName);
        if (cached == null) {
            Method found = null;
            Class<?> c = cls;
            while (c != null) {
                try {
                    Method m = c.getDeclaredMethod(methodName);
                    m.setAccessible(true);
                    found = m;
                    break;
                } catch (NoSuchMethodException ignored) {
                    c = c.getSuperclass();
                }
            }
            cached = found != null ? found : NO_METHOD_SENTINEL;
            classCache.putIfAbsent(methodName, cached);
        }
        if (cached == NO_METHOD_SENTINEL) return null;
        try {
            return ((Method) cached).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invoke(Object target, String methodName, Class<?>[] paramTypes, Object... args)
            throws Throwable {
        if (target == null) return null;
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(methodName, paramTypes);
                m.setAccessible(true);
                return m.invoke(target, args);
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + methodName);
    }

    private static Object invokeStaticOrInstance(Object target, String methodName, Class<?>[] paramTypes, Object... args)
            throws Throwable {
        return invoke(target, methodName, paramTypes, args);
    }

    private static boolean invokeStaticBool(Class<?> cls, String methodName, boolean fallback) {
        if (cls == null) return fallback;
        try {
            Method m = cls.getDeclaredMethod(methodName);
            m.setAccessible(true);
            Object r = m.invoke(null);
            return r instanceof Boolean ? (Boolean) r : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
