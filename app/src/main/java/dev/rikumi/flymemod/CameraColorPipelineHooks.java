package dev.rikumi.flymemod;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.ColorSpace;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.DynamicRangeProfiles;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.os.Build;
import android.os.Bundle;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class CameraColorPipelineHooks {
    private static final String LTM_DARK_BOOST_TAG = "org.quic.camera.ltmDynamicContrast.ltmDarkBoostStrength";
    private static final String LTM_DYNAMIC_CONTRAST_TAG = "org.quic.camera.ltmDynamicContrast.ltmDynamicContrastStrength";
    private static final String LTM_BRIGHT_SUPPRESS_TAG = "org.quic.camera.ltmDynamicContrast.ltmBrightSupressStrength";
    private static final String QCOM_SATURATION_TAG = "org.codeaurora.qcamera3.saturation.use_saturation";

    private static final int SHADOW_DESAT_LUMA_KNEE = 108;

    private static final int SNAP_MODE_OFF = 0;
    private static final int SNAP_MODE_ACTION_SHOT = 1;
    private static final int SNAP_MODE_RAW_MFNR = 2;

    private final SharedPreferences settings;
    private final BiConsumer<String, Throwable> log;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> onSettingsChanged(key);

    private Field deviceWideGamutField;
    private AtomicBoolean eglWideGamut;
    private volatile boolean originalWideGamut = true;
    private volatile boolean wideGamutResolved;
    private volatile boolean ltmLogged;
    private volatile boolean saturationLogged;
    private volatile boolean shadowDesatLogged;
    private volatile boolean pipelineLogged;
    private volatile boolean qualityLogged;

    private Method setTag;
    private Method getTag;
    private Method currentModeMethod;
    private CaptureRequest.Key<Integer> hdrEnableKey;
    private CaptureRequest.Key<Integer> hdrCustomTriggerKey;
    private CaptureRequest.Key<Integer> mfnrEnableKey;
    private CaptureRequest.Key<Integer> actionShotKey;
    private CaptureRequest.Key<Integer> superZoomKey;
    private CaptureRequest.Key<Integer> superZoomTypeKey;
    private CaptureRequest.Key<Float> ltmDarkBoostKey;
    private CaptureRequest.Key<Float> ltmDynamicContrastKey;
    private CaptureRequest.Key<Float> ltmBrightSuppressKey;
    private CaptureRequest.Key<Integer> qcomSaturationKey;
    private Integer superZoomTypeNone;

    private Method taskGetParamData;
    private Field paramJpegQualityField;
    private Method watermarkEffectGetYuvData;
    private volatile int cachedShadowStrength = -1;
    private volatile int[] cachedShadowLut;

    CameraColorPipelineHooks(SharedPreferences settings, BiConsumer<String, Throwable> log) {
        this.settings = settings;
        this.log = log;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        try {
            settings.registerOnSharedPreferenceChangeListener(listener);
        } catch (RuntimeException error) {
            log.accept("Cannot observe camera pipeline settings", error);
        }
        try {
            installWideGamutAndIcc(loader, installer, deoptimize);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera color space/ICC hooks", error);
        }
        try {
            installSessionColorSpace(loader, installer);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera session color space hooks", error);
        }
        try {
            installHalPipelineControls(loader, installer, deoptimize);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera HAL pipeline/LTM hooks", error);
        }
        try {
            installJpegQualityOverride(loader, installer, deoptimize);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera JPEG quality hook", error);
        }
        try {
            installShadowDesaturate(loader, installer, deoptimize);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera shadow desaturation hook", error);
        }
    }

    private int colorSpaceMode() {
        try {
            return settings.getInt(ModuleSettings.CAMERA_COLOR_SPACE_MODE, ModuleSettings.CAMERA_COLOR_SPACE_DEFAULT);
        } catch (RuntimeException error) {
            return ModuleSettings.CAMERA_COLOR_SPACE_DEFAULT;
        }
    }

    private boolean disableMeizuP3() {
        int mode = colorSpaceMode();
        return mode == ModuleSettings.CAMERA_COLOR_SPACE_NATIVE_SRGB
                || mode == ModuleSettings.CAMERA_COLOR_SPACE_DISABLE_P3;
    }

    private boolean disableHdrFusion() {
        return getBool(ModuleSettings.CAMERA_DISABLE_HDR_FUSION);
    }

    private boolean disableRawMfnr() {
        return shouldDisableRawMfnr(getBool(ModuleSettings.CAMERA_DISABLE_RAW_MFNR), currentModeName());
    }

    static boolean shouldDisableRawMfnr(boolean settingEnabled, String modeName) {
        return settingEnabled && !isHighPixelMode(modeName);
    }

    static boolean isHighPixelMode(String modeName) {
        return "HIGH_PIXEL".equals(modeName);
    }

    private String currentModeName() {
        Method method = currentModeMethod;
        if (method == null) return null;
        try {
            Object mode = method.invoke(null);
            if (mode instanceof Enum<?>) {
                return ((Enum<?>) mode).name();
            }
            return mode != null ? mode.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean disableActionShot() {
        return getBool(ModuleSettings.CAMERA_DISABLE_ACTION_SHOT);
    }

    private boolean disableQcomMfnr() {
        return getBool(ModuleSettings.CAMERA_DISABLE_QCOM_MFNR);
    }

    private boolean disableSuperZoom() {
        return getBool(ModuleSettings.CAMERA_DISABLE_SUPER_ZOOM);
    }

    private int noiseReductionSelection() {
        return getInt(ModuleSettings.CAMERA_NOISE_REDUCTION_MODE, ModuleSettings.CAMERA_MODE_DEFAULT);
    }

    private int edgeModeSelection() {
        return getInt(ModuleSettings.CAMERA_EDGE_MODE, ModuleSettings.CAMERA_MODE_DEFAULT);
    }

    private boolean ltmDarkBoostEnabled() {
        return getBool(ModuleSettings.CAMERA_LTM_DARK_BOOST_ENABLED);
    }

    private int ltmDarkBoostValue() {
        return ModuleSettings.cameraLtmStrength(
                getInt(ModuleSettings.CAMERA_LTM_DARK_BOOST, ModuleSettings.CAMERA_LTM_DARK_BOOST_DEFAULT));
    }

    private boolean ltmDynamicContrastEnabled() {
        return getBool(ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST_ENABLED);
    }

    private int ltmDynamicContrastValue() {
        return ModuleSettings.cameraLtmStrength(
                getInt(ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST, ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST_DEFAULT));
    }

    private boolean ltmBrightSuppressEnabled() {
        return getBool(ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS_ENABLED);
    }

    private int ltmBrightSuppressValue() {
        return ModuleSettings.cameraLtmStrength(
                getInt(ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS, ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS_DEFAULT));
    }

    private boolean customJpegQualityEnabled() {
        return getBool(ModuleSettings.CAMERA_JPEG_QUALITY_ENABLED);
    }

    private int customJpegQuality() {
        return ModuleSettings.cameraJpegQuality(
                getInt(ModuleSettings.CAMERA_JPEG_QUALITY, ModuleSettings.CAMERA_JPEG_QUALITY_DEFAULT));
    }

    private boolean shadowDesaturateEnabled() {
        return getBool(ModuleSettings.CAMERA_SHADOW_DESATURATE_ENABLED);
    }

    private int shadowDesaturateStrength() {
        return ModuleSettings.cameraShadowDesaturate(
                getInt(ModuleSettings.CAMERA_SHADOW_DESATURATE, ModuleSettings.CAMERA_SHADOW_DESATURATE_DEFAULT));
    }

    private boolean qcomSaturationEnabled() {
        return getBool(ModuleSettings.CAMERA_QCOM_SATURATION_ENABLED);
    }

    private int qcomSaturationValue() {
        return ModuleSettings.cameraQcomSaturation(
                getInt(ModuleSettings.CAMERA_QCOM_SATURATION, ModuleSettings.CAMERA_QCOM_SATURATION_DEFAULT));
    }

    private boolean getBool(String key) {
        try {
            return settings.getBoolean(key, false);
        } catch (RuntimeException error) {
            return false;
        }
    }

    private int getInt(String key, int fallback) {
        try {
            return settings.getInt(key, fallback);
        } catch (RuntimeException error) {
            return fallback;
        }
    }

    private void onSettingsChanged(String key) {
        if (key == null || ModuleSettings.CAMERA_COLOR_SPACE_MODE.equals(key)) {
            syncWideGamut();
        }
        if (key == null
                || ModuleSettings.CAMERA_LTM_DARK_BOOST_ENABLED.equals(key)
                || ModuleSettings.CAMERA_LTM_DARK_BOOST.equals(key)
                || ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST_ENABLED.equals(key)
                || ModuleSettings.CAMERA_LTM_DYNAMIC_CONTRAST.equals(key)
                || ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS_ENABLED.equals(key)
                || ModuleSettings.CAMERA_LTM_BRIGHT_SUPPRESS.equals(key)) {
            ltmLogged = false;
        }
        if (key == null
                || ModuleSettings.CAMERA_DISABLE_HDR_FUSION.equals(key)
                || ModuleSettings.CAMERA_DISABLE_RAW_MFNR.equals(key)
                || ModuleSettings.CAMERA_DISABLE_ACTION_SHOT.equals(key)
                || ModuleSettings.CAMERA_DISABLE_QCOM_MFNR.equals(key)
                || ModuleSettings.CAMERA_DISABLE_SUPER_ZOOM.equals(key)
                || ModuleSettings.CAMERA_NOISE_REDUCTION_MODE.equals(key)
                || ModuleSettings.CAMERA_EDGE_MODE.equals(key)) {
            pipelineLogged = false;
        }
        if (key == null
                || ModuleSettings.CAMERA_JPEG_QUALITY_ENABLED.equals(key)
                || ModuleSettings.CAMERA_JPEG_QUALITY.equals(key)) {
            qualityLogged = false;
        }
        if (key == null
                || ModuleSettings.CAMERA_QCOM_SATURATION_ENABLED.equals(key)
                || ModuleSettings.CAMERA_QCOM_SATURATION.equals(key)) {
            saturationLogged = false;
        }
        if (key == null
                || ModuleSettings.CAMERA_SHADOW_DESATURATE_ENABLED.equals(key)
                || ModuleSettings.CAMERA_SHADOW_DESATURATE.equals(key)) {
            shadowDesatLogged = false;
        }
    }

    private void syncWideGamut() {
        if (!wideGamutResolved) return;
        boolean target = !disableMeizuP3() && originalWideGamut;
        try {
            if (deviceWideGamutField != null) {
                deviceWideGamutField.setBoolean(null, target);
            }
            if (eglWideGamut != null) {
                eglWideGamut.set(target);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot synchronize camera wide gamut flag", error);
        }
    }

    private void installWideGamutAndIcc(ClassLoader loader, SignalHooks.Installer installer,
                                        Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> deviceHelper = loader.loadClass("com.meizu.media.camera.util.DeviceHelper");
        deviceWideGamutField = deviceHelper.getDeclaredField("C7");
        deviceWideGamutField.setAccessible(true);

        try {
            Class<?> eglUtils = loader.loadClass("com.meizu.camera.effectlib.utils.EGLUtils");
            Field eglField = eglUtils.getDeclaredField("deviceSupportWideGamut");
            eglField.setAccessible(true);
            eglWideGamut = (AtomicBoolean) eglField.get(null);
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot resolve camera EGLUtils wide gamut flag", error);
        }

        originalWideGamut = deviceWideGamutField.getBoolean(null);
        wideGamutResolved = true;
        syncWideGamut();

        Method initDevice = deviceHelper.getDeclaredMethod("e");
        installer.hook(deviceHelper.getName(), "e", chain -> {
            Object result = chain.proceed();
            try {
                originalWideGamut = deviceWideGamutField.getBoolean(null);
                wideGamutResolved = true;
                syncWideGamut();
                log.accept("Camera color space init: mode=" + colorSpaceMode()
                        + ", originalC7=" + originalWideGamut
                        + ", appliedC7=" + deviceWideGamutField.getBoolean(null), null);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot update DeviceHelper.C7 after init", error);
            }
            return result;
        });
        deoptimize.accept(initDevice);

        Class<?> baseActivity = loader.loadClass("com.meizu.media.camera.a");
        Method baseOnCreate = baseActivity.getDeclaredMethod("onCreate", Bundle.class);
        installer.hook(baseActivity.getName(), "onCreate", chain -> {
            syncWideGamut();
            Object result = chain.proceed();
            if (disableMeizuP3() && chain.getThisObject() instanceof Activity) {
                Activity activity = (Activity) chain.getThisObject();
                if (activity.getWindow() != null) {
                    activity.getWindow().setColorMode(ActivityInfo.COLOR_MODE_DEFAULT);
                }
            }
            return result;
        }, Bundle.class);
        deoptimize.accept(baseOnCreate);

        Class<?> exifStream = loader.loadClass("t4.e");
        Method setWriteIcc = exifStream.getDeclaredMethod("B", boolean.class);
        installer.hook(exifStream.getName(), "B", chain -> {
            if (disableMeizuP3()) {
                return chain.proceed(new Object[]{Boolean.FALSE});
            }
            return chain.proceed();
        }, boolean.class);
        deoptimize.accept(setWriteIcc);
        try {
            Class<?> exifInterface = loader.loadClass("t4.c");
            deoptimize.accept(exifInterface.getDeclaredMethod("d0",
                    byte[].class, OutputStream.class, boolean.class, boolean.class));
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot deoptimize t4.c.d0", error);
        }
        log.accept("Camera color space/ICC hooks registered", null);
    }

    private void installSessionColorSpace(ClassLoader loader, SignalHooks.Installer installer)
            throws ReflectiveOperationException {
        if (Build.VERSION.SDK_INT < 34) {
            return;
        }
        Method isVideoModeMethod = null;
        try {
            Class<?> modeTypeHelper = loader.loadClass("com.meizu.media.camera.mode.CameraModeType");
            isVideoModeMethod = modeTypeHelper.getDeclaredMethod("D");
            isVideoModeMethod.setAccessible(true);
        } catch (ReflectiveOperationException ignored) {
        }
        final Method videoModeCheck = isVideoModeMethod;

        Class<?> deviceImpl = loader.loadClass("android.hardware.camera2.impl.CameraDeviceImpl");
        deviceImpl.getDeclaredMethod("createCaptureSession", SessionConfiguration.class);
        installer.hook(deviceImpl.getName(), "createCaptureSession", chain -> {
            SessionConfiguration config = (SessionConfiguration) chain.getArg(0);
            int mode = colorSpaceMode();
            ColorSpace.Named target = null;
            if (mode == ModuleSettings.CAMERA_COLOR_SPACE_NATIVE_SRGB) {
                target = ColorSpace.Named.SRGB;
            } else if (mode == ModuleSettings.CAMERA_COLOR_SPACE_NATIVE_P3) {
                target = ColorSpace.Named.DISPLAY_P3;
            }
            if (config == null || target == null || !isStandardDynamicRangeSession(config)) {
                return chain.proceed();
            }
            if (config.getSessionType() == SessionConfiguration.SESSION_HIGH_SPEED
                    || isVideoMode(videoModeCheck)) {
                log.accept("Camera session color space skipped for video/high-speed session: sessionType="
                        + config.getSessionType(), null);
                return chain.proceed();
            }
            boolean applied = false;
            try {
                config.setColorSpace(target);
                applied = true;
                log.accept("Camera session color space applied: target=" + target.name()
                        + ", sessionType=" + config.getSessionType()
                        + ", outputs=" + config.getOutputConfigurations().size(), null);
            } catch (RuntimeException error) {
                log.accept("Cannot set camera session color space " + target.name(), error);
            }
            if (!applied) {
                return chain.proceed();
            }
            try {
                return chain.proceed();
            } catch (IllegalArgumentException | CameraAccessException error) {
                log.accept("Camera session rejected color space " + target.name() + ", falling back to default", error);
                try {
                    config.clearColorSpace();
                } catch (RuntimeException ignored) {
                }
                return chain.proceed();
            }
        }, SessionConfiguration.class);
        log.accept("Camera session color space hooks registered", null);
    }

    private static boolean isVideoMode(Method isVideoModeMethod) {
        if (isVideoModeMethod == null) return false;
        try {
            return Boolean.TRUE.equals(isVideoModeMethod.invoke(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isStandardDynamicRangeSession(SessionConfiguration config) {
        if (Build.VERSION.SDK_INT < 33) return true;
        List<OutputConfiguration> outputs = config.getOutputConfigurations();
        if (outputs == null) return true;
        for (OutputConfiguration output : outputs) {
            if (output != null && output.getDynamicRangeProfile() != DynamicRangeProfiles.STANDARD) {
                return false;
            }
        }
        return true;
    }

    private void installHalPipelineControls(ClassLoader loader, SignalHooks.Installer installer,
                                            Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> keyEx = loader.loadClass("com.meizu.media.camera.util.CameraKeyExKt");
        setTag = keyEx.getDeclaredMethod(
                "setIgnoreExc", CaptureRequest.Builder.class, CaptureRequest.Key.class, Object.class);
        getTag = keyEx.getDeclaredMethod(
                "getIgnoreExc", CaptureRequest.Builder.class, CaptureRequest.Key.class);
        Class<?> meizuTagClass = loader.loadClass("com.meizu.camera.customtag.MeizuTag");
        Object meizuTag = meizuTagClass.getField("INSTANCE").get(null);

        hdrEnableKey = resolveKey(meizuTagClass, meizuTag, "getHdr_enable_request");
        hdrCustomTriggerKey = resolveKey(meizuTagClass, meizuTag, "getHdr_custom_trigger_request");
        mfnrEnableKey = resolveKey(meizuTagClass, meizuTag, "getMfnr_enable_request");
        actionShotKey = resolveKey(meizuTagClass, meizuTag, "getAction_shot_enable_request");
        superZoomKey = resolveKey(meizuTagClass, meizuTag, "getSuper_zoom_enable_request");
        superZoomTypeKey = resolveKey(meizuTagClass, meizuTag, "getSuper_zoom_type_request");
        ltmDarkBoostKey = createKey(LTM_DARK_BOOST_TAG, Float.class);
        ltmDynamicContrastKey = createKey(LTM_DYNAMIC_CONTRAST_TAG, Float.class);
        ltmBrightSuppressKey = createKey(LTM_BRIGHT_SUPPRESS_TAG, Float.class);
        qcomSaturationKey = createKey(QCOM_SATURATION_TAG, Integer.class);
        if (ltmDarkBoostKey == null || ltmDynamicContrastKey == null || ltmBrightSuppressKey == null) {
            log.accept("Cannot construct Qualcomm LTM CaptureRequest keys: dark="
                    + (ltmDarkBoostKey != null) + ", contrast=" + (ltmDynamicContrastKey != null)
                    + ", bright=" + (ltmBrightSuppressKey != null), null);
        }

        try {
            Class<?> modeTypeHelper = loader.loadClass("com.meizu.media.camera.mode.CameraModeType");
            currentModeMethod = modeTypeHelper.getDeclaredMethod("d");
            currentModeMethod.setAccessible(true);
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot resolve CameraModeType.d()", error);
        }

        try {
            Class<?> srTypeKt = loader.loadClass("com.meizu.media.camera.util.SuperZoomTypeKt");
            Object srTypeObj = srTypeKt.getDeclaredMethod("getType").invoke(null);
            if (srTypeObj != null) {
                superZoomTypeNone = (Integer) srTypeObj.getClass().getDeclaredMethod("getNONE").invoke(srTypeObj);
            }
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot resolve SuperZoomType.NONE", error);
        }

        // 1. CaptureZoomUtil gates: cleanly turn off individual multi-frame branches without breaking others.
        try {
            Class<?> zoomUtil = loader.loadClass("com.meizu.media.camera.util.CaptureZoomUtil");
            Method rawMfnr = zoomUtil.getDeclaredMethod("isRawMfnrSupported", int.class, int.class);
            Method actionShot = zoomUtil.getDeclaredMethod("isAutoActionShotSupported", int.class, int.class);
            Method triggerSr = zoomUtil.getDeclaredMethod("isCurrentZoomNeedTriggerSr", int.class, int.class);

            installer.hook(zoomUtil.getName(), "isRawMfnrSupported", chain -> {
                if (disableRawMfnr()) return Boolean.FALSE;
                return chain.proceed();
            }, int.class, int.class);
            installer.hook(zoomUtil.getName(), "isAutoActionShotSupported", chain -> {
                if (disableActionShot()) return Boolean.FALSE;
                return chain.proceed();
            }, int.class, int.class);
            installer.hook(zoomUtil.getName(), "isCurrentZoomNeedTriggerSr", chain -> {
                if (disableSuperZoom()) return Boolean.FALSE;
                return chain.proceed();
            }, int.class, int.class);

            deoptimize.accept(rawMfnr);
            deoptimize.accept(actionShot);
            deoptimize.accept(triggerSr);
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot hook CaptureZoomUtil branch selectors", error);
        }

        // 2. i0.q8 (EV list) and i0.a8 (SnapMode: OFF=0, SNAP=1, RAW_MFNR=2).
        try {
            Class<?> controller = loader.loadClass("com.meizu.media.camera.camcontroller.i0");
            Class<?> algoType = loader.loadClass("com.meizu.media.camera.hdr.DfsAlgoType");
            Method applyEvList = controller.getDeclaredMethod("q8", CaptureRequest.Builder.class, algoType);
            installer.hook(controller.getName(), "q8", chain -> {
                Object arg = chain.getArg(1);
                String name = arg instanceof Enum<?> ? ((Enum<?>) arg).name() : "";
                if ("DFS_AT_HDR".equals(name) && disableHdrFusion()) {
                    return Boolean.FALSE;
                }
                if ("DFS_AT_MFNR".equals(name) && disableRawMfnr()) {
                    return Boolean.FALSE;
                }
                if (("DFS_AT_SR".equals(name) || "DFS_AT_HDSR".equals(name)) && disableSuperZoom()) {
                    return Boolean.FALSE;
                }
                return chain.proceed();
            }, CaptureRequest.Builder.class, algoType);
            deoptimize.accept(applyEvList);

            Method applyActionShot = controller.getDeclaredMethod("a8", CaptureRequest.Builder.class, int.class);
            installer.hook(controller.getName(), "a8", chain -> {
                int snapMode = (Integer) chain.getArg(1);
                if (snapMode == SNAP_MODE_ACTION_SHOT && disableActionShot()) {
                    return chain.proceed(new Object[]{chain.getArg(0), SNAP_MODE_OFF});
                }
                if (snapMode == SNAP_MODE_RAW_MFNR && disableRawMfnr()) {
                    return chain.proceed(new Object[]{chain.getArg(0), SNAP_MODE_OFF});
                }
                return chain.proceed();
            }, CaptureRequest.Builder.class, int.class);
            deoptimize.accept(applyActionShot);

            try {
                deoptimize.accept(controller.getDeclaredMethod("P8",
                        CaptureRequest.Builder.class, boolean.class, boolean.class, boolean.class));
                Class<?> hdrMode = loader.loadClass("com.meizu.media.camera.camcontroller.CameraController$HdrMode");
                deoptimize.accept(controller.getDeclaredMethod("C8", CaptureRequest.Builder.class, hdrMode));
            } catch (ReflectiveOperationException ignored) {
            }
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot hook i0.q8 / i0.a8 pipeline selectors", error);
        }

        // 3. Per-request overrides on CaptureRequest.Builder.build().
        installer.hook(CaptureRequest.Builder.class.getName(), "build", chain -> {
            CaptureRequest.Builder builder = (CaptureRequest.Builder) chain.getThisObject();
            if (builder != null) {
                applyRequestOverrides(builder);
            }
            return chain.proceed();
        });
        log.accept("Camera HAL pipeline and LTM hooks registered", null);
    }

    private void applyRequestOverrides(CaptureRequest.Builder builder) {
        boolean noHdr = disableHdrFusion();
        boolean noRawMfnr = disableRawMfnr();
        boolean noAction = disableActionShot();
        boolean noQcomMfnr = disableQcomMfnr();
        boolean noSr = disableSuperZoom();
        int nrSelection = noiseReductionSelection();
        int edgeSelection = edgeModeSelection();

        boolean hasStillOverride = noHdr || noRawMfnr || noAction || noQcomMfnr || noSr
                || nrSelection > 0 || edgeSelection > 0;
        if (hasStillOverride) {
            Integer intent = null;
            try {
                intent = builder.get(CaptureRequest.CONTROL_CAPTURE_INTENT);
            } catch (RuntimeException ignored) {
            }
            boolean isStill = intent != null && (intent == CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE
                    || intent == CaptureRequest.CONTROL_CAPTURE_INTENT_ZERO_SHUTTER_LAG);
            if (isStill) {
                if (noHdr) {
                    setVendorTag(builder, hdrEnableKey, 0);
                    setVendorTag(builder, hdrCustomTriggerKey, 0);
                }
                if (noQcomMfnr) {
                    setVendorTag(builder, mfnrEnableKey, 0);
                }
                if (noAction || noRawMfnr) {
                    Integer currentSnap = readIntTag(builder, actionShotKey);
                    if (currentSnap != null) {
                        if ((currentSnap == SNAP_MODE_ACTION_SHOT && noAction)
                                || (currentSnap == SNAP_MODE_RAW_MFNR && noRawMfnr)) {
                            setVendorTag(builder, actionShotKey, SNAP_MODE_OFF);
                        }
                    }
                }
                if (noSr) {
                    setVendorTag(builder, superZoomKey, 0);
                    if (superZoomTypeNone != null) {
                        setVendorTag(builder, superZoomTypeKey, superZoomTypeNone);
                    }
                }
                if (nrSelection > 0) {
                    try {
                        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, nrSelection - 1);
                    } catch (RuntimeException ignored) {
                    }
                }
                if (edgeSelection > 0) {
                    try {
                        builder.set(CaptureRequest.EDGE_MODE, edgeSelection - 1);
                    } catch (RuntimeException ignored) {
                    }
                }
                if (!pipelineLogged) {
                    pipelineLogged = true;
                    log.accept("Camera HAL pipeline overrides applied: hdrOff=" + noHdr
                            + ", rawMfnrOff=" + noRawMfnr
                            + ", actionShotOff=" + noAction
                            + ", qcomMfnrOff=" + noQcomMfnr
                            + ", superZoomOff=" + noSr
                            + ", nr=" + (nrSelection > 0 ? (nrSelection - 1) : -1)
                            + ", edge=" + (edgeSelection > 0 ? (edgeSelection - 1) : -1)
                            + ", mode=" + currentModeName(), null);
                }
            }
        }

        boolean darkOn = ltmDarkBoostEnabled();
        boolean contrastOn = ltmDynamicContrastEnabled();
        boolean brightOn = ltmBrightSuppressEnabled();
        if (darkOn || contrastOn || brightOn) {
            // Qualcomm CamX IPE/OPE pipelines require all three LTM vendor tags to be present simultaneously;
            // if any of the three pointers is NULL, HAL skips applying all of them.
            // Passing 0.0f for disabled sliders leaves their tuned strength unchanged.
            float darkVal = darkOn ? (float) ltmDarkBoostValue() : 0.0f;
            float contrastVal = contrastOn ? (float) ltmDynamicContrastValue() : 0.0f;
            float brightVal = brightOn ? (float) ltmBrightSuppressValue() : 0.0f;
            setVendorTag(builder, ltmDarkBoostKey, darkVal);
            setVendorTag(builder, ltmDynamicContrastKey, contrastVal);
            setVendorTag(builder, ltmBrightSuppressKey, brightVal);
            if (!ltmLogged) {
                ltmLogged = true;
                Float rbDark = readFloatTag(builder, ltmDarkBoostKey);
                Float rbContrast = readFloatTag(builder, ltmDynamicContrastKey);
                Float rbBright = readFloatTag(builder, ltmBrightSuppressKey);
                log.accept("Camera LTM overrides applied: dark=" + darkVal + " (rb=" + rbDark + ")"
                        + ", contrast=" + contrastVal + " (rb=" + rbContrast + ")"
                        + ", bright=" + brightVal + " (rb=" + rbBright + ")", null);
            }
        }

        if (qcomSaturationEnabled() && qcomSaturationKey != null) {
            int sat = qcomSaturationValue();
            setVendorTag(builder, qcomSaturationKey, sat);
            if (!saturationLogged) {
                saturationLogged = true;
                log.accept("Camera Qualcomm saturation applied: " + sat, null);
            }
        }
    }

    private Integer readIntTag(CaptureRequest.Builder builder, CaptureRequest.Key<Integer> key) {
        if (key == null) return null;
        try {
            Object val = getTag != null ? getTag.invoke(null, builder, key) : builder.get(key);
            return val instanceof Integer ? (Integer) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Float readFloatTag(CaptureRequest.Builder builder, CaptureRequest.Key<Float> key) {
        if (key == null) return null;
        try {
            Object val = getTag != null ? getTag.invoke(null, builder, key) : builder.get(key);
            return val instanceof Float ? (Float) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void installJpegQualityOverride(ClassLoader loader, SignalHooks.Installer installer,
                                            Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> paramDataClass = loader.loadClass("com.meizu.media.camera.data.ParamData");
        paramJpegQualityField = paramDataClass.getField("mJpegQuality");
        Class<?> taskClass = loader.loadClass("com.meizu.media.camera.process.Task");
        taskGetParamData = taskClass.getDeclaredMethod("getParamData");
        Class<?> engineClass = loader.loadClass("com.meizu.media.camera.process.ProcessTaskEngine");
        Method handleTask = engineClass.getDeclaredMethod("handleTaskExecute", taskClass);
        installer.hook(engineClass.getName(), "handleTaskExecute", chain -> {
            if (customJpegQualityEnabled()) {
                try {
                    Object task = chain.getArg(0);
                    Object paramData = task == null ? null : taskGetParamData.invoke(task);
                    if (paramData != null) {
                        int quality = customJpegQuality();
                        paramJpegQualityField.setInt(paramData, quality);
                        if (!qualityLogged) {
                            qualityLogged = true;
                            log.accept("Camera JPEG quality override applied: " + quality, null);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log.accept("Cannot override camera JPEG quality", error);
                }
            }
            return chain.proceed();
        }, taskClass);
        deoptimize.accept(handleTask);
        log.accept("Camera JPEG quality hook registered", null);
    }

    private void installShadowDesaturate(ClassLoader loader, SignalHooks.Installer installer,
                                         Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> watermarkMgr = loader.loadClass("com.meizu.media.camera.process.watermark.YuvWatermarkProcessMgr");
        Class<?> paramDataClass = loader.loadClass("com.meizu.media.camera.data.ParamData");
        Class<?> watermarkPkgClass = loader.loadClass("com.meizu.media.camera.process.watermark.WatermarkPackage");
        Class<?> effectDataClass = loader.loadClass("com.meizu.media.photoalgorithm.AdaptiveWatermarkHelper$WatermarkEffectData");
        watermarkEffectGetYuvData = effectDataClass.getDeclaredMethod("getYuvData");

        Class<?>[] args = {
                paramDataClass, watermarkPkgClass, effectDataClass,
                int.class, int.class, boolean.class, boolean.class
        };
        Method doWatermark = watermarkMgr.getDeclaredMethod("doWatermarkIfNeed", args);
        installer.hook(watermarkMgr.getName(), "doWatermarkIfNeed", chain -> {
            if (shadowDesaturateEnabled()) {
                try {
                    Object effectData = chain.getArg(2);
                    int width = (Integer) chain.getArg(3);
                    int height = (Integer) chain.getArg(4);
                    byte[] yuv = effectData == null ? null : (byte[]) watermarkEffectGetYuvData.invoke(effectData);
                    if (yuv != null && width > 1 && height > 1) {
                        int strength = shadowDesaturateStrength();
                        long startNs = System.nanoTime();
                        desaturateNv21Shadows(yuv, width, height, shadowDesatLut(strength));
                        if (!shadowDesatLogged) {
                            shadowDesatLogged = true;
                            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
                            log.accept("Camera shadow desaturation applied: strength=" + strength
                                    + "%, size=" + width + "x" + height + ", cost=" + elapsedMs + "ms", null);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log.accept("Cannot apply camera shadow desaturation", error);
                }
            }
            return chain.proceed();
        }, args);
        deoptimize.accept(doWatermark);
        for (Method method : watermarkMgr.getDeclaredMethods()) {
            if ("doWatermarkIfNeed$default".equals(method.getName())) {
                deoptimize.accept(method);
            }
        }
        log.accept("Camera shadow desaturation hook registered", null);
    }

    private int[] shadowDesatLut(int strengthPercent) {
        int[] lut = cachedShadowLut;
        if (lut != null && cachedShadowStrength == strengthPercent) {
            return lut;
        }
        int[] built = new int[256];
        double strength = strengthPercent / 100.0;
        for (int y = 0; y < 256; y++) {
            if (y >= SHADOW_DESAT_LUMA_KNEE) {
                built[y] = 256;
            } else {
                double t = y / (double) SHADOW_DESAT_LUMA_KNEE;
                double smooth = t * t * (3.0 - 2.0 * t);
                double scale = (1.0 - strength) + strength * smooth;
                int fixed = (int) Math.round(scale * 256.0);
                built[y] = Math.max(0, Math.min(256, fixed));
            }
        }
        cachedShadowLut = built;
        cachedShadowStrength = strengthPercent;
        return built;
    }

    private static void desaturateNv21Shadows(byte[] yuv, int width, int height, int[] lut) {
        int frameSize = width * height;
        int uvRows = height >> 1;
        int uvCols = width & ~1;
        if (frameSize <= 0 || yuv.length < frameSize + uvRows * width) {
            return;
        }
        for (int row = 0; row < uvRows; row++) {
            int yRow0 = (row << 1) * width;
            int yRow1 = yRow0 + width;
            int uvRow = frameSize + row * width;
            for (int col = 0; col < uvCols; col += 2) {
                int yAvg = ((yuv[yRow0 + col] & 0xFF)
                        + (yuv[yRow0 + col + 1] & 0xFF)
                        + (yuv[yRow1 + col] & 0xFF)
                        + (yuv[yRow1 + col + 1] & 0xFF)) >> 2;
                int scale = lut[yAvg];
                if (scale < 256) {
                    int uvIdx = uvRow + col;
                    int v = (yuv[uvIdx] & 0xFF) - 128;
                    int u = (yuv[uvIdx + 1] & 0xFF) - 128;
                    int newV = v == 0 ? 0 : (v > 0 ? ((v * scale + 128) >> 8) : -(((-v) * scale + 128) >> 8));
                    int newU = u == 0 ? 0 : (u > 0 ? ((u * scale + 128) >> 8) : -(((-u) * scale + 128) >> 8));
                    yuv[uvIdx] = (byte) (128 + newV);
                    yuv[uvIdx + 1] = (byte) (128 + newU);
                }
            }
        }
    }

    private void setVendorTag(CaptureRequest.Builder builder, CaptureRequest.Key<?> key, Object value) {
        if (key == null) return;
        try {
            if (setTag != null) {
                setTag.invoke(null, builder, key, value);
            } else {
                @SuppressWarnings("unchecked")
                CaptureRequest.Key<Object> raw = (CaptureRequest.Key<Object>) key;
                builder.set(raw, value);
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> CaptureRequest.Key<T> resolveKey(Class<?> owner, Object instance, String getter) {
        try {
            return (CaptureRequest.Key<T>) owner.getMethod(getter).invoke(instance);
        } catch (ReflectiveOperationException error) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> CaptureRequest.Key<T> createKey(String name, Class<T> type) {
        try {
            Constructor<?> ctor = CaptureRequest.Key.class.getConstructor(String.class, Class.class);
            return (CaptureRequest.Key<T>) ctor.newInstance(name, type);
        } catch (ReflectiveOperationException error) {
            return null;
        }
    }
}
