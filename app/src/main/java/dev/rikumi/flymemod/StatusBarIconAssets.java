package dev.rikumi.flymemod;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import java.util.HashMap;
import java.util.Map;

/** Loads extracted artwork through module resources, never through SystemUI resource IDs. */
final class StatusBarIconAssets {
    private final Context context;
    private final Map<String, Drawable.ConstantState> states = new HashMap<>();
    private final Map<String, Integer> ids = new HashMap<>();
    private final Map<Integer, Boolean> available = new HashMap<>();
    StatusBarIconAssets(Context host) throws android.content.pm.PackageManager.NameNotFoundException {
        context = host.createPackageContext("dev.rikumi.flymemod", 0);
    }
    private String prefix(int style) {
        return style == StatusBarIconStyle.HYPER_OS ? "status_bar_hyperos_" : "status_bar_coloros_";
    }
    private int id(String name) {
        return ids.computeIfAbsent(name, key -> context.getResources().getIdentifier(key, "drawable", "dev.rikumi.flymemod"));
    }
    boolean available(int style) {
        if (StatusBarIconStyle.clamp(style) == 0) return false;
        Boolean cached = available.get(style);
        if (cached != null) return cached;
        boolean result = hasResources(style); available.put(style, result); return result;
    }
    private boolean hasResources(int style) {
        String prefix = prefix(style);
        for (String type : new String[]{"wifi", "mobile"}) for (int i = 0; i <= 4; i++)
            if (id(prefix + type + "_" + i) == 0) return false;
        String battery = prefix + (style == StatusBarIconStyle.COLOR_OS_VERTICAL ? "vertical_" : "") + "battery_";
        return id(battery + "frame") != 0 && id(battery + "fill") != 0;
    }
    private Drawable load(String name) {
        int resource = id(name); if (resource == 0) return null;
        Drawable.ConstantState state = states.get(name);
        if (state == null) {
            Drawable drawable = context.getDrawable(resource);
            state = drawable.getConstantState();
            if (state == null) return drawable.mutate();
            states.put(name, state);
        }
        return state.newDrawable(context.getResources()).mutate();
    }
    Drawable signal(int style, StatusBarIconStyle.Signal signal) {
        String prefix = prefix(style), type = signal.wifi() ? "wifi" : "mobile";
        int levels = style == StatusBarIconStyle.HYPER_OS && signal.wifi() ? 3 : 4;
        int level = StatusBarIconStyle.bars(signal, levels);
        if (signal.unavailable()) {
            String unavailable = prefix + type + "_unavailable" + (signal.wifi() ? "_" + level : "");
            Drawable special = load(unavailable);
            if (special != null) return special;
        }
        return load(prefix + type + "_" + level);
    }
    int batteryColor(int style, boolean charging, boolean powerSave, int level, int tint) {
        String state = charging ? "charging" : powerSave ? "power_save" : level <= 20 ? "low" : null;
        if (state == null) return tint;
        String name = prefix(style) + "battery_" + state + "_color";
        int color = ids.computeIfAbsent(name, key -> context.getResources().getIdentifier(key, "color", "dev.rikumi.flymemod"));
        return color == 0 ? tint : context.getColor(color);
    }
    Drawable battery(int style, String part) {
        String prefix = prefix(style);
        if (!part.equals("charging") && style == StatusBarIconStyle.COLOR_OS_VERTICAL) prefix += "vertical_";
        return load(prefix + "battery_" + part);
    }
    float signalInset(int style) {
        float density = context.getResources().getDisplayMetrics().density;
        return style == StatusBarIconStyle.COLOR_OS || style == StatusBarIconStyle.COLOR_OS_VERTICAL ? Math.round(density) : 0f;
    }
    float batterySpacing(int style) {
        return style == StatusBarIconStyle.COLOR_OS || style == StatusBarIconStyle.COLOR_OS_VERTICAL
                ? 1.5f * context.getResources().getDisplayMetrics().density
                : 0f;
    }
    static void fit(Drawable drawable, Rect bounds) {
        float ratio = Math.min(bounds.width() / (float) Math.max(1, drawable.getIntrinsicWidth()),
                bounds.height() / (float) Math.max(1, drawable.getIntrinsicHeight()));
        int width = Math.round(drawable.getIntrinsicWidth() * ratio), height = Math.round(drawable.getIntrinsicHeight() * ratio);
        int left = bounds.left + (bounds.width() - width) / 2, top = bounds.top + (bounds.height() - height) / 2;
        drawable.setBounds(left, top, left + width, top + height);
    }
}
