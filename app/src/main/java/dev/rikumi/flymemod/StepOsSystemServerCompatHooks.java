package dev.rikumi.flymemod;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Binder;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * System-server compatibility hooks for ported StepAOS SystemUI components running on a Flyme 12 base.
 *
 * Specifically, com.stepos.systemuiex (ScreenRecordService) adds its floating control overlay with
 * meizuFlags |= 0x400 (MEIZU_FLAG_SKIP_CAPTURE) so the recorder bar does not appear in captured video.
 * On Flyme 12's WindowManagerService, addWindow() requires the signature|preinstalled permission
 * "flyme.permission.SKIP_CAPTURE", which com.stepos.systemuiex does not declare in its manifest.
 * Granting that check specifically for the privileged com.stepos.systemuiex package restores screen
 * recording without stripping skip-capture protection.
 */
final class StepOsSystemServerCompatHooks {
    private static final String PERMISSION_SKIP_CAPTURE = "flyme.permission.SKIP_CAPTURE";
    private static final String STEPOS_SYSTEMUIEX_PACKAGE = "com.stepos.systemuiex";

    private StepOsSystemServerCompatHooks() {}

    static void install(ClassLoader loader,
                        SignalHooks.Installer installer,
                        Consumer<Method> deoptimizer,
                        BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        Class<?> wmsClass = loader.loadClass("com.android.server.wm.WindowManagerService");
        Field contextField = StepOsCompat.declaredField(wmsClass, "mContext", null);
        if (deoptimizer != null) {
            for (Method method : wmsClass.getDeclaredMethods()) {
                String name = method.getName();
                if ("addWindow".equals(name) || "checkCallingPermission".equals(name)) {
                    try { deoptimizer.accept(method); } catch (Throwable ignored) {}
                }
            }
        }
        installer.hook("com.android.server.wm.WindowManagerService", "checkCallingPermission", chain -> {
            Object result = chain.proceed();
            if (Boolean.TRUE.equals(result)) return result;
            if (!PERMISSION_SKIP_CAPTURE.equals(chain.getArg(0))) return result;
            int callingUid = Binder.getCallingUid();
            Context context = (Context) contextField.get(chain.getThisObject());
            if (context == null) return result;
            long token = Binder.clearCallingIdentity();
            try {
                PackageManager pm = context.getPackageManager();
                if (pm == null) return result;
                String[] packages = pm.getPackagesForUid(callingUid);
                if (packages != null) {
                    for (String pkg : packages) {
                        if (STEPOS_SYSTEMUIEX_PACKAGE.equals(pkg)) {
                            return Boolean.TRUE;
                        }
                    }
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
            return result;
        }, String.class, String.class, boolean.class);
        log.accept("StepAOS system_server SKIP_CAPTURE compatibility hook installed", null);
    }
}
