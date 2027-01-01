package dev.rikumi.flymemod;

import android.content.Context;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

final class PseudoTrueToneHooks {
    private static final String TAG = "FlymeMod";
    private static final String SYSTEM_COLOR_TEMP_KEY = "flyme_color_temperature";
    private static final String STEPOS_COLOR_TEMP_KEY = "stepos_color_temperature";
    private volatile String resolvedColorTempKey;
    private static final String NIGHT_DISPLAY_KEY = "night_display_activated";

    // 模式 1：基于亮度（原伪原彩显示）
    private static final int WARM_MIN_TEMP = -333; // 2/3 of -500 (full warm)
    private static final float STANDARD_THRESHOLD = 0.5f;
    private static final long EVENT_FLAG_DISPLAY_BRIGHTNESS = 1L << 3;

    // 模式 2：基于色温传感器（移植自 OPPO 环境色自适应算法）
    private static final float MIN_VALID_CCT = 500f;
    private static final float MAX_VALID_CCT = 20000f;
    private static final float JUMP_ABS_THRESHOLD = 2000f;
    private static final float JUMP_REL_THRESHOLD = 0.35f;
    private static final float JUMP_CLUSTER_TOLERANCE = 800f;
    private static final int JUMP_CONFIRM_FRAMES = 3;
    private static final int FAST_STABLE_WINDOW = 3;
    private static final int NORMAL_STABLE_WINDOW = 10;
    private static final float STABLE_DEADZONE_K = 150f;
    private static final float CCT_CHANGE_DEADBAND_K = 500f;
    private static final int LUX_WINDOW_SIZE = 10;
    private static final float LOW_LUX_ENTER = 30f;
    private static final float LOW_LUX_EXIT = 70f;
    private static final long LOW_LUX_LOCK_DELAY_MS = 60_000L;
    private static final float LOW_LUX_TARGET_SCREEN_CCT = 5300f;
    private static final float HIGH_LUX_FAST_RAMP = 300f;
    private static final int MIN_TEMP_WRITE_DELTA = 12;
    private static final int SLOW_RAMP_STEP = 40;
    private static final long SLOW_RAMP_INTERVAL_MS = 2500L;
    private static final int SENSOR_MIN_FLYME_TEMP = -500;
    private static final int SENSOR_MAX_FLYME_TEMP = 450;

    // OPPO DefaultConfig.XS -> YS_FOR_TRUE_TONE (环境 CCT -> 目标屏幕白点 CCT)
    private static final float[] AMBIENT_CCT_XS = {
            2500f, 2750f, 3000f, 3250f, 3500f, 3750f, 4000f, 4250f,
            4500f, 4750f, 5000f, 5250f, 5500f, 5750f, 6000f, 6250f,
            6500f, 6750f, 7000f, 7250f, 7500f, 7750f, 8000f, 8250f,
            8500f, 8750f, 9000f, 9250f, 9500f, 9750f, 10000f
    };
    private static final float[] TARGET_SCREEN_CCT_YS = {
            5150f, 5150f, 5150f, 5238f, 5294f, 5394f, 5450f, 5530f,
            5640f, 5750f, 5850f, 6030f, 6250f, 6450f, 6650f, 6800f,
            6950f, 7050f, 7150f, 7200f, 7230f, 7260f, 7270f, 7285f,
            7305f, 7318f, 7330f, 7350f, 7350f, 7450f, 7450f
    };

    // 魅族 FlymeColorTemperatureTintController 实测系数标定（目标屏幕白点 CCT -> flyme_color_temperature）
    private static final float[] FLYME_CALIB_CCT = {
            5156f, 5300f, 5500f, 5750f, 6000f, 6250f,
            6503f, 6750f, 7000f, 7250f, 7449f, 7774f
    };
    private static final float[] FLYME_CALIB_TEMP = {
            -500f, -444f, -368f, -274f, -182f, -91f,
            0f, 101f, 206f, 313f, 400f, 500f
    };

    private final ClassLoader loader;
    private final Consumer<Context> settings;
    private final IntSupplier modeSupplier;
    private final BiConsumer<String, Throwable> log;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private Method brightnessFloatToProgress;
    private int seekbarMaxInt = 65535;
    private Method getBrightnessInfo;
    private Field infoBrightness, infoMin, infoMax;

    private Context appContext;
    private DisplayManager displayManager;
    private DisplayManager.DisplayListener brightnessDisplayListener;
    private ContentObserver brightnessObserver;
    private ContentObserver nightDisplayObserver;
    private boolean brightnessMonitoring;

    // 传感器模式状态
    private SensorManager sensorManager;
    private Sensor cctSensor;
    private Sensor proximitySensor;
    private DisplayManager.DisplayListener sensorDisplayListener;
    private boolean sensorMonitoring;
    private boolean sensorsRegistered;
    private boolean proximityNear;
    private boolean needEffectiveImmediately = true;
    private float gateCct = -1f;
    private float jumpAnchorCct = -1f;
    private int jumpConfirmCount;
    private float stableCct = -1f;
    private int stableDirection;
    private int stableCount;
    private float stableSum;
    private int stableNoiseCount;
    private float appliedAmbientCct = -1f;
    private final float[] luxWindow = new float[LUX_WINDOW_SIZE];
    private int luxWindowIndex;
    private int luxWindowCount;
    private long lowLuxStartElapsed = -1L;
    private boolean lowLuxLocked;
    private int rampTargetTemp;
    private boolean rampScheduled;

    private int activeMode = ModuleSettings.TRUE_TONE_OFF;
    private boolean savedUserTempValid;
    private int savedUserTemp;
    private Integer lastAppliedTemp;

    private final Runnable slowRampRunnable = new Runnable() {
        @Override public void run() {
            rampScheduled = false;
            if (activeMode != ModuleSettings.TRUE_TONE_SENSOR || appContext == null) return;
            if (isNightDisplayActive() || !isScreenOn()) return;
            int current = lastAppliedTemp != null
                    ? lastAppliedTemp
                    : Settings.System.getInt(appContext.getContentResolver(), SYSTEM_COLOR_TEMP_KEY, 0);
            int diff = rampTargetTemp - current;
            if (Math.abs(diff) <= SLOW_RAMP_STEP) {
                commitColorTemperature(rampTargetTemp);
            } else {
                int next = current + (diff > 0 ? SLOW_RAMP_STEP : -SLOW_RAMP_STEP);
                commitColorTemperature(next);
                rampScheduled = true;
                mainHandler.postDelayed(this, SLOW_RAMP_INTERVAL_MS);
            }
        }
    };

    private final SensorEventListener sensorEventListener = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent event) {
            if (activeMode != ModuleSettings.TRUE_TONE_SENSOR || event == null || event.values == null) return;
            if (proximitySensor != null && event.sensor == proximitySensor) {
                float dist = event.values.length > 0 ? event.values[0] : proximitySensor.getMaximumRange();
                float maxRange = proximitySensor.getMaximumRange();
                proximityNear = dist <= 0.01f || (maxRange > 0f && dist < Math.min(maxRange, 5f));
                return;
            }
            if (cctSensor != null && event.sensor == cctSensor) {
                onCctSample(event.values);
            }
        }

        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    PseudoTrueToneHooks(ClassLoader loader, Consumer<Context> settings, IntSupplier modeSupplier,
                        BiConsumer<String, Throwable> log) {
        this.loader = loader;
        this.settings = settings;
        this.modeSupplier = modeSupplier;
        this.log = log;
        resolveBrightnessHelpers();
    }

    private void resolveBrightnessHelpers() {
        try {
            Class<?> utils = loader.loadClass("com.android.settingslib.display.BrightnessUtils");
            brightnessFloatToProgress = utils.getMethod("brightnessFloatToProgress", float.class);
            Field maxField = utils.getField("SEEKBAR_MAX_INT");
            int val = maxField.getInt(null);
            if (val > 0) seekbarMaxInt = val;
        } catch (Throwable ignored) {
        }
        try {
            getBrightnessInfo = Display.class.getMethod("getBrightnessInfo");
            Class<?> infoClass = Class.forName("android.hardware.display.BrightnessInfo", false, loader);
            infoBrightness = infoClass.getField("brightness");
            infoMin = infoClass.getField("brightnessMinimum");
            infoMax = infoClass.getField("brightnessMaximum");
        } catch (Throwable ignored) {
        }
    }

    void install(SignalHooks.Installer installer) {
        installer.hook("com.android.systemui.settings.brightness.BrightnessController", "updateSlider", chain -> {
            Object result = chain.proceed();
            Object controller = chain.getThisObject();
            try {
                Field ctxField = controller.getClass().getField("mContext");
                Object ctx = ctxField.get(controller);
                if (ctx instanceof Context context) {
                    attachContext(context);
                    if (effectiveMode() == ModuleSettings.TRUE_TONE_BRIGHTNESS) {
                        float brightness = ((Number) chain.getArg(0)).floatValue();
                        applyForLinearBrightness(brightness);
                    }
                }
            } catch (Throwable ignored) {
            }
            return result;
        }, float.class, boolean.class);

        installer.hook("com.android.systemui.statusbar.phone.CentralSurfacesImpl", "start", chain -> {
            Object result = chain.proceed();
            try {
                Field ctxField = chain.getThisObject().getClass().getField("mContext");
                Object ctx = ctxField.get(chain.getThisObject());
                if (ctx instanceof Context context) attachContext(context);
            } catch (Throwable ignored) {
            }
            return result;
        });
    }

    void attachContext(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        boolean firstAttach = (appContext == null);
        appContext = app;
        if (firstAttach) {
            settings.accept(app);
            onSettingsChanged();
        }
    }

    private int effectiveMode() {
        int requested = modeSupplier.getAsInt();
        if (requested == ModuleSettings.TRUE_TONE_BRIGHTNESS) {
            return ModuleSettings.TRUE_TONE_BRIGHTNESS;
        }
        if (requested == ModuleSettings.TRUE_TONE_SENSOR) {
            return (appContext != null && TrueToneSensorSupport.hasColorTempSensor(appContext))
                    ? ModuleSettings.TRUE_TONE_SENSOR
                    : ModuleSettings.TRUE_TONE_OFF;
        }
        return ModuleSettings.TRUE_TONE_OFF;
    }

    void onSettingsChanged() {
        mainHandler.post(() -> {
            if (appContext == null) return;
            int targetMode = effectiveMode();
            int previousMode = activeMode;
            if (targetMode == previousMode) {
                if (targetMode == ModuleSettings.TRUE_TONE_BRIGHTNESS) {
                    startBrightnessMonitoring();
                    updateFromCurrentDisplay();
                } else if (targetMode == ModuleSettings.TRUE_TONE_SENSOR) {
                    startSensorMonitoring();
                }
                return;
            }

            if (previousMode == ModuleSettings.TRUE_TONE_BRIGHTNESS) {
                stopBrightnessMonitoring();
            } else if (previousMode == ModuleSettings.TRUE_TONE_SENSOR) {
                stopSensorMonitoring();
            }

            if (previousMode == ModuleSettings.TRUE_TONE_OFF && targetMode != ModuleSettings.TRUE_TONE_OFF) {
                savedUserTemp = Settings.System.getInt(appContext.getContentResolver(), colorTempKey(), 0);
                savedUserTempValid = true;
            }

            activeMode = targetMode;
            lastAppliedTemp = null;

            if (targetMode == ModuleSettings.TRUE_TONE_OFF) {
                if (previousMode != ModuleSettings.TRUE_TONE_OFF) {
                    int restore = savedUserTempValid ? savedUserTemp : 0;
                    savedUserTempValid = false;
                    writeColorTemperature(restore);
                    Log.i(TAG, "TrueTone disabled, restored flyme_color_temperature=" + restore);
                }
            } else if (targetMode == ModuleSettings.TRUE_TONE_BRIGHTNESS) {
                startBrightnessMonitoring();
                updateFromCurrentDisplay();
                Log.i(TAG, "TrueTone switched to brightness mode");
            } else if (targetMode == ModuleSettings.TRUE_TONE_SENSOR) {
                startSensorMonitoring();
                Log.i(TAG, "TrueTone switched to color temperature sensor mode");
            }
        });
    }

    // ---------- 公共护眼监听 ----------

    private void ensureNightDisplayObserver() {
        if (nightDisplayObserver != null || appContext == null) return;
        try {
            nightDisplayObserver = new ContentObserver(mainHandler) {
                @Override public void onChange(boolean selfChange) {
                    if (activeMode == ModuleSettings.TRUE_TONE_BRIGHTNESS) {
                        lastAppliedTemp = null;
                        updateFromCurrentDisplay();
                    } else if (activeMode == ModuleSettings.TRUE_TONE_SENSOR) {
                        syncSensorRegistration();
                    }
                }
            };
            appContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(NIGHT_DISPLAY_KEY), false, nightDisplayObserver);
        } catch (Throwable ignored) {
        }
    }

    private void removeNightDisplayObserverIfIdle() {
        if (brightnessMonitoring || sensorMonitoring || nightDisplayObserver == null || appContext == null) return;
        try {
            appContext.getContentResolver().unregisterContentObserver(nightDisplayObserver);
        } catch (Throwable ignored) {
        }
        nightDisplayObserver = null;
    }

    // ---------- 模式 1：基于亮度 ----------

    private void startBrightnessMonitoring() {
        if (brightnessMonitoring || appContext == null) return;
        displayManager = appContext.getSystemService(DisplayManager.class);
        if (displayManager != null) {
            brightnessDisplayListener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int displayId) {}
                @Override public void onDisplayRemoved(int displayId) {}
                @Override public void onDisplayChanged(int displayId) {
                    if (displayId == Display.DEFAULT_DISPLAY && activeMode == ModuleSettings.TRUE_TONE_BRIGHTNESS) {
                        updateFromCurrentDisplay();
                    }
                }
            };
            try {
                Method registerWithFlags = DisplayManager.class.getMethod(
                        "registerDisplayListener", DisplayManager.DisplayListener.class, Handler.class, long.class);
                registerWithFlags.invoke(displayManager, brightnessDisplayListener, mainHandler, EVENT_FLAG_DISPLAY_BRIGHTNESS);
            } catch (Throwable ignored) {
                displayManager.registerDisplayListener(brightnessDisplayListener, mainHandler);
            }
        }
        try {
            brightnessObserver = new ContentObserver(mainHandler) {
                @Override public void onChange(boolean selfChange) {
                    if (activeMode == ModuleSettings.TRUE_TONE_BRIGHTNESS) updateFromCurrentDisplay();
                }
            };
            appContext.getContentResolver().registerContentObserver(
                    Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, brightnessObserver);
        } catch (Throwable t) {
            log.accept("Cannot observe screen brightness for True Tone", t);
        }
        brightnessMonitoring = true;
        ensureNightDisplayObserver();
    }

    private void stopBrightnessMonitoring() {
        if (!brightnessMonitoring) return;
        if (displayManager != null && brightnessDisplayListener != null) {
            try {
                displayManager.unregisterDisplayListener(brightnessDisplayListener);
            } catch (Throwable ignored) {
            }
        }
        if (appContext != null && brightnessObserver != null) {
            try {
                appContext.getContentResolver().unregisterContentObserver(brightnessObserver);
            } catch (Throwable ignored) {
            }
        }
        brightnessDisplayListener = null;
        brightnessObserver = null;
        brightnessMonitoring = false;
        removeNightDisplayObserverIfIdle();
    }

    private void updateFromCurrentDisplay() {
        if (appContext == null || activeMode != ModuleSettings.TRUE_TONE_BRIGHTNESS) return;
        if (isNightDisplayActive()) return;
        if (!isScreenOn()) return;
        Display display = displayManager != null ? displayManager.getDisplay(Display.DEFAULT_DISPLAY) : null;
        float fraction = readBrightnessFraction(display);
        if (Float.isNaN(fraction)) return;
        applyForFraction(fraction);
    }

    private void applyForLinearBrightness(float linearBrightness) {
        if (appContext == null || activeMode != ModuleSettings.TRUE_TONE_BRIGHTNESS || isNightDisplayActive()) return;
        if (Float.isNaN(linearBrightness) || linearBrightness < 0f) return;
        float fraction = linearToFraction(linearBrightness, 0f, 1f);
        if (!Float.isNaN(fraction)) applyForFraction(fraction);
    }

    private float readBrightnessFraction(Display display) {
        if (display != null && getBrightnessInfo != null && infoBrightness != null) {
            try {
                Object info = getBrightnessInfo.invoke(display);
                if (info != null) {
                    float val = infoBrightness.getFloat(info);
                    float min = infoMin != null ? infoMin.getFloat(info) : 0f;
                    float max = infoMax != null ? infoMax.getFloat(info) : 1f;
                    if (!Float.isNaN(val) && val >= 0f) {
                        return linearToFraction(val, min, max);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            int raw = Settings.System.getInt(appContext.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1);
            if (raw >= 0) {
                float maxRaw = raw > 255 ? 10000f : 255f;
                return Math.max(0f, Math.min(1f, raw / maxRaw));
            }
        } catch (Throwable ignored) {
        }
        return Float.NaN;
    }

    private float linearToFraction(float val, float min, float max) {
        if (brightnessFloatToProgress != null && seekbarMaxInt > 0) {
            try {
                int progress = ((Number) brightnessFloatToProgress.invoke(null, val)).intValue();
                return Math.max(0f, Math.min(1f, progress / (float) seekbarMaxInt));
            } catch (Throwable ignored) {
            }
        }
        float effectiveMax = max > min ? max : 1f;
        float norm = Math.max(0f, Math.min(1f, (val - min) / (effectiveMax - min)));
        float scaled = norm * 12f;
        float gamma = scaled <= 1f
                ? (float) (Math.sqrt(scaled) * 0.5)
                : (float) (Math.log(scaled - 0.28466892) * 0.17883277 + 0.5599107);
        return Math.max(0f, Math.min(1f, gamma));
    }

    private void applyForFraction(float fraction) {
        int target = computeColorTemperature(fraction);
        commitColorTemperature(target);
    }

    static int computeColorTemperature(float brightnessFraction) {
        float clamped = Math.max(0f, Math.min(1f, brightnessFraction));
        if (clamped >= STANDARD_THRESHOLD) return 0;
        float warmFactor = 1f - (clamped / STANDARD_THRESHOLD);
        return Math.round(WARM_MIN_TEMP * warmFactor);
    }

    // ---------- 模式 2：基于色温传感器（OPPO 环境色自适应移植） ----------

    private void startSensorMonitoring() {
        if (sensorMonitoring || appContext == null) return;
        sensorManager = appContext.getSystemService(SensorManager.class);
        displayManager = appContext.getSystemService(DisplayManager.class);
        cctSensor = TrueToneSensorSupport.findColorTempSensor(appContext);
        if (sensorManager == null || cctSensor == null) {
            Log.w(TAG, "Color temperature sensor unavailable, cannot start sensor TrueTone");
            return;
        }
        proximitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        resetSensorFilterState(true);

        if (displayManager != null) {
            sensorDisplayListener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int displayId) {}
                @Override public void onDisplayRemoved(int displayId) {}
                @Override public void onDisplayChanged(int displayId) {
                    if (displayId == Display.DEFAULT_DISPLAY && activeMode == ModuleSettings.TRUE_TONE_SENSOR) {
                        syncSensorRegistration();
                    }
                }
            };
            displayManager.registerDisplayListener(sensorDisplayListener, mainHandler);
        }

        sensorMonitoring = true;
        ensureNightDisplayObserver();
        syncSensorRegistration();
    }

    private void stopSensorMonitoring() {
        if (!sensorMonitoring) return;
        cancelSlowRamp();
        unregisterSensors();
        if (displayManager != null && sensorDisplayListener != null) {
            try {
                displayManager.unregisterDisplayListener(sensorDisplayListener);
            } catch (Throwable ignored) {
            }
        }
        sensorDisplayListener = null;
        sensorMonitoring = false;
        removeNightDisplayObserverIfIdle();
    }

    private void syncSensorRegistration() {
        if (!sensorMonitoring || activeMode != ModuleSettings.TRUE_TONE_SENSOR) return;
        boolean shouldListen = isScreenOn() && !isNightDisplayActive();
        if (shouldListen && !sensorsRegistered) {
            resetSensorFilterState(true);
            registerSensors();
        } else if (!shouldListen && sensorsRegistered) {
            cancelSlowRamp();
            unregisterSensors();
        }
    }

    private void registerSensors() {
        if (sensorsRegistered || sensorManager == null || cctSensor == null) return;
        try {
            boolean ok = sensorManager.registerListener(
                    sensorEventListener, cctSensor, SensorManager.SENSOR_DELAY_NORMAL, mainHandler);
            if (!ok) {
                log.accept("Failed to register color temperature sensor: " + cctSensor.getName(), null);
                return;
            }
            if (proximitySensor != null) {
                sensorManager.registerListener(
                        sensorEventListener, proximitySensor, SensorManager.SENSOR_DELAY_NORMAL, mainHandler);
            }
            sensorsRegistered = true;
            Log.i(TAG, "TrueTone registered sensor: " + cctSensor.getName() + " (" + cctSensor.getStringType() + ")");
        } catch (Throwable t) {
            log.accept("Cannot register color temperature sensor", t);
        }
    }

    private void unregisterSensors() {
        if (!sensorsRegistered || sensorManager == null) return;
        try {
            sensorManager.unregisterListener(sensorEventListener);
        } catch (Throwable ignored) {
        }
        sensorsRegistered = false;
        proximityNear = false;
    }

    private void resetSensorFilterState(boolean fastImmediate) {
        proximityNear = false;
        needEffectiveImmediately = fastImmediate;
        gateCct = -1f;
        jumpAnchorCct = -1f;
        jumpConfirmCount = 0;
        stableCct = -1f;
        stableDirection = 0;
        stableCount = 0;
        stableSum = 0f;
        stableNoiseCount = 0;
        luxWindowIndex = 0;
        luxWindowCount = 0;
        lowLuxStartElapsed = -1L;
        lowLuxLocked = false;
    }

    private void onCctSample(float[] values) {
        if (values.length == 0 || proximityNear || isNightDisplayActive() || !isScreenOn()) return;
        float cct = values[0];
        float lux = values.length >= 2 ? values[1] : -1f;
        if (Float.isNaN(cct) || cct < MIN_VALID_CCT || cct > MAX_VALID_CCT) return;

        // 1. 维护照度滑动窗口（10 帧均值）
        float avgLux = -1f;
        if (!Float.isNaN(lux) && lux >= 0f) {
            luxWindow[luxWindowIndex] = lux;
            luxWindowIndex = (luxWindowIndex + 1) % LUX_WINDOW_SIZE;
            if (luxWindowCount < LUX_WINDOW_SIZE) luxWindowCount++;
            float sum = 0f;
            for (int i = 0; i < luxWindowCount; i++) sum += luxWindow[i];
            avgLux = sum / luxWindowCount;
        }

        // 2. 低光暗场冻结与 60s 后锁暖（5300K），回升至 70 lux 解锁
        long now = SystemClock.elapsedRealtime();
        if (avgLux >= 0f) {
            if (avgLux <= LOW_LUX_ENTER) {
                if (lowLuxStartElapsed < 0L) {
                    lowLuxStartElapsed = now;
                }
                if (!lowLuxLocked && now - lowLuxStartElapsed >= LOW_LUX_LOCK_DELAY_MS) {
                    lowLuxLocked = true;
                    appliedAmbientCct = -1f;
                    applyTargetScreenCct(LOW_LUX_TARGET_SCREEN_CCT, avgLux, false);
                    return;
                }
                if (lowLuxLocked) {
                    return;
                }
                // 首次启动且从未写过色温时，允许先完成一次快速收敛；已有有效色温则在 60s 内冻结
                if (lastAppliedTemp != null && !needEffectiveImmediately) {
                    return;
                }
            } else if (avgLux >= LOW_LUX_EXIT) {
                lowLuxStartElapsed = -1L;
                if (lowLuxLocked) {
                    lowLuxLocked = false;
                    needEffectiveImmediately = true;
                    stableCct = -1f;
                    stableCount = 0;
                    stableSum = 0f;
                }
            }
        }

        // 3. 异常跳变门限 + 3 帧聚类确认（过滤单帧毛刺）
        if (gateCct > 0f) {
            float absDiff = Math.abs(cct - gateCct);
            if (absDiff > JUMP_ABS_THRESHOLD && absDiff / gateCct > JUMP_REL_THRESHOLD) {
                if (jumpConfirmCount == 0 || Math.abs(cct - jumpAnchorCct) > JUMP_CLUSTER_TOLERANCE) {
                    jumpAnchorCct = cct;
                    jumpConfirmCount = 1;
                    return;
                }
                jumpConfirmCount++;
                if (jumpConfirmCount < JUMP_CONFIRM_FRAMES) {
                    return;
                }
                gateCct = cct;
                jumpConfirmCount = 0;
                jumpAnchorCct = -1f;
            } else {
                gateCct = cct;
                jumpConfirmCount = 0;
                jumpAnchorCct = -1f;
            }
        } else {
            gateCct = cct;
        }

        // 4. 单侧稳定队列（首次/亮屏 3 帧快速收敛，日常 10 帧防抖，允许 1 帧噪声）
        int window = needEffectiveImmediately ? FAST_STABLE_WINDOW : NORMAL_STABLE_WINDOW;
        if (stableCct <= 0f) {
            stableSum += cct;
            stableCount++;
            if (stableCount >= window) {
                float mean = stableSum / stableCount;
                stableCct = mean;
                stableCount = 0;
                stableSum = 0f;
                stableDirection = 0;
                stableNoiseCount = 0;
                onStableAmbientCct(mean, avgLux);
            }
            return;
        }

        float deltaFromStable = cct - stableCct;
        if (Math.abs(deltaFromStable) < STABLE_DEADZONE_K) {
            stableNoiseCount++;
            if (stableNoiseCount >= 2) {
                stableCount = 0;
                stableSum = 0f;
                stableDirection = 0;
                stableNoiseCount = 0;
            }
            return;
        }

        int dir = deltaFromStable > 0f ? 1 : -1;
        if (stableDirection == 0 || stableDirection == dir) {
            stableDirection = dir;
            stableSum += cct;
            stableCount++;
            stableNoiseCount = 0;
            if (stableCount >= window) {
                float mean = stableSum / stableCount;
                stableCct = mean;
                stableCount = 0;
                stableSum = 0f;
                stableDirection = 0;
                stableNoiseCount = 0;
                onStableAmbientCct(mean, avgLux);
            }
        } else {
            stableNoiseCount++;
            if (stableNoiseCount >= 2) {
                stableDirection = dir;
                stableSum = cct;
                stableCount = 1;
                stableNoiseCount = 0;
            }
        }
    }

    private void onStableAmbientCct(float ambientCct, float avgLux) {
        boolean immediate = needEffectiveImmediately || appliedAmbientCct <= 0f;
        if (!immediate && Math.abs(ambientCct - appliedAmbientCct) < CCT_CHANGE_DEADBAND_K) {
            return;
        }
        appliedAmbientCct = ambientCct;
        needEffectiveImmediately = false;
        float targetScreenCct = mapAmbientCctToScreenCct(ambientCct);
        applyTargetScreenCct(targetScreenCct, avgLux, immediate);
    }

    private void applyTargetScreenCct(float targetScreenCct, float avgLux, boolean immediate) {
        int targetTemp = mapScreenCctToFlymeTemp(targetScreenCct);
        int current = lastAppliedTemp != null
                ? lastAppliedTemp
                : Settings.System.getInt(appContext.getContentResolver(), SYSTEM_COLOR_TEMP_KEY, 0);
        if (!immediate && Math.abs(targetTemp - current) < MIN_TEMP_WRITE_DELTA) {
            return;
        }
        Log.i(TAG, String.format(java.util.Locale.ROOT,
                "TrueTone sensor update: ambient=%.0fK avgLux=%.1f -> screen=%.0fK -> flyme=%d (immediate=%b)",
                appliedAmbientCct, avgLux, targetScreenCct, targetTemp, immediate));

        cancelSlowRamp();
        if (immediate || avgLux >= HIGH_LUX_FAST_RAMP || Math.abs(targetTemp - current) <= SLOW_RAMP_STEP) {
            // 直接写入，交由 Flyme ColorDisplayService 原生 3000ms 硬件渐变平滑过渡
            commitColorTemperature(targetTemp);
        } else {
            rampTargetTemp = targetTemp;
            int next = current + (targetTemp > current ? SLOW_RAMP_STEP : -SLOW_RAMP_STEP);
            commitColorTemperature(next);
            rampScheduled = true;
            mainHandler.postDelayed(slowRampRunnable, SLOW_RAMP_INTERVAL_MS);
        }
    }

    private void cancelSlowRamp() {
        if (rampScheduled) {
            mainHandler.removeCallbacks(slowRampRunnable);
            rampScheduled = false;
        }
    }

    static float mapAmbientCctToScreenCct(float ambientCct) {
        return interpolateTable(ambientCct, AMBIENT_CCT_XS, TARGET_SCREEN_CCT_YS);
    }

    static int mapScreenCctToFlymeTemp(float screenCct) {
        float raw = interpolateTable(screenCct, FLYME_CALIB_CCT, FLYME_CALIB_TEMP);
        return Math.max(SENSOR_MIN_FLYME_TEMP, Math.min(SENSOR_MAX_FLYME_TEMP, Math.round(raw)));
    }

    private static float interpolateTable(float x, float[] xs, float[] ys) {
        if (x <= xs[0]) return ys[0];
        int last = xs.length - 1;
        if (x >= xs[last]) return ys[last];
        for (int i = 0; i < last; i++) {
            if (x <= xs[i + 1]) {
                float span = xs[i + 1] - xs[i];
                if (span <= 0f) return ys[i];
                float t = (x - xs[i]) / span;
                return ys[i] + (ys[i + 1] - ys[i]) * t;
            }
        }
        return ys[last];
    }

    // ---------- 公共读写工具 ----------

    private boolean isScreenOn() {
        Display display = displayManager != null ? displayManager.getDisplay(Display.DEFAULT_DISPLAY) : null;
        return display == null || display.getState() == Display.STATE_ON;
    }

    private boolean isNightDisplayActive() {
        if (appContext == null) return false;
        try {
            return Settings.Secure.getInt(appContext.getContentResolver(), NIGHT_DISPLAY_KEY, 0) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String colorTempKey() {
        String key = resolvedColorTempKey;
        if (key != null) return key;
        if (appContext != null) {
            try {
                if (Settings.System.getString(appContext.getContentResolver(), STEPOS_COLOR_TEMP_KEY) != null) {
                    resolvedColorTempKey = STEPOS_COLOR_TEMP_KEY;
                    return STEPOS_COLOR_TEMP_KEY;
                }
            } catch (Throwable ignored) {}
        }
        resolvedColorTempKey = SYSTEM_COLOR_TEMP_KEY;
        return SYSTEM_COLOR_TEMP_KEY;
    }

    private void commitColorTemperature(int target) {
        if (appContext == null) return;
        String key = colorTempKey();
        if (lastAppliedTemp != null && lastAppliedTemp == target) {
            int current = Settings.System.getInt(appContext.getContentResolver(), key, target);
            if (current == target) return;
        }
        lastAppliedTemp = target;
        writeColorTemperature(target);
    }

    private void writeColorTemperature(int value) {
        if (appContext == null) return;
        String key = colorTempKey();
        try {
            Settings.System.putInt(appContext.getContentResolver(), key, value);
        } catch (Throwable t) {
            log.accept("Cannot update " + key, t);
        }
    }
}
