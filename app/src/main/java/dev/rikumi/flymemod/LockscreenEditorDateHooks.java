package dev.rikumi.flymemod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ReplacementSpan;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Pattern;

final class LockscreenEditorDateHooks {
    private static final String CLOCK = "com.flyme.systemuieditor.widget.view.clockview.EditorClockTextView";
    private static final long WEATHER_REFRESH_INTERVAL_MS = 5L * 60L * 1000L;
    private static final Pattern TRAILING_LUNAR = Pattern.compile(
            "[\\s\\u00A0]+(?:(?:[甲乙丙丁戊己庚辛壬癸][子丑寅卯辰巳午未申酉戌亥]年\\s*)?(?:闰)?(?:正|冬|腊|[一二三四五六七八九十]{1,2})月(?:初[一二三四五六七八九十]|十[一二三四五六七八九]?|廿[一二三四五六七八九十]?|三十))$");

    private final SharedPreferences preferences;
    private final Class<?> clockClass;
    private final Method getClockStyleMethod;
    private final BiConsumer<String, Throwable> log;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService weatherExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "FlymeMod-EditorWeather");
        t.setDaemon(true);
        return t;
    });
    private final Map<TextView, DateViewState> trackedDates = Collections.synchronizedMap(new WeakHashMap<>());
    private final ThreadLocal<Boolean> applying = ThreadLocal.withInitial(() -> false);

    private volatile Context appContext;
    private volatile LockscreenWeatherSupport.WeatherSnapshot latestWeather;
    private volatile boolean weatherFetching;
    private boolean weatherReceiverRegistered;
    private boolean weatherTimerRunning;

    private final Runnable weatherRefreshTask = new Runnable() {
        @Override public void run() {
            if (!isWeatherEnabled() || appContext == null) {
                weatherTimerRunning = false;
                return;
            }
            fetchSystemWeather();
            mainHandler.postDelayed(this, WEATHER_REFRESH_INTERVAL_MS);
        }
    };

    private final BroadcastReceiver weatherReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (isWeatherEnabled()) fetchSystemWeather();
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (prefs, key) -> {
        if (key == null
                || ModuleSettings.LOCK_DATE_SINK_ENABLED.equals(key)
                || ModuleSettings.LOCK_DATE_SINK_DP.equals(key)
                || ModuleSettings.LOCK_DATE_TEXT_SIZE_ENABLED.equals(key)
                || ModuleSettings.LOCK_DATE_TEXT_SIZE_SP.equals(key)
                || ModuleSettings.LOCK_DATE_WEATHER.equals(key)) {
            mainHandler.post(() -> {
                syncWeatherClient();
                refreshAll();
            });
        }
    };

    LockscreenEditorDateHooks(ClassLoader loader, SharedPreferences preferences, BiConsumer<String, Throwable> log) {
        this.preferences = preferences;
        this.log = log;
        Class<?> c = null;
        Method styleMethod = null;
        try {
            c = loader.loadClass(CLOCK);
            styleMethod = c.getMethod("getClockStyle");
        } catch (ReflectiveOperationException ignored) {
        }
        clockClass = c;
        getClockStyleMethod = styleMethod;
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        preferences.registerOnSharedPreferenceChangeListener(prefListener);
        installer.hook("android.widget.TextView", "setText", chain -> {
            TextView view = (TextView) chain.getThisObject();
            if (!applying.get()) {
                DateKind kind = classifyDateView(view);
                if (kind != DateKind.NONE) {
                    captureRawText(view, (CharSequence) chain.getArg(0));
                }
            }
            Object result = chain.proceed();
            if (!applying.get()) {
                DateKind kind = classifyDateView(view);
                if (kind != DateKind.NONE) applyDateView(view, kind);
            }
            return result;
        }, CharSequence.class);
        installer.hook("android.widget.TextView", "setText", chain -> {
            TextView view = (TextView) chain.getThisObject();
            if (!applying.get()) {
                DateKind kind = classifyDateView(view);
                if (kind != DateKind.NONE) {
                    captureRawText(view, (CharSequence) chain.getArg(0));
                }
            }
            Object result = chain.proceed();
            if (!applying.get()) {
                DateKind kind = classifyDateView(view);
                if (kind != DateKind.NONE) applyDateView(view, kind);
            }
            return result;
        }, CharSequence.class, TextView.BufferType.class);
        installer.hook("android.widget.TextView", "onMeasure", chain -> {
            TextView view = (TextView) chain.getThisObject();
            if (!applying.get()) {
                DateKind kind = classifyDateView(view);
                if (kind != DateKind.NONE) applyDateView(view, kind);
            }
            return chain.proceed();
        }, int.class, int.class);
        installer.hook("android.widget.TextView", "onAttachedToWindow", chain -> {
            Object result = chain.proceed();
            TextView view = (TextView) chain.getThisObject();
            if (!applying.get()) {
                DateKind kind = classifyDateView(view);
                if (kind != DateKind.NONE) applyDateView(view, kind);
            }
            return result;
        });
        if (clockClass != null) {
            for (Method m : clockClass.getDeclaredMethods()) {
                if ("setLayoutType".equals(m.getName()) || "setClockStyle".equals(m.getName())) {
                    installer.hook(CLOCK, m.getName(), chain -> {
                        Object result = chain.proceed();
                        if (chain.getThisObject() instanceof View clockView) {
                            refreshSiblingDate(clockView);
                        }
                        return result;
                    }, m.getParameterTypes());
                    deoptimize.accept(m);
                }
            }
        }
        for (Method method : TextView.class.getDeclaredMethods()) {
            String name = method.getName();
            if ("setText".equals(name) || "onMeasure".equals(name) || "onAttachedToWindow".equals(name)) {
                deoptimize.accept(method);
            }
        }
    }

    private void refreshSiblingDate(View clockView) {
        ViewParent parent = clockView.getParent();
        if (!(parent instanceof ViewGroup group)) return;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView tv) {
                DateKind kind = classifyDateView(tv);
                if (kind != DateKind.NONE) applyDateView(tv, kind);
            }
        }
    }

    private void refreshAll() {
        ArrayList<TextView> snapshot;
        synchronized (trackedDates) {
            snapshot = new ArrayList<>(trackedDates.keySet());
        }
        for (TextView tv : snapshot) {
            if (tv == null) continue;
            DateKind kind = classifyDateView(tv);
            if (kind != DateKind.NONE) applyDateView(tv, kind);
        }
    }

    private void captureRawText(TextView view, CharSequence text) {
        DateViewState state = stateFor(view);
        if (text instanceof Spanned spanned && spanned.getSpans(0, spanned.length(), WeatherIconSpan.class).length > 0) {
            return;
        }
        state.rawText = text == null ? "" : text.toString();
    }

    private DateViewState stateFor(TextView view) {
        synchronized (trackedDates) {
            DateViewState state = trackedDates.get(view);
            if (state == null) {
                state = new DateViewState();
                trackedDates.put(view, state);
            }
            return state;
        }
    }

    private void applyDateView(TextView view, DateKind kind) {
        if (view == null || kind == DateKind.NONE) return;
        Context context = view.getContext();
        if (context == null) return;
        if (appContext == null) {
            appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        }
        syncWeatherClient();

        DateViewState state = stateFor(view);
        if (state.rawText == null) {
            CharSequence existing = view.getText();
            if (!(existing instanceof Spanned spanned
                    && spanned.getSpans(0, spanned.length(), WeatherIconSpan.class).length > 0)) {
                state.rawText = existing == null ? "" : existing.toString();
            }
        }

        ensureUnclipped(view);

        // 1. Date text size (auto-scaled via view's DisplayMetrics density/scaledDensity)
        if (!state.metricsCaptured) {
            state.baseTextSizePx = view.getTextSize();
            state.baseLineHeight = view.getLineHeight();
            state.metricsCaptured = true;
        }
        if (isTextSizeEnabled()) {
            int sp = ModuleSettings.lockDateTextSizeSp(
                    preferences.getInt(ModuleSettings.LOCK_DATE_TEXT_SIZE_SP, ModuleSettings.LOCK_DATE_TEXT_SIZE_DEFAULT));
            float px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, view.getResources().getDisplayMetrics());
            if (px > 0.5f) {
                if (Math.abs(view.getTextSize() - px) > 0.25f) {
                    view.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
                }
                int targetLineHeight = Math.max(1, Math.round(px * 1.25f));
                if (view.getLineHeight() != targetLineHeight) {
                    view.setLineHeight(targetLineHeight);
                }
            }
        } else if (state.metricsCaptured) {
            if (Math.abs(view.getTextSize() - state.baseTextSizePx) > 0.25f) {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, state.baseTextSizePx);
            }
            if (state.baseLineHeight > 0 && view.getLineHeight() != state.baseLineHeight) {
                view.setLineHeight(state.baseLineHeight);
            }
        }

        // 2. Date vertical sink (skip rotated vertical AOD layouts to avoid sideways shift)
        if (!state.translationCaptured) {
            state.baseTranslationY = view.getTranslationY();
            state.translationCaptured = true;
        }
        if (kind != DateKind.AOD_VERTICAL) {
            float offset = isSinkEnabled()
                    ? ModuleSettings.lockDateSinkDp(preferences.getInt(
                            ModuleSettings.LOCK_DATE_SINK_DP, ModuleSettings.LOCK_DATE_SINK_DEFAULT))
                    * view.getResources().getDisplayMetrics().density
                    : 0f;
            float targetY = state.baseTranslationY + offset;
            if (Math.abs(view.getTranslationY() - targetY) > 0.1f) {
                view.setTranslationY(targetY);
            }
        } else if (Math.abs(view.getTranslationY() - state.baseTranslationY) > 0.1f) {
            view.setTranslationY(state.baseTranslationY);
        }

        // 3. Weather next to lockscreen date & lunar hiding (lockscreen previews only)
        if (kind == DateKind.LOCKSCREEN) {
            applyLockscreenWeatherText(view, state);
        } else if (state.rawText != null && hasWeatherSpan(view.getText())) {
            applying.set(true);
            try {
                view.setText(state.rawText);
            } finally {
                applying.remove();
            }
            state.appliedWeatherKey = null;
        }
    }

    private void applyLockscreenWeatherText(TextView view, DateViewState state) {
        String raw = state.rawText;
        if (raw == null) return;
        boolean showWeather = isWeatherEnabled();
        if (!showWeather) {
            if (!TextUtils.equals(view.getText(), raw) || hasWeatherSpan(view.getText())) {
                applying.set(true);
                try {
                    view.setText(raw);
                } finally {
                    applying.remove();
                }
            }
            state.appliedWeatherKey = null;
            return;
        }

        String dateOnly = stripLunar(raw);
        LockscreenWeatherSupport.WeatherSnapshot snapshot = latestWeather;
        boolean doubleLine = isDoubleLineClock(view, raw);
        float density = view.getResources().getDisplayMetrics().density;
        float textSizePx = view.getTextSize();
        String key = dateOnly + "|" + doubleLine + "|" + Math.round(textSizePx * 4f) + "|"
                + Math.round(density * 100f) + "|"
                + (snapshot == null ? "none" : (snapshot.tempDisplay + ":" + snapshot.glyphType));

        if (key.equals(state.appliedWeatherKey)
                && (snapshot == null ? !hasWeatherSpan(view.getText()) : hasWeatherSpan(view.getText()))) {
            return;
        }
        state.appliedWeatherKey = key;

        if (snapshot == null || TextUtils.isEmpty(snapshot.tempDisplay)) {
            if (!TextUtils.equals(view.getText(), dateOnly) || hasWeatherSpan(view.getText())) {
                applying.set(true);
                try {
                    view.setText(dateOnly);
                } finally {
                    applying.remove();
                }
            }
            return;
        }

        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(dateOnly);
        if (doubleLine) {
            if (sb.length() > 0) sb.append('\n');
        } else if (sb.length() > 0) {
            int gapStart = sb.length();
            sb.append('\u200B');
            int gapPx = Math.max(1, Math.round(8f * density));
            sb.setSpan(new SpacerSpan(gapPx), gapStart, gapStart + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }

        int iconSize = Math.max(Math.max(1, Math.round(14f * density)), Math.round(textSizePx * 1.15f));
        int iconStart = sb.length();
        sb.append('\uFFFC');
        sb.setSpan(new WeatherIconSpan(snapshot.glyphType, iconSize),
                iconStart, iconStart + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);

        int innerGapStart = sb.length();
        sb.append('\u200B');
        int innerGapPx = Math.max(1, Math.round(3f * density));
        sb.setSpan(new SpacerSpan(innerGapPx), innerGapStart, innerGapStart + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);

        sb.append(snapshot.tempDisplay);

        applying.set(true);
        try {
            view.setText(sb);
        } finally {
            applying.remove();
        }
    }

    private static boolean hasWeatherSpan(CharSequence text) {
        return text instanceof Spanned spanned
                && spanned.getSpans(0, spanned.length(), WeatherIconSpan.class).length > 0;
    }

    private static String stripLunar(String raw) {
        if (TextUtils.isEmpty(raw)) return "";
        String trimmed = raw.trim();
        int newline = trimmed.indexOf('\n');
        if (newline >= 0) {
            String firstLine = trimmed.substring(0, newline).trim();
            if (!firstLine.isEmpty()) return firstLine;
        }
        String stripped = TRAILING_LUNAR.matcher(trimmed).replaceFirst("").trim();
        return stripped.isEmpty() ? trimmed : stripped;
    }

    private boolean isDoubleLineClock(TextView dateView, String rawText) {
        if (clockClass != null && getClockStyleMethod != null) {
            ViewParent parent = dateView.getParent();
            if (parent instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    View child = group.getChildAt(i);
                    if (clockClass.isInstance(child)) {
                        try {
                            int style = ((Number) getClockStyleMethod.invoke(child)).intValue();
                            return style == 2 || style == 3 || style == 5;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        return rawText != null && rawText.indexOf('\n') >= 0;
    }

    private DateKind classifyDateView(TextView view) {
        int id = view.getId();
        if (id == View.NO_ID) return DateKind.NONE;
        String name = entryName(view, id);
        if ("tv_lockscreen_date".equals(name)) {
            return isAodPreview(view) ? DateKind.AOD_HORIZONTAL : DateKind.LOCKSCREEN;
        }
        if ("tv_date".equals(name) || "tv_datetime".equals(name) || "tv_lunar_calendar".equals(name)) {
            if (!isAodPreview(view)) return DateKind.NONE;
            return isInRotatedAodLayout(view) ? DateKind.AOD_VERTICAL : DateKind.AOD_HORIZONTAL;
        }
        return DateKind.NONE;
    }

    private boolean isAodPreview(View view) {
        ViewParent parent = view.getParent();
        if (parent instanceof View pView) {
            String pName = entryName(pView, pView.getId());
            if ("layout_lockscreen_clock".equals(pName)) {
                ViewGroup.LayoutParams lp = pView.getLayoutParams();
                if (lp != null && lp.height == ViewGroup.LayoutParams.MATCH_PARENT) {
                    return true;
                }
            }
        }
        for (int depth = 0; parent instanceof View current && depth < 14; depth++, parent = current.getParent()) {
            String name = entryName(current, current.getId());
            if (name.isEmpty()) continue;
            if (name.contains("aod") || name.contains("Aod")) return true;
            if ("tv_lockscreen_clock_container".equals(name)
                    || "layout_lockscreen_v3_container".equals(name)
                    || "container_sysui_lockscreen_big".equals(name)
                    || "container_sysui_lockscreen_small".equals(name)
                    || "layout_lockscreen_container".equals(name)
                    || "sysui_legacy_lockscreen_preview_container".equals(name)
                    || "fl_lockscreen_legacy_container".equals(name)
                    || "card_view_lockscreen".equals(name)
                    || "card_view_lockscreen_big".equals(name)) {
                return false;
            }
        }
        return false;
    }

    private boolean isInRotatedAodLayout(View view) {
        ViewParent parent = view.getParent();
        for (int depth = 0; parent instanceof View current && depth < 6; depth++, parent = current.getParent()) {
            if ("rotation_layout".equals(entryName(current, current.getId()))) return true;
        }
        return false;
    }

    private static String entryName(View view, int id) {
        if (id == View.NO_ID) return "";
        try {
            return view.getResources().getResourceEntryName(id);
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static void ensureUnclipped(View view) {
        ViewParent parent = view.getParent();
        for (int depth = 0; parent instanceof ViewGroup vg && depth < 5; depth++, parent = vg.getParent()) {
            vg.setClipChildren(false);
            vg.setClipToPadding(false);
        }
    }

    private boolean isSinkEnabled() {
        return preferences.getBoolean(ModuleSettings.LOCK_DATE_SINK_ENABLED, false);
    }

    private boolean isTextSizeEnabled() {
        return preferences.getBoolean(ModuleSettings.LOCK_DATE_TEXT_SIZE_ENABLED, false);
    }

    private boolean isWeatherEnabled() {
        return preferences.getBoolean(ModuleSettings.LOCK_DATE_WEATHER, false);
    }

    private void syncWeatherClient() {
        Context ctx = appContext;
        if (ctx == null) return;
        if (isWeatherEnabled()) {
            registerWeatherReceiver(ctx);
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
            unregisterWeatherReceiver(ctx);
        }
    }

    private void registerWeatherReceiver(Context ctx) {
        if (weatherReceiverRegistered) return;
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction("com.meizu.flyme.weather.weather_change");
            filter.addAction("com.meizu.flyme.weather.widget_change");
            filter.addAction("flyme.weather.broadcast.NOTIFY_WEATHER_UPDATE");
            filter.addAction("com.stepos.weather.weather_change");
            filter.addAction("com.stepos.weather.widget_change");
            filter.addAction("stepos.weather.broadcast.NOTIFY_WEATHER_UPDATE");
            ctx.registerReceiver(weatherReceiver, filter, Context.RECEIVER_EXPORTED);
            weatherReceiverRegistered = true;
        } catch (Throwable t) {
            log.accept("Cannot register editor weather broadcast receiver", t);
        }
    }

    private void unregisterWeatherReceiver(Context ctx) {
        if (!weatherReceiverRegistered) return;
        try {
            ctx.unregisterReceiver(weatherReceiver);
        } catch (Throwable ignored) {
        }
        weatherReceiverRegistered = false;
    }

    private void fetchSystemWeather() {
        final Context ctx = appContext;
        if (ctx == null || !isWeatherEnabled() || weatherFetching) return;
        weatherFetching = true;
        weatherExecutor.execute(() -> {
            try {
                LockscreenWeatherSupport.WeatherSnapshot snapshot = null;
                if (LockscreenWeatherSupport.resolveSystemWeatherPackage(ctx) != null) {
                    snapshot = LockscreenWeatherSupport.queryOutsideProvider(ctx);
                }
                if (snapshot == null) {
                    snapshot = LockscreenWeatherSupport.queryCachedSnapshot(ctx);
                }
                if (snapshot != null) {
                    latestWeather = snapshot;
                    mainHandler.post(this::refreshAll);
                }
            } catch (Throwable t) {
                log.accept("Cannot query system weather in editor", t);
            } finally {
                weatherFetching = false;
            }
        });
    }

    private enum DateKind {
        NONE,
        LOCKSCREEN,
        AOD_HORIZONTAL,
        AOD_VERTICAL
    }

    private static final class DateViewState {
        String rawText;
        String appliedWeatherKey;
        boolean metricsCaptured;
        float baseTextSizePx;
        int baseLineHeight;
        boolean translationCaptured;
        float baseTranslationY;
    }

    private static final class SpacerSpan extends ReplacementSpan {
        private final int widthPx;

        SpacerSpan(int widthPx) {
            this.widthPx = widthPx;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            return widthPx;
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end, float x,
                         int top, int y, int bottom, Paint paint) {
        }
    }

    private static final class WeatherIconSpan extends ReplacementSpan {
        private final int glyphType;
        private final int sizePx;
        private final LockscreenWeatherSupport.WeatherGlyphDrawable drawable =
                new LockscreenWeatherSupport.WeatherGlyphDrawable();

        WeatherIconSpan(int glyphType, int sizePx) {
            this.glyphType = glyphType;
            this.sizePx = Math.max(1, sizePx);
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            return sizePx;
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end, float x,
                         int top, int y, int bottom, Paint paint) {
            drawable.update(glyphType, paint.getColor());
            drawable.setBounds(0, 0, sizePx, sizePx);
            Paint.FontMetrics fm = paint.getFontMetrics();
            float textCenterY = y + (fm.ascent + fm.descent) * 0.5f;
            float drawTop = textCenterY - sizePx * 0.5f;
            int save = canvas.save();
            canvas.translate(x, drawTop);
            drawable.draw(canvas);
            canvas.restoreToCount(save);
        }
    }
}
