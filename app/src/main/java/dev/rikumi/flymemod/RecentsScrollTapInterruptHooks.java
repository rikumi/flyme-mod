package dev.rikumi.flymemod;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Allows tapping a task card while RecentsView is scrolling horizontally (both stacked and native):
 * immediately halts the scroll animation on ACTION_DOWN without intercepting the touch so the
 * tap dispatches straight to the TaskView under the finger and switches directly to that app.
 */
final class RecentsScrollTapInterruptHooks {
    private static final String PAGED_VIEW = "com.android.launcher3.PagedView";
    private static final String RECENTS_VIEW = "com.android.quickstep.views.RecentsView";

    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final BiConsumer<String, Throwable> log;

    private final Class<?> pagedViewClass;
    private final Class<?> recentsViewClass;
    private final Field isBeingDragged;
    private final Field edgeGlowLeft;
    private final Field edgeGlowRight;
    private final Field needCheckSnap;
    private final Field touchDownToStartHome;
    private final Method isScrollerFinished;
    private final Method isPageInTransition;
    private final Method abortScrollerAnimation;
    private Method edgeFinishedMethod;
    private Class<?> edgeGlowClass;

    private final Map<View, Long> interruptedDownTimes = new WeakHashMap<>();

    RecentsScrollTapInterruptHooks(ClassLoader loader, Consumer<Context> settings,
                                   BooleanSupplier enabled, BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        this.settings = settings;
        this.enabled = enabled;
        this.log = log;
        pagedViewClass = loader.loadClass(PAGED_VIEW);
        recentsViewClass = loader.loadClass(RECENTS_VIEW);
        isBeingDragged = field(pagedViewClass, "mIsBeingDragged");
        edgeGlowLeft = optionalField(pagedViewClass, "mEdgeGlowLeft");
        edgeGlowRight = optionalField(pagedViewClass, "mEdgeGlowRight");
        needCheckSnap = optionalField(recentsViewClass, "mNeedCheckSnapToDestination");
        touchDownToStartHome = optionalField(recentsViewClass, "mTouchDownToStartHome");
        isScrollerFinished = method(pagedViewClass, "isScrollerFinished");
        isPageInTransition = method(pagedViewClass, "isPageInTransition");
        abortScrollerAnimation = method(pagedViewClass, "abortScrollerAnimation", boolean.class);
        // Validate hook targets up front.
        method(pagedViewClass, "updateIsBeingDraggedOnTouchDown", MotionEvent.class);
        method(recentsViewClass, "onTouchEvent", MotionEvent.class);
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ReflectiveOperationException {
        installer.hook(PAGED_VIEW, "updateIsBeingDraggedOnTouchDown", chain -> {
            View view = (View) chain.getThisObject();
            if (!recentsViewClass.isInstance(view)) return chain.proceed();
            settings.accept(view.getContext());
            if (!enabled.getAsBoolean()) return chain.proceed();
            MotionEvent event = (MotionEvent) chain.getArg(0);
            try {
                boolean scrolling = !(Boolean) isScrollerFinished.invoke(view);
                boolean transitioning = (Boolean) isPageInTransition.invoke(view);
                boolean edgeActive = isEdgeActive(view);
                if (!scrolling && !transitioning && !edgeActive) return chain.proceed();
                // Stop scrolling immediately while leaving mIsBeingDragged=false so ACTION_DOWN
                // continues down to the TaskView under the finger.
                isBeingDragged.setBoolean(view, false);
                abortScrollerAnimation.invoke(view, true);
                if (needCheckSnap != null) needCheckSnap.setBoolean(view, true);
                if (event != null) interruptedDownTimes.put(view, event.getDownTime());
                return null;
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot interrupt recents scroll on tap", error);
                return chain.proceed();
            }
        }, MotionEvent.class);

        installer.hook(RECENTS_VIEW, "onTouchEvent", chain -> {
            Object result = chain.proceed();
            if (!enabled.getAsBoolean() || interruptedDownTimes.isEmpty()) return result;
            View view = (View) chain.getThisObject();
            MotionEvent event = (MotionEvent) chain.getArg(0);
            if (event == null) return result;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                Long interrupted = interruptedDownTimes.get(view);
                if (interrupted != null && interrupted == event.getDownTime() && touchDownToStartHome != null) {
                    // Tapping outside a card while stopping a scroll should settle to the nearest page
                    // instead of unexpectedly dismissing overview to home.
                    touchDownToStartHome.setBoolean(view, false);
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                interruptedDownTimes.remove(view);
            }
            return result;
        }, MotionEvent.class);

        deoptimize.accept(method(pagedViewClass, "onInterceptTouchEvent", MotionEvent.class));
        deoptimize.accept(method(pagedViewClass, "onTouchEvent", MotionEvent.class));
        try {
            deoptimize.accept(method(recentsViewClass, "onInterceptTouchEvent", MotionEvent.class));
        } catch (NoSuchMethodException ignored) {}
    }

    private boolean isEdgeActive(View view) throws ReflectiveOperationException {
        return isGlowActive(edgeGlowLeft == null ? null : edgeGlowLeft.get(view))
                || isGlowActive(edgeGlowRight == null ? null : edgeGlowRight.get(view));
    }

    private boolean isGlowActive(Object glow) throws ReflectiveOperationException {
        if (glow == null) return false;
        Class<?> cls = glow.getClass();
        if (edgeFinishedMethod == null || edgeGlowClass != cls) {
            edgeFinishedMethod = cls.getMethod("isFinished");
            edgeGlowClass = cls;
        }
        return !(Boolean) edgeFinishedMethod.invoke(glow);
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

    private static Method method(Class<?> type, String name, Class<?>... parameters)
            throws NoSuchMethodException {
        Method method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }
}
