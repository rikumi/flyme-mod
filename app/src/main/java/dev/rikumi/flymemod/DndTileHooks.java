package dev.rikumi.flymemod;

import java.lang.reflect.Method;
import java.util.function.Consumer;

/** A module-owned spec backed by a separate native DndTile and native 2x1 view. */
final class DndTileHooks {
    private static boolean matches(Object spec) {
        return DndTileService.SPEC.equals(spec) || DndTileService.FULL_SPEC.equals(spec);
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        String factory = "com.android.systemui.qs.tileimpl.QSFactoryImpl";
        String specs = "com.flyme.systemui.controlcenter.qs.TileSpecUtil";
        String types = "com.flyme.systemui.controlcenter.qs.TileTypeUtil";
        Class<?> factoryClass = loader.loadClass(factory);
        factoryClass.getDeclaredMethod("createTileInternal", String.class);
        loader.loadClass(specs).getDeclaredMethod("isDndTile", String.class);
        loader.loadClass(types).getDeclaredMethod("getTileType", String.class);
        // The outer native factory still initializes the tile once and assigns the
        // module spec. Keep that identity for independent layout, editing and removal.
        installer.hook(factory, "createTileInternal", chain -> matches(chain.getArg(0))
                ? chain.proceed(new Object[]{"dnd"}) : chain.proceed(), String.class);
        // Native view creation, dynamic focus-mode icon/description, side target and
        // default 2x1 sizing must classify this spec exactly like the stock DND spec.
        installer.hook(specs, "isDndTile", chain -> matches(chain.getArg(0)) ? true : chain.proceed(), String.class);
        installer.hook(types, "getTileType", chain -> matches(chain.getArg(0))
                ? chain.proceed(new Object[]{"dnd"}) : chain.proceed(), String.class);
        installer.hook("com.android.systemui.qs.tileimpl.QSIconViewImpl", "getCircleIconBgColor", chain ->
                matches(chain.getArg(0)) ? chain.proceed(new Object[]{"dnd", chain.getArg(1)}) : chain.proceed(),
                String.class, int.class);
        for (String name : new String[]{factory, specs, types,
                "com.flyme.systemui.controlcenter.phone.MzQSPanelController",
                "com.android.systemui.qs.tileimpl.QSTileViewImpl"}) {
            for (Method method : loader.loadClass(name).getDeclaredMethods()) {
                if (method.getName().equals("createTile") || method.getName().equals("createTileInternal")
                        || method.getName().equals("isDndTile") || method.getName().equals("getTileType")
                        || method.getName().equals("addTile") || method.getName().equals("getUnavailableColor")
                        || method.getName().equals("getUnavailableColorNightModel")) deoptimize.accept(method);
            }
        }
    }
}
