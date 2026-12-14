package dev.rikumi.flymemod;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * SAF document picker result routing for FlymeLauncher.
 * QuickstepLauncher uses launchMode=singleTask on the home task, so direct startActivityForResult
 * against DocumentsUI can lose or cancel results; routing through Launcher's own ProxyActivityStarter
 * guarantees reliable result delivery and keeps temporary URI read grants alive while decoding.
 */
final class LauncherIconFileChooser {
    private static final int REQUEST = 0x4649;
    private static final String LAUNCHER = "com.android.launcher3.Launcher";
    private static final String PROXY = "com.android.launcher3.proxy.ProxyActivityStarter";
    private static final String PARAMS = "com.android.launcher3.util.StartActivityParams";

    private record Request(Activity launcher, Object token, BiConsumer<Uri, Runnable> result) {}

    private static volatile Request pending;
    private static volatile boolean active;
    private static volatile Constructor<?> paramsCtor;
    private static volatile Field paramsIntentField;
    private static volatile Field paramsRequireResultField;
    private static volatile Method proxyLaunchIntentMethod;

    static void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        Class<?> launcher = loader.loadClass(LAUNCHER);
        Method launcherOnResult = launcher.getDeclaredMethod("onActivityResult", int.class, int.class, Intent.class);
        installer.hook(LAUNCHER, "onActivityResult", chain -> {
            Request request = pending;
            if (active && request != null && request.launcher == chain.getThisObject()
                    && (Integer) chain.getArg(0) == REQUEST) {
                pending = null;
                Intent data = (Intent) chain.getArg(2);
                Uri uri = (Integer) chain.getArg(1) == Activity.RESULT_OK && data != null ? data.getData() : null;
                request.result.accept(uri, () -> {});
                return null;
            }
            return chain.proceed();
        }, int.class, int.class, Intent.class);
        deoptimize.accept(launcherOnResult);

        try {
            Class<?> proxy = loader.loadClass(PROXY);
            Class<?> params = loader.loadClass(PARAMS);
            Constructor<?> ctor = params.getConstructor(PendingIntent.class, int.class);
            Field intentField = params.getField("intent");
            Field requireResultField = params.getField("requireActivityResult");
            Method getLaunchIntent = proxy.getMethod("getLaunchIntent", Context.class, params);
            Method proxyOnResult = proxy.getDeclaredMethod("onActivityResult", int.class, int.class, Intent.class);
            Method proxyOnDestroy = proxy.getDeclaredMethod("onDestroy");

            installer.hook(PROXY, "onActivityResult", chain -> {
                Request request = pending;
                if (active && request != null && (Integer) chain.getArg(0) == REQUEST) {
                    pending = null;
                    Activity proxyActivity = (Activity) chain.getThisObject();
                    Intent data = (Intent) chain.getArg(2);
                    Uri uri = (Integer) chain.getArg(1) == Activity.RESULT_OK && data != null ? data.getData() : null;
                    Runnable finish = () -> {
                        if (!proxyActivity.isFinishing() && !proxyActivity.isDestroyed()) {
                            proxyActivity.finishAndRemoveTask();
                        }
                    };
                    if (uri == null) {
                        request.result.accept(null, () -> {});
                        finish.run();
                    } else {
                        request.result.accept(uri, finish);
                    }
                    return null;
                }
                return chain.proceed();
            }, int.class, int.class, Intent.class);

            installer.hook(PROXY, "onDestroy", chain -> {
                Object result = chain.proceed();
                Request request = pending;
                Activity proxyActivity = (Activity) chain.getThisObject();
                if (request != null && proxyActivity.isFinishing()) {
                    // Proxy closed without delivering a result (e.g. task dismissed); clear stale request.
                    pending = null;
                    request.result.accept(null, () -> {});
                }
                return result;
            });

            deoptimize.accept(proxyOnResult);
            deoptimize.accept(proxyOnDestroy);

            paramsCtor = ctor;
            paramsIntentField = intentField;
            paramsRequireResultField = requireResultField;
            proxyLaunchIntentMethod = getLaunchIntent;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Fallback to direct Launcher.onActivityResult when ProxyActivityStarter is unavailable.
        }

        active = true;
    }

    static void open(Activity activity, Object token, BiConsumer<Uri, Runnable> result) {
        if (!active || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            throw new IllegalStateException("图片选择器当前不可用");
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        pending = new Request(activity, token, result);
        try {
            if (paramsCtor != null && paramsIntentField != null && proxyLaunchIntentMethod != null) {
                Object params = paramsCtor.newInstance((PendingIntent) null, REQUEST);
                paramsIntentField.set(params, intent);
                if (paramsRequireResultField != null) paramsRequireResultField.setBoolean(params, true);
                Intent proxyIntent = (Intent) proxyLaunchIntentMethod.invoke(null, activity, params);
                activity.startActivity(proxyIntent);
                return;
            }
            activity.startActivityForResult(intent, REQUEST);
        } catch (Throwable error) {
            pending = null;
            if (error instanceof RuntimeException runtime) throw runtime;
            throw new RuntimeException(error);
        }
    }

    static void cancel(Object token) {
        Request current = pending;
        if (current != null && current.token == token) pending = null;
    }

    private LauncherIconFileChooser() {}
}
