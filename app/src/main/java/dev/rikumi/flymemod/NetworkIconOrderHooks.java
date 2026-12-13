package dev.rikumi.flymemod;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/** Adjusts native animation destinations instead of moving or reattaching views. */
final class NetworkIconOrderHooks {
    private static final String CONTAINER = "com.android.systemui.statusbar.phone.StatusIconContainer";
    private static final String MOBILE = "com.flyme.systemui.statusbar.net.mobile.ui.view.FlymeModernStatusBarMobileView";
    private static final String WIFI = "com.flyme.systemui.statusbar.net.wifi.FlymeStatusBarWifiView";
    private final Consumer<Context> settings;
    private final IntSupplier mode, style;
    private final Map<View, Integer> reservedWidths = new WeakHashMap<>();
    private final Set<ViewGroup> containers = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Class<?>, Method[]> iconMethods = new java.util.HashMap<>();
    private Class<?> wifiClass, mobileClass;
    private int mobileGroupId = Integer.MIN_VALUE;

    NetworkIconOrderHooks(Consumer<Context> settings, IntSupplier mode, IntSupplier style) {
        this.settings = settings; this.mode = mode; this.style = style;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> type = loader.loadClass(CONTAINER);
        try { wifiClass = loader.loadClass(WIFI); } catch (ClassNotFoundException ignored) {}
        try { mobileClass = loader.loadClass(MOBILE); } catch (ClassNotFoundException ignored) {}
        Method stateFor = type.getDeclaredMethod("getViewStateFromChild", View.class);
        stateFor.setAccessible(true);
        Class<?> stateType = stateFor.getReturnType();
        Field visible = stateType.getField("visibleState");
        Method getX = stateType.getMethod("getXTranslation");
        Method setX = stateType.getMethod("setXTranslation", float.class);
        installer.hook(CONTAINER, "onMeasure", chain -> {
            ViewGroup root = (ViewGroup) chain.getThisObject();
            containers.add(root); settings.accept(root.getContext());
            ArrayList<Integer> kinds = new ArrayList<>();
            View wifi = null;
            boolean rtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            for (int i = 0; i < root.getChildCount(); i++) {
                View view = root.getChildAt(rtl ? root.getChildCount() - 1 - i : i);
                if (isWifi(view)) reservedWidths.remove(view);
                if (view.getVisibility() != View.VISIBLE || !isIconVisibleAndUnblocked(view)) continue;
                int kind = kind(root, view);
                if (kind < 0) continue;
                kinds.add(kind);
                if (kind == NetworkIconOrder.WIFI) wifi = view;
            }
            int[] categories = new int[kinds.size()];
            for (int i = 0; i < categories.length; i++) categories[i] = kinds.get(i);
            int extra = Math.round(NetworkIconOrder.reservedDp(categories, mode.getAsInt(), style.getAsInt())
                    * root.getResources().getDisplayMetrics().density);
            if (wifi != null && extra > 0) reservedWidths.put(wifi, extra);
            return chain.proceed();
        }, int.class, int.class);
        for (String method : new String[]{"getViewTotalMeasuredWidth", "getViewTotalWidth"}) {
            installer.hook(CONTAINER, method, chain -> {
                Object result = chain.proceed();
                int extra = reservedWidths.getOrDefault((View) chain.getArg(0), 0);
                return extra == 0 ? result : ((Number) result).intValue() + extra;
            }, View.class);
        }
        installer.hook(CONTAINER, "calculateIconTranslations", chain -> {
            Object result = chain.proceed();
            ViewGroup root = (ViewGroup) chain.getThisObject();
            containers.add(root); settings.accept(root.getContext());
            int order = mode.getAsInt();
            int iconStyle = style.getAsInt();
            if (order == 0 && iconStyle == StatusBarIconStyle.DEFAULT) return result;
            ArrayList<Object> states = new ArrayList<>();
            ArrayList<View> views = new ArrayList<>();
            ArrayList<Integer> kinds = new ArrayList<>();
            for (int i = 0; i < root.getChildCount(); i++) {
                View view = root.getChildAt(i);
                Object state = stateFor.invoke(null, view);
                if (state == null || visible.getInt(state) != 0 || view.getVisibility() != View.VISIBLE || view.getWidth() <= 0) continue;
                int kind = kind(root, view);
                if (kind < 0) continue;
                states.add(state); views.add(view); kinds.add(kind);
            }
            int count = states.size();
            float[] x = new float[count], widths = new float[count];
            int[] categories = new int[count];
            for (int i = 0; i < count; i++) {
                x[i] = ((Number) getX.invoke(states.get(i))).floatValue();
                widths[i] = views.get(i).getWidth(); categories[i] = kinds.get(i);
            }
            boolean rtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            // Undo the temporary native width contribution before sorting, so it
            // follows the Wi-Fi/mobile boundary rather than moving between SIMs.
            for (int i = 0; i < count; i++) {
                int reserved = reservedWidths.getOrDefault(views.get(i), 0);
                if (reserved == 0) continue;
                float edge = x[i];
                for (int j = 0; j < count; j++) if (rtl ? x[j] >= edge : x[j] <= edge) x[j] += rtl ? -reserved : reserved;
            }
            float[] positions = NetworkIconOrder.positions(x, widths, categories, order);
            positions = NetworkIconOrder.spaced(positions, categories, iconStyle,
                    root.getResources().getDisplayMetrics().density, rtl);
            for (int i = 0; i < count; i++) setX.invoke(states.get(i), positions[i]);
            return result;
        });
        deoptimize.accept(type.getDeclaredMethod("onLayout", boolean.class, int.class, int.class, int.class, int.class));
        deoptimize.accept(type.getDeclaredMethod("onMeasure", int.class, int.class));
    }

    private boolean isWifi(View view) {
        return wifiClass != null ? wifiClass.isInstance(view) : view.getClass().getName().equals(WIFI);
    }

    private boolean isMobile(View view) {
        return mobileClass != null ? mobileClass.isInstance(view) : view.getClass().getName().equals(MOBILE);
    }

    private boolean isIconVisibleAndUnblocked(View view) throws ReflectiveOperationException {
        Class<?> cls = view.getClass();
        Method[] pair = iconMethods.get(cls);
        if (pair == null) {
            pair = new Method[]{cls.getMethod("isIconVisible"), cls.getMethod("isIconBlocked")};
            iconMethods.put(cls, pair);
        }
        return (Boolean) pair[0].invoke(view) && !(Boolean) pair[1].invoke(view);
    }

    private int kind(ViewGroup root, View view) {
        if (isWifi(view)) return NetworkIconOrder.WIFI;
        if (!isMobile(view)) return NetworkIconOrder.OTHER;
        int id = mobileGroupId;
        if (id == Integer.MIN_VALUE) {
            id = root.getResources().getIdentifier("mobile_group", "id", "com.android.systemui");
            mobileGroupId = id;
        }
        View group = id == 0 ? null : view.findViewById(id);
        // The merged second SIM has no slot even though its native state is visible.
        return group != null && group.getAlpha() == 0f ? -1 : NetworkIconOrder.MOBILE;
    }

    void refresh() { for (ViewGroup root : new ArrayList<>(containers)) root.requestLayout(); }
}
