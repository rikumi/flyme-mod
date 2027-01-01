package dev.rikumi.flymemod;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Message;
import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class MBackAssistantHooks {
    private static final String ACTIONS = "com.flyme.systemui.navigationbar.actions.NavBarActionsConfig";
    private static final String[] ASSISTANTS = {
            "com.meizu.voiceassistant",
            "com.stepos.ailauncher"
    };
    private final ClassLoader loader;
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;

    MBackAssistantHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled)
            throws ReflectiveOperationException {
        this.loader = loader;
        this.settings = settings;
        this.enabled = enabled;
        loader.loadClass(ACTIONS).getDeclaredMethod("getMBackLongTouchAction", Context.class);
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        installer.hook(ACTIONS, "getMBackLongTouchAction", chain -> {
            Object action = chain.proceed();
            Context context = (Context) chain.getArg(0);
            settings.accept(context);
            if (!enabled.getAsBoolean() || !"ai".equals(action)) return action;
            PackageManager pm = context.getPackageManager();
            for (String pkg : ASSISTANTS) {
                try {
                    pm.getApplicationInfo(pkg, 0);
                    return action;
                } catch (PackageManager.NameNotFoundException ignored) {
                }
            }
            return "home";
        }, Context.class);
        deoptimize.accept(loader.loadClass("com.flyme.systemui.navigationbar.MBackButtonController$1")
                .getDeclaredMethod("handleMessage", Message.class));
        deoptimize.accept(loader.loadClass("com.flyme.systemui.navigationbar.NavBarExt")
                .getDeclaredMethod("onLongTouchWithoutPressure"));
        deoptimize.accept(loader.loadClass("com.flyme.systemui.navigationbar.MBackButtonController")
                .getDeclaredMethod("prepareLongClickTime"));
    }
}
