package dev.rikumi.flymemod;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import java.lang.reflect.*;
import java.util.function.*;

final class AddPanelHooks {
    private static final String PANEL = "com.flyme.systemui.controlcenter.qs.customize.TileWidgetLayoutContainer";
    private static final String SQUARE = "com.flyme.systemui.qs.tileimpl.SquareQSTileViewImpl";
    private final BooleanSupplier names;
    private final Consumer<Context> settings;
    private final BiConsumer<String, Throwable> log;
    private final ThreadLocal<Boolean> labelScope = new ThreadLocal<>();
    private Field labelVisibleField;
    private Method getLabelContainer, getLabel, applyConstraints, repositionIconAndLabel;

    AddPanelHooks(Consumer<Context> settings, BooleanSupplier names, BiConsumer<String, Throwable> log) {
        this.settings = settings;
        this.names = names;
        this.log = log;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        Class<?> panel = loader.loadClass(PANEL);
        Class<?> square = loader.loadClass(SQUARE);
        Class<?> record = loader.loadClass("com.android.systemui.qs.QSPanelControllerBase$TileRecord");
        labelVisibleField = square.getField("labelVisible");
        getLabelContainer = square.getMethod("getLabelContainer");
        getLabel = square.getMethod("getLabel");
        applyConstraints = square.getMethod("applyConstraints");
        repositionIconAndLabel = square.getMethod("repositionIconAndLabel");

        installer.hook("com.android.systemui.Prefs", "getBoolean", chain -> {
            if (Boolean.TRUE.equals(labelScope.get()) && names.getAsBoolean()
                    && "QsShowTileLabel".equals(chain.getArg(1))) return true;
            return chain.proceed();
        }, Context.class, String.class, boolean.class);

        try {
            panel.getDeclaredMethod("createTileView", record);
            installer.hook(PANEL, "createTileView", chain -> {
                View view = (View) chain.getThisObject();
                settings.accept(view.getContext());
                Boolean previous = labelScope.get();
                labelScope.set(true);
                try { return chain.proceed(); }
                finally { restoreScope(previous); }
            }, record);
        } catch (NoSuchMethodException ignored) {
            panel.getDeclaredMethod("createQsTileView", String.class);
            installer.hook(PANEL, "createQsTileView", chain -> {
                View view = (View) chain.getThisObject();
                settings.accept(view.getContext());
                Boolean previous = labelScope.get();
                labelScope.set(true);
                try { return chain.proceed(); }
                finally { restoreScope(previous); }
            }, String.class);
        }

        for (String method : new String[]{"onAttachedToWindow", "updateLabelVisibility", "onInit"}) {
            boolean syncAfter = !"onInit".equals(method);
            installer.hook(SQUARE, method, chain -> {
                View view = (View) chain.getThisObject();
                settings.accept(view.getContext());
                boolean inPanel = isInPanel(view, panel);
                Boolean previous = labelScope.get();
                labelScope.set(inPanel);
                try {
                    Object result = chain.proceed();
                    if (syncAfter) syncLabelView(view);
                    return result;
                } finally {
                    restoreScope(previous);
                }
            });
            deoptimize.accept(square.getDeclaredMethod(method));
        }
        deoptimize.accept(loader.loadClass("com.android.systemui.Prefs")
                .getDeclaredMethod("getBoolean", Context.class, String.class, boolean.class));
    }

    private static boolean isInPanel(View view, Class<?> panel) {
        for (View v = view; v != null; v = v.getParent() instanceof View p ? p : null) {
            if (panel.isInstance(v)) return true;
        }
        return false;
    }

    private void syncLabelView(View view) {
        try {
            boolean visible = labelVisibleField.getBoolean(view);
            View container = (View) getLabelContainer.invoke(view);
            View label = (View) getLabel.invoke(view);
            if (!visible) {
                boolean changed = false;
                if (container != null) {
                    container.animate().cancel();
                    if (container.getParent() instanceof ViewGroup parent) {
                        parent.removeView(container);
                        changed = true;
                    }
                    if (container.getVisibility() != View.GONE) {
                        container.setVisibility(View.GONE);
                        changed = true;
                    }
                }
                if (label != null) {
                    label.animate().cancel();
                    if (label.getVisibility() != View.GONE) {
                        label.setVisibility(View.GONE);
                        changed = true;
                    }
                }
                if (changed) {
                    applyConstraints.invoke(view);
                    view.post(() -> {
                        try { applyConstraints.invoke(view); }
                        catch (ReflectiveOperationException | RuntimeException ignored) {}
                    });
                }
            } else if (container != null && (container.getParent() == null
                    || container.getVisibility() != View.VISIBLE
                    || (label != null && label.getVisibility() != View.VISIBLE))) {
                repositionIconAndLabel.invoke(view);
                container.animate().cancel();
                container.setAlpha(1f);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot synchronize QS tile label visibility", error);
        }
    }

    private void restoreScope(Boolean previous) {
        if (previous == null) labelScope.remove();
        else labelScope.set(previous);
    }
}
