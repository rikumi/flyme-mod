package dev.rikumi.flymemod;

import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Fixes a Flyme Launcher cold-start AB-BA deadlock after Zygote restart:
 * - launcher-loader holds BgDataModel in WorkspaceIconUpdateTask.execute() while calling
 *   updatePrivacyIconCacheIfNeed() -> ModelDbController.query() (waiting for SQLiteConnectionPool).
 * - launcher-loader-sharer holds the SQLite transaction connection in ModelWriter.UpdateItemsRunnable
 *   while calling updateItemArrays() (waiting for BgDataModel).
 * - main thread waits for BgDataModel in FlymeModelCallbacks.migrateRecommendFolder() and ANRs.
 *
 * updatePrivacyIconCacheIfNeed() does not access BgDataModel at all, so executing it before
 * entering the synchronized (bgDataModel) block breaks the lock-order inversion safely.
 */
final class LauncherDeadlockFixHooks {
    private static final String TASK = "com.meizu.flyme.launcher.iconpack.WorkspaceIconUpdateTask";
    private final ThreadLocal<Boolean> executedOutsideLock = new ThreadLocal<>();
    private final BiConsumer<String, Throwable> log;

    LauncherDeadlockFixHooks(BiConsumer<String, Throwable> log) {
        this.log = log;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        Class<?> taskClass = loader.loadClass(TASK);
        Class<?> controllerClass = loader.loadClass("com.android.launcher3.model.ModelTaskController");
        Class<?> bgDataModelClass = loader.loadClass("com.android.launcher3.model.BgDataModel");
        Class<?> allAppsListClass = loader.loadClass("com.android.launcher3.model.AllAppsList");

        Method execute = taskClass.getDeclaredMethod("execute", controllerClass, bgDataModelClass, allAppsListClass);
        Method updatePrivacy = taskClass.getDeclaredMethod("updatePrivacyIconCacheIfNeed", controllerClass);
        updatePrivacy.setAccessible(true);

        installer.hook(TASK, "updatePrivacyIconCacheIfNeed", chain -> {
            if (Boolean.TRUE.equals(executedOutsideLock.get())) {
                return null;
            }
            return chain.proceed();
        }, controllerClass);

        installer.hook(TASK, "execute", chain -> {
            Object task = chain.getThisObject();
            Object controller = chain.getArg(0);
            try {
                updatePrivacy.invoke(task, controller);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Pre-lock updatePrivacyIconCacheIfNeed failed", error);
            }
            Boolean previous = executedOutsideLock.get();
            executedOutsideLock.set(Boolean.TRUE);
            try {
                return chain.proceed();
            } finally {
                if (previous == null) executedOutsideLock.remove();
                else executedOutsideLock.set(previous);
            }
        }, controllerClass, bgDataModelClass, allAppsListClass);

        deoptimize.accept(execute);
        log.accept("Flyme launcher cold-start deadlock fix registered", null);
    }
}
