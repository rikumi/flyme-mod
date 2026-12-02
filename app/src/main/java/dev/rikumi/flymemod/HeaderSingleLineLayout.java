package dev.rikumi.flymemod;

import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Keeps native clock/date views, click listeners and locale-specific updates intact. */
final class HeaderSingleLineLayout {
    private final Map<View, State> states = new WeakHashMap<>();

    void restore(View header) {
        State state = states.remove(header);
        if (state != null) state.restore();
    }

    void apply(View header, int sizeSp, boolean hideLunar) throws ReflectiveOperationException {
        Class<?> type = header.getClass();
        TextView time = (TextView) type.getField("mTime").get(header);
        TextView amPm = (TextView) type.getField("mAmPm").get(header);
        TextView date = (TextView) type.getField("mDateExpanded").get(header);
        TextView lunar = (TextView) type.getField("mLunarView").get(header);
        LinearLayout clock = (LinearLayout) type.getField("mClockView").get(header);
        LinearLayout group = (LinearLayout) type.getField("mDateGroup").get(header);
        LinearLayout container = (LinearLayout) type.getField("mTimeContainer").get(header);
        if (time == null || date == null || lunar == null || clock == null || group == null || container == null
                || container.getLayoutParams() == null) return;
        State state = states.computeIfAbsent(header, ignored -> new State(container, clock, group, time, amPm, date, lunar));
        container.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        container.setBaselineAligned(false);
        clock.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        clock.setBaselineAligned(false);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        group.setBaselineAligned(false);
        for (TextView text : new TextView[]{time, amPm, date, lunar}) if (text != null) {
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
            text.setIncludeFontPadding(false);
            text.setMaxLines(1);
            // Native lunar view is capped at 108dp for the stacked layout.
            // Let the weighted date group reserve room for the native buttons.
            text.setMaxWidth(Integer.MAX_VALUE);
            text.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams lp = cleanParams(text);
            lp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            text.setLayoutParams(lp);
        }
        clock.setLayoutParams(cleanParams(clock));
        LinearLayout.LayoutParams dp = cleanParams(group);
        dp.setMarginStart(Math.round(time.getPaint().measureText("  ")));
        group.setLayoutParams(dp);
        LinearLayout.LayoutParams lunarParams = cleanParams(lunar);
        lunarParams.setMarginStart(Math.round(date.getPaint().measureText("  ")));
        lunar.setLayoutParams(lunarParams);
        if (hideLunar) { state.hiddenLunar = lunar; state.lunarVisibility = lunar.getVisibility(); lunar.setVisibility(View.GONE); }
        // These two groups used to receive independent baseline/date offsets. In single
        // line mode both are aligned against the actual (possibly moved) native buttons.
        clock.setTranslationY(0f); group.setTranslationY(0f);
        time.setTranslationY(0f);
        if (amPm != null) amPm.setTranslationY(0f);
        state.buttons = new View[]{(View) type.getField("mQsTilesSettingButton").get(header),
                (View) type.getField("mQSTilesEditButton").get(header),
                (View) type.getField("mQSNotificationFilterBtn").get(header)};
    }

    void align(View header) {
        State state = states.get(header);
        if (state == null) return;
        for (View button : state.buttons) {
            if (button == null || button.getVisibility() != View.VISIBLE || button.getHeight() <= 0) continue;
            float center = button.getTop() + button.getTranslationY() + button.getHeight() / 2f;
            for (View group : new View[]{state.clock, state.group}) {
                if (group.getHeight() <= 0) continue;
                float offset = center - group.getTop() - group.getHeight() / 2f;
                if (Math.abs(group.getTranslationY() - offset) > .01f) group.setTranslationY(offset);
            }
            alignBaseline(state.time, state.date, state.container);
            if (state.amPm != null) alignBaseline(state.amPm, state.date, state.container);
            break;
        }
    }

    private static void alignBaseline(TextView clock, TextView date, View container) {
        if (clock.getHeight() <= 0 || date.getHeight() <= 0 || date.getBaseline() < 0) return;
        float baseline = clock.getBaseline();
        if (clock.getClass().getName().equals("com.flyme.systemui.statusbar.phone.MzTextClockAlignBottom")) {
            android.text.Layout layout = clock.getLayout();
            if (layout == null || layout.getLineCount() == 0) return;
            baseline = (clock.getHeight() - layout.getHeight()) / 2f + layout.getLineBaseline(0);
        }
        float delta = position(date, container) + date.getBaseline() - position(clock, container) - baseline;
        if (Math.abs(delta) > .01f) clock.setTranslationY(clock.getTranslationY() + delta);
    }

    private static float position(View view, View root) {
        float y = 0f;
        for (View current = view; current != root; ) {
            y += current.getTop() + current.getTranslationY();
            if (!(current.getParent() instanceof View parent)) break;
            current = parent;
        }
        return y;
    }

    private static LinearLayout.LayoutParams cleanParams(View view) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((LinearLayout.LayoutParams) view.getLayoutParams());
        lp.gravity = Gravity.CENTER_VERTICAL;
        lp.leftMargin = lp.rightMargin = lp.topMargin = lp.bottomMargin = 0;
        lp.setMarginStart(0); lp.setMarginEnd(0);
        return lp;
    }

    private static ViewGroup.LayoutParams copyParams(ViewGroup.LayoutParams params) {
        try {
            return (ViewGroup.LayoutParams) params.getClass().getConstructor(params.getClass()).newInstance(params);
        } catch (ReflectiveOperationException ignored) {
            try {
                return (ViewGroup.LayoutParams) params.getClass().getConstructor(ViewGroup.LayoutParams.class).newInstance(params);
            } catch (ReflectiveOperationException unsupported) {
                return params instanceof ViewGroup.MarginLayoutParams margins
                        ? new ViewGroup.MarginLayoutParams(margins) : new ViewGroup.LayoutParams(params);
            }
        }
    }

    private static final class State {
        final LinearLayout container, clock, group;
        final TextView time, amPm, date;
        final List<SavedView> saved = new ArrayList<>();
        View[] buttons = new View[0];
        TextView hiddenLunar;
        int lunarVisibility;
        State(LinearLayout container, LinearLayout clock, LinearLayout group, TextView... text) {
            this.container = container; this.clock = clock; this.group = group;
            time = text[0]; amPm = text[1]; date = text[2];
            for (View view : new View[]{container, clock, group}) saved.add(new SavedView(view));
            for (TextView view : text) if (view != null) saved.add(new SavedView(view));
        }
        void restore() {
            for (SavedView view : saved) view.restore();
            if (hiddenLunar != null) hiddenLunar.setVisibility(lunarVisibility);
        }
    }

    private static final class SavedView {
        final View view;
        final ViewGroup.LayoutParams params;
        final float translation, size;
        final int gravity, orientation, maxLines, maxWidth;
        final boolean baseline, fontPadding;
        SavedView(View view) {
            this.view = view;
            params = view.getLayoutParams() == null ? null : copyParams(view.getLayoutParams());
            translation = view.getTranslationY();
            if (view instanceof TextView text) {
                size = text.getTextSize(); gravity = text.getGravity(); maxLines = text.getMaxLines(); maxWidth = text.getMaxWidth();
                fontPadding = text.getIncludeFontPadding(); orientation = 0; baseline = false;
            } else if (view instanceof LinearLayout layout) {
                size = 0; gravity = layout.getGravity(); maxLines = 0; maxWidth = 0; fontPadding = false;
                orientation = layout.getOrientation(); baseline = layout.isBaselineAligned();
            } else throw new IllegalArgumentException("Unsupported header view");
        }
        void restore() {
            if (params != null) view.setLayoutParams(copyParams(params));
            view.setTranslationY(translation);
            if (view instanceof TextView text) {
                text.setTextSize(TypedValue.COMPLEX_UNIT_PX, size); text.setGravity(gravity);
                text.setMaxLines(maxLines); text.setMaxWidth(maxWidth); text.setIncludeFontPadding(fontPadding);
            } else if (view instanceof LinearLayout layout) {
                layout.setGravity(gravity); layout.setOrientation(orientation); layout.setBaselineAligned(baseline);
            }
        }
    }
}
