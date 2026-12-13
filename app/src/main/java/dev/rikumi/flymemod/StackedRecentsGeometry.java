package dev.rikumi.flymemod;

final class StackedRecentsGeometry {
    private static final double LOG_TWO = Math.log(2d);
    private static final float LEFT_EFFECT_START = 1.25f;
    private static final float LEFT_CULL_DISTANCE = 3f;
    private static final float RIGHT_SCALE_STEP = .05f;
    private static final float RIGHT_SCALE_MAX = 1.14f;

    static float curve(float distance) {
        return Float.isFinite(distance) ? (float) (Math.log1p(Math.abs(distance)) / LOG_TWO) : 0f;
    }

    private static float leftProgress(float distance) {
        float amount = curve(distance);
        return amount / (amount + 3f);
    }

    static float offset(float distance, float cardWidth, float anchor, float edgeInset) {

        return distance < 0f ? -(anchor + edgeInset) * leftProgress(distance)
                : cardWidth * .425f * distance * (1f + curve(distance));
    }

    static float scale(float distance) {
        float amount = curve(distance);
        return distance < 0f ? Math.max(.72f, 1f - .065f * amount)
                : Math.min(RIGHT_SCALE_MAX, 1f + RIGHT_SCALE_STEP * amount);
    }

    static float entryScale(float nativeScale, float startScale, float stackScale,
            float progress, float fullscreenStrength) {
        return nativeScale + nativeScale * (stackScale - 1f) * progress * fullscreenStrength
                + (startScale - nativeScale) * (1f - progress);
    }

    static float translationForCenter(float center, float origin, float scroll,
            float size, float pivot, float scale) {
        return center - (origin - scroll + pivot + (size * .5f - pivot) * scale);
    }

    static float alpha(float distance) {
        return distance < -LEFT_EFFECT_START
                ? Math.max(.25f, 1f - .28f * curve(distance + LEFT_EFFECT_START)) : 1f;
    }

    static float leftEdgeVisibility(float distance) {
        // Fade and blur start together; reverse motion remains continuous.
        float progress = Math.max(0f, Math.min(1f,
                (distance + LEFT_CULL_DISTANCE) / (LEFT_CULL_DISTANCE - LEFT_EFFECT_START)));
        return progress * progress * (3f - 2f * progress);
    }

    static float blurDp(float distance) {
        return distance < -LEFT_EFFECT_START ? Math.min(6f, 3f * curve(distance + LEFT_EFFECT_START)) : 0f;
    }

    static float titleVisibility(float distance) {
        float progress = Math.max(0f, Math.min(1f, distance + 1.5f));
        return progress * progress * (3f - 2f * progress);
    }

    static int previousPage(int running, int next, int count) {
        // Preserve an explicit horizontal selection. The next MRU item is index + 1.
        return running >= 0 && next == running && running + 1 < count ? running + 1 : -1;
    }

    static int dismissFocus(int current, int removed, int count) {
        if (count <= 1 || removed < 0 || removed >= count) return -1;
        current = Math.max(0, Math.min(current, count - 1));
        return current != removed ? current : removed == count - 1 ? removed - 1 : removed + 1;
    }

    static final class Projection {
        private boolean valid;
        private float distance, size, anchor, inset;
        float scale, offset, opacity, title, blur;

        boolean update(float distance, float size, float anchor, float inset) {
            if (valid && this.distance == distance && this.size == size
                    && this.anchor == anchor && this.inset == inset) return false;
            this.distance = distance;
            this.size = size;
            this.anchor = anchor;
            this.inset = inset;
            float amount = curve(distance);
            scale = distance < 0f ? Math.max(.72f, 1f - .065f * amount)
                    : Math.min(RIGHT_SCALE_MAX, 1f + RIGHT_SCALE_STEP * amount);
            offset = distance < 0f ? -(anchor + inset) * (amount / (amount + 3f))
                    : size * .425f * distance * (1f + amount);
            float fade = distance < -LEFT_EFFECT_START ? curve(distance + LEFT_EFFECT_START) : 0f;
            opacity = (distance < -LEFT_EFFECT_START ? Math.max(.25f, 1f - .28f * fade) : 1f)
                    * leftEdgeVisibility(distance);
            blur = distance < -LEFT_EFFECT_START ? Math.min(6f, 3f * fade) : 0f;
            title = titleVisibility(distance);
            valid = true;
            return true;
        }
    }

    private StackedRecentsGeometry() {}
}
