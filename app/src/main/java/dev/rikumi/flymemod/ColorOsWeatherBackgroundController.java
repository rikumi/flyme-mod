package dev.rikumi.flymemod;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.graphics.RenderEffect;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import dalvik.system.InMemoryDexClassLoader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.function.BiConsumer;

/** Hosts the ColorOS 15 OpenGL weather effect engine inside Meizu Weather's background view. */
final class ColorOsWeatherBackgroundController {
    private static final String ENGINE_DEX_ASSET = "coloros_weather_engine.dex";
    private static final int PAGE_HEIGHT_DIMEN_ID = 0x7f070aca;
    private static final float PAGE_HEIGHT_DP = 248f;

    // ColorOS 15 WeatherScreenType constants
    static final int SCREEN_SUN_DAY = 1;
    static final int SCREEN_HAIL = 2;
    static final int SCREEN_CLOUDY = 4;
    static final int SCREEN_OVERCAST = 5;
    static final int SCREEN_LIGHT_RAIN = 6;
    static final int SCREEN_MIDDLE_RAIN = 7;
    static final int SCREEN_HEAVY_RAIN = 8;
    static final int SCREEN_THUNDERSHOWER = 9;
    static final int SCREEN_LIGHT_SNOW = 10;
    static final int SCREEN_MIDDLE_SNOW = 11;
    static final int SCREEN_HEAVY_SNOW = 12;
    static final int SCREEN_FOG = 13;
    static final int SCREEN_SAND_DUST = 14;
    static final int SCREEN_SMOG = 15;
    static final int SCREEN_THUNDERSTORM = 16;
    static final int SCREEN_SLEET = 17;
    static final int SCREEN_THUNDERSHOWER_HAIL = 18;
    static final int SCREEN_WIND = 19;
    static final int SCREEN_STORM = 20;

    private static volatile Engine cachedEngine;
    private static final Object ENGINE_LOCK = new Object();

    private final Engine engine;
    private final TextureView view;
    private final Activity hostActivity;
    private final Application.ActivityLifecycleCallbacks lifecycleCallbacks;
    private final BiConsumer<String, Throwable> log;

    private int lastScreenType = -1;
    private int lastPageIndex = 0;
    private int lastCurrentMin = -1;
    private int lastSunriseMin = 390;
    private int lastSunsetMin = 1080;
    private int lastWindBucket = 0;
    private int lastPmValue = 0;
    private boolean released;
    private boolean resumed;

    private ColorOsWeatherBackgroundController(Engine engine, TextureView view, Activity hostActivity,
                                               BiConsumer<String, Throwable> log) {
        this.engine = engine;
        this.view = view;
        this.hostActivity = hostActivity;
        this.log = log;
        if (hostActivity != null && hostActivity.getApplication() != null) {
            lifecycleCallbacks = new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity a, Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityResumed(Activity a) {
                    if (a == hostActivity) resume();
                }
                @Override public void onActivityPaused(Activity a) {
                    if (a == hostActivity) pause();
                }
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle out) {}
                @Override public void onActivityDestroyed(Activity a) {
                    if (a == hostActivity) release();
                }
            };
            hostActivity.getApplication().registerActivityLifecycleCallbacks(lifecycleCallbacks);
        } else {
            lifecycleCallbacks = null;
        }
    }

    static ColorOsWeatherBackgroundController create(Context hostContext, Activity hostActivity,
                                                     BiConsumer<String, Throwable> log) {
        try {
            Context moduleContext = hostContext.createPackageContext(
                    "dev.rikumi.flymemod", Context.CONTEXT_IGNORE_SECURITY);
            Engine engine = ensureEngine(moduleContext.getAssets());
            if (engine == null) return null;
            ModuleAssetContext wrapped = new ModuleAssetContext(hostContext, moduleContext.getAssets());
            engine.gdxLiteInit.invoke(null, wrapped);
            TextureView textureView = (TextureView) engine.weatherTextureViewCtor.newInstance(wrapped, null);
            textureView.setOpaque(true);
            int pageHeightPx = Math.round(PAGE_HEIGHT_DP * hostContext.getResources().getDisplayMetrics().density);
            engine.setPageHeight.invoke(textureView, pageHeightPx);
            return new ColorOsWeatherBackgroundController(engine, textureView, hostActivity, log);
        } catch (Throwable t) {
            log.accept("Cannot create ColorOS 15 weather background view", t);
            return null;
        }
    }

    TextureView view() {
        return view;
    }

    void setRenderEffect(RenderEffect effect) {
        if (!released) view.setRenderEffect(effect);
    }

    void setScrollOffset(float scrollFraction) {
        if (released) return;
        try {
            float clamped = Math.max(0f, Math.min(1f, scrollFraction));
            float shiftPx = -clamped * 72f * view.getResources().getDisplayMetrics().density;
            view.setTranslationY(shiftPx);
        } catch (Throwable ignored) {}
    }

    void resume() {
        if (released || resumed) return;
        resumed = true;
        try {
            engine.onResume.invoke(view);
        } catch (Throwable t) {
            log.accept("Cannot resume ColorOS weather background", t);
        }
    }

    void pause() {
        if (released || !resumed) return;
        resumed = false;
        try {
            engine.onPause.invoke(view);
        } catch (Throwable t) {
            log.accept("Cannot pause ColorOS weather background", t);
        }
    }

    void release() {
        if (released) return;
        released = true;
        resumed = false;
        if (hostActivity != null && lifecycleCallbacks != null && hostActivity.getApplication() != null) {
            try {
                hostActivity.getApplication().unregisterActivityLifecycleCallbacks(lifecycleCallbacks);
            } catch (Throwable ignored) {}
        }
        try {
            engine.release.invoke(view);
        } catch (Throwable ignored) {}
        if (view.getParent() instanceof ViewGroup parent) {
            parent.removeView(view);
        }
    }

    void updateFromWeatherBean(Object bean, int pageIndex) {
        if (released || bean == null) return;
        try {
            Object value = invokeNoArg(bean, "getValue");
            if (value == null) return;
            Object realtime = invokeNoArg(value, "getRealtime");
            if (realtime == null) return;
            Object city = invokeNoArg(value, "getCity");
            Object pm25Obj = invokeNoArg(value, "getPm25");

            String img = stringOrEmpty(invokeNoArg(realtime, "getImg"));
            String weatherDesc = stringOrEmpty(invokeNoArg(realtime, "getWeather"));
            String sunriseStr = stringOrEmpty(invokeNoArg(realtime, "getSun_rise_time"));
            String sunsetStr = stringOrEmpty(invokeNoArg(realtime, "getSun_down_time"));
            String wsStr = stringOrEmpty(invokeNoArg(realtime, "getWs"));
            String tzId = city != null ? stringOrEmpty(invokeNoArg(city, "getIanatimezone")) : "";
            String aqiStr = pm25Obj != null ? stringOrEmpty(invokeNoArg(pm25Obj, "getAqi")) : "";

            int sunriseMin = parseHourMinute(sunriseStr, 390);
            int sunsetMin = parseHourMinute(sunsetStr, 1080);
            if (sunsetMin <= sunriseMin) {
                sunriseMin = 390;
                sunsetMin = 1080;
            }
            TimeZone tz = !TextUtils.isEmpty(tzId) ? TimeZone.getTimeZone(tzId) : TimeZone.getDefault();
            Calendar cal = Calendar.getInstance(tz);
            int currentMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);

            int screenType = mapMeizuCodeToColorOs(parseIntSafe(img, -1), weatherDesc);
            int windBucket = parseWindBucket(wsStr);
            int pmValue = parseIntSafe(aqiStr, 0);

            applyEffect(screenType, currentMin, sunriseMin, sunsetMin, windBucket, pmValue, pageIndex);
        } catch (Throwable t) {
            log.accept("Cannot update ColorOS weather background from WeatherModelBean", t);
        }
    }

    void updateFromMeizuBgCode(int meizuBgCode, int pageIndex) {
        if (released || meizuBgCode < 0) return;
        int screenType = mapMeizuCodeToColorOs(meizuBgCode, "");
        int sunriseMin = 390;
        int sunsetMin = 1080;
        int currentMin;
        if (meizuBgCode == 100 || meizuBgCode == 102) {
            currentMin = sunriseMin + 30; // Sunrise period
        } else if (meizuBgCode == 101 || meizuBgCode == 103) {
            currentMin = sunsetMin - 30; // Sunset period
        } else if (isMeizuNightBgCode(meizuBgCode)) {
            currentMin = sunsetMin + 120; // Night period
        } else {
            Calendar cal = Calendar.getInstance();
            int nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
            // If Meizu specifically selected a daytime bg code, keep inside daytime band
            if (nowMin >= sunriseMin && nowMin < sunsetMin) {
                currentMin = nowMin;
            } else {
                currentMin = 720;
            }
        }
        applyEffect(screenType, currentMin, sunriseMin, sunsetMin, 0, 0, pageIndex);
    }

    private void applyEffect(int screenType, int currentMin, int sunriseMin, int sunsetMin,
                             int windBucket, int pmValue, int pageIndex) {
        if (released) return;
        boolean same = screenType == lastScreenType
                && pageIndex == lastPageIndex
                && Math.abs(currentMin - lastCurrentMin) <= 2
                && sunriseMin == lastSunriseMin
                && sunsetMin == lastSunsetMin
                && windBucket == lastWindBucket
                && pmValue == lastPmValue;
        if (same) return;
        lastScreenType = screenType;
        lastPageIndex = pageIndex;
        lastCurrentMin = currentMin;
        lastSunriseMin = sunriseMin;
        lastSunsetMin = sunsetMin;
        lastWindBucket = windBucket;
        lastPmValue = pmValue;

        try {
            Object timeInfo = engine.timeInfoCtor.newInstance();
            engine.setSunriseTime.invoke(timeInfo, sunriseMin);
            engine.setSunsetTime.invoke(timeInfo, sunsetMin);
            engine.setCurrentTime.invoke(timeInfo, currentMin);

            Object windLevel = engine.windLevels[Math.max(0, Math.min(engine.windLevels.length - 1, windBucket))];
            Object additionInfo = engine.additionInfoCtor.newInstance(windLevel, timeInfo, pmValue);

            view.post(() -> {
                if (released) return;
                try {
                    engine.doWeatherUpdateAnim.invoke(view, screenType, additionInfo, pageIndex);
                    if (!resumed && view.isAttachedToWindow()) {
                        resume();
                    }
                } catch (Throwable t) {
                    log.accept("Cannot dispatch ColorOS weather update animation", t);
                }
            });
        } catch (Throwable t) {
            log.accept("Cannot build ColorOS weather effect parameters", t);
        }
    }

    private static boolean isMeizuNightBgCode(int code) {
        return switch (code) {
            case 30, 31, 32, 33, 34, 35, 36, 46, 104, 105, 109, 110 -> true;
            default -> false;
        };
    }

    static int mapMeizuCodeToColorOs(int code, String desc) {
        switch (code) {
            case 0, 30, 100, 101:
                return SCREEN_SUN_DAY;
            case 1, 31, 102, 103, 99:
                return SCREEN_CLOUDY;
            case 2, 104:
                return SCREEN_OVERCAST;
            case 3, 7, 19, 21, 33:
                return SCREEN_LIGHT_RAIN;
            case 8, 22:
                return SCREEN_MIDDLE_RAIN;
            case 9, 10, 11, 12, 23, 24, 25, 105:
                return SCREEN_HEAVY_RAIN;
            case 4, 109:
                return SCREEN_THUNDERSHOWER;
            case 5:
                return SCREEN_THUNDERSHOWER_HAIL;
            case 6:
                return SCREEN_SLEET;
            case 13, 14, 26, 34:
                return SCREEN_LIGHT_SNOW;
            case 15, 27:
                return SCREEN_MIDDLE_SNOW;
            case 16, 17, 28, 110:
                return SCREEN_HEAVY_SNOW;
            case 18, 32, 49, 57, 58:
                return SCREEN_FOG;
            case 20, 29, 35, 36:
                return SCREEN_SAND_DUST;
            case 45, 46, 53, 54, 55, 56:
                return SCREEN_SMOG;
            default:
                break;
        }
        String text = desc != null ? desc : "";
        if (text.contains("雷") && text.contains("雹")) return SCREEN_THUNDERSHOWER_HAIL;
        if (text.contains("雷")) return SCREEN_THUNDERSHOWER;
        if (text.contains("冰雹")) return SCREEN_HAIL;
        if (text.contains("雨夹雪")) return SCREEN_SLEET;
        if (text.contains("暴雨") || text.contains("大雨")) return SCREEN_HEAVY_RAIN;
        if (text.contains("中雨")) return SCREEN_MIDDLE_RAIN;
        if (text.contains("雨")) return SCREEN_LIGHT_RAIN;
        if (text.contains("暴雪") || text.contains("大雪")) return SCREEN_HEAVY_SNOW;
        if (text.contains("中雪")) return SCREEN_MIDDLE_SNOW;
        if (text.contains("雪")) return SCREEN_LIGHT_SNOW;
        if (text.contains("雾")) return SCREEN_FOG;
        if (text.contains("霾")) return SCREEN_SMOG;
        if (text.contains("沙") || text.contains("尘")) return SCREEN_SAND_DUST;
        if (text.contains("台风") || text.contains("风暴") || text.contains("飓风")) return SCREEN_STORM;
        if (text.contains("风")) return SCREEN_WIND;
        if (text.contains("阴")) return SCREEN_OVERCAST;
        if (text.contains("云")) return SCREEN_CLOUDY;
        return SCREEN_SUN_DAY;
    }

    private static int parseHourMinute(String text, int fallback) {
        if (TextUtils.isEmpty(text)) return fallback;
        String[] parts = text.trim().split(":");
        if (parts.length < 2) return fallback;
        int h = parseIntSafe(parts[0], -1);
        int m = parseIntSafe(parts[1], -1);
        if (h < 0 || h > 23 || m < 0 || m > 59) return fallback;
        return h * 60 + m;
    }

    private static int parseWindBucket(String ws) {
        if (TextUtils.isEmpty(ws)) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < ws.length(); i++) {
            char c = ws.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
            else if (digits.length() > 0) break;
        }
        int level = parseIntSafe(digits.toString(), 0);
        if (level >= 6) return 2;
        if (level >= 4) return 1;
        return 0;
    }

    private static int parseIntSafe(String s, int fallback) {
        if (TextUtils.isEmpty(s)) return fallback;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            return target.getClass().getMethod(name).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String stringOrEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static Engine ensureEngine(AssetManager moduleAssets) throws Exception {
        Engine existing = cachedEngine;
        if (existing != null) return existing;
        synchronized (ENGINE_LOCK) {
            if (cachedEngine != null) return cachedEngine;
            byte[] dexBytes;
            try (InputStream is = moduleAssets.open(ENGINE_DEX_ASSET)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(65536, is.available()));
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) >= 0) {
                    if (n > 0) out.write(buf, 0, n);
                }
                dexBytes = out.toByteArray();
            }
            ClassLoader cl = new InMemoryDexClassLoader(
                    ByteBuffer.wrap(dexBytes),
                    ColorOsWeatherBackgroundController.class.getClassLoader());
            cachedEngine = new Engine(cl);
            return cachedEngine;
        }
    }

    private static final class Engine {
        final Method gdxLiteInit;
        final Constructor<?> weatherTextureViewCtor;
        final Method setPageHeight;
        final Method doWeatherUpdateAnim;
        final Method onResume;
        final Method onPause;
        final Method release;
        final Constructor<?> timeInfoCtor;
        final Method setSunriseTime, setSunsetTime, setCurrentTime;
        final Constructor<?> additionInfoCtor;
        final Object[] windLevels;

        Engine(ClassLoader cl) throws Exception {
            Class<?> gdxLite = cl.loadClass("com.oplusos.gdxlite.GdxLite");
            gdxLiteInit = gdxLite.getMethod("init", Context.class);

            Class<?> viewCls = cl.loadClass("com.oplus.weathereffect.WeatherTextureView");
            Class<?> additionCls = cl.loadClass("com.oplus.weathereffect.AdditionInfo");
            Class<?> timeCls = cl.loadClass("com.oplus.weathereffect.TimeInfo");
            Class<?> windCls = cl.loadClass("com.oplus.weathereffect.WindLevel");

            weatherTextureViewCtor = viewCls.getConstructor(Context.class, android.util.AttributeSet.class);
            setPageHeight = viewCls.getMethod("setPageHeight", int.class);
            doWeatherUpdateAnim = viewCls.getMethod("doWeatherUpdateAnim", int.class, additionCls, int.class);
            onResume = viewCls.getMethod("onResume");
            onPause = viewCls.getMethod("onPause");
            release = viewCls.getMethod("release");

            timeInfoCtor = timeCls.getConstructor();
            setSunriseTime = timeCls.getMethod("setSunriseTime", int.class);
            setSunsetTime = timeCls.getMethod("setSunsetTime", int.class);
            setCurrentTime = timeCls.getMethod("setCurrentTime", int.class);

            additionInfoCtor = additionCls.getConstructor(windCls, timeCls, int.class);
            Object[] constants = windCls.getEnumConstants();
            Object light = constants != null && constants.length > 0 ? constants[0] : null;
            Object middle = constants != null && constants.length > 1 ? constants[1] : light;
            Object heavy = constants != null && constants.length > 2 ? constants[2] : middle;
            if (constants != null) {
                for (Object c : constants) {
                    String name = String.valueOf(c).toUpperCase(Locale.ROOT);
                    if (name.contains("LIGHT")) light = c;
                    else if (name.contains("MID")) middle = c;
                    else if (name.contains("HEAVY") || name.contains("STRONG")) heavy = c;
                }
            }
            windLevels = new Object[]{light, middle, heavy};
        }
    }

    private static final class ModuleAssetContext extends ContextWrapper {
        private final AssetManager moduleAssets;
        private final Resources proxiedResources;

        ModuleAssetContext(Context base, AssetManager moduleAssets) {
            super(base);
            this.moduleAssets = moduleAssets;
            Resources baseRes = base.getResources();
            this.proxiedResources = new Resources(
                    moduleAssets, baseRes.getDisplayMetrics(), baseRes.getConfiguration()) {
                @Override
                public int getDimensionPixelSize(int id) throws NotFoundException {
                    if (id == PAGE_HEIGHT_DIMEN_ID) {
                        return Math.round(PAGE_HEIGHT_DP * getDisplayMetrics().density);
                    }
                    try {
                        return super.getDimensionPixelSize(id);
                    } catch (NotFoundException e) {
                        return baseRes.getDimensionPixelSize(id);
                    }
                }
            };
        }

        @Override
        public AssetManager getAssets() {
            return moduleAssets;
        }

        @Override
        public Resources getResources() {
            return proxiedResources;
        }
    }
}
