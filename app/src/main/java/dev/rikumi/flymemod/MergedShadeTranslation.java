package dev.rikumi.flymemod;

import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

final class MergedShadeTranslation {
    interface SinkProvider {
        float sinkFor(Object owner);
        void onSinkApplied(Object owner, float applied);
    }

    private final Field[] views;
    private final Field notifications;
    private final Method notificationTranslation;
    private final Field stackScrollView;
    private final Method overdragTargetMethod;
    private final float[] factors;
    private final float[] reducedFactors;
    private final Field miniPanel;
    private final Field panelController;
    private final Method panelControllerTranslation;
    private final Map<Object, Boolean> nativeChildrenClean = new WeakHashMap<>();
    private SinkProvider sinkProvider;

    void setSinkProvider(SinkProvider provider) {
        sinkProvider = provider;
    }

    // Match Flyme 22 native MzQSImpl.setQSTranslationY factors:
    // mQSStatusBar=0.50f, mHeader=0.51f, mQSPanelMini/mMzQSPanelController=0.54f.
    private static final float[] DEFAULT_FACTORS = {0.50f, 0.51f, 0.54f};

    MergedShadeTranslation(Class<?> type) throws ReflectiveOperationException {
        views = new Field[]{field(type, "mQSStatusBar"), field(type, "mHeader"),
                StepOsCompat.declaredField(type, "mMzQSContainer", "mStepOSQSContainer")};
        float[] sequence = DEFAULT_FACTORS;
        try {
            Object raw = field(type, "FIBONACCI_SEQUENCE").get(null);
            if (raw instanceof float[] arr && arr.length > 0) sequence = arr;
        } catch (NoSuchFieldException ignored) {}
        factors = sequence;
        reducedFactors = sequence.clone();
        for (int i = 0; i < reducedFactors.length; i++) {
            reducedFactors[i] = 0.54f + (reducedFactors[i] - 0.54f) * 0.5f;
        }
        notifications = optionalField(type, "mSharedNotificationContainerInteractor");
        notificationTranslation = notifications == null
                ? null : notifications.getType().getMethod("setTranslationY", float.class);
        stackScrollView = notifications != null ? null : optionalField(type, "mStackScrollView");
        overdragTargetMethod = stackScrollView == null
                ? null : optionalMethod(type, "getNotificationStackOverdragTarget");
        if (notifications == null && stackScrollView == null) {
            throw new NoSuchFieldException("No field mSharedNotificationContainerInteractor or mStackScrollView in " + type.getName());
        }
        miniPanel = optionalField(type, "mQSPanelMini");
        Field pc = optionalField(type, "mMzQSPanelController");
        if (pc == null) pc = optionalField(type, "mStepOSQSPanelController");
        panelController = pc;
        panelControllerTranslation = panelController == null
                ? null : optionalMethod(panelController.getType(), "setQSTranslationY", float.class);
    }

    void apply(Object owner, float translation) throws ReflectiveOperationException {
        apply(owner, translation, false);
    }

    void apply(Object owner, float translation, boolean reducedRowStretch) throws ReflectiveOperationException {
        clearNativeChildrenIfNeeded(owner);
        float[] activeFactors = reducedRowStretch ? reducedFactors : factors;
        float sink = sinkProvider != null ? sinkProvider.sinkFor(owner) : 0f;
        int group = 0;
        for (Field field : views) {
            int idx = group++;
            View view = (View) field.get(owner);
            if (view == null) continue;
            float extra = idx == 1 ? sink : (idx == 2 ? 2f * sink : 0f);
            float target = translation * activeFactors[Math.min(idx, activeFactors.length - 1)] + extra;
            if (view.getTranslationY() != target) view.setTranslationY(target);
        }
        if (sinkProvider != null) sinkProvider.onSinkApplied(owner, sink);
        float notifTarget = translation * (reducedRowStretch ? .57f : .6f);
        if (notifications != null && notificationTranslation != null) {
            Object interactor = notifications.get(owner);
            if (interactor != null) notificationTranslation.invoke(interactor, notifTarget);
        } else if (stackScrollView != null) {
            View stack = (View) stackScrollView.get(owner);
            if (stack != null) {
                View target = stack;
                if (overdragTargetMethod != null) {
                    Object resolved = overdragTargetMethod.invoke(owner);
                    if (resolved instanceof View v) target = v;
                }
                if (target.getTranslationY() != notifTarget) target.setTranslationY(notifTarget);
            }
        }
    }

    View hostView(Object owner) throws IllegalAccessException {
        for (int i = views.length - 1; i >= 0; i--) {
            View view = (View) views[i].get(owner);
            if (view != null) return view;
        }
        return null;
    }

    void onNativeFallback(Object owner) throws IllegalAccessException {
        nativeChildrenClean.remove(owner);
        float sink = sinkProvider != null ? sinkProvider.sinkFor(owner) : 0f;
        View container = (View) views[2].get(owner);
        float target = 2f * sink;
        if (container != null && container.getTranslationY() != target) container.setTranslationY(target);
    }

    void applySinkAfterNative(Object owner) throws IllegalAccessException {
        if (sinkProvider == null) return;
        float sink = sinkProvider.sinkFor(owner);
        View header = (View) views[1].get(owner);
        if (header != null && sink != 0f) {
            header.setTranslationY(header.getTranslationY() + sink);
        }
        View container = (View) views[2].get(owner);
        float target = 2f * sink;
        if (container != null && container.getTranslationY() != target) {
            container.setTranslationY(target);
        }
        sinkProvider.onSinkApplied(owner, sink);
    }

    private void clearNativeChildrenIfNeeded(Object owner) throws ReflectiveOperationException {
        boolean needControllerClear = !Boolean.TRUE.equals(nativeChildrenClean.get(owner));
        if (miniPanel != null) {
            View mini = (View) miniPanel.get(owner);
            if (mini != null && mini.getTranslationY() != 0f) {
                mini.setTranslationY(0f);
                needControllerClear = true;
            }
        }
        if (needControllerClear) {
            if (panelController != null && panelControllerTranslation != null) {
                Object controller = panelController.get(owner);
                if (controller != null) panelControllerTranslation.invoke(controller, 0f);
            }
            nativeChildrenClean.put(owner, Boolean.TRUE);
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Field optionalField(Class<?> type, String name) {
        try {
            return field(type, name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Method optionalMethod(Class<?> type, String name, Class<?>... parameters) {
        try {
            Method method = type.getDeclaredMethod(name, parameters);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}
