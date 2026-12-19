package dev.rikumi.flymemod;

import android.content.SharedPreferences;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.MetricAffectingSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ClockPreviewFontHooks {
    private static final String CLOCK = "com.flyme.systemuieditor.widget.view.clockview.EditorClockTextView";
    private static final String PERSPECTIVE = "com.flyme.systemui.plugins.clocks.core.ui.view.PerspectiveDigitClockView";
    private static final Pattern WEIGHT = Pattern.compile("'?wght'?\\s+([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern TNUM_PATTERN = Pattern.compile("(?i)(?:,\\s*)?'?tnum'?");
    private final SharedPreferences preferences;
    private final Class<?> clock, perspective;
    private final ClockTypefaceLoader fonts = new ClockTypefaceLoader();
    private final Map<TextView, Typeface> originals = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<TextView, Boolean> customFontApplied = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<TextView, String> variations = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<TextView, String> originalFontFeatures = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<TextView, Float> spacings = new WeakHashMap<>();
    private final Map<View, Integer> margins = new WeakHashMap<>();
    private final Set<TextView> views = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Set<ViewGroup> clocks = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final ThreadLocal<Boolean> applying = ThreadLocal.withInitial(() -> false);
    private final Rect colonDigitBounds = new Rect();
    private final Rect colonGlyphBounds = new Rect();
    private Typeface lastColonTypeface;
    private float lastColonTextSize = -1f;
    private float lastColonShift;
    private final BiConsumer<String, Throwable> log;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean failed;
    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (prefs, key) -> {
        if (key == null
                || ModuleSettings.LOCK_CLOCK_FONT.equals(key)
                || ModuleSettings.CLOCK_FONT_WEIGHT.equals(key)
                || ModuleSettings.LOCK_CLOCK_MONOSPACE.equals(key)
                || ModuleSettings.LOCK_CLOCK_SPACING_ENABLED.equals(key)
                || ModuleSettings.LOCK_CLOCK_SPACING.equals(key)) {
            handler.post(this::refreshAll);
        }
    };

    ClockPreviewFontHooks(ClassLoader loader, SharedPreferences preferences, BiConsumer<String, Throwable> log)
            throws ClassNotFoundException {
        this.preferences = preferences;
        this.log = log;
        clock = loader.loadClass(CLOCK);
        perspective = loader.loadClass(PERSPECTIVE);
    }

    private void refreshAll() {
        ArrayList<TextView> snapshot;
        synchronized (views) {
            snapshot = new ArrayList<>(views);
        }
        for (TextView view : snapshot) {
            if (view == null) continue;
            apply(view);
            view.requestLayout();
            view.invalidate();
        }
        ArrayList<ViewGroup> clockSnapshot;
        synchronized (clocks) {
            clockSnapshot = new ArrayList<>(clocks);
        }
        for (ViewGroup group : clockSnapshot) {
            if (group == null) continue;
            applySplitSpacing(group, selectedSpacing());
            group.requestLayout();
            group.invalidate();
        }
    }

    private boolean digit(TextView view) {
        if (perspective.isInstance(view)) return true;
        for (View parent = view; parent != null; parent = parent.getParent() instanceof View next ? next : null) {
            if (clock.isInstance(parent)) return true;
        }
        return false;
    }

    private Typeface replacement(TextView view, Typeface original) {
        if (failed) return null;
        try {
            int family = preferences.getInt(ModuleSettings.LOCK_CLOCK_FONT, 0);
            if (family <= 0 || family >= ModuleSettings.CLOCK_FONT_NAMES.length) return null;
            int weight = preferences.getInt(ModuleSettings.CLOCK_FONT_WEIGHT, 0);
            if (weight == 0) {
                String variation = variations.get(view);
                Matcher match = variation == null ? null : WEIGHT.matcher(variation);
                if (match != null && match.find()) weight = Math.round(Float.parseFloat(match.group(1)));
            }
            return fonts.resolve(view.getContext(), family, weight, original);
        } catch (Exception | LinkageError error) {
            failed = true;
            log.accept("Cannot load editor clock preview font", error);
            return null;
        }
    }

    private void apply(TextView view) {
        if (!applying.get() && digit(view)) {
            views.add(view);
            if (perspective.isInstance(view)) applyTextSpacing(view);
            Typeface original = originals.containsKey(view) ? originals.get(view) : view.getTypeface();
            Typeface replacement = replacement(view, original);
            customFontApplied.put(view, replacement != null);
            if (replacement != null) originals.putIfAbsent(view, original);
            Typeface target = replacement == null ? original : replacement;
            if (view.getTypeface() != target) {
                applying.set(true);
                try {
                    view.setTypeface(target);
                    if (replacement == null && variations.containsKey(view)) {
                        view.setFontVariationSettings(variations.get(view));
                    }
                } finally {
                    applying.remove();
                }
            }
            if (replacement == null) originals.remove(view);
            applyMonospace(view);
            applyColonCenter(view);
        }
    }

    private String fontFeatures(String nativeFeatures) {
        boolean enabled = preferences.getBoolean(ModuleSettings.LOCK_CLOCK_MONOSPACE, false);
        String features = nativeFeatures == null ? "" : nativeFeatures.trim();
        if (!features.isEmpty() && (features.indexOf('t') >= 0 || features.indexOf('T') >= 0)) {
            features = TNUM_PATTERN.matcher(features).replaceAll("").trim();
            while (features.startsWith(",")) features = features.substring(1).trim();
            while (features.endsWith(",")) features = features.substring(0, features.length() - 1).trim();
        }
        if (enabled) return features.isEmpty() ? "'tnum'" : features + ", 'tnum'";
        return features.isEmpty() ? null : features;
    }

    private void applyMonospace(TextView view) {
        if (!originalFontFeatures.containsKey(view)) {
            originalFontFeatures.put(view, view.getFontFeatureSettings());
        }
        String target = fontFeatures(originalFontFeatures.get(view));
        if (!Objects.equals(view.getFontFeatureSettings(), target)) {
            applying.set(true);
            try {
                view.setFontFeatureSettings(target);
            } finally {
                applying.remove();
            }
        }
    }

    private void applyColonCenter(TextView view) {
        CharSequence current = view.getText();
        if (current == null) return;
        boolean enabled = Boolean.TRUE.equals(customFontApplied.get(view));
        int colonCount = 0;
        for (int i = 0, len = current.length(); i < len; i++) {
            if (current.charAt(i) == ':') colonCount++;
        }
        ColonCenterSpan[] existing = current instanceof Spanned spanned
                ? spanned.getSpans(0, current.length(), ColonCenterSpan.class) : null;
        int existingCount = existing == null ? 0 : existing.length;
        if (!enabled && existingCount == 0) return;
        if (enabled && colonCount == 0 && existingCount == 0) return;
        Paint paint = view.getPaint();
        Typeface tf = paint.getTypeface();
        float size = paint.getTextSize();
        float shift;
        if (tf == lastColonTypeface && size == lastColonTextSize) {
            shift = lastColonShift;
        } else {
            paint.getTextBounds("8", 0, 1, colonDigitBounds);
            paint.getTextBounds(":", 0, 1, colonGlyphBounds);
            shift = ((colonDigitBounds.top + colonDigitBounds.bottom)
                    - (colonGlyphBounds.top + colonGlyphBounds.bottom)) / 2f;
            lastColonTypeface = tf;
            lastColonTextSize = size;
            lastColonShift = shift;
        }
        if (enabled && existingCount == colonCount) {
            boolean allMatch = true;
            if (existing != null) {
                for (ColonCenterSpan span : existing) {
                    if (Math.abs(span.verticalOffset - shift) >= 0.25f) {
                        allMatch = false;
                        break;
                    }
                }
            }
            if (allMatch) return;
        }
        SpannableString text = new SpannableString(current);
        ColonCenterSpan[] spans = text.getSpans(0, text.length(), ColonCenterSpan.class);
        for (ColonCenterSpan span : spans) text.removeSpan(span);
        if (enabled) {
            for (int i = 0, len = text.length(); i < len; i++) {
                if (text.charAt(i) == ':') {
                    text.setSpan(new ColonCenterSpan(shift), i, i + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        }
        applying.set(true);
        try {
            view.setText(text);
        } finally {
            applying.remove();
        }
    }

    private Float selectedSpacing() {
        return preferences.getBoolean(ModuleSettings.LOCK_CLOCK_SPACING_ENABLED, false)
                ? Math.max(-10, Math.min(10, preferences.getInt(ModuleSettings.LOCK_CLOCK_SPACING, 0))) * 0.01f : null;
    }

    private void applyTextSpacing(TextView view) {
        Float desired = selectedSpacing();
        if (desired != null) spacings.putIfAbsent(view, view.getLetterSpacing());
        Float target = desired != null ? desired : spacings.remove(view);
        if (target != null && Float.compare(view.getLetterSpacing(), target) != 0) {
            applying.set(true);
            try {
                view.setLetterSpacing(target);
            } finally {
                applying.remove();
            }
        }
    }

    private float textSize(View view) {
        if (view instanceof TextView text) {
            views.add(text);
            return text.getTextSize();
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                float size = textSize(group.getChildAt(i));
                if (size > 0) return size;
            }
        }
        return 0;
    }

    private void ensureClockUnclipped(ViewGroup group) {
        group.setClipChildren(false);
        group.setClipToPadding(false);
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof ViewGroup nested) {
                nested.setClipChildren(false);
                nested.setClipToPadding(false);
            }
        }
    }

    private void applySplitSpacing(ViewGroup group, Float spacing) {
        boolean horizontal = group instanceof LinearLayout row && row.getOrientation() == LinearLayout.HORIZONTAL;
        int visibleIndex = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof ViewGroup nested) applySplitSpacing(nested, spacing);
            if (!(child.getLayoutParams() instanceof ViewGroup.MarginLayoutParams params)) continue;
            float size = textSize(child);
            if (size <= 0) continue;
            boolean visible = child.getVisibility() != View.GONE;
            Integer original = margins.get(child);
            if (spacing != null && original == null) {
                original = params.getMarginStart();
                margins.put(child, original);
            }
            if (original != null) {
                int extra = horizontal && visible && visibleIndex > 0 && spacing != null
                        ? Math.round(spacing * size) : 0;
                int target = original + extra;
                if (params.getMarginStart() != target) {
                    params.setMarginStart(target);
                    child.setLayoutParams(params);
                }
                if (spacing == null) margins.remove(child);
            }
            if (visible) visibleIndex++;
        }
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        preferences.registerOnSharedPreferenceChangeListener(changes);
        installer.hook("android.widget.LinearLayout", "onMeasure", chain -> {
            Object owner = chain.getThisObject();
            if (clock.isInstance(owner)) {
                ViewGroup group = (ViewGroup) owner;
                clocks.add(group);
                ensureClockUnclipped(group);
                applySplitSpacing(group, selectedSpacing());
            }
            return chain.proceed();
        }, int.class, int.class);
        installer.hook("android.widget.TextView", "setLetterSpacing", chain -> {
            TextView view = (TextView) chain.getThisObject();
            if (applying.get() || !perspective.isInstance(view)) return chain.proceed();
            views.add(view);
            Float desired = selectedSpacing();
            if (desired == null) {
                spacings.remove(view);
                return chain.proceed();
            }
            spacings.put(view, (Float) chain.getArg(0));
            return chain.proceed(new Object[]{desired});
        }, float.class);
        for (boolean styled : new boolean[]{false, true}) {
            installer.hook("android.widget.TextView", "setTypeface", chain -> {
                TextView view = (TextView) chain.getThisObject();
                if (applying.get() || !digit(view)) return chain.proceed();
                views.add(view);
                Typeface original = (Typeface) chain.getArg(0);
                if (styled) original = Typeface.create(original, (Integer) chain.getArg(1));
                originals.put(view, original);
                Typeface replacement = replacement(view, original);
                customFontApplied.put(view, replacement != null);
                if (replacement == null) {
                    Object result = chain.proceed();
                    applyColonCenter(view);
                    return result;
                }
                applying.set(true);
                try {
                    Object result = chain.proceed(styled
                            ? new Object[]{replacement, Typeface.NORMAL}
                            : new Object[]{replacement});
                    applyColonCenter(view);
                    return result;
                } finally {
                    applying.remove();
                }
            }, styled ? new Class<?>[]{Typeface.class, int.class} : new Class<?>[]{Typeface.class});
        }
        installer.hook("android.widget.TextView", "setFontVariationSettings", chain -> {
            TextView view = (TextView) chain.getThisObject();
            if (applying.get() || !digit(view)) return chain.proceed();
            views.add(view);
            variations.put(view, (String) chain.getArg(0));
            if (preferences.getInt(ModuleSettings.LOCK_CLOCK_FONT, 0) > 0 && !failed) {
                apply(view);
                return true;
            }
            return chain.proceed();
        }, String.class);
        installer.hook("android.widget.TextView", "setFontFeatureSettings", chain -> {
            TextView view = (TextView) chain.getThisObject();
            if (applying.get() || !digit(view)) return chain.proceed();
            views.add(view);
            String nativeFeatures = (String) chain.getArg(0);
            originalFontFeatures.put(view, nativeFeatures);
            return chain.proceed(new Object[]{fontFeatures(nativeFeatures)});
        }, String.class);
        installer.hook("android.widget.TextView", "setText", chain -> {
            Object result = chain.proceed();
            TextView view = (TextView) chain.getThisObject();
            if (!applying.get() && digit(view)) {
                views.add(view);
                applyColonCenter(view);
            }
            return result;
        }, CharSequence.class);
        installer.hook("android.widget.TextView", "setText", chain -> {
            Object result = chain.proceed();
            TextView view = (TextView) chain.getThisObject();
            if (!applying.get() && digit(view)) {
                views.add(view);
                applyColonCenter(view);
            }
            return result;
        }, CharSequence.class, TextView.BufferType.class);
        for (String owner : new String[]{"android.widget.TextView", PERSPECTIVE}) {
            installer.hook(owner, "onMeasure", chain -> {
                apply((TextView) chain.getThisObject());
                return chain.proceed();
            }, int.class, int.class);
        }
        for (Class<?> type : new Class<?>[]{clock, perspective, TextView.class, LinearLayout.class, View.class}) {
            for (Method method : type.getDeclaredMethods()) {
                String name = method.getName();
                if (type == clock || name.equals("measure") || name.equals("onMeasure")
                        || name.equals("setFontVariationSettings") || name.equals("setFontFeatureSettings")
                        || name.equals("setText")) {
                    deoptimize.accept(method);
                }
            }
        }
    }

    private static final class ColonCenterSpan extends MetricAffectingSpan {
        private final float verticalOffset;

        ColonCenterSpan(float verticalOffset) {
            this.verticalOffset = verticalOffset;
        }

        @Override public void updateMeasureState(TextPaint paint) {}

        @Override public void updateDrawState(TextPaint paint) {
            paint.baselineShift += Math.round(verticalOffset);
        }
    }
}
