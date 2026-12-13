package dev.rikumi.flymemod;

import android.content.Context;
import android.graphics.Typeface;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class ClockTypefaceLoader {
    private final Map<Integer, Typeface> fonts = new ConcurrentHashMap<>();
    private final Set<Integer> prewarmedFamilies = ConcurrentHashMap.newKeySet();
    private volatile Context moduleContext;

    Typeface resolve(Context context, int family, int selectedWeight, Typeface nativeFont) throws Exception {
        if (family <= 0 || family >= ModuleSettings.CLOCK_FONT_NAMES.length) return null;
        int fontWeight = normalizeWeight(family, selectedWeight, nativeFont);
        int key = family * 1000 + fontWeight;
        Typeface cached = fonts.get(key);
        if (cached != null) return cached;
        Typeface built = buildFont(context, family, fontWeight, key);
        scheduleFamilyPrewarm(context, family);
        return built;
    }

    private static int normalizeWeight(int family, int selectedWeight, Typeface nativeFont) {
        int fontWeight = selectedWeight == 0 ? (nativeFont == null ? 400 : nativeFont.getWeight()) : selectedWeight;
        fontWeight = Math.max(100, Math.min(900, fontWeight));
        if (family == 2) fontWeight = Math.max(200, Math.min(800, fontWeight));
        if (family == 3) fontWeight = Math.max(300, fontWeight);
        if (family == 4) fontWeight = fontWeight >= 600 ? 700 : fontWeight >= 500 ? 500 : 400;
        return fontWeight;
    }

    private synchronized Typeface buildFont(Context context, int family, int fontWeight, int key) throws Exception {
        Typeface cached = fonts.get(key);
        if (cached != null) return cached;
        Context ctx = moduleContext;
        if (ctx == null) {
            ctx = context.getApplicationContext().createPackageContext("dev.rikumi.flymemod", 0);
            moduleContext = ctx;
        }
        String asset = family == 4
                ? (fontWeight >= 600 ? "Lato-Bold.ttf" : fontWeight >= 500 ? "Lato-Medium.ttf" : "Lato-Regular.ttf")
                : ModuleSettings.CLOCK_FONT_NAMES[family] + ".ttf";
        Typeface.Builder builder = new Typeface.Builder(ctx.getAssets(), "clock_fonts/" + asset);
        if (family != 4) builder.setFontVariationSettings("'wght' " + fontWeight + (family == 1 ? ", 'opsz' 32" : ""));
        Typeface result = builder.setWeight(fontWeight).setItalic(false).build();
        if (result == null) throw new IllegalStateException("Cannot load clock font " + asset);
        fonts.put(key, result);
        return result;
    }

    private void scheduleFamilyPrewarm(Context context, int family) {
        if (!prewarmedFamilies.add(family)) return;
        Context appContext = context.getApplicationContext();
        Thread t = new Thread(() -> {
            for (int w : new int[]{300, 400, 500, 600}) {
                int normalized = normalizeWeight(family, w, null);
                int key = family * 1000 + normalized;
                if (fonts.containsKey(key)) continue;
                try { buildFont(appContext, family, normalized, key); }
                catch (Exception ignored) {}
            }
        }, "FlymeMod-font-prewarm");
        t.setDaemon(true);
        t.start();
    }
}
