package dev.rikumi.flymemod;

import android.content.SharedPreferences;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * System-server package visibility filter modeled after Hide My Applist (HMA):
 * hides selected root-environment packages from other non-system applications while
 * allowing system apps and mutual visibility among packages inside the hidden set.
 */
final class RootEnvironmentHideHooks {
    private static volatile String cachedRawPackages;
    private static volatile Set<String> cachedPackageSet = Collections.emptySet();

    private RootEnvironmentHideHooks() {}

    static void install(ClassLoader loader, SignalHooks.Installer installer,
                        Supplier<SharedPreferences> remotePrefsSupplier,
                        Consumer<Method> deoptimize, BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        Class<?> appsFilterBase = loader.loadClass("com.android.server.pm.AppsFilterBase");
        Class<?> packageStateInternal = loader.loadClass("com.android.server.pm.pkg.PackageStateInternal");
        Class<?> sharedUserApi = loader.loadClass("com.android.server.pm.pkg.SharedUserApi");
        Class<?> snapshotClass = loader.loadClass("com.android.server.pm.snapshot.PackageDataSnapshot");

        Method getPackageName = packageStateInternal.getMethod("getPackageName");
        Method isSystem = packageStateInternal.getMethod("isSystem");
        Method getAppId = packageStateInternal.getMethod("getAppId");
        Method getPackageStates = sharedUserApi.getMethod("getPackageStates");

        Method targetMethod = appsFilterBase.getDeclaredMethod(
                "shouldFilterApplication",
                snapshotClass, int.class, Object.class, packageStateInternal, int.class);
        deoptimize.accept(targetMethod);

        try {
            Class<?> computerEngine = loader.loadClass("com.android.server.pm.ComputerEngine");
            for (Method m : computerEngine.getDeclaredMethods()) {
                if ("shouldFilterApplication".equals(m.getName())) {
                    deoptimize.accept(m);
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }

        installer.hook(appsFilterBase.getName(), "shouldFilterApplication", chain -> {
            SharedPreferences prefs = remotePrefsSupplier.get();
            if (prefs == null || !prefs.getBoolean(ModuleSettings.HIDE_ROOT_ENV_APPS_ENABLED, false)) {
                return chain.proceed();
            }
            Set<String> hidden = parseHiddenPackages(prefs.getString(ModuleSettings.HIDE_ROOT_ENV_APP_PACKAGES, ""));
            if (hidden.isEmpty()) return chain.proceed();

            int callingUid = (Integer) chain.getArg(1);
            int callingAppId = callingUid % 100000;
            if (callingAppId < 10000) return chain.proceed();

            Object targetState = chain.getArg(3);
            if (targetState == null) return chain.proceed();
            int targetAppId = (Integer) getAppId.invoke(targetState);
            if (callingAppId == targetAppId) return chain.proceed();

            String targetPkg = (String) getPackageName.invoke(targetState);
            if (targetPkg == null || !hidden.contains(targetPkg)) return chain.proceed();

            Object callingSetting = chain.getArg(2);
            if (callingSetting == null) return chain.proceed();
            if (isCallerExempt(callingSetting, hidden, packageStateInternal, sharedUserApi,
                    getPackageName, isSystem, getPackageStates)) {
                return chain.proceed();
            }
            return true;
        }, snapshotClass, int.class, Object.class, packageStateInternal, int.class);

        log.accept("Root environment package visibility filter hook registered", null);
    }

    private static Set<String> parseHiddenPackages(String raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        if (raw.equals(cachedRawPackages)) return cachedPackageSet;
        Set<String> parsed = new HashSet<>();
        for (String line : raw.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) parsed.add(trimmed);
        }
        Set<String> result = parsed.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(parsed);
        cachedRawPackages = raw;
        cachedPackageSet = result;
        return result;
    }

    private static boolean isCallerExempt(Object callingSetting, Set<String> hidden,
                                          Class<?> packageStateInternal, Class<?> sharedUserApi,
                                          Method getPackageName, Method isSystem, Method getPackageStates) {
        try {
            if (packageStateInternal.isInstance(callingSetting)) {
                if (Boolean.TRUE.equals(isSystem.invoke(callingSetting))) return true;
                String callerPkg = (String) getPackageName.invoke(callingSetting);
                return callerPkg != null && hidden.contains(callerPkg);
            }
            if (sharedUserApi.isInstance(callingSetting)) {
                Object statesObj = getPackageStates.invoke(callingSetting);
                if (statesObj instanceof Collection<?> states && !states.isEmpty()) {
                    boolean allSystem = true;
                    for (Object state : states) {
                        if (!packageStateInternal.isInstance(state)) continue;
                        String callerPkg = (String) getPackageName.invoke(state);
                        if (callerPkg != null && hidden.contains(callerPkg)) return true;
                        if (!Boolean.TRUE.equals(isSystem.invoke(state))) allSystem = false;
                    }
                    return allSystem;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return true;
        }
        return false;
    }
}
