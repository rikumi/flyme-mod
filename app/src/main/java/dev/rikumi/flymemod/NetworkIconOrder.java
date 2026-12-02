package dev.rikumi.flymemod;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Reorders network entries in physical left-to-right order, preserving widths and gaps. */
final class NetworkIconOrder {
    static final int OTHER = 0, WIFI = 1, MOBILE = 2;

    // ColorOS already trims 1dp per facing edge.
    // Restore that trim between Wi-Fi and mobile in either order.
    static float gapDp(int style, int left, int right) {
        if (!((left == WIFI && right == MOBILE) || (left == MOBILE && right == WIFI))) return 0f;
        if (style == StatusBarIconStyle.HYPER_OS) return 2f;
        return style == StatusBarIconStyle.COLOR_OS || style == StatusBarIconStyle.COLOR_OS_VERTICAL ? 2f : 0f;
    }

    static float reservedDp(int[] kinds, int mode, int style) {
        List<Integer> networks = new ArrayList<>();
        for (int kind : kinds) if (kind != OTHER) networks.add(kind);
        if (mode == WIFI || mode == MOBILE) networks.sort(Comparator.comparingInt(kind -> kind == mode ? 0 : 1));
        int next = 0, previous = OTHER;
        float gap = 0f;
        for (int kind : kinds) {
            int current = kind == OTHER ? OTHER : networks.get(next++);
            gap += gapDp(style, previous, current);
            previous = current;
        }
        return gap;
    }

    static float[] spaced(float[] positions, int[] kinds, int style, float density, boolean rtl) {
        float[] result = positions.clone();
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < positions.length; i++) order.add(i);
        order.sort(Comparator.comparingDouble(i -> positions[i]));
        for (int i = 1; i < order.size(); i++) {
            float gap = Math.round(gapDp(style, kinds[order.get(i - 1)], kinds[order.get(i)]) * density);
            // Keep the battery-facing edge fixed in both layout directions.
            for (int j = rtl ? i : 0; j < (rtl ? order.size() : i); j++) result[order.get(j)] += rtl ? gap : -gap;
        }
        return result;
    }

    static float[] positions(float[] x, float[] widths, int[] kinds, int mode) {
        float[] result = x.clone();
        if (mode != WIFI && mode != MOBILE) return result;
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < x.length; i++) order.add(i);
        order.sort(Comparator.comparingDouble(i -> x[i]));
        List<Integer> networks = new ArrayList<>();
        boolean wifi = false, mobile = false;
        for (int index : order) {
            if (kinds[index] == OTHER) continue;
            networks.add(index);
            wifi |= kinds[index] == WIFI;
            mobile |= kinds[index] == MOBILE;
        }
        if (!wifi || !mobile) return result;
        // Stable sorting retains the native order of the two SIMs, including RTL layouts.
        networks.sort(Comparator.comparingInt(i -> kinds[i] == mode ? 0 : 1));
        float next = x[order.get(0)];
        int networkIndex = 0;
        for (int i = 0; i < order.size(); i++) {
            int original = order.get(i);
            int target = kinds[original] == OTHER ? original : networks.get(networkIndex++);
            result[target] = next;
            next += widths[target];
            if (i + 1 < order.size()) {
                next += x[order.get(i + 1)] - x[original] - widths[original];
            }
        }
        return result;
    }
}
