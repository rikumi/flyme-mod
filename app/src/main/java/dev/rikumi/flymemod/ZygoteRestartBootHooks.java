package dev.rikumi.flymemod;

import android.os.Handler;
import android.os.SystemClock;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class ZygoteRestartBootHooks {
    private static final int PHASE_SYSTEM_SERVICES_READY = 500;
    private static final int H_VOLUME_MOUNT = 5;
    private static final int H_VOLUME_BROADCAST = 7;
    private static final int STRONG_AUTH_REQUIRED_AFTER_BOOT = 0x1;

    static void install(ClassLoader loader, SignalHooks.Installer installer,
                        BooleanSupplier unlockLagFixEnabled, BooleanSupplier passwordFixEnabled,
                        Consumer<Method> deoptimize, BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        Class<?> properties = loader.loadClass("android.os.SystemProperties");
        // Capture before ActivityManagerService writes this property at the end of boot.
        boolean alreadyBooted = (Boolean) properties.getMethod("getBoolean", String.class, boolean.class)
                .invoke(null, "sys.boot_completed", false);
        if (!alreadyBooted) return;

        try {
            installApexBootNotificationHook(loader, installer, unlockLagFixEnabled, deoptimize, log);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log.accept("Cannot register Zygote restart APEX boot notification hook", error);
        }
        try {
            installEarlyVoldResetHook(loader, installer, unlockLagFixEnabled, deoptimize, log);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log.accept("Cannot register Zygote restart early vold reset hook", error);
        }
        try {
            installStrongAuthBootBypassHook(loader, installer, passwordFixEnabled, deoptimize, log);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log.accept("Cannot register Zygote restart strong-auth bypass hook", error);
        }
    }

    private static void installApexBootNotificationHook(ClassLoader loader, SignalHooks.Installer installer,
                                                        BooleanSupplier enabled, Consumer<Method> deoptimize,
                                                        BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        Class<?> staging = loader.loadClass("com.android.server.pm.StagingManager");
        Method notification = staging.getDeclaredMethod("markBootCompleted");
        Field successfulSessions = staging.getDeclaredField("mSuccessfulStagedSessionIds");
        successfulSessions.setAccessible(true);
        deoptimize.accept(staging.getDeclaredMethod("markStagedSessionsAsSuccessful"));
        deoptimize.accept(loader.loadClass("com.android.server.pm.StagingManager$Lifecycle")
                .getDeclaredMethod("onBootPhase", int.class));
        deoptimize.accept(notification);
        installer.hook(staging.getName(), "markBootCompleted", chain -> {
            if (!enabled.getAsBoolean()) return chain.proceed();
            List<?> sessions = (List<?>) successfulSessions.get(chain.getThisObject());
            synchronized (sessions) {
                if (sessions.isEmpty()) {
                    log.accept("Skipped duplicate APEX boot notification after Zygote restart", null);
                    return null;
                }
            }
            return chain.proceed();
        });
        log.accept("Zygote restart APEX boot notification hook registered", null);
    }

    /**
     * After a Zygote-only restart, vold keeps the previous emulated FUSE mount alive until
     * PHASE_BOOT_COMPLETED (1000). Early system apps started after PHASE_ACTIVITY_MANAGER_READY
     * (550) can open files on that stale mount, causing vold's KillProcessesWithOpenFiles to
     * sleep 5 seconds while holding VolumeManager's lock and blocking User 0 unlock.
     * Pre-resetting vold on StorageManagerService's handler at PHASE_SYSTEM_SERVICES_READY (500)
     * cleanly unmounts the stale FUSE mount before any app process opens files on it.
     */
    private static void installEarlyVoldResetHook(ClassLoader loader, SignalHooks.Installer installer,
                                                  BooleanSupplier enabled, Consumer<Method> deoptimize,
                                                  BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        Class<?> lifecycle = loader.loadClass("com.android.server.StorageManagerService$Lifecycle");
        Class<?> smsClass = loader.loadClass("com.android.server.StorageManagerService");
        Method onBootPhase = lifecycle.getDeclaredMethod("onBootPhase", int.class);
        Field smsField = lifecycle.getDeclaredField("mStorageManagerService");
        Field handlerField = smsClass.getDeclaredField("mHandler");
        Field voldField = smsClass.getDeclaredField("mVold");
        Field bootCompletedField = smsClass.getDeclaredField("mBootCompleted");
        Field lockField = smsClass.getDeclaredField("mLock");
        Field disksField = smsClass.getDeclaredField("mDisks");
        Field volumesField = smsClass.getDeclaredField("mVolumes");
        Method addInternalVolumeLocked = smsClass.getDeclaredMethod("addInternalVolumeLocked");
        smsField.setAccessible(true);
        handlerField.setAccessible(true);
        voldField.setAccessible(true);
        bootCompletedField.setAccessible(true);
        lockField.setAccessible(true);
        disksField.setAccessible(true);
        volumesField.setAccessible(true);
        addInternalVolumeLocked.setAccessible(true);
        deoptimize.accept(onBootPhase);
        AtomicBoolean posted = new AtomicBoolean();
        installer.hook(lifecycle.getName(), "onBootPhase", chain -> {
            Object result = chain.proceed();
            int phase = (Integer) chain.getArg(0);
            if (phase != PHASE_SYSTEM_SERVICES_READY || !enabled.getAsBoolean() || !posted.compareAndSet(false, true)) {
                return result;
            }
            Object sms = smsField.get(chain.getThisObject());
            if (sms == null) return result;
            Handler handler = (Handler) handlerField.get(sms);
            if (handler == null) return result;
            handler.post(() -> {
                try {
                    if (bootCompletedField.getBoolean(sms)) return;
                    Object vold = voldField.get(sms);
                    if (vold == null) return;
                    Object lock = lockField.get(sms);
                    Object disks = disksField.get(sms);
                    Object volumes = volumesField.get(sms);
                    Method clearDisks = disks.getClass().getMethod("clear");
                    Method clearVolumes = volumes.getClass().getMethod("clear");
                    Method voldReset = vold.getClass().getMethod("reset");
                    long start = SystemClock.uptimeMillis();
                    synchronized (lock) {
                        clearDisks.invoke(disks);
                        clearVolumes.invoke(volumes);
                        addInternalVolumeLocked.invoke(sms);
                    }
                    voldReset.invoke(vold);
                    handler.removeMessages(H_VOLUME_MOUNT);
                    handler.removeMessages(H_VOLUME_BROADCAST);
                    synchronized (lock) {
                        clearDisks.invoke(disks);
                        clearVolumes.invoke(volumes);
                        addInternalVolumeLocked.invoke(sms);
                    }
                    log.accept("Pre-reset vold after Zygote restart in " + (SystemClock.uptimeMillis() - start) + "ms", null);
                } catch (Throwable error) {
                    log.accept("Failed to pre-reset vold after Zygote restart", error);
                }
            });
            return result;
        }, int.class);
        log.accept("Zygote restart early vold reset hook registered", null);
    }

    /**
     * After a Zygote-only restart, vold and keystore2 remain running with CE storage already
     * unlocked, yet LockSettingsStrongAuth re-initializes every user with
     * STRONG_AUTH_REQUIRED_AFTER_BOOT (0x1). Clearing only that post-boot flag for users whose
     * CE storage is genuinely already unlocked lets fingerprint, face, and trust agents work
     * without requiring a primary password, while preserving cold-boot encryption and lockdown.
     */
    private static void installStrongAuthBootBypassHook(ClassLoader loader, SignalHooks.Installer installer,
                                                        BooleanSupplier enabled, Consumer<Method> deoptimize,
                                                        BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        Class<?> lssClass = loader.loadClass("com.android.server.locksettings.LockSettingsService");
        Class<?> strongAuthClass = loader.loadClass("com.android.server.locksettings.LockSettingsStrongAuth");
        Field strongAuthField = lssClass.getDeclaredField("mStrongAuth");
        Field userManagerField = lssClass.getDeclaredField("mUserManager");
        Method isCeStorageUnlocked = lssClass.getDeclaredMethod("isCeStorageUnlocked", int.class);
        Method systemReady = lssClass.getDeclaredMethod("systemReady");
        Method onUserUnlocking = lssClass.getDeclaredMethod("onUserUnlocking", int.class);
        Method noLongerRequireStrongAuth = strongAuthClass.getDeclaredMethod("noLongerRequireStrongAuth", int.class, int.class);
        Method reportSuccessfulStrongAuthUnlock = strongAuthClass.getDeclaredMethod("reportSuccessfulStrongAuthUnlock", int.class);
        strongAuthField.setAccessible(true);
        userManagerField.setAccessible(true);
        isCeStorageUnlocked.setAccessible(true);
        deoptimize.accept(systemReady);
        deoptimize.accept(onUserUnlocking);
        try {
            Class<?> lifecycle = loader.loadClass("com.android.server.locksettings.LockSettingsService$Lifecycle");
            for (Method method : lifecycle.getDeclaredMethods()) {
                String name = method.getName();
                if ("onBootPhase".equals(name) || "onUserUnlocking".equals(name)) {
                    deoptimize.accept(method);
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }

        Set<Integer> clearedBootStrongAuth = Collections.newSetFromMap(new ConcurrentHashMap<>());
        Set<Integer> scheduledTimeout = Collections.newSetFromMap(new ConcurrentHashMap<>());

        installer.hook(lssClass.getName(), "systemReady", chain -> {
            Object result = chain.proceed();
            if (!enabled.getAsBoolean()) return result;
            Object lss = chain.getThisObject();
            Object strongAuth = strongAuthField.get(lss);
            if (strongAuth == null) return result;
            List<Integer> userIds = resolveUserIds(userManagerField.get(lss));
            for (int userId : userIds) {
                try {
                    if (!Boolean.TRUE.equals(isCeStorageUnlocked.invoke(lss, userId))) continue;
                    if (!clearedBootStrongAuth.add(userId)) continue;
                    noLongerRequireStrongAuth.invoke(strongAuth, STRONG_AUTH_REQUIRED_AFTER_BOOT, userId);
                    log.accept("Cleared post-boot strong auth after Zygote restart for user " + userId, null);
                } catch (Throwable error) {
                    log.accept("Failed to clear post-boot strong auth at systemReady for user " + userId, error);
                }
            }
            return result;
        });

        installer.hook(lssClass.getName(), "onUserUnlocking", chain -> {
            Object result = chain.proceed();
            if (!enabled.getAsBoolean()) return result;
            int userId = (Integer) chain.getArg(0);
            if (!scheduledTimeout.add(userId)) return result;
            Object lss = chain.getThisObject();
            Object strongAuth = strongAuthField.get(lss);
            if (strongAuth == null) return result;
            try {
                if (!Boolean.TRUE.equals(isCeStorageUnlocked.invoke(lss, userId))) return result;
                if (clearedBootStrongAuth.add(userId)) {
                    noLongerRequireStrongAuth.invoke(strongAuth, STRONG_AUTH_REQUIRED_AFTER_BOOT, userId);
                    log.accept("Cleared post-boot strong auth on user unlocking after Zygote restart for user " + userId, null);
                }
                reportSuccessfulStrongAuthUnlock.invoke(strongAuth, userId);
            } catch (Throwable error) {
                log.accept("Failed to finalize strong auth state after Zygote restart for user " + userId, error);
            }
            return result;
        }, int.class);

        log.accept("Zygote restart strong-auth bypass hook registered", null);
    }

    private static List<Integer> resolveUserIds(Object userManager) {
        if (userManager == null) return Collections.singletonList(0);
        try {
            Object usersObj = userManager.getClass().getMethod("getUsers").invoke(userManager);
            if (usersObj instanceof List<?> users && !users.isEmpty()) {
                java.util.ArrayList<Integer> ids = new java.util.ArrayList<>(users.size());
                for (Object user : users) {
                    if (user == null) continue;
                    ids.add(user.getClass().getField("id").getInt(user));
                }
                if (!ids.isEmpty()) return ids;
            }
        } catch (Throwable ignored) {
        }
        return Collections.singletonList(0);
    }
}
