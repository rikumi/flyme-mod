package dev.rikumi.flymemod;

import android.view.View;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

final class TileForegroundBrightness {
    private static final int SUBTITLE_BRIGHTNESS_PERCENT = 70;
    private final BooleanSupplier enabled, subtitleEnabled, splitNetwork;
    private final IntSupplier percentage;
    private final BiConsumer<String, Throwable> log;
    private final Class<?> tile;
    private final Method square;
    private final Set<View> tiles = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<View> icons = Collections.newSetFromMap(new WeakHashMap<>());

    TileForegroundBrightness(ClassLoader loader, BooleanSupplier enabled, IntSupplier percentage,
                             BooleanSupplier subtitleEnabled, BooleanSupplier splitNetwork,
                             BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        this.enabled = enabled;
        this.percentage = percentage;
        this.subtitleEnabled = subtitleEnabled;
        this.splitNetwork = splitNetwork;
        this.log = log;
        tile = loader.loadClass("com.android.systemui.qs.tileimpl.QSTileViewImpl");
        square = tile.getMethod("isSquareTile");
    }

    int subtitle(View owner, int color) throws ReflectiveOperationException {
        tiles.add(owner);
        if (!subtitleEnabled.getAsBoolean()) return color;
        boolean horizontal = tile.isInstance(owner) ? !(Boolean) square.invoke(owner)
                : splitNetwork.getAsBoolean() && owner.getClass().getName().equals(
                        "com.flyme.systemui.qs.tileimpl.ConnectivityQSTileViewImpl");
        return horizontal ? withBrightness(color, SUBTITLE_BRIGHTNESS_PERCENT) : color;
    }

    int icon(View owner, int state, int color) {
        icons.add(owner);
        return enabled.getAsBoolean() && (state == 0 || state == 1) && isGray(color)
                ? withBrightness(color, percentage.getAsInt()) : color;
    }

    // Flyme expresses gray foreground brightness through alpha over the tile surface.
    // Keep the native day/night RGB and replace alpha rather than multiplying it repeatedly.
    static int withBrightness(int color, int percentage) {
        if ((color >>> 24) == 0) return color;
        return (color & 0x00ffffff) | (Math.round(
                ModuleSettings.tileForegroundBrightness(percentage) * 255f / 100f) << 24);
    }

    private static boolean isGray(int color) {
        int r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
        return Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 16;
    }

    void refresh() {
        refresh(tiles, "updateResources");
        refresh(icons, "setIconForUiModelChange");
    }

    private void refresh(Set<View> views, String method) {
        for (View view : new ArrayList<>(views)) {
            try { view.getClass().getMethod(method).invoke(view); }
            catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot refresh tile foreground brightness", error);
            }
        }
    }
}
