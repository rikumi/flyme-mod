package dev.rikumi.flymemod;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.text.Layout;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

final class EmptyShadeTextHooks {
    private static final String EMPTY_SHADE = "com.android.systemui.statusbar.notification.emptyshade.ui.view.EmptyShadeView";
    private static final float TARGET_MIN_TEXT_SIZE_SP = 12f;

    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final IntSupplier percent;
    private final BiConsumer<String, Throwable> log;
    private final Field emptyTextField;
    private final Field emptyFooterField;
    private final Field cslStateSpecsField;
    private final Field cslColorsField;
    private final Map<TextView, State> tracked = new WeakHashMap<>();
    private final ThreadLocal<Boolean> applyingColor = ThreadLocal.withInitial(() -> false);

    EmptyShadeTextHooks(ClassLoader loader, Consumer<Context> settings,
                        BooleanSupplier enabled, IntSupplier percent,
                        BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings;
        this.enabled = enabled;
        this.percent = percent;
        this.log = log;
        Class<?> cls = loader.loadClass(EMPTY_SHADE);
        emptyTextField = cls.getField("mEmptyText");
        emptyFooterField = cls.getField("mEmptyFooterText");
        cslStateSpecsField = optionalField(ColorStateList.class, "mStateSpecs");
        cslColorsField = optionalField(ColorStateList.class, "mColors");
    }

    void install(SignalHooks.Installer installer) throws ReflectiveOperationException {
        for (String method : new String[]{"onFinishInflate", "onAttachedToWindow"}) {
            installer.hook(EMPTY_SHADE, method, chain -> {
                Object result = chain.proceed();
                observeHost((View) chain.getThisObject());
                return result;
            });
        }
        installer.hook(EMPTY_SHADE, "onConfigurationChanged", chain -> {
            Object result = chain.proceed();
            observeHost((View) chain.getThisObject());
            return result;
        }, Configuration.class);

        installer.hook("android.widget.TextView", "setTextColor", chain -> {
            Object target = chain.getThisObject();
            if (Boolean.TRUE.equals(applyingColor.get()) || !(target instanceof TextView tv)) {
                return chain.proceed();
            }
            State state = tracked.get(tv);
            if (state == null) return chain.proceed();
            int color = ((Number) chain.getArg(0)).intValue();
            state.baseColors = ColorStateList.valueOf(color);
            settings.accept(tv.getContext());
            if (!enabled.getAsBoolean()) return chain.proceed();
            state.modified = true;
            return chain.proceed(new Object[]{scaleColorAlpha(color, alphaFactor())});
        }, int.class);

        installer.hook("android.widget.TextView", "setTextColor", chain -> {
            Object target = chain.getThisObject();
            if (Boolean.TRUE.equals(applyingColor.get()) || !(target instanceof TextView tv)) {
                return chain.proceed();
            }
            State state = tracked.get(tv);
            if (state == null) return chain.proceed();
            ColorStateList colors = (ColorStateList) chain.getArg(0);
            state.baseColors = colors;
            settings.accept(tv.getContext());
            if (!enabled.getAsBoolean() || colors == null) return chain.proceed();
            state.modified = true;
            return chain.proceed(new Object[]{scaleColorStateListAlpha(colors, alphaFactor())});
        }, ColorStateList.class);

        installer.hook("android.widget.TextView", "setCompoundDrawableTintList", chain -> {
            Object target = chain.getThisObject();
            if (Boolean.TRUE.equals(applyingColor.get()) || !(target instanceof TextView tv)) {
                return chain.proceed();
            }
            State state = tracked.get(tv);
            if (state == null) return chain.proceed();
            ColorStateList tint = (ColorStateList) chain.getArg(0);
            state.baseDrawableTint = tint;
            settings.accept(tv.getContext());
            if (!enabled.getAsBoolean() || tint == null) return chain.proceed();
            state.modified = true;
            return chain.proceed(new Object[]{scaleColorStateListAlpha(tint, alphaFactor())});
        }, ColorStateList.class);
    }

    void refresh() {
        for (TextView tv : new ArrayList<>(tracked.keySet())) {
            if (tv != null) apply(tv);
        }
    }

    private void observeHost(View host) {
        if (host == null) return;
        try {
            settings.accept(host.getContext());
            observeText(emptyTextField.get(host));
            observeText(emptyFooterField.get(host));
        } catch (Throwable t) {
            log.accept("Cannot observe EmptyShadeView text", t);
        }
    }

    private void observeText(Object candidate) {
        if (!(candidate instanceof TextView tv)) return;
        State state = tracked.get(tv);
        if (state == null) {
            state = new State(tv.getTextColors(), tv.getCompoundDrawableTintList());
            tracked.put(tv, state);
            tv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (v instanceof TextView textView) applyScaleOnly(textView);
            });
        }
        apply(tv);
    }

    private void applyScaleOnly(TextView tv) {
        State state = tracked.get(tv);
        if (state == null) return;
        if (enabled.getAsBoolean()) {
            float scale = scaleFactor(tv);
            updateTopCenterPivot(tv);
            tv.setScaleX(scale);
            tv.setScaleY(scale);
            state.modified = true;
        }
    }

    private void apply(TextView tv) {
        State state = tracked.get(tv);
        if (state == null) return;
        boolean active = enabled.getAsBoolean();
        if (active) {
            float scale = scaleFactor(tv);
            updateTopCenterPivot(tv);
            tv.setScaleX(scale);
            tv.setScaleY(scale);
            applyColors(tv, state, alphaFactor());
            state.modified = true;
        } else if (state.modified) {
            tv.setScaleX(1f);
            tv.setScaleY(1f);
            tv.resetPivot();
            applyColors(tv, state, 1f);
            state.modified = false;
        }
    }

    private void applyColors(TextView tv, State state, float alphaFactor) {
        applyingColor.set(true);
        try {
            if (state.baseColors != null) {
                tv.setTextColor(alphaFactor >= 0.999f
                        ? state.baseColors
                        : scaleColorStateListAlpha(state.baseColors, alphaFactor));
            }
            if (state.baseDrawableTint != null) {
                tv.setCompoundDrawableTintList(alphaFactor >= 0.999f
                        ? state.baseDrawableTint
                        : scaleColorStateListAlpha(state.baseDrawableTint, alphaFactor));
            }
        } finally {
            applyingColor.set(false);
        }
    }

    private ColorStateList scaleColorStateListAlpha(ColorStateList source, float alphaFactor) {
        if (source == null) return null;
        if (cslStateSpecsField != null && cslColorsField != null) {
            try {
                int[][] specs = (int[][]) cslStateSpecsField.get(source);
                int[] colors = (int[]) cslColorsField.get(source);
                if (specs != null && colors != null && specs.length == colors.length && colors.length > 0) {
                    int[] scaled = new int[colors.length];
                    for (int i = 0; i < colors.length; i++) {
                        scaled[i] = scaleColorAlpha(colors[i], alphaFactor);
                    }
                    return new ColorStateList(specs, scaled);
                }
            } catch (Throwable ignored) {}
        }
        return ColorStateList.valueOf(scaleColorAlpha(source.getDefaultColor(), alphaFactor));
    }

    private static int scaleColorAlpha(int color, float alphaFactor) {
        int a = Math.max(0, Math.min(255, Math.round(Color.alpha(color) * alphaFactor)));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    private static Field optionalField(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void updateTopCenterPivot(TextView tv) {
        int width = tv.getWidth();
        int height = tv.getHeight();
        if (width <= 0 || height <= 0) return;
        float pivotX = width * 0.5f;
        float pivotY;
        Layout layout = tv.getLayout();
        if (layout != null && layout.getLineCount() > 0) {
            int padTop = tv.getCompoundPaddingTop();
            int padBottom = tv.getCompoundPaddingBottom();
            int availH = Math.max(0, height - padTop - padBottom);
            int textH = layout.getHeight();
            float verticalOffset = Math.max(0f, (availH - textH) * 0.5f);
            pivotY = padTop + verticalOffset + layout.getLineTop(0);
        } else {
            pivotY = Math.max(0f, (height - tv.getTextSize()) * 0.5f);
        }
        tv.setPivotX(pivotX);
        tv.setPivotY(pivotY);
    }

    private float progress() {
        int pct = ModuleSettings.emptyShadeShrinkFadePercent(percent.getAsInt());
        return Math.max(0f, Math.min(1f, pct / 100f));
    }

    private float alphaFactor() {
        return 1f - progress();
    }

    private float scaleFactor(TextView tv) {
        float textSizePx = tv.getTextSize();
        if (textSizePx <= 0f) return 1f;
        float minSizePx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, TARGET_MIN_TEXT_SIZE_SP, tv.getResources().getDisplayMetrics());
        float minScale = Math.max(0f, Math.min(1f, minSizePx / textSizePx));
        return 1f - progress() * (1f - minScale);
    }

    private static final class State {
        ColorStateList baseColors;
        ColorStateList baseDrawableTint;
        boolean modified;

        State(ColorStateList baseColors, ColorStateList baseDrawableTint) {
            this.baseColors = baseColors;
            this.baseDrawableTint = baseDrawableTint;
        }
    }
}
