package dev.rikumi.flymemod;

import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

final class MergedShadeTranslation {
    private final Field[] views;
    private final Field notifications;
    private final Method notificationTranslation;
    private final float[] factors;
    private final float[] reducedFactors;
    private final Field miniPanel;
    private final Field panelController;
    private final Method panelControllerTranslation;
    private final Map<Object, Boolean> nativeChildrenClean = new WeakHashMap<>();

    // Match Flyme 22 native MzQSImpl.setQSTranslationY factors:
    // mQSStatusBar=0.50f, mHeader=0.51f, mQSPanelMini/mMzQSPanelController=0.54f.
    private static final float[] DEFAULT_FACTORS = {0.50f, 0.51f, 0.54f};

    MergedShadeTranslation(Class<?> type) throws ReflectiveOperationException {
        views = new Field[]{field(type, "mQSStatusBar"), field(type, "mHeader"), field(type, "mMzQSContainer")};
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
        notifications = field(type, "mSharedNotificationContainerInteractor");
        notificationTranslation = notifications.getType().getMethod("setTranslationY", float.class);
        miniPanel = optionalField(type, "mQSPanelMini");
        panelController = optionalField(type, "mMzQSPanelController");
        panelControllerTranslation = panelController == null
                ? null : optionalMethod(panelController.getType(), "setQSTranslationY", float.class);
    }

    void apply(Object owner, float translation) throws ReflectiveOperationException {
        apply(owner, translation, false);
    }

    void apply(Object owner, float translation, boolean reducedRowStretch) throws ReflectiveOperationException {
        clearNativeChildrenIfNeeded(owner);
        float[] activeFactors = reducedRowStretch ? reducedFactors : factors;
        int group = 0;
        for (Field field : views) {
            View view = (View) field.get(owner);
            if (view == null) continue;
            float target = translation * activeFactors[Math.min(group++, activeFactors.length - 1)];
            if (view.getTranslationY() != target) view.setTranslationY(target);
        }
        Object interactor = notifications.get(owner);
        if (interactor != null) notificationTranslation.invoke(interactor, translation * (reducedRowStretch ? .57f : .6f));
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
        View container = (View) views[2].get(owner);
        if (container != null && container.getTranslationY() != 0f) container.setTranslationY(0f);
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
