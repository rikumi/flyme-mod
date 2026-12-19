package dev.rikumi.flymemod;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import org.json.JSONObject;

final class LockscreenDateHooks {
    private static final String FLYME_LOCK_CLOCK = "com.flyme.keyguard.clock.FlymeDigitalClockLockScreen";
    private static final String FLYME_LOCK_CLOCK_EXT = "com.flyme.keyguard.clock.FlymeDigitalClockForLockScreenExt";
    private static final String LEGACY_LOCK_CLOCK = "com.flyme.keyguard.clock.DigitalClockAndWeatherForLockScreen";
    private static final String LEGACY_LOCK_CLOCK_EXT = "com.flyme.keyguard.clock.DigitalClockForLockScreenExt";
    private static final String AOD_CLOCK_VIEW = "com.flyme.aod.view.ClockView";
    private static final String AOD_BASIC = "com.flyme.aod.view.AODBasicView";
    private static final String AOD_MODEL = "com.flyme.aod.model.AODModelImpl";
    private static final Uri OUTSIDE_WEATHER_URI = Uri.parse("content://com.meizu.flyme.weather.outsideprovider");
    private static final String WEATHER_SERVICE_ACTION = "com.meizu.flyme.weather.common.IWeatherInformationService";
    private static final String WEATHER_STUB = "com.meizu.flyme.weather.common.IWeatherInformationService$Stub";
    private static final long WEATHER_REFRESH_INTERVAL_MS = 5L * 60L * 1000L;

    private final ClassLoader loader;
    private final Consumer<Context> settings;
    private final BooleanSupplier sinkEnabled;
    private final IntSupplier sinkDp;
    private final BooleanSupplier textSizeEnabled;
    private final IntSupplier textSizeSp;
    private final BooleanSupplier weatherEnabled;
    private final BiConsumer<String, Throwable> log;

    private final LockClockBinding flymeBinding;
    private final LockClockBinding legacyBinding;
    private final Field aodClockDateBox, aodClockDateFirst, aodClockDateLast, aodClockAmPm, aodClockLunar;
    private final Field aodBasicDate, aodBasicWeek, aodBasicLunar;
    private final Method weatherStubAsInterface, weatherGetWidgetInfo, weatherGetPosInfo;

    private final Map<View, LockClockState> flymeLockClocks = new WeakHashMap<>();
    private final Map<View, LockClockState> legacyLockClocks = new WeakHashMap<>();
    private final Map<View, AodClockState> aodClockViews = new WeakHashMap<>();
    private final Map<View, AodBasicState> aodBasicViews = new WeakHashMap<>();
    private final Set<TextView> managedDateViews = Collections.newSetFromMap(new WeakHashMap<>());
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService weatherExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "FlymeMod-Weather");
        t.setDaemon(true);
        return t;
    });

    private Context appContext;
    private volatile WeatherSnapshot latestWeather;
    private volatile Object weatherService;
    private boolean weatherBound;
    private boolean weatherReceiverRegistered;
    private boolean weatherTimerRunning;
    private volatile boolean weatherFetching;
    private final Runnable weatherRefreshTask = new Runnable() {
        @Override public void run() {
            if (!weatherEnabled.getAsBoolean() || appContext == null) {
                weatherTimerRunning = false;
                return;
            }
            fetchSystemWeather();
            mainHandler.postDelayed(this, WEATHER_REFRESH_INTERVAL_MS);
        }
    };
    private final ServiceConnection weatherConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            try {
                weatherService = weatherStubAsInterface != null ? weatherStubAsInterface.invoke(null, service) : null;
                if (weatherService != null) fetchSystemWeather();
            } catch (Throwable t) {
                log.accept("Cannot bind Flyme weather interface", t);
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            weatherService = null;
        }
    };
    private final BroadcastReceiver weatherReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (weatherEnabled.getAsBoolean()) fetchSystemWeather();
        }
    };

    LockscreenDateHooks(ClassLoader loader, Consumer<Context> settings,
                        BooleanSupplier sinkEnabled, IntSupplier sinkDp,
                        BooleanSupplier textSizeEnabled, IntSupplier textSizeSp,
                        BooleanSupplier weatherEnabled, BiConsumer<String, Throwable> log) {
        this.loader = loader;
        this.settings = settings;
        this.sinkEnabled = sinkEnabled;
        this.sinkDp = sinkDp;
        this.textSizeEnabled = textSizeEnabled;
        this.textSizeSp = textSizeSp;
        this.weatherEnabled = weatherEnabled;
        this.log = log;

        flymeBinding = resolveLockBinding(loader, FLYME_LOCK_CLOCK, false);
        legacyBinding = resolveLockBinding(loader, LEGACY_LOCK_CLOCK, true);

        Field acBox = null, acFirst = null, acLast = null, acAmPm = null, acLunar = null;
        try {
            Class<?> c = loader.loadClass(AOD_CLOCK_VIEW);
            acBox = field(c, "mDateBoxAndKeyguardLunar");
            acFirst = field(c, "mDateViewFirst");
            acLast = field(c, "mDateViewLast");
            acAmPm = field(c, "mAmPm");
            acLunar = field(c, "mFlymeLunarDateView");
        } catch (ReflectiveOperationException ignored) {
        }
        aodClockDateBox = acBox;
        aodClockDateFirst = acFirst;
        aodClockDateLast = acLast;
        aodClockAmPm = acAmPm;
        aodClockLunar = acLunar;

        Field abDate = null, abWeek = null, abLunar = null;
        try {
            Class<?> c = loader.loadClass(AOD_BASIC);
            abDate = field(c, "mDate");
            abWeek = field(c, "mWeek");
            abLunar = field(c, "mLunarDate");
        } catch (ReflectiveOperationException ignored) {
        }
        aodBasicDate = abDate;
        aodBasicWeek = abWeek;
        aodBasicLunar = abLunar;

        Method asInterface = null, getWidget = null, getPos = null;
        try {
            Class<?> stub = loader.loadClass(WEATHER_STUB);
            asInterface = stub.getMethod("asInterface", IBinder.class);
            Class<?> iface = loader.loadClass(WEATHER_SERVICE_ACTION);
            getWidget = iface.getMethod("getWidgetCityWeatherInfo");
            try {
                getPos = iface.getMethod("getPositioningCityWeatherInfo");
            } catch (NoSuchMethodException ignored) {
            }
        } catch (ReflectiveOperationException ignored) {
        }
        weatherStubAsInterface = asInterface;
        weatherGetWidgetInfo = getWidget;
        weatherGetPosInfo = getPos;
    }

    private static LockClockBinding resolveLockBinding(ClassLoader loader, String className, boolean legacy) {
        try {
            Class<?> c = loader.loadClass(className);
            Field box = field(c, "mDateBoxAndKeyguardLunar");
            Field first = field(c, "mDateViewFirst");
            Field last = field(c, "mDateViewLast");
            Field amPm = field(c, "mAmPm");
            Field lunar = field(c, "mKeyguardLunarView");
            Field lunarEnable = optionalField(c, "mLunarEnable");
            Method setLunar = legacy
                    ? optionalMethod(c, "updateKeyguardLunarVisible", boolean.class)
                    : optionalMethod(c, "setLunarVisible", boolean.class);
            return new LockClockBinding(className, c, box, first, last, amPm, lunar, lunarEnable, setLunar, legacy);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getField(name);
        f.setAccessible(true);
        return f;
    }

    private static Field optionalField(Class<?> c, String name) {
        try {
            Field f = c.getField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Method optionalMethod(Class<?> c, String name, Class<?>... params) {
        try {
            Method m = c.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        if (flymeBinding != null) {
            installLockHooks(installer, deoptimize, flymeBinding, FLYME_LOCK_CLOCK_EXT, flymeLockClocks);
        }
        if (legacyBinding != null) {
            installLockHooks(installer, deoptimize, legacyBinding, LEGACY_LOCK_CLOCK_EXT, legacyLockClocks);
        }
        if (aodClockDateBox != null) {
            installAodClockHooks(installer, deoptimize);
        }
        if (aodBasicDate != null) {
            installAodBasicHooks(installer);
        }
        try {
            Class<?> beanClass = loader.loadClass("com.flyme.aod.bean.WidgetWeatherBean");
            installer.hook(AOD_MODEL, "handleWeatherUpdateWithBean", chain -> {
                Object result = chain.proceed();
                Object bean = chain.getArg(0);
                if (bean != null) {
                    WeatherSnapshot snapshot = parseBean(bean);
                    if (snapshot != null) {
                        latestWeather = snapshot;
                        mainHandler.post(this::refreshWeatherViews);
                    }
                }
                return result;
            }, beanClass);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private void installLockHooks(SignalHooks.Installer installer, Consumer<Method> deoptimize,
                                  LockClockBinding binding, String extClassName,
                                  Map<View, LockClockState> map) {
        String base = binding.className;
        for (String method : new String[]{"onFinishInflate", "onAttachedToWindow", "loadNormalModeView", "setThemeValues"}) {
            if (optionalMethod(binding.type, method) != null) {
                installer.hook(base, method, chain -> {
                    Object result = chain.proceed();
                    applyLockClock((View) chain.getThisObject(), binding, map);
                    return result;
                });
            }
        }
        if (optionalMethod(binding.type, "onConfigurationChanged", Configuration.class) != null) {
            installer.hook(base, "onConfigurationChanged", chain -> {
                Object result = chain.proceed();
                applyLockClock((View) chain.getThisObject(), binding, map);
                return result;
            }, Configuration.class);
        }
        if (optionalMethod(binding.type, "updateColors", int.class) != null) {
            installer.hook(base, "updateColors", chain -> {
                Object result = chain.proceed();
                applyLockClock((View) chain.getThisObject(), binding, map);
                return result;
            }, int.class);
        }
        if (optionalMethod(binding.type, "setTranslationY", float.class) != null) {
            installer.hook(base, "setTranslationY", chain -> {
                View clock = (View) chain.getThisObject();
                float requested = ((Number) chain.getArg(0)).floatValue();
                settings.accept(clock.getContext());
                LockClockState state = stateFor(map, clock);
                state.baseTranslationY = requested;
                float offset = sinkEnabled.getAsBoolean() ? dp(clock.getContext(), sinkDp.getAsInt()) : 0f;
                return chain.proceed(new Object[]{requested + offset});
            }, float.class);
        }
        if (optionalMethod(binding.type, "checkTextSize", TextView.class) != null) {
            installer.hook(base, "checkTextSize", chain -> {
                View clock = (View) chain.getThisObject();
                settings.accept(clock.getContext());
                Object arg = chain.getArg(0);
                if (textSizeEnabled.getAsBoolean() && arg instanceof TextView tv && managedDateViews.contains(tv)) {
                    return null;
                }
                return chain.proceed();
            }, TextView.class);
        }
        if (binding.setLunarVisible != null) {
            String lunarMethod = binding.setLunarVisible.getName();
            installer.hook(base, lunarMethod, chain -> {
                View clock = (View) chain.getThisObject();
                boolean requested = Boolean.TRUE.equals(chain.getArg(0));
                settings.accept(clock.getContext());
                LockClockState state = stateFor(map, clock);
                state.lastLunarVisible = requested;
                state.lunarStateCaptured = true;
                if (weatherEnabled.getAsBoolean()) {
                    Object lunar = binding.lunar.get(clock);
                    if (lunar instanceof View v) v.setVisibility(View.GONE);
                    return null;
                }
                return chain.proceed();
            }, boolean.class);
        }
        try {
            Class<?> ext = loader.loadClass(extClassName);
            if (optionalMethod(ext, "setTimePosition", int.class) != null) {
                installer.hook(extClassName, "setTimePosition", chain -> {
                    Object result = chain.proceed();
                    applyLockClock((View) chain.getThisObject(), binding, map);
                    return result;
                }, int.class);
            }
            for (Method m : ext.getDeclaredMethods()) {
                if (m.getName().equals("setTimePosition") || m.getName().equals("updateTimeLayout")
                        || m.getName().equals("setThemeValues")) {
                    deoptimize.accept(m);
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
        for (Method m : binding.type.getDeclaredMethods()) {
            String n = m.getName();
            if (n.equals("loadNormalModeView") || n.equals("setThemeValues")
                    || n.equals("onConfigurationChanged") || n.equals("updateColors")
                    || n.equals("checkTextSize") || n.equals("setLunarVisible")
                    || n.equals("updateKeyguardLunarVisible") || n.equals("updateLockTimeData")
                    || n.equals("onAttachedToWindow")) {
                deoptimize.accept(m);
            }
        }
    }

    private void installAodClockHooks(SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        try {
            Class<?> c = loader.loadClass(AOD_CLOCK_VIEW);
            for (String method : new String[]{"onFinishInflate", "onAttachedToWindow"}) {
                if (optionalMethod(c, method) != null) {
                    installer.hook(AOD_CLOCK_VIEW, method, chain -> {
                        Object result = chain.proceed();
                        applyAodClock((View) chain.getThisObject());
                        return result;
                    });
                }
            }
            if (optionalMethod(c, "onConfigurationChanged", Configuration.class) != null) {
                installer.hook(AOD_CLOCK_VIEW, "onConfigurationChanged", chain -> {
                    Object result = chain.proceed();
                    applyAodClock((View) chain.getThisObject());
                    return result;
                }, Configuration.class);
            }
            if (optionalMethod(c, "updateTimePosition", int.class) != null) {
                installer.hook(AOD_CLOCK_VIEW, "updateTimePosition", chain -> {
                    Object result = chain.proceed();
                    applyAodClock((View) chain.getThisObject());
                    return result;
                }, int.class);
            }
            try {
                Class<?> clockData = loader.loadClass("com.flyme.aod.bean.ClockData");
                if (optionalMethod(c, "updateLayout", clockData) != null) {
                    installer.hook(AOD_CLOCK_VIEW, "updateLayout", chain -> {
                        Object result = chain.proceed();
                        applyAodClock((View) chain.getThisObject());
                        return result;
                    }, clockData);
                }
            } catch (ReflectiveOperationException ignored) {
            }
            try {
                Class<?> listenerClass = loader.loadClass(AOD_CLOCK_VIEW + "$1");
                Field outerField = listenerClass.getDeclaredField("this$0");
                outerField.setAccessible(true);
                installer.hook(AOD_CLOCK_VIEW + "$1", "onDensityOrFontScaleChanged", chain -> {
                    Object result = chain.proceed();
                    Object outer = outerField.get(chain.getThisObject());
                    if (outer instanceof View v) applyAodClock(v);
                    return result;
                });
            } catch (ReflectiveOperationException ignored) {
            }
            for (Method m : c.getDeclaredMethods()) {
                String n = m.getName();
                if (n.equals("onAttachedToWindow") || n.equals("updateLayout")
                        || n.equals("updateTimePosition") || n.equals("onConfigurationChanged")) {
                    deoptimize.accept(m);
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private void installAodBasicHooks(SignalHooks.Installer installer) {
        for (String method : new String[]{"onFinishInflate", "onAttachedToWindow", "updateView"}) {
            installer.hook(AOD_BASIC, method, chain -> {
                Object result = chain.proceed();
                applyAodBasic((View) chain.getThisObject());
                return result;
            });
        }
        installer.hook(AOD_BASIC, "updateDate", chain -> {
            Object result = chain.proceed();
            applyAodBasic((View) chain.getThisObject());
            return result;
        }, String.class, String.class, CharSequence.class);
    }

    void refreshAll() {
        mainHandler.post(() -> {
            syncWeatherClient();
            if (flymeBinding != null) {
                for (View clock : new ArrayList<>(flymeLockClocks.keySet())) {
                    if (clock != null) applyLockClock(clock, flymeBinding, flymeLockClocks);
                }
            }
            if (legacyBinding != null) {
                for (View clock : new ArrayList<>(legacyLockClocks.keySet())) {
                    if (clock != null) applyLockClock(clock, legacyBinding, legacyLockClocks);
                }
            }
            for (View aod : new ArrayList<>(aodClockViews.keySet())) {
                if (aod != null) applyAodClock(aod);
            }
            for (View aod : new ArrayList<>(aodBasicViews.keySet())) {
                if (aod != null) applyAodBasic(aod);
            }
        });
    }

    private void applyLockClock(View clock, LockClockBinding binding, Map<View, LockClockState> map) {
        if (clock == null || binding == null) return;
        try {
            Context context = clock.getContext();
            if (context == null) return;
            appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            settings.accept(context);
            syncWeatherClient();

            LockClockState state = stateFor(map, clock);
            LinearLayout container = (LinearLayout) binding.dateBoxAndLunar.get(clock);
            TextView dateFirst = (TextView) binding.dateFirst.get(clock);
            TextView dateLast = (TextView) binding.dateLast.get(clock);
            TextView amPm = (TextView) binding.amPm.get(clock);
            TextView lunar = (TextView) binding.lunar.get(clock);

            ensureUnclipped(clock, container);

            // 1. Date vertical sink
            if (container != null) {
                float offset = sinkEnabled.getAsBoolean() ? dp(context, sinkDp.getAsInt()) : 0f;
                container.setTranslationY(state.baseTranslationY + offset);
            }

            // 2. Date text size
            applyTextSize(state.firstMetrics, dateFirst, context);
            applyTextSize(state.lastMetrics, dateLast, context);
            applyTextSize(state.amPmMetrics, amPm, context);
            applyTextSize(state.lunarMetrics, lunar, context);

            // 3. Weather next to lockscreen date & lunar hiding
            boolean showWeather = weatherEnabled.getAsBoolean();
            if (lunar != null) {
                if (showWeather) {
                    if (!state.lunarStateCaptured && !state.weatherWasEnabled) {
                        state.lastLunarVisible = lunar.getVisibility() == View.VISIBLE;
                        state.lunarStateCaptured = true;
                    }
                    lunar.setVisibility(View.GONE);
                } else if (state.weatherWasEnabled) {
                    boolean restore = state.lastLunarVisible;
                    if (!state.lunarStateCaptured && binding.lunarEnable != null) {
                        restore = binding.lunarEnable.getBoolean(clock);
                    }
                    if (binding.setLunarVisible != null) {
                        binding.setLunarVisible.invoke(clock, restore);
                    } else {
                        lunar.setVisibility(restore ? View.VISIBLE : View.GONE);
                    }
                }
            }
            state.weatherWasEnabled = showWeather;
            updateLockWeatherView(state, container, dateFirst, showWeather);
        } catch (Throwable t) {
            log.accept("Cannot apply lockscreen date customizations", t);
        }
    }

    private void applyAodClock(View aod) {
        if (aod == null || aodClockDateBox == null) return;
        try {
            Context context = aod.getContext();
            if (context == null) return;
            settings.accept(context);
            AodClockState state = aodClockViews.computeIfAbsent(aod, ignored -> new AodClockState());
            LinearLayout container = (LinearLayout) aodClockDateBox.get(aod);
            TextView dateFirst = (TextView) aodClockDateFirst.get(aod);
            TextView dateLast = (TextView) aodClockDateLast.get(aod);
            TextView amPm = (TextView) aodClockAmPm.get(aod);
            TextView lunar = (TextView) aodClockLunar.get(aod);

            ensureUnclipped(aod, container);
            float offset = sinkEnabled.getAsBoolean() ? dp(context, sinkDp.getAsInt()) : 0f;
            applyBaseTranslation(state.containerTrans, container, offset);

            applyTextSize(state.firstMetrics, dateFirst, context);
            applyTextSize(state.lastMetrics, dateLast, context);
            applyTextSize(state.amPmMetrics, amPm, context);
            applyTextSize(state.lunarMetrics, lunar, context);
        } catch (Throwable t) {
            log.accept("Cannot apply AOD ClockView date customizations", t);
        }
    }

    private void applyAodBasic(View aod) {
        if (aod == null || aodBasicDate == null) return;
        try {
            Context context = aod.getContext();
            if (context == null) return;
            settings.accept(context);
            AodBasicState state = aodBasicViews.computeIfAbsent(aod, ignored -> new AodBasicState());
            TextView date = (TextView) aodBasicDate.get(aod);
            TextView week = (TextView) aodBasicWeek.get(aod);
            TextView lunar = (TextView) aodBasicLunar.get(aod);

            ensureUnclipped(aod, null);
            float offset = sinkEnabled.getAsBoolean() ? dp(context, sinkDp.getAsInt()) : 0f;
            applyBaseTranslation(state.dateTrans, date, offset);
            applyBaseTranslation(state.weekTrans, week, offset);
            applyBaseTranslation(state.lunarTrans, lunar, offset);

            applyTextSize(state.dateMetrics, date, context);
            applyTextSize(state.weekMetrics, week, context);
            applyTextSize(state.lunarMetrics, lunar, context);
        } catch (Throwable t) {
            log.accept("Cannot apply AOD basic date customizations", t);
        }
    }

    private void applyBaseTranslation(BaseFloat holder, View view, float offset) {
        if (view == null) return;
        if (!holder.captured) {
            holder.value = view.getTranslationY();
            holder.captured = true;
        }
        view.setTranslationY(holder.value + offset);
    }

    private void applyTextSize(TextMetrics metrics, TextView view, Context context) {
        if (view == null) return;
        managedDateViews.add(view);
        if (!metrics.captured) {
            metrics.textSizePx = view.getTextSize();
            metrics.lineHeight = view.getLineHeight();
            metrics.captured = true;
        }
        if (textSizeEnabled.getAsBoolean()) {
            int sp = ModuleSettings.lockDateTextSizeSp(textSizeSp.getAsInt());
            float px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, context.getResources().getDisplayMetrics());
            if (Math.abs(view.getTextSize() - px) > 0.25f) {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
            }
            int targetLineHeight = Math.round(px * 1.25f);
            if (view.getLineHeight() != targetLineHeight) {
                view.setLineHeight(targetLineHeight);
            }
        } else if (metrics.captured) {
            if (Math.abs(view.getTextSize() - metrics.textSizePx) > 0.25f) {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.textSizePx);
            }
            if (metrics.lineHeight > 0 && view.getLineHeight() != metrics.lineHeight) {
                view.setLineHeight(metrics.lineHeight);
            }
        }
    }

    private void ensureUnclipped(View view, View container) {
        if (container instanceof ViewGroup vg) {
            vg.setClipChildren(false);
            vg.setClipToPadding(false);
        }
        View current = view;
        for (int depth = 0; current != null && depth < 4; depth++) {
            if (current instanceof ViewGroup vg) {
                vg.setClipChildren(false);
                vg.setClipToPadding(false);
            }
            ViewParent p = current.getParent();
            current = p instanceof View pv ? pv : null;
        }
    }

    private void updateLockWeatherView(LockClockState state, LinearLayout container, TextView refDate, boolean showWeather) {
        if (container == null || refDate == null) return;
        if (!showWeather) {
            if (state.weatherBox != null) state.weatherBox.setVisibility(View.GONE);
            return;
        }
        Context context = container.getContext();
        if (state.weatherBox == null) {
            LinearLayout box = new LinearLayout(context);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setClipChildren(false);
            box.setClipToPadding(false);

            ImageView icon = new ImageView(context);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);

            TextView temp = new TextView(context);
            temp.setIncludeFontPadding(false);
            temp.setMaxLines(1);
            temp.setGravity(Gravity.CENTER_VERTICAL);

            int initIconSize = Math.max(Math.round(dp(context, 14)), Math.round(refDate.getTextSize() * 1.15f));
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(initIconSize, initIconSize);
            iconLp.setMarginEnd(Math.round(dp(context, 3)));
            box.addView(icon, iconLp);
            box.addView(temp, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            boxLp.gravity = Gravity.CENTER_VERTICAL;
            container.addView(box, boxLp);

            state.weatherBox = box;
            state.weatherIcon = icon;
            state.weatherTemp = temp;
            state.weatherDrawable = new WeatherGlyphDrawable();
            icon.setImageDrawable(state.weatherDrawable);
        } else if (state.weatherBox.getParent() != container) {
            ViewParent p = state.weatherBox.getParent();
            if (p instanceof ViewGroup vg) vg.removeView(state.weatherBox);
            container.addView(state.weatherBox);
        }

        LinearLayout.LayoutParams boxLp = (LinearLayout.LayoutParams) state.weatherBox.getLayoutParams();
        if (container.getOrientation() == LinearLayout.HORIZONTAL) {
            boxLp.setMarginStart(Math.round(dp(context, 8)));
            boxLp.topMargin = 0;
        } else {
            boxLp.setMarginStart(0);
            boxLp.topMargin = Math.round(dp(context, 2));
        }
        boxLp.gravity = container.getOrientation() == LinearLayout.HORIZONTAL ? Gravity.CENTER_VERTICAL : Gravity.CENTER_HORIZONTAL;
        state.weatherBox.setLayoutParams(boxLp);

        WeatherSnapshot snapshot = latestWeather;
        if (snapshot == null || TextUtils.isEmpty(snapshot.tempDisplay)) {
            state.weatherBox.setVisibility(View.GONE);
            return;
        }

        float sizePx = refDate.getTextSize();
        int color = refDate.getCurrentTextColor();
        state.weatherTemp.setText(snapshot.tempDisplay);
        state.weatherTemp.setTextColor(color);
        state.weatherTemp.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx);
        state.weatherTemp.setTypeface(refDate.getTypeface());
        state.weatherTemp.setLineHeight(refDate.getLineHeight());

        int iconSize = Math.max(Math.round(dp(context, 14)), Math.round(sizePx * 1.15f));
        ViewGroup.LayoutParams iconLp = state.weatherIcon.getLayoutParams();
        if (iconLp.width != iconSize || iconLp.height != iconSize) {
            iconLp.width = iconSize;
            iconLp.height = iconSize;
            state.weatherIcon.setLayoutParams(iconLp);
        }
        state.weatherDrawable.update(snapshot.glyphType, color);
        state.weatherBox.setVisibility(View.VISIBLE);
    }

    private void refreshWeatherViews() {
        if (flymeBinding != null) {
            for (View clock : new ArrayList<>(flymeLockClocks.keySet())) {
                if (clock != null) applyLockClock(clock, flymeBinding, flymeLockClocks);
            }
        }
        if (legacyBinding != null) {
            for (View clock : new ArrayList<>(legacyLockClocks.keySet())) {
                if (clock != null) applyLockClock(clock, legacyBinding, legacyLockClocks);
            }
        }
    }

    private void syncWeatherClient() {
        if (appContext == null) return;
        boolean enabled = weatherEnabled.getAsBoolean();
        if (enabled) {
            registerWeatherReceiver();
            bindWeatherServiceIfNeeded();
            if (!weatherTimerRunning) {
                weatherTimerRunning = true;
                mainHandler.removeCallbacks(weatherRefreshTask);
                mainHandler.post(weatherRefreshTask);
            } else if (latestWeather == null) {
                fetchSystemWeather();
            }
        } else {
            if (weatherTimerRunning) {
                weatherTimerRunning = false;
                mainHandler.removeCallbacks(weatherRefreshTask);
            }
            unregisterWeatherReceiver();
            unbindWeatherService();
        }
    }

    private void registerWeatherReceiver() {
        if (weatherReceiverRegistered || appContext == null) return;
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction("com.meizu.flyme.weather.weather_change");
            filter.addAction("com.meizu.flyme.weather.widget_change");
            filter.addAction("flyme.weather.broadcast.NOTIFY_WEATHER_UPDATE");
            appContext.registerReceiver(weatherReceiver, filter, Context.RECEIVER_EXPORTED);
            weatherReceiverRegistered = true;
        } catch (Throwable t) {
            log.accept("Cannot register Flyme weather broadcast receiver", t);
        }
    }

    private void unregisterWeatherReceiver() {
        if (!weatherReceiverRegistered || appContext == null) return;
        try {
            appContext.unregisterReceiver(weatherReceiver);
        } catch (Throwable ignored) {
        }
        weatherReceiverRegistered = false;
    }

    private String resolveSystemWeatherPackage(Context context) {
        PackageManager pm = context.getPackageManager();
        for (String pkg : new String[]{"com.meizu.flyme.weather", "com.hy.weather.mz"}) {
            try {
                pm.getPackageInfo(pkg, 0);
                return pkg;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        return null;
    }

    private void bindWeatherServiceIfNeeded() {
        if (appContext == null || weatherService != null || weatherBound || weatherStubAsInterface == null) return;
        String pkg = resolveSystemWeatherPackage(appContext);
        if (pkg == null) return;
        try {
            Intent intent = new Intent(WEATHER_SERVICE_ACTION);
            intent.setPackage(pkg);
            weatherBound = appContext.bindService(intent, weatherConnection, Context.BIND_AUTO_CREATE);
        } catch (Throwable t) {
            log.accept("Cannot bind Flyme system weather service", t);
        }
    }

    private void unbindWeatherService() {
        if (appContext != null && weatherBound) {
            try {
                appContext.unbindService(weatherConnection);
            } catch (Throwable ignored) {
            }
        }
        weatherBound = false;
        weatherService = null;
    }

    private void fetchSystemWeather() {
        final Context ctx = appContext;
        if (ctx == null || !weatherEnabled.getAsBoolean() || weatherFetching) return;
        if (resolveSystemWeatherPackage(ctx) == null) return;
        weatherFetching = true;
        weatherExecutor.execute(() -> {
            try {
                WeatherSnapshot snapshot = queryOutsideProvider(ctx);
                if (snapshot == null) snapshot = queryWeatherService();
                if (snapshot != null) {
                    latestWeather = snapshot;
                    mainHandler.post(this::refreshWeatherViews);
                }
            } catch (Throwable t) {
                log.accept("Cannot query Flyme system weather", t);
            } finally {
                weatherFetching = false;
            }
        });
    }

    private WeatherSnapshot queryOutsideProvider(Context ctx) {
        for (String method : new String[]{"GET_REAL_WEATHER", "GET_WIDGET_WEATHER"}) {
            try {
                Bundle result = ctx.getContentResolver().call(OUTSIDE_WEATHER_URI, method, null, null);
                if (result == null) continue;
                String json = result.getString("weather");
                if (TextUtils.isEmpty(json)) continue;
                WeatherSnapshot snapshot = parseJson(json);
                if (snapshot != null) return snapshot;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private WeatherSnapshot queryWeatherService() {
        Object svc = weatherService;
        if (svc == null) {
            mainHandler.post(this::bindWeatherServiceIfNeeded);
            return null;
        }
        for (Method m : new Method[]{weatherGetPosInfo, weatherGetWidgetInfo}) {
            if (m == null) continue;
            try {
                Object raw = m.invoke(svc);
                if (raw instanceof String json && !json.isEmpty()) {
                    WeatherSnapshot snapshot = parseJson(json);
                    if (snapshot != null) return snapshot;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private WeatherSnapshot parseJson(String json) {
        try {
            JSONObject root = new JSONObject(json);
            JSONObject src = null;
            JSONObject value = root.optJSONObject("value");
            if (value != null) {
                JSONObject realtime = value.optJSONObject("realtime");
                if (realtime != null) src = realtime;
                else src = value;
            }
            if (src == null) {
                JSONObject widget = root.optJSONObject("widget");
                src = widget != null ? widget : root;
            }
            String temp = src.optString("temp", "");
            String weather = src.optString("weather", "");
            String img = src.optString("img", "");
            return buildSnapshot(temp, weather, img);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private WeatherSnapshot parseBean(Object bean) {
        try {
            String temp = stringGetter(bean, "getTemp");
            String weather = stringGetter(bean, "getWeather");
            String img = stringGetter(bean, "getImg");
            return buildSnapshot(temp, weather, img);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String stringGetter(Object target, String name) {
        try {
            Object val = target.getClass().getMethod(name).invoke(target);
            return val != null ? String.valueOf(val) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private WeatherSnapshot buildSnapshot(String rawTemp, String weather, String img) {
        if (TextUtils.isEmpty(rawTemp)) return null;
        String clean = rawTemp.trim().replace("℃", "").replace("°C", "").replace("°", "").trim();
        if (clean.isEmpty() || "--".equals(clean)) return null;
        int glyph = resolveGlyphType(img, weather);
        return new WeatherSnapshot(clean + "°", glyph);
    }

    private int resolveGlyphType(String img, String weather) {
        boolean night = isNightHour();
        if (!TextUtils.isEmpty(img)) {
            String code = img.trim();
            switch (code) {
                case "0": return night ? WeatherGlyphDrawable.MOON : WeatherGlyphDrawable.SUN;
                case "1": return night ? WeatherGlyphDrawable.PARTLY_CLOUDY_NIGHT : WeatherGlyphDrawable.PARTLY_CLOUDY;
                case "2": return WeatherGlyphDrawable.CLOUDY;
                case "4": case "5": return WeatherGlyphDrawable.THUNDER;
                case "3": case "7": case "8": case "9": case "10": case "11": case "12":
                case "19": case "21": case "22": case "23": case "24": case "25":
                    return WeatherGlyphDrawable.RAIN;
                case "6": case "13": case "14": case "15": case "16": case "17":
                case "26": case "27": case "28":
                    return WeatherGlyphDrawable.SNOW;
                case "18": case "32": case "49": case "53": case "54": case "55": case "56": case "57": case "58":
                    return WeatherGlyphDrawable.FOG;
                case "20": case "29": case "30": case "31":
                    return WeatherGlyphDrawable.WIND;
                default: break;
            }
        }
        String desc = weather != null ? weather : "";
        if (desc.contains("雷")) return WeatherGlyphDrawable.THUNDER;
        if (desc.contains("雪") || desc.contains("冰雹")) return WeatherGlyphDrawable.SNOW;
        if (desc.contains("雨")) return WeatherGlyphDrawable.RAIN;
        if (desc.contains("雾") || desc.contains("霾")) return WeatherGlyphDrawable.FOG;
        if (desc.contains("风") || desc.contains("沙") || desc.contains("尘")) return WeatherGlyphDrawable.WIND;
        if (desc.contains("阴")) return WeatherGlyphDrawable.CLOUDY;
        if (desc.contains("云")) return night ? WeatherGlyphDrawable.PARTLY_CLOUDY_NIGHT : WeatherGlyphDrawable.PARTLY_CLOUDY;
        return night ? WeatherGlyphDrawable.MOON : WeatherGlyphDrawable.SUN;
    }

    private static boolean isNightHour() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour < 6 || hour >= 18;
    }

    private static LockClockState stateFor(Map<View, LockClockState> map, View clock) {
        return map.computeIfAbsent(clock, ignored -> new LockClockState());
    }

    private static float dp(Context context, float value) {
        return value * context.getResources().getDisplayMetrics().density;
    }

    private static final class LockClockBinding {
        final String className;
        final Class<?> type;
        final Field dateBoxAndLunar, dateFirst, dateLast, amPm, lunar, lunarEnable;
        final Method setLunarVisible;
        final boolean legacy;

        LockClockBinding(String className, Class<?> type, Field dateBoxAndLunar, Field dateFirst,
                         Field dateLast, Field amPm, Field lunar, Field lunarEnable,
                         Method setLunarVisible, boolean legacy) {
            this.className = className;
            this.type = type;
            this.dateBoxAndLunar = dateBoxAndLunar;
            this.dateFirst = dateFirst;
            this.dateLast = dateLast;
            this.amPm = amPm;
            this.lunar = lunar;
            this.lunarEnable = lunarEnable;
            this.setLunarVisible = setLunarVisible;
            this.legacy = legacy;
        }
    }

    private static final class BaseFloat {
        boolean captured;
        float value;
    }

    private static final class TextMetrics {
        boolean captured;
        float textSizePx;
        int lineHeight;
    }

    private static final class LockClockState {
        float baseTranslationY;
        boolean weatherWasEnabled;
        boolean lunarStateCaptured;
        boolean lastLunarVisible;
        final TextMetrics firstMetrics = new TextMetrics();
        final TextMetrics lastMetrics = new TextMetrics();
        final TextMetrics amPmMetrics = new TextMetrics();
        final TextMetrics lunarMetrics = new TextMetrics();
        LinearLayout weatherBox;
        ImageView weatherIcon;
        TextView weatherTemp;
        WeatherGlyphDrawable weatherDrawable;
    }

    private static final class AodClockState {
        final BaseFloat containerTrans = new BaseFloat();
        final TextMetrics firstMetrics = new TextMetrics();
        final TextMetrics lastMetrics = new TextMetrics();
        final TextMetrics amPmMetrics = new TextMetrics();
        final TextMetrics lunarMetrics = new TextMetrics();
    }

    private static final class AodBasicState {
        final BaseFloat dateTrans = new BaseFloat();
        final BaseFloat weekTrans = new BaseFloat();
        final BaseFloat lunarTrans = new BaseFloat();
        final TextMetrics dateMetrics = new TextMetrics();
        final TextMetrics weekMetrics = new TextMetrics();
        final TextMetrics lunarMetrics = new TextMetrics();
    }

    private static final class WeatherSnapshot {
        final String tempDisplay;
        final int glyphType;

        WeatherSnapshot(String tempDisplay, int glyphType) {
            this.tempDisplay = tempDisplay;
            this.glyphType = glyphType;
        }
    }

    private static final class WeatherGlyphDrawable extends Drawable {
        static final int SUN = 0;
        static final int MOON = 1;
        static final int PARTLY_CLOUDY = 2;
        static final int PARTLY_CLOUDY_NIGHT = 3;
        static final int CLOUDY = 4;
        static final int RAIN = 5;
        static final int THUNDER = 6;
        static final int SNOW = 7;
        static final int FOG = 8;
        static final int WIND = 9;

        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF oval = new RectF();
        private int type = SUN;
        private int color = 0xFFFFFFFF;

        WeatherGlyphDrawable() {
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
        }

        void update(int glyphType, int tintColor) {
            if (this.type == glyphType && this.color == tintColor) return;
            this.type = glyphType;
            this.color = tintColor;
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float size = Math.min(b.width(), b.height());
            if (size <= 0f) return;
            float s = size / 24f;
            stroke.setColor(color);
            fill.setColor(color);
            stroke.setStrokeWidth(Math.max(1.5f, 1.8f * s));

            int save = canvas.save();
            canvas.translate(b.left + (b.width() - size) * 0.5f, b.top + (b.height() - size) * 0.5f);
            switch (type) {
                case SUN -> drawSun(canvas, s, 12f, 12f, 4.6f, 7.6f, 10f);
                case MOON -> drawMoon(canvas, s, 12f, 12f, 7.2f);
                case PARTLY_CLOUDY -> {
                    drawSun(canvas, s, 9.2f, 8.8f, 3.0f, 5.2f, 6.8f);
                    drawCloud(canvas, s, 13.5f, 15.2f, 0.78f);
                }
                case PARTLY_CLOUDY_NIGHT -> {
                    drawMoon(canvas, s, 9.2f, 8.2f, 4.5f);
                    drawCloud(canvas, s, 13.5f, 15.2f, 0.78f);
                }
                case CLOUDY -> drawCloud(canvas, s, 12f, 13.5f, 0.96f);
                case RAIN -> {
                    drawCloud(canvas, s, 12f, 10.2f, 0.85f);
                    for (float x : new float[]{8.2f, 12.0f, 15.8f}) {
                        canvas.drawLine(x * s, 16.4f * s, (x - 1.1f) * s, 20.2f * s, stroke);
                    }
                }
                case THUNDER -> {
                    drawCloud(canvas, s, 12f, 9.8f, 0.85f);
                    path.reset();
                    path.moveTo(13.0f * s, 15.2f * s);
                    path.lineTo(10.0f * s, 19.0f * s);
                    path.lineTo(12.6f * s, 19.0f * s);
                    path.lineTo(11.0f * s, 22.2f * s);
                    canvas.drawPath(path, stroke);
                }
                case SNOW -> {
                    drawCloud(canvas, s, 12f, 10.0f, 0.85f);
                    float r = 1.25f * s;
                    canvas.drawCircle(8.4f * s, 18.0f * s, r, fill);
                    canvas.drawCircle(12.2f * s, 19.5f * s, r, fill);
                    canvas.drawCircle(15.8f * s, 18.0f * s, r, fill);
                }
                case FOG -> {
                    drawCloud(canvas, s, 12f, 9.5f, 0.8f);
                    canvas.drawLine(5.5f * s, 16.5f * s, 18.5f * s, 16.5f * s, stroke);
                    canvas.drawLine(7.0f * s, 19.8f * s, 17.0f * s, 19.8f * s, stroke);
                }
                case WIND -> {
                    canvas.drawLine(4.5f * s, 9.2f * s, 16.5f * s, 9.2f * s, stroke);
                    canvas.drawLine(4.5f * s, 13.2f * s, 19.5f * s, 13.2f * s, stroke);
                    canvas.drawLine(7.0f * s, 17.2f * s, 15.5f * s, 17.2f * s, stroke);
                }
            }
            canvas.restoreToCount(save);
        }

        private void drawSun(Canvas canvas, float s, float cx, float cy, float r, float r1, float r2) {
            canvas.drawCircle(cx * s, cy * s, r * s, fill);
            for (int i = 0; i < 8; i++) {
                double a = i * Math.PI / 4.0;
                float cos = (float) Math.cos(a);
                float sin = (float) Math.sin(a);
                canvas.drawLine((cx + cos * r1) * s, (cy + sin * r1) * s,
                        (cx + cos * r2) * s, (cy + sin * r2) * s, stroke);
            }
        }

        private void drawMoon(Canvas canvas, float s, float cx, float cy, float r) {
            path.reset();
            Path outer = new Path();
            outer.addCircle(cx * s, cy * s, r * s, Path.Direction.CW);
            Path cutout = new Path();
            cutout.addCircle((cx + r * 0.42f) * s, (cy - r * 0.25f) * s, r * 0.82f * s, Path.Direction.CW);
            path.op(outer, cutout, Path.Op.DIFFERENCE);
            canvas.drawPath(path, fill);
        }

        private void drawCloud(Canvas canvas, float s, float cx, float cy, float scale) {
            float w = 16.0f * scale * s;
            float h = 6.2f * scale * s;
            float left = cx * s - w * 0.5f;
            float bottom = cy * s + h * 0.45f;
            oval.set(left, bottom - h, left + w, bottom);
            canvas.drawRoundRect(oval, h * 0.5f, h * 0.5f, fill);
            canvas.drawCircle(cx * s - w * 0.16f, bottom - h * 0.72f, 3.8f * scale * s, fill);
            canvas.drawCircle(cx * s + w * 0.14f, bottom - h * 0.62f, 3.0f * scale * s, fill);
        }

        @Override public void setAlpha(int alpha) { stroke.setAlpha(alpha); fill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) {
            stroke.setColorFilter(colorFilter);
            fill.setColorFilter(colorFilter);
        }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
