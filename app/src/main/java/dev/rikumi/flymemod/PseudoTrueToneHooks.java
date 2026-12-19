package dev.rikumi.flymemod;

import android.content.Context;
import android.database.ContentObserver;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class PseudoTrueToneHooks {
    private static final String SYSTEM_COLOR_TEMP_KEY = "flyme_color_temperature";
    private static final String NIGHT_DISPLAY_KEY = "night_display_activated";
    private static final int WARM_MIN_TEMP = -333; // 2/3 of -500 (full warm)
    private static final float STANDARD_THRESHOLD = 0.5f;
    private static final long EVENT_FLAG_DISPLAY_BRIGHTNESS = 1L << 3;

    private final ClassLoader loader;
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final BiConsumer<String, Throwable> log;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private Method brightnessFloatToProgress;
    private int seekbarMaxInt = 65535;
    private Method getBrightnessInfo;
    private Field infoBrightness, infoMin, infoMax;

    private Context appContext;
    private DisplayManager displayManager;
    private DisplayManager.DisplayListener displayListener;
    private ContentObserver brightnessObserver;
    private ContentObserver nightDisplayObserver;
    private boolean monitoring;
    private boolean wasEnabled;
    private boolean savedUserTempValid;
    private int savedUserTemp;
    private Integer lastAppliedTemp;

    PseudoTrueToneHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
                        BiConsumer<String, Throwable> log) {
        this.loader = loader;
        this.settings = settings;
        this.enabled = enabled;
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
                    if (enabled.getAsBoolean()) {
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

    void onSettingsChanged() {
        mainHandler.post(() -> {
            if (appContext == null) return;
            boolean active = enabled.getAsBoolean();
            if (active) {
                if (!wasEnabled) {
                    wasEnabled = true;
                    savedUserTemp = Settings.System.getInt(appContext.getContentResolver(), SYSTEM_COLOR_TEMP_KEY, 0);
                    savedUserTempValid = true;
                    lastAppliedTemp = null;
                }
                startMonitoring();
                updateFromCurrentDisplay();
            } else {
                stopMonitoring();
                if (wasEnabled) {
                    wasEnabled = false;
                    int restore = savedUserTempValid ? savedUserTemp : 0;
                    savedUserTempValid = false;
                    lastAppliedTemp = null;
                    writeColorTemperature(restore);
                }
            }
        });
    }

    private void startMonitoring() {
        if (monitoring || appContext == null) return;
        displayManager = appContext.getSystemService(DisplayManager.class);
        if (displayManager != null) {
            displayListener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int displayId) {}
                @Override public void onDisplayRemoved(int displayId) {}
                @Override public void onDisplayChanged(int displayId) {
                    if (displayId == Display.DEFAULT_DISPLAY && enabled.getAsBoolean()) {
                        updateFromCurrentDisplay();
                    }
                }
            };
            try {
                Method registerWithFlags = DisplayManager.class.getMethod(
                        "registerDisplayListener", DisplayManager.DisplayListener.class, Handler.class, long.class);
                registerWithFlags.invoke(displayManager, displayListener, mainHandler, EVENT_FLAG_DISPLAY_BRIGHTNESS);
            } catch (Throwable ignored) {
                displayManager.registerDisplayListener(displayListener, mainHandler);
            }
        }
        try {
            brightnessObserver = new ContentObserver(mainHandler) {
                @Override public void onChange(boolean selfChange) {
                    if (enabled.getAsBoolean()) updateFromCurrentDisplay();
                }
            };
            appContext.getContentResolver().registerContentObserver(
                    Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, brightnessObserver);
        } catch (Throwable t) {
            log.accept("Cannot observe screen brightness for pseudo True Tone", t);
        }
        try {
            nightDisplayObserver = new ContentObserver(mainHandler) {
                @Override public void onChange(boolean selfChange) {
                    if (enabled.getAsBoolean()) {
                        lastAppliedTemp = null;
                        updateFromCurrentDisplay();
                    }
                }
            };
            appContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(NIGHT_DISPLAY_KEY), false, nightDisplayObserver);
        } catch (Throwable ignored) {
        }
        monitoring = true;
    }

    private void stopMonitoring() {
        if (!monitoring) return;
        if (displayManager != null && displayListener != null) {
            try {
                displayManager.unregisterDisplayListener(displayListener);
            } catch (Throwable ignored) {
            }
        }
        if (appContext != null && brightnessObserver != null) {
            try {
                appContext.getContentResolver().unregisterContentObserver(brightnessObserver);
            } catch (Throwable ignored) {
            }
        }
        if (appContext != null && nightDisplayObserver != null) {
            try {
                appContext.getContentResolver().unregisterContentObserver(nightDisplayObserver);
            } catch (Throwable ignored) {
            }
        }
        displayListener = null;
        brightnessObserver = null;
        nightDisplayObserver = null;
        monitoring = false;
    }

    private void updateFromCurrentDisplay() {
        if (appContext == null || !enabled.getAsBoolean()) return;
        if (isNightDisplayActive()) return;
        Display display = displayManager != null ? displayManager.getDisplay(Display.DEFAULT_DISPLAY) : null;
        if (display != null && display.getState() != Display.STATE_ON) return;

        float fraction = readBrightnessFraction(display);
        if (Float.isNaN(fraction)) return;
        applyForFraction(fraction);
    }

    private void applyForLinearBrightness(float linearBrightness) {
        if (appContext == null || !enabled.getAsBoolean() || isNightDisplayActive()) return;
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
        if (lastAppliedTemp != null && lastAppliedTemp == target) {
            int current = Settings.System.getInt(appContext.getContentResolver(), SYSTEM_COLOR_TEMP_KEY, target);
            if (current == target) return;
        }
        lastAppliedTemp = target;
        writeColorTemperature(target);
    }

    static int computeColorTemperature(float brightnessFraction) {
        float clamped = Math.max(0f, Math.min(1f, brightnessFraction));
        if (clamped >= STANDARD_THRESHOLD) return 0;
        float warmFactor = 1f - (clamped / STANDARD_THRESHOLD);
        return Math.round(WARM_MIN_TEMP * warmFactor);
    }

    private boolean isNightDisplayActive() {
        if (appContext == null) return false;
        try {
            return Settings.Secure.getInt(appContext.getContentResolver(), NIGHT_DISPLAY_KEY, 0) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void writeColorTemperature(int value) {
        if (appContext == null) return;
        try {
            Settings.System.putInt(appContext.getContentResolver(), SYSTEM_COLOR_TEMP_KEY, value);
        } catch (Throwable t) {
            log.accept("Cannot update flyme_color_temperature", t);
        }
    }
}
