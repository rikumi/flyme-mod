package dev.rikumi.flymemod;

import android.os.SystemClock;
import android.view.View;
import java.lang.ref.WeakReference;

/**
 * Frame-paced slew-rate limiter with C1-continuous exponential ease-out deceleration.
 * Caps peak velocity at {@code maxRatePerSec} during fast flicks and smoothly eases out
 * as the animated value approaches the target instead of stopping abruptly at constant speed.
 */
final class RateLimitedSmoother {
    private static final float MAX_DT_SEC = 0.05f;
    private static final float INITIAL_STEP_DT_SEC = 0.008f;
    private static final long IDLE_RESET_MS = 64L;
    static final float DEFAULT_EASE_TIME_SEC = 0.060f;
    private static final float MIN_RATE_RATIO = 0.25f;

    private final float epsilon;
    private final float easeTimeSec;
    private boolean initialized;
    private boolean scheduled;
    private float current;
    private float target;
    private float lastMaxRate;
    private long lastUpdateMs;
    private WeakReference<View> hostRef = new WeakReference<>(null);
    private Runnable onStep;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            scheduled = false;
            View host = hostRef.get();
            if (host == null || !host.isAttachedToWindow()) {
                current = target;
                return;
            }
            step(host, lastMaxRate);
            Runnable callback = onStep;
            if (callback != null) callback.run();
        }
    };

    RateLimitedSmoother(float epsilon) {
        this(epsilon, DEFAULT_EASE_TIME_SEC);
    }

    RateLimitedSmoother(float epsilon, float easeTimeSec) {
        this.epsilon = epsilon;
        this.easeTimeSec = Math.max(0.02f, easeTimeSec);
    }

    float update(View host, float nextTarget, float maxRatePerSec, Runnable onFrame) {
        if (!Float.isFinite(nextTarget) || maxRatePerSec <= 0f) {
            snap(host, Float.isFinite(nextTarget) ? nextTarget : 0f);
            return current;
        }
        onStep = onFrame;
        target = nextTarget;
        lastMaxRate = maxRatePerSec;
        if (!initialized) {
            initialized = true;
            current = nextTarget;
            lastUpdateMs = SystemClock.uptimeMillis();
            return current;
        }
        if (Math.abs(target - current) <= epsilon) {
            current = target;
            cancel(host);
            lastUpdateMs = SystemClock.uptimeMillis();
            return current;
        }
        step(host, maxRatePerSec);
        return current;
    }

    private void step(View host, float maxRatePerSec) {
        long now = SystemClock.uptimeMillis();
        float dt;
        if (!scheduled && (lastUpdateMs == 0L || now - lastUpdateMs > IDLE_RESET_MS)) {
            dt = INITIAL_STEP_DT_SEC;
            lastUpdateMs = now;
        } else if (now <= lastUpdateMs) {
            dt = 0f;
        } else {
            dt = Math.min(MAX_DT_SEC, (now - lastUpdateMs) / 1000f);
            lastUpdateMs = now;
        }
        float diff = target - current;
        float absDiff = Math.abs(diff);
        if (absDiff <= epsilon) {
            current = target;
            cancel(host);
            return;
        }
        if (dt > 0f) {
            // Exponential ease-out bounded between a crisp minimum finishing rate and the peak rate.
            float easedStep = absDiff * (1f - (float) Math.exp(-dt / easeTimeSec));
            float minStep = maxRatePerSec * MIN_RATE_RATIO * dt;
            float maxStep = maxRatePerSec * dt;
            float delta = Math.min(absDiff, Math.min(maxStep, Math.max(easedStep, minStep)));
            if (absDiff - delta <= epsilon) {
                current = target;
                cancel(host);
                return;
            }
            current += Math.copySign(delta, diff);
        }
        schedule(host);
    }

    private void schedule(View host) {
        if (host == null || !host.isAttachedToWindow()) return;
        View previous = hostRef.get();
        if (previous != null && previous != host && scheduled) {
            previous.removeCallbacks(tick);
            scheduled = false;
        }
        hostRef = new WeakReference<>(host);
        if (!scheduled) {
            scheduled = true;
            host.postOnAnimation(tick);
        }
    }

    void snap(View host, float value) {
        cancel(host);
        initialized = true;
        current = value;
        target = value;
        lastUpdateMs = SystemClock.uptimeMillis();
    }

    void cancel(View host) {
        if (scheduled) {
            View prev = hostRef.get();
            if (prev != null) prev.removeCallbacks(tick);
            if (host != null && host != prev) host.removeCallbacks(tick);
            scheduled = false;
        }
    }

    void reset() {
        cancel(null);
        initialized = false;
        current = 0f;
        target = 0f;
        lastUpdateMs = 0L;
        onStep = null;
    }

    boolean isSettling() {
        return initialized && (scheduled || Math.abs(target - current) > epsilon);
    }

    float current() {
        return current;
    }

    float target() {
        return target;
    }

    void setMaxRate(float maxRatePerSec) {
        if (Float.isFinite(maxRatePerSec) && maxRatePerSec > 0f) {
            lastMaxRate = maxRatePerSec;
        }
    }
}
