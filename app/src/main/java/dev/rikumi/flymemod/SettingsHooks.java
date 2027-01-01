package dev.rikumi.flymemod;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;
import android.widget.SeekBar;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;

final class SettingsHooks {
    private static final String DISPLAY_MODE_SETTINGS = "com.meizu.settings.display.MzDisplayModeSettings";
    private static final String PSEUDO_TRUE_TONE_TITLE = "屏幕色温（由 Flyme Mod 伪原彩控制）";
    private static final String SENSOR_TRUE_TONE_TITLE = "屏幕色温（由 Flyme Mod 原彩控制）";
    private volatile boolean hideDisabled;
    private volatile int trueToneMode;
    private volatile String colorTempKey = "flyme_color_temperature";
    private ContentObserver observer;
    private ContentObserver colorTempObserver;
    private Context observerContext;
    private final BiConsumer<String, Throwable> log;
    private final Map<Object, DisplayModeUiState> displayModeFragments = new WeakHashMap<>();

    SettingsHooks(BiConsumer<String, Throwable> log) { this.log = log; }

    void install(ClassLoader loader, SignalHooks.Installer installer) throws ReflectiveOperationException {
        String stateName = "com.meizu.settings.applications.ApplicationsState";
        Class<?> state = Class.forName(stateName, false, loader);
        Class<?> entry = Class.forName(stateName + "$AppEntry", false, loader);
        Object allApps = state.getField("FILTER_ALL_ENABLED_DISABLED").get(null);
        installer.hook(allApps.getClass().getName(), "filterApp", chain -> {
            Object result = chain.proceed();
            if (chain.getThisObject() != allApps || !hideDisabled || !Boolean.TRUE.equals(result)) return result;
            ApplicationInfo info = (ApplicationInfo) entry.getField("info").get(chain.getArg(0));
            int enabled = ApplicationInfo.class.getField("enabledSetting").getInt(info);
            return info.enabled && enabled != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    && enabled != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    && enabled != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED;
        }, entry);
        installer.hook("com.meizu.settings.FlymeSettingsApplication", "onCreate", chain -> {
            Object result = chain.proceed();
            Context context = (Context) chain.getThisObject();
            read(context);
            ensureObservers(context);
            return result;
        });
        installer.hook("com.meizu.settings.applications.ManageApplications", "onResume", chain -> {
            Context context = (Context) chain.getThisObject().getClass().getMethod("getActivity").invoke(chain.getThisObject());
            if (context != null) read(context);
            return chain.proceed();
        });
        installDisplayModeHooks(loader, installer);
    }

    private void installDisplayModeHooks(ClassLoader loader, SignalHooks.Installer installer) {
        try {
            Class<?> fragClass = Class.forName(DISPLAY_MODE_SETTINGS, false, loader);
            if (fragClass.getName().contains("StepOS")) {
                colorTempKey = "stepos_color_temperature";
            }
            Field screenField = fragClass.getField("mScreen");
            Field seekbarField = fragClass.getField("mBreakerSeekbar");
            Field standFlagField = fragClass.getField("mColorTemperatureStandFlag");
            Field contextField = fragClass.getField("mContext");
            Method updateViewStatusMethod = fragClass.getMethod("updateViewStatus");

            installer.hook(DISPLAY_MODE_SETTINGS, "onCreate", chain -> {
                Object result = chain.proceed();
                Object frag = chain.getThisObject();
                Context ctx = (Context) contextField.get(frag);
                if (ctx != null) {
                    read(ctx);
                    ensureObservers(ctx);
                }
                captureColorTempCategory(frag, screenField);
                applyDisplayModeUi(frag, seekbarField, standFlagField, contextField);
                return result;
            }, Bundle.class);

            installer.hook(DISPLAY_MODE_SETTINGS, "onResume", chain -> {
                Object frag = chain.getThisObject();
                Context ctx = (Context) contextField.get(frag);
                if (ctx != null) read(ctx);
                Object result = chain.proceed();
                applyDisplayModeUi(frag, seekbarField, standFlagField, contextField);
                return result;
            });

            installer.hook(DISPLAY_MODE_SETTINGS, "updateViewStatus", chain -> {
                Object result = chain.proceed();
                applyDisplayModeUi(chain.getThisObject(), seekbarField, standFlagField, contextField);
                return result;
            });

            installer.hook(DISPLAY_MODE_SETTINGS, "onProgressChanged", chain -> {
                Object frag = chain.getThisObject();
                Context ctx = (Context) contextField.get(frag);
                boolean active = isTrueToneActive(ctx);
                boolean fromUser = Boolean.TRUE.equals(chain.getArg(2));
                if (active && fromUser) {
                    applyDisplayModeUi(frag, seekbarField, standFlagField, contextField);
                    return null;
                }
                if (active) return null;
                return chain.proceed();
            }, SeekBar.class, int.class, boolean.class);

            installer.hook(DISPLAY_MODE_SETTINGS, "onOptionsItemSelected", chain -> {
                Object frag = chain.getThisObject();
                Context ctx = (Context) contextField.get(frag);
                if (!isTrueToneActive(ctx)) return chain.proceed();
                int before = ctx != null
                        ? Settings.System.getInt(ctx.getContentResolver(), colorTempKey, 0)
                        : 0;
                Object result = chain.proceed();
                if (ctx != null) {
                    Settings.System.putInt(ctx.getContentResolver(), colorTempKey, before);
                }
                applyDisplayModeUi(frag, seekbarField, standFlagField, contextField);
                return result;
            }, MenuItem.class);

            // Store reflective helpers for observer-driven refreshes
            this.displayModeUpdateViewStatus = updateViewStatusMethod;
            this.displayModeScreenField = screenField;
            this.displayModeSeekbarField = seekbarField;
            this.displayModeStandFlagField = standFlagField;
            this.displayModeContextField = contextField;
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.accept("Cannot install color temperature Settings hooks", e);
        }
    }

    private Method displayModeUpdateViewStatus;
    private Field displayModeScreenField, displayModeSeekbarField, displayModeStandFlagField, displayModeContextField;

    private void ensureObservers(Context context) {
        if (observer != null || context == null) return;
        observerContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        Handler mainHandler = new Handler(Looper.getMainLooper());
        observer = new ContentObserver(mainHandler) {
            @Override public void onChange(boolean selfChange) {
                read(observerContext);
                refreshAllDisplayModeFragments();
            }
        };
        observerContext.getContentResolver().registerContentObserver(ModuleSettings.URI, false, observer);
        colorTempObserver = new ContentObserver(mainHandler) {
            @Override public void onChange(boolean selfChange) {
                if (isTrueToneActive(observerContext)) refreshAllDisplayModeFragments();
            }
        };
        observerContext.getContentResolver().registerContentObserver(
                Settings.System.getUriFor(colorTempKey), false, colorTempObserver);
    }

    private void refreshAllDisplayModeFragments() {
        if (displayModeSeekbarField == null) return;
        for (Object frag : new ArrayList<>(displayModeFragments.keySet())) {
            if (frag == null) continue;
            try {
                if (displayModeUpdateViewStatus != null) displayModeUpdateViewStatus.invoke(frag);
                applyDisplayModeUi(frag, displayModeSeekbarField, displayModeStandFlagField, displayModeContextField);
            } catch (Throwable ignored) {
            }
        }
    }

    private void captureColorTempCategory(Object frag, Field screenField) {
        if (frag == null || screenField == null) return;
        try {
            Object screen = screenField.get(frag);
            if (screen == null) return;
            java.util.List<?> prefs = readChildPreferences(screen);
            if (prefs == null) return;
            for (Object pref : prefs) {
                if (pref == null) continue;
                int order = readPreferenceOrder(pref);
                CharSequence title = readPreferenceTitle(pref);
                if (order == 98 || (title != null && (title.toString().contains("色温")
                        || title.toString().toLowerCase(java.util.Locale.ROOT).contains("color temperature")
                        || title.toString().toLowerCase(java.util.Locale.ROOT).contains("colour temperature")))) {
                    DisplayModeUiState state = displayModeFragments.computeIfAbsent(frag, ignored -> new DisplayModeUiState());
                    state.category = pref;
                    if (state.originalTitle == null && title != null
                            && !PSEUDO_TRUE_TONE_TITLE.contentEquals(title)
                            && !SENSOR_TRUE_TONE_TITLE.contentEquals(title)) {
                        state.originalTitle = title;
                    }
                    break;
                }
            }
        } catch (Throwable t) {
            log.accept("Cannot locate color temperature PreferenceCategory", t);
        }
    }

    private static java.util.List<?> readChildPreferences(Object screen) {
        try {
            Field f = findField(screen.getClass(), "mPreferences");
            if (f != null) {
                Object val = f.get(screen);
                if (val instanceof java.util.List<?> list) return list;
            }
        } catch (Throwable ignored) {}
        try {
            Method getCount = screen.getClass().getMethod("getPreferenceCount");
            Method getPref = screen.getClass().getMethod("getPreference", int.class);
            int count = ((Number) getCount.invoke(screen)).intValue();
            java.util.List<Object> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) list.add(getPref.invoke(screen, i));
            return list;
        } catch (Throwable ignored) {}
        return null;
    }

    private static int readPreferenceOrder(Object pref) {
        try {
            Field f = findField(pref.getClass(), "mOrder");
            if (f != null) return f.getInt(pref);
        } catch (Throwable ignored) {}
        try {
            Method m = pref.getClass().getMethod("getOrder");
            return ((Number) m.invoke(pref)).intValue();
        } catch (Throwable ignored) {}
        return Integer.MAX_VALUE;
    }

    private static CharSequence readPreferenceTitle(Object pref) {
        try {
            Field f = findField(pref.getClass(), "mTitle");
            if (f != null) {
                Object v = f.get(pref);
                if (v instanceof CharSequence cs) return cs;
            }
        } catch (Throwable ignored) {}
        try {
            Method m = pref.getClass().getMethod("getTitle");
            Object v = m.invoke(pref);
            if (v instanceof CharSequence cs) return cs;
        } catch (Throwable ignored) {}
        return null;
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private void applyDisplayModeUi(Object frag, Field seekbarField, Field standFlagField, Field contextField) {
        try {
            DisplayModeUiState state = displayModeFragments.computeIfAbsent(frag, ignored -> new DisplayModeUiState());
            if (state.category == null && displayModeScreenField != null) {
                captureColorTempCategory(frag, displayModeScreenField);
            }
            Context ctx = (Context) contextField.get(frag);
            boolean active = isTrueToneActive(ctx);

            if (state.category != null) {
                Method setTitle = state.category.getClass().getMethod("setTitle", CharSequence.class);
                if (active) {
                    String title = trueToneMode == ModuleSettings.TRUE_TONE_SENSOR
                            ? SENSOR_TRUE_TONE_TITLE
                            : PSEUDO_TRUE_TONE_TITLE;
                    setTitle.invoke(state.category, title);
                } else if (state.originalTitle != null) {
                    setTitle.invoke(state.category, state.originalTitle);
                }
            }

            Object sbObj = seekbarField.get(frag);
            if (sbObj instanceof SeekBar seekBar) {
                if (active) {
                    seekBar.setEnabled(false);
                    if (ctx != null) {
                        int cur = Settings.System.getInt(ctx.getContentResolver(), colorTempKey, 0);
                        if (seekBar.getProgress() != cur) seekBar.setProgress(cur);
                        Object flagObj = standFlagField.get(frag);
                        if (flagObj instanceof ImageView flag) {
                            flag.setVisibility(cur == 0 ? View.GONE : View.VISIBLE);
                        }
                    }
                }
                View row = findColorTempRow(seekBar);
                if (row != null) {
                    row.setAlpha(active ? 0.45f : 1.0f);
                    setEnabledRecursive(row, !active);
                }
            }
        } catch (Throwable t) {
            log.accept("Cannot update color temperature preference state", t);
        }
    }

    private View findColorTempRow(View seekBar) {
        ViewParent p1 = seekBar.getParent();
        if (p1 instanceof View v1) {
            ViewParent p2 = v1.getParent();
            if (p2 instanceof View v2) return v2;
            return v1;
        }
        return seekBar;
    }

    private void setEnabledRecursive(View view, boolean enabled) {
        if (view instanceof SeekBar) {
            if (!enabled) view.setEnabled(false);
            return;
        }
        if (view instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                setEnabledRecursive(vg.getChildAt(i), enabled);
            }
        } else {
            view.setEnabled(enabled);
        }
    }

    private boolean isTrueToneActive(Context context) {
        int mode = trueToneMode;
        if (mode == ModuleSettings.TRUE_TONE_BRIGHTNESS) return true;
        if (mode == ModuleSettings.TRUE_TONE_SENSOR) {
            Context target = context != null ? context : observerContext;
            return target != null && TrueToneSensorSupport.hasColorTempSensor(target);
        }
        return false;
    }

    private void read(Context context) {
        try (Cursor cursor = context.getContentResolver().query(ModuleSettings.URI, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(ModuleSettings.HIDE_DISABLED_APPS);
                hideDisabled = column >= 0 && cursor.getInt(column) != 0;
                int modeCol = cursor.getColumnIndex(ModuleSettings.TRUE_TONE_MODE);
                if (modeCol >= 0) {
                    trueToneMode = Math.max(ModuleSettings.TRUE_TONE_OFF,
                            Math.min(ModuleSettings.TRUE_TONE_SENSOR, cursor.getInt(modeCol)));
                } else {
                    int trueToneCol = cursor.getColumnIndex(ModuleSettings.PSEUDO_TRUE_TONE);
                    trueToneMode = (trueToneCol >= 0 && cursor.getInt(trueToneCol) != 0)
                            ? ModuleSettings.TRUE_TONE_BRIGHTNESS
                            : ModuleSettings.TRUE_TONE_OFF;
                }
            }
        } catch (RuntimeException e) {
            log.accept("Cannot read Settings app preferences", e);
        }
    }

    private static final class DisplayModeUiState {
        Object category;
        CharSequence originalTitle;
    }
}
