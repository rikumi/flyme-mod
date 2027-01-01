package dev.rikumi.flymemod;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.graphics.Color;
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

final class LockscreenDateHooks {
    private static final String FLYME_LOCK_CLOCK = "com.flyme.keyguard.clock.FlymeDigitalClockLockScreen";
    private static final String FLYME_LOCK_CLOCK_EXT = "com.flyme.keyguard.clock.FlymeDigitalClockForLockScreenExt";
    private static final String LEGACY_LOCK_CLOCK = "com.flyme.keyguard.clock.DigitalClockAndWeatherForLockScreen";
    private static final String LEGACY_LOCK_CLOCK_EXT = "com.flyme.keyguard.clock.DigitalClockForLockScreenExt";
    private static final String AOD_CLOCK_VIEW = "com.flyme.aod.view.ClockView";
    private static final String AOD_BASIC = "com.flyme.aod.view.AODBasicView";
    private static final String AOD_MODEL = "com.flyme.aod.model.AODModelImpl";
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
    private volatile LockscreenWeatherSupport.WeatherSnapshot latestWeather;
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
            acLunar = StepOsCompat.field(c, "mFlymeLunarDateView", "mStepOSLunarDateView");
            acLunar.setAccessible(true);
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
            Field defaultColor = optionalField(c, "mDefaultColor");
            Field region = optionalField(c, "mRegion");
            Method setLunar = legacy
                    ? optionalMethod(c, "updateKeyguardLunarVisible", boolean.class)
                    : optionalMethod(c, "setLunarVisible", boolean.class);
            return new LockClockBinding(className, c, box, first, last, amPm, lunar, lunarEnable,
                    defaultColor, region, setLunar, legacy);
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
                    LockscreenWeatherSupport.WeatherSnapshot snapshot = LockscreenWeatherSupport.parseBean(bean);
                    if (snapshot != null) {
                        latestWeather = snapshot;
                        Context ctx = appContext;
                        if (ctx != null) {
                            weatherExecutor.execute(() -> LockscreenWeatherSupport.publishCachedSnapshot(ctx, snapshot));
                        }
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
                View clock = (View) chain.getThisObject();
                int requested = ((Number) chain.getArg(0)).intValue();
                if (Color.alpha(requested) > 0) {
                    stateFor(map, clock).lastClockColor = requested;
                }
                Object result = chain.proceed();
                applyLockClock(clock, binding, map);
                return result;
            }, int.class);
        }
        if (optionalMethod(binding.type, "applyAgentDateTextStyle") != null) {
            installer.hook(base, "applyAgentDateTextStyle", chain -> {
                Object result = chain.proceed();
                applyLockClock((View) chain.getThisObject(), binding, map);
                return result;
            });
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
            if (optionalMethod(ext, "applyAgentDateTextStyle") != null) {
                installer.hook(extClassName, "applyAgentDateTextStyle", chain -> {
                    Object result = chain.proceed();
                    applyLockClock((View) chain.getThisObject(), binding, map);
                    return result;
                });
            }
            for (Method m : ext.getDeclaredMethods()) {
                if (m.getName().equals("setTimePosition") || m.getName().equals("updateTimeLayout")
                        || m.getName().equals("setThemeValues") || m.getName().equals("applyAgentDateTextStyle")) {
                    deoptimize.accept(m);
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
        // StepAOS BigDigitalClockLockScreen overrides updateColors & applyAgentDateTextStyle
        // without calling super and binds ClockTextGlass (which sets refDate textColor to 0).
        if (!binding.legacy) {
            final String bigClockName = "com.stepos.keyguard.clock.bigclock.BigDigitalClockLockScreen";
            try {
                Class<?> bigClock = loader.loadClass(bigClockName);
                if (optionalMethod(bigClock, "updateColors", int.class) != null) {
                    installer.hook(bigClockName, "updateColors", chain -> {
                        View clock = (View) chain.getThisObject();
                        int requested = ((Number) chain.getArg(0)).intValue();
                        if (Color.alpha(requested) > 0) {
                            stateFor(map, clock).lastClockColor = requested;
                        }
                        Object result = chain.proceed();
                        applyLockClock(clock, binding, map);
                        return result;
                    }, int.class);
                }
                for (String method : new String[]{"applyAgentDateTextStyle", "onAttachedToWindow"}) {
                    if (optionalMethod(bigClock, method) != null) {
                        installer.hook(bigClockName, method, chain -> {
                            Object result = chain.proceed();
                            applyLockClock((View) chain.getThisObject(), binding, map);
                            return result;
                        });
                    }
                }
                if (optionalMethod(bigClock, "onConfigurationChanged", Configuration.class) != null) {
                    installer.hook(bigClockName, "onConfigurationChanged", chain -> {
                        Object result = chain.proceed();
                        applyLockClock((View) chain.getThisObject(), binding, map);
                        return result;
                    }, Configuration.class);
                }
                for (Method m : bigClock.getDeclaredMethods()) {
                    String n = m.getName();
                    if (n.equals("updateColors") || n.equals("applyAgentDateTextStyle")
                            || n.equals("onAttachedToWindow") || n.equals("onConfigurationChanged")) {
                        deoptimize.accept(m);
                    }
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }
        for (Method m : binding.type.getDeclaredMethods()) {
            String n = m.getName();
            if (n.equals("loadNormalModeView") || n.equals("setThemeValues")
                    || n.equals("onConfigurationChanged") || n.equals("updateColors")
                    || n.equals("applyAgentDateTextStyle")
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
            updateLockWeatherView(clock, binding, state, container, dateFirst, showWeather);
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
            TextView dateFirst = aodClockDateFirst != null ? (TextView) aodClockDateFirst.get(aod) : null;
            TextView dateLast = aodClockDateLast != null ? (TextView) aodClockDateLast.get(aod) : null;
            TextView amPm = aodClockAmPm != null ? (TextView) aodClockAmPm.get(aod) : null;
            TextView lunar = aodClockLunar != null ? (TextView) aodClockLunar.get(aod) : null;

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

    private int resolveLockWeatherColor(View clock, LockClockBinding binding, LockClockState state, TextView refDate) {
        int refColor = refDate.getCurrentTextColor();
        if (Color.alpha(refColor) > 0) {
            return refColor;
        }
        // StepAOS ClockTextGlass/GlassTextBinding hides the native TextView fill by setting
        // textColor to 0 (transparent) while rendering the glyphs via a backdrop shader.
        // Fall back to the clock's adaptive or default visible color so the weather remains visible.
        if (Color.alpha(state.lastClockColor) > 0) {
            return state.lastClockColor;
        }
        try {
            if (binding.defaultColor != null) {
                int defColor = binding.defaultColor.getInt(clock);
                if (Color.alpha(defColor) > 0) return defColor;
            }
        } catch (IllegalAccessException | RuntimeException ignored) {
        }
        for (Field f : new Field[]{binding.region, binding.amPm, binding.lunar}) {
            if (f == null) continue;
            try {
                Object obj = f.get(clock);
                if (obj instanceof TextView tv) {
                    int c = tv.getCurrentTextColor();
                    if (Color.alpha(c) > 0) return c;
                }
            } catch (IllegalAccessException | RuntimeException ignored) {
            }
        }
        return 0xE6FFFFFF;
    }

    private void updateLockWeatherView(View clock, LockClockBinding binding, LockClockState state,
                                       LinearLayout container, TextView refDate, boolean showWeather) {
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
            state.weatherDrawable = new LockscreenWeatherSupport.WeatherGlyphDrawable();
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

        LockscreenWeatherSupport.WeatherSnapshot snapshot = latestWeather;
        if (snapshot == null || TextUtils.isEmpty(snapshot.tempDisplay)) {
            state.weatherBox.setVisibility(View.GONE);
            return;
        }

        float sizePx = refDate.getTextSize();
        int color = resolveLockWeatherColor(clock, binding, state, refDate);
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
        state.weatherBox.setAlpha(1f);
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
            filter.addAction("com.stepos.weather.weather_change");
            filter.addAction("com.stepos.weather.widget_change");
            filter.addAction("stepos.weather.broadcast.NOTIFY_WEATHER_UPDATE");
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

    private void bindWeatherServiceIfNeeded() {
        if (appContext == null || weatherService != null || weatherBound || weatherStubAsInterface == null) return;
        String pkg = LockscreenWeatherSupport.resolveSystemWeatherPackage(appContext);
        if (pkg == null) return;
        try {
            String action = "com.stepos.weather".equals(pkg)
                    ? "com.stepos.weather.common.IWeatherInformationService"
                    : WEATHER_SERVICE_ACTION;
            Intent intent = new Intent(action);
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
        if (LockscreenWeatherSupport.resolveSystemWeatherPackage(ctx) == null) return;
        weatherFetching = true;
        weatherExecutor.execute(() -> {
            try {
                LockscreenWeatherSupport.WeatherSnapshot snapshot = LockscreenWeatherSupport.queryOutsideProvider(ctx);
                if (snapshot == null) snapshot = queryWeatherService();
                if (snapshot != null) {
                    latestWeather = snapshot;
                    LockscreenWeatherSupport.publishCachedSnapshot(ctx, snapshot);
                    mainHandler.post(this::refreshWeatherViews);
                }
            } catch (Throwable t) {
                log.accept("Cannot query Flyme system weather", t);
            } finally {
                weatherFetching = false;
            }
        });
    }

    private LockscreenWeatherSupport.WeatherSnapshot queryWeatherService() {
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
                    LockscreenWeatherSupport.WeatherSnapshot snapshot = LockscreenWeatherSupport.parseJson(json);
                    if (snapshot != null) return snapshot;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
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
        final Field dateBoxAndLunar, dateFirst, dateLast, amPm, lunar, lunarEnable, defaultColor, region;
        final Method setLunarVisible;
        final boolean legacy;

        LockClockBinding(String className, Class<?> type, Field dateBoxAndLunar, Field dateFirst,
                         Field dateLast, Field amPm, Field lunar, Field lunarEnable,
                         Field defaultColor, Field region,
                         Method setLunarVisible, boolean legacy) {
            this.className = className;
            this.type = type;
            this.dateBoxAndLunar = dateBoxAndLunar;
            this.dateFirst = dateFirst;
            this.dateLast = dateLast;
            this.amPm = amPm;
            this.lunar = lunar;
            this.lunarEnable = lunarEnable;
            this.defaultColor = defaultColor;
            this.region = region;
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
        int lastClockColor;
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
        LockscreenWeatherSupport.WeatherGlyphDrawable weatherDrawable;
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
}
