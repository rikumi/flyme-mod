package dev.rikumi.flymemod;

import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.util.Map;
import java.util.WeakHashMap;

/** Stable vertical anchors, with measured space for the activity/RAT row. */
final class MobileIconLayout {
    private final Map<FrameLayout, State> states = new WeakHashMap<>();

    void apply(ImageView signal, boolean enabled, boolean independent) {
        if (!(signal.getParent() instanceof FrameLayout frame)
                || !(signal.getLayoutParams() instanceof FrameLayout.LayoutParams signalParams)) return;
        ViewGroup.LayoutParams fp = frame.getLayoutParams();
        if (fp == null) return;
        if (!enabled || !(signal.getDrawable() instanceof StatusBarSignalDrawable styled)) {
            State old = states.remove(frame);
            if (old != null) {
                fp.width = old.width; fp.height = old.height; frame.setLayoutParams(fp);
                signal.setLayoutParams(new FrameLayout.LayoutParams(old.signal.original));
                for (Map.Entry<ImageView, Tracked> entry : old.overlays.entrySet())
                    entry.getKey().setLayoutParams(new FrameLayout.LayoutParams(entry.getValue().original));
            }
            return;
        }
        State state = states.computeIfAbsent(frame, ignored -> new State(fp, signalParams));
        if (fp.width != state.appliedWidth) state.width = fp.width;
        if (fp.height != state.appliedHeight) state.height = fp.height;
        state.signal.sync(signalParams);
        ImageView type = child(frame, "mobile_type"), arrows = child(frame, "mobile_inout");
        Tracked typeParams = state.track(type), arrowParams = state.track(arrows);
        int width = state.signal.original.width > 0 ? state.signal.original.width
                : Math.max(1, styled.getIntrinsicWidth()) + signal.getPaddingLeft() + signal.getPaddingRight();
        int nativeHeight = state.signal.original.height > 0 ? state.signal.original.height
                : Math.max(1, styled.nativeHeight()) + signal.getPaddingTop() + signal.getPaddingBottom();
        float density = frame.getResources().getDisplayMetrics().density;
        int textWidth = iconWidth(type, typeParams), arrowWidth = iconWidth(arrows, arrowParams);
        boolean text = !independent && type != null && type.getDrawable() instanceof NetworkTypeDrawable
                && type.getVisibility() == View.VISIBLE;
        boolean activity = arrows != null && arrows.getVisibility() == View.VISIBLE && arrowWidth > 0;
        int gap = Math.round(.5f * density);
        int textLeft = text ? Math.max(0, width - textWidth - typeParams.original.getMarginEnd()) - Math.round(density) : 0;
        int prefix = text ? Math.max(0, (activity ? arrowWidth + gap : 0) - textLeft) : 0;
        state.appliedWidth = width + prefix + frame.getPaddingLeft() + frame.getPaddingRight();
        state.appliedHeight = state.height > 0 ? state.height : nativeHeight + frame.getPaddingTop() + frame.getPaddingBottom();
        if (fp.width != state.appliedWidth || fp.height != state.appliedHeight) {
            fp.width = state.appliedWidth; fp.height = state.appliedHeight; frame.setLayoutParams(fp);
        }
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(state.signal.original);
        sp.gravity = Gravity.LEFT | Gravity.CENTER_VERTICAL;
        left(sp, prefix, signal.getLayoutDirection());
        state.signal.apply(signal, sp);
        if (typeParams != null && textWidth > 0) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(typeParams.original);
            lp.width = textWidth;
            if (text) {
                lp.gravity = Gravity.LEFT | Gravity.TOP;
                lp.topMargin = typeParams.original.topMargin - Math.round(.5f * density);
                left(lp, prefix + textLeft, type.getLayoutDirection());
            } else lp.setMarginEnd(Math.min(typeParams.original.getMarginEnd(), Math.max(0, width - textWidth)));
            typeParams.apply(type, lp);
        }
        if (arrowParams != null && arrowWidth > 0) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(arrowParams.original);
            lp.width = arrowWidth; lp.gravity = Gravity.LEFT | Gravity.TOP;
            left(lp, text && activity ? prefix + textLeft - gap - arrowWidth : prefix, arrows.getLayoutDirection());
            arrowParams.apply(arrows, lp);
        }
    }

    private static ImageView child(FrameLayout frame, String name) {
        int id = frame.getResources().getIdentifier(name, "id", "com.android.systemui");
        return frame.findViewById(id) instanceof ImageView image && image.getParent() == frame
                && image.getLayoutParams() instanceof FrameLayout.LayoutParams ? image : null;
    }
    private static int iconWidth(ImageView image, Tracked params) {
        if (image == null || params == null) return 0;
        Drawable drawable = image.getDrawable();
        return params.original.width > 0 ? params.original.width : drawable == null ? 0
                : Math.max(0, drawable.getIntrinsicWidth()) + image.getPaddingLeft() + image.getPaddingRight();
    }
    private static void left(FrameLayout.LayoutParams lp, int x, int direction) {
        lp.leftMargin = x; lp.rightMargin = 0;
        lp.setMarginStart(direction == View.LAYOUT_DIRECTION_RTL ? 0 : x);
        lp.setMarginEnd(direction == View.LAYOUT_DIRECTION_RTL ? x : 0);
    }
    private static boolean same(FrameLayout.LayoutParams a, FrameLayout.LayoutParams b) {
        return a.width == b.width && a.height == b.height && a.gravity == b.gravity
                && a.leftMargin == b.leftMargin && a.rightMargin == b.rightMargin
                && a.topMargin == b.topMargin && a.bottomMargin == b.bottomMargin
                && a.getMarginStart() == b.getMarginStart() && a.getMarginEnd() == b.getMarginEnd();
    }
    private static final class Tracked {
        final FrameLayout.LayoutParams original;
        FrameLayout.LayoutParams applied;
        Tracked(FrameLayout.LayoutParams lp) { original = new FrameLayout.LayoutParams(lp); applied = new FrameLayout.LayoutParams(lp); }
        void sync(FrameLayout.LayoutParams lp) {
            if (lp.width != applied.width) original.width = lp.width;
            if (lp.height != applied.height) original.height = lp.height;
            if (lp.gravity != applied.gravity) original.gravity = lp.gravity;
            if (lp.leftMargin != applied.leftMargin) original.leftMargin = lp.leftMargin;
            if (lp.rightMargin != applied.rightMargin) original.rightMargin = lp.rightMargin;
            if (lp.topMargin != applied.topMargin) original.topMargin = lp.topMargin;
            if (lp.bottomMargin != applied.bottomMargin) original.bottomMargin = lp.bottomMargin;
            if (lp.getMarginStart() != applied.getMarginStart()) original.setMarginStart(lp.getMarginStart());
            if (lp.getMarginEnd() != applied.getMarginEnd()) original.setMarginEnd(lp.getMarginEnd());
        }
        void apply(ImageView view, FrameLayout.LayoutParams lp) {
            if (!same((FrameLayout.LayoutParams) view.getLayoutParams(), lp)) view.setLayoutParams(lp);
            applied = new FrameLayout.LayoutParams(lp);
        }
    }
    private static final class State {
        int width, height, appliedWidth, appliedHeight;
        final Tracked signal;
        final Map<ImageView, Tracked> overlays = new WeakHashMap<>();
        State(ViewGroup.LayoutParams frame, FrameLayout.LayoutParams sp) {
            width = appliedWidth = frame.width; height = appliedHeight = frame.height; signal = new Tracked(sp);
        }
        Tracked track(ImageView view) {
            if (view == null) return null;
            Tracked value = overlays.computeIfAbsent(view, ignored -> new Tracked((FrameLayout.LayoutParams) view.getLayoutParams()));
            value.sync((FrameLayout.LayoutParams) view.getLayoutParams()); return value;
        }
    }
}
