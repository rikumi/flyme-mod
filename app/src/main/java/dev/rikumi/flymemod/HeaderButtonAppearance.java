package dev.rikumi.flymemod;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import java.util.Map;
import java.util.WeakHashMap;

/** Decorates the image alone, preserving native button bounds and click targets. */
final class HeaderButtonAppearance {
    private final Map<ImageView, Saved> buttons = new WeakHashMap<>();
    private final Map<ViewGroup, Clip> clipping = new WeakHashMap<>();
    private int backgroundColor = 0x33000000;
    void setBackgroundColor(int color) { backgroundColor = color; }

    void apply(View header, View[] candidates, boolean enabled, boolean moved, boolean filterIsSettings) {
        int visible = 0;
        for (View view : candidates) if (view != null && (view != candidates[2] || filterIsSettings) && view.getVisibility() == View.VISIBLE) visible++;
        for (View view : candidates) {
            if (!(view instanceof ImageView image)) continue;
            if (enabled && (view != candidates[2] || filterIsSettings)) {
                Saved saved = buttons.computeIfAbsent(image, Saved::new);
                if (saved.color != backgroundColor) { saved.color = backgroundColor; saved.circle.setColor(backgroundColor); }
                if (image.getTranslationX() != saved.appliedX) saved.originalX = image.getTranslationX();
                saved.appliedX = saved.originalX - 4f * image.getResources().getDisplayMetrics().density;
                if (image.getTranslationX() != saved.appliedX) image.setTranslationX(saved.appliedX);
                if (image.getBackground() != saved.background) {
                    saved.originalBackground = image.getBackground();
                    image.setBackground(saved.background);
                }
                Drawable current = image.getDrawable();
                if (current != null && !(current instanceof Icon)) image.setImageDrawable(new Icon(current));
                if (image.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp) {
                    if (lp.getMarginEnd() != saved.appliedEnd) saved.originalEnd = lp.getMarginEnd();
                    int extra = image.getVisibility() == View.VISIBLE && --visible > 0
                            ? Math.round(6f * image.getResources().getDisplayMetrics().density) : 0;
                    saved.appliedEnd = saved.originalEnd + extra;
                    if (lp.getMarginEnd() != saved.appliedEnd) { lp.setMarginEnd(saved.appliedEnd); image.setLayoutParams(lp); }
                }
            } else {
                Saved saved = buttons.remove(image);
                if (saved != null) {
                    if (image.getTranslationX() == saved.appliedX) image.setTranslationX(saved.originalX);
                    if (image.getBackground() == saved.background) image.setBackground(saved.originalBackground);
                    if (image.getDrawable() instanceof Icon icon) image.setImageDrawable(icon.getDrawable());
                    if (image.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp && lp.getMarginEnd() == saved.appliedEnd) {
                        lp.setMarginEnd(saved.originalEnd); image.setLayoutParams(lp);
                    }
                }
            }
        }
        if (moved) {
            // Include ancestors above the header: native translation can cross its top edge.
            for (View current = header; current != null; current = current.getParent() instanceof View parent ? parent : null) {
                if (!(current instanceof ViewGroup group)) continue;
                clipping.computeIfAbsent(group, Clip::new);
                group.setClipChildren(false); group.setClipToPadding(false);
            }
            for (View button : candidates) for (View current = button != null && button.getParent() instanceof View parent ? parent : null;
                    current != null && current != header; current = current.getParent() instanceof View parent ? parent : null) {
                if (current instanceof ViewGroup group) {
                    clipping.computeIfAbsent(group, Clip::new);
                    group.setClipChildren(false); group.setClipToPadding(false);
                }
            }
        } else if (!clipping.isEmpty()) {
            for (Map.Entry<ViewGroup, Clip> entry : clipping.entrySet()) {
                entry.getKey().setClipChildren(entry.getValue().children);
                entry.getKey().setClipToPadding(entry.getValue().padding);
            }
            clipping.clear();
        }
    }

    private static final class Icon extends DrawableWrapper {
        Icon(Drawable original) { super(original); }
        @Override public void draw(Canvas canvas) {
            int saved = canvas.save();
            try {
                canvas.scale(.85f, .85f, getBounds().exactCenterX(), getBounds().exactCenterY());
                super.draw(canvas);
            } finally { canvas.restoreToCount(saved); }
        }
    }

    private static final class Saved {
        Drawable originalBackground;
        final Drawable background;
        final GradientDrawable circle = new GradientDrawable();
        int color;
        int originalEnd, appliedEnd;
        float originalX, appliedX;
        Saved(ImageView image) {
            originalX = appliedX = image.getTranslationX();
            originalBackground = image.getBackground();
            circle.setShape(GradientDrawable.OVAL);
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL); mask.setColor(0xffffffff);
            background = new RippleDrawable(ColorStateList.valueOf(0x33ffffff), circle, mask);
            if (image.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp) originalEnd = appliedEnd = lp.getMarginEnd();
        }
    }

    private static final class Clip {
        final boolean children, padding;
        Clip(ViewGroup group) { children = group.getClipChildren(); padding = group.getClipToPadding(); }
    }
}
