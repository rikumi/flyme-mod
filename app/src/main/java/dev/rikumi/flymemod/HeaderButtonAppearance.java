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

    void restore(View[] candidates) {
        for (View view : candidates) if (view instanceof ImageView image) {
            Saved saved = buttons.remove(image);
            if (saved != null) saved.restore(image);
        }
    }

    void apply(View header, View[] candidates, boolean enabled, boolean moved, boolean filterIsSettings) {
        apply(header, candidates, enabled, moved, filterIsSettings, -1f);
    }

    void apply(View header, View[] candidates, boolean enabled, boolean moved, boolean filterIsSettings,
               float rightAlignEdgePx) {
        int visible = 0;
        float rightmostBase = -1f;
        for (View view : candidates) {
            if (view instanceof ImageView image && view.getVisibility() == View.VISIBLE) {
                if (view != candidates[2] || filterIsSettings) visible++;
                if (rightAlignEdgePx > 0f && header != null && image.getWidth() > 0) {
                    Saved existing = buttons.get(image);
                    float origX = existing != null ? existing.originalX : image.getTranslationX();
                    float rightInHeader = rightInAncestor(image, header) + origX;
                    if (rightInHeader > rightmostBase) rightmostBase = rightInHeader;
                }
            }
        }
        boolean alignRight = rightAlignEdgePx > 0f && rightmostBase > 0f;
        float alignShift = alignRight ? (rightAlignEdgePx - rightmostBase) : 0f;

        for (View view : candidates) {
            if (!(view instanceof ImageView image)) continue;
            boolean decorate = enabled && (view != candidates[2] || filterIsSettings);
            if (decorate || alignRight) {
                Saved saved = buttons.computeIfAbsent(image, Saved::new);
                if (decorate) {
                    if (saved.color != backgroundColor) { saved.color = backgroundColor; saved.circle.setColor(backgroundColor); }
                    if (image.getBackground() != saved.background) {
                        saved.originalBackground = image.getBackground();
                        image.setBackground(saved.background);
                    }
                    Drawable current = image.getDrawable();
                    if (current != null && !(current instanceof Icon)) image.setImageDrawable(new Icon(current));
                    if (image.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp) {
                        int extra = image.getVisibility() == View.VISIBLE && --visible > 0
                                ? Math.round(6f * image.getResources().getDisplayMetrics().density) : 0;
                        saved.appliedEnd = saved.originalEnd + extra;
                        if (lp.getMarginEnd() != saved.appliedEnd) { lp.setMarginEnd(saved.appliedEnd); image.setLayoutParams(lp); }
                    }
                } else {
                    if (image.getBackground() == saved.background) image.setBackground(saved.originalBackground);
                    if (image.getDrawable() instanceof Icon icon) image.setImageDrawable(icon.getDrawable());
                    if (image.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp && lp.getMarginEnd() != saved.originalEnd) {
                        lp.setMarginEnd(saved.originalEnd); image.setLayoutParams(lp);
                    }
                }
                saved.appliedX = alignRight
                        ? saved.originalX + alignShift
                        : saved.originalX - 4f * image.getResources().getDisplayMetrics().density;
                if (Math.abs(image.getTranslationX() - saved.appliedX) > 0.1f) image.setTranslationX(saved.appliedX);
            } else {
                Saved saved = buttons.remove(image);
                if (saved != null) saved.restore(image);
            }
        }
        if (moved || alignRight) {
            // Include ancestors above the header: native translation can cross its top/right edge.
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

    private static float rightInAncestor(View view, View ancestor) {
        float x = view.getRight();
        for (View cur = view.getParent() instanceof View p ? p : null;
             cur != null && cur != ancestor;
             cur = cur.getParent() instanceof View p ? p : null) {
            x += cur.getLeft() + cur.getTranslationX();
        }
        return x;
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
        void restore(ImageView image) {
            image.setTranslationX(originalX);
            if (image.getBackground() == background) image.setBackground(originalBackground);
            if (image.getDrawable() instanceof Icon icon) image.setImageDrawable(icon.getDrawable());
            if (image.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp && lp.getMarginEnd() != originalEnd) {
                lp.setMarginEnd(originalEnd); image.setLayoutParams(lp);
            }
        }
    }

    private static final class Clip {
        final boolean children, padding;
        Clip(ViewGroup group) { children = group.getClipChildren(); padding = group.getClipToPadding(); }
    }
}
