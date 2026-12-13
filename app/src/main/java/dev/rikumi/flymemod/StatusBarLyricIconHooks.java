package dev.rikumi.flymemod;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Only the persistent native lyric ticker owns these icon switchers. */
final class StatusBarLyricIconHooks {
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<View, State> icons = new WeakHashMap<>();
    private final ThreadLocal<Boolean> applying = new ThreadLocal<>();

    StatusBarLyricIconHooks(Consumer<Context> settings, BooleanSupplier enabled) {
        this.settings = settings; this.enabled = enabled;
    }
    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        Class<?> ticker = loader.loadClass("com.flyme.systemui.statusbar.ticker.AdvertTickerView");
        Field icon = ticker.getField("mIconSwitcher");
        installer.hook(ticker.getName(), "onFinishInflate", chain -> {
            Object result = chain.proceed();
            View view = (View) icon.get(chain.getThisObject());
            if (view != null && !icons.containsKey(view)) {
                settings.accept(view.getContext());
                State state = new State(view); icons.put(view, state);
                view.addOnAttachStateChangeListener(state); state.apply();
            }
            return result;
        });
        installer.hook("android.view.View", "setVisibility", chain -> {
            if (icons.isEmpty()) return chain.proceed();
            View view = (View) chain.getThisObject();
            State state = icons.get(view);
            if (state == null || Boolean.TRUE.equals(applying.get())) return chain.proceed();
            settings.accept(view.getContext());
            int visibility = (Integer) chain.getArg(0);
            state.nativeVisibility = visibility;
            // GONE removes the ImageSwitcher's width and its own end margin in LinearLayout.
            return chain.proceed(new Object[]{enabled.getAsBoolean() ? View.GONE : visibility});
        }, int.class);
        for (String method : new String[]{"addNotification", "removeNotification", "setVisibility", "onFinishInflate"})
            for (Method candidate : ticker.getDeclaredMethods())
                if (candidate.getName().equals(method)) deoptimize.accept(candidate);
    }
    void refresh() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(this::refresh); return; }
        for (State state : new ArrayList<>(icons.values())) state.apply();
    }
    private final class State implements View.OnAttachStateChangeListener {
        private final WeakReference<View> owner;
        private int nativeVisibility;
        State(View icon) { owner = new WeakReference<>(icon); nativeVisibility = icon.getVisibility(); }
        void apply() {
            View icon = owner.get(); if (icon == null) return;
            int target = enabled.getAsBoolean() ? View.GONE : nativeVisibility;
            if (icon.getVisibility() == target) return;
            applying.set(Boolean.TRUE);
            try { icon.setVisibility(target); } finally { applying.remove(); }
        }
        @Override public void onViewAttachedToWindow(View view) { apply(); }
        @Override public void onViewDetachedFromWindow(View view) { }
    }
}
