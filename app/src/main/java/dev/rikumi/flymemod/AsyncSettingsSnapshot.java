package dev.rikumi.flymemod;

import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** No provider work or snapshot application while holding the scheduling lock. */
final class AsyncSettingsSnapshot<T extends AutoCloseable> {
    interface RetryScheduler {
        void schedule(Runnable task, long delayMs);
    }

    private final Executor worker, owner;
    private final Supplier<T> read;
    private final Consumer<T> apply;
    private final Consumer<Throwable> error;
    private final LongSupplier clock;
    private final RetryScheduler retryScheduler;
    private boolean pending;
    private boolean retryScheduled;
    private volatile boolean loaded;
    private long generation, retryAt;
    private int consecutiveFailures;

    AsyncSettingsSnapshot(Executor worker, Executor owner, Supplier<T> read, Consumer<T> apply,
                          Consumer<Throwable> error, LongSupplier clock) {
        this(worker, owner, read, apply, error, clock, null);
    }

    AsyncSettingsSnapshot(Executor worker, Executor owner, Supplier<T> read, Consumer<T> apply,
                          Consumer<Throwable> error, LongSupplier clock, RetryScheduler retryScheduler) {
        this.worker = worker; this.owner = owner; this.read = read; this.apply = apply;
        this.error = error; this.clock = clock; this.retryScheduler = retryScheduler;
    }

    void invalidate() {
        synchronized (this) {
            generation++;
            loaded = false;
            retryAt = 0;
            consecutiveFailures = 0;
        }
        request();
    }

    void request() {
        if (loaded) return;
        long ticket;
        long delayMs = 0;
        boolean needSchedule = false;
        synchronized (this) {
            if (pending || loaded) return;
            long now = clock.getAsLong();
            if (now < retryAt) {
                if (retryScheduler != null && !retryScheduled) {
                    retryScheduled = true;
                    delayMs = Math.max(50L, retryAt - now);
                    needSchedule = true;
                }
                ticket = -1;
            } else {
                pending = true;
                ticket = generation;
            }
        }
        if (needSchedule) {
            retryScheduler.schedule(this::runScheduledRetry, delayMs);
            return;
        }
        if (ticket < 0) return;
        worker.execute(() -> {
            T snapshot = null;
            Throwable failure = null;
            try { snapshot = read.get(); }
            catch (RuntimeException e) { failure = e; }
            T result = snapshot;
            Throwable problem = failure;
            owner.execute(() -> complete(ticket, result, problem));
        });
    }

    private void runScheduledRetry() {
        synchronized (this) { retryScheduled = false; }
        request();
    }

    private void complete(long ticket, T snapshot, Throwable failure) {
        boolean stale;
        synchronized (this) { stale = ticket != generation; }
        boolean success = false;
        try {
            if (!stale && snapshot != null) { apply.accept(snapshot); success = true; }
            if (!stale && failure != null) error.accept(failure);
        } finally {
            if (snapshot != null) try { snapshot.close(); } catch (Exception ignored) {}
            long nextRetryDelay = 0;
            boolean scheduleRetry = false;
            synchronized (this) {
                pending = false;
                loaded = success && ticket == generation;
                if (loaded) {
                    consecutiveFailures = 0;
                    retryAt = 0;
                } else if (ticket == generation) {
                    consecutiveFailures++;
                    nextRetryDelay = consecutiveFailures <= 2 ? 500L : (consecutiveFailures <= 5 ? 1000L : 2000L);
                    retryAt = clock.getAsLong() + nextRetryDelay;
                    if (retryScheduler != null && !retryScheduled) {
                        retryScheduled = true;
                        scheduleRetry = true;
                    }
                }
                stale = ticket != generation;
            }
            if (stale) request();
            else if (scheduleRetry) retryScheduler.schedule(this::runScheduledRetry, nextRetryDelay);
        }
    }
}
