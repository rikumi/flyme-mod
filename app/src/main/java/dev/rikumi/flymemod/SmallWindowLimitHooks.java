package dev.rikumi.flymemod;

import android.content.SharedPreferences;
import android.content.ComponentName;
import android.graphics.Point;
import android.graphics.Rect;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

final class SmallWindowLimitHooks {
    private static final String WM = "com.android.server.wm.";
    private final SharedPreferences preferences;
    private final BiConsumer<String, Throwable> log;
    private volatile boolean limitEnabled;
    private volatile int limitCount = ModuleSettings.SMALL_WINDOW_LIMIT_DEFAULT;
    private boolean hooksInstalled;
    private ClassLoader savedLoader;
    private SignalHooks.Installer savedInstaller;
    private Consumer<Method> savedDeoptimize;
    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (prefs, key) -> {
        if (key == null || ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED.equals(key)
                || ModuleSettings.SMALL_WINDOW_LIMIT.equals(key)) {
            readPrefs();
            if (limitEnabled && !hooksInstalled) {
                try { installHooks(); }
                catch (ReflectiveOperationException | RuntimeException | LinkageError error) { reportCountingError(error); }
            }
        }
    };
    private final ThreadLocal<Trim> trimming = new ThreadLocal<>();
    private final Map<Object, Point> rememberedPinPositions = Collections.synchronizedMap(new WeakHashMap<>());
    private Field displayArea;
    private Field activityComponent, launchedFromPackage, taskSupervisor;
    private Method rootActivity, topNonFinishingActivity, removeTask;
    private Method childCount, childAt, asTask, mode, home, deferBack, activityCount, rootTask, parent, moveWindow, position;
    private final ThreadLocal<Boolean> collapsing = new ThreadLocal<>();
    private boolean errorLogged;
    private record Trim(Object controller, Object incoming, boolean privatePath, boolean floatingDestination) {}

    SmallWindowLimitHooks(SharedPreferences preferences, BiConsumer<String, Throwable> log) {
        this.preferences = preferences; this.log = log;
        readPrefs();
    }

    private void readPrefs() {
        limitEnabled = preferences.getBoolean(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED, false);
        limitCount = Math.max(1, Math.min(ModuleSettings.SMALL_WINDOW_LIMIT_MAX,
                preferences.getInt(ModuleSettings.SMALL_WINDOW_LIMIT, ModuleSettings.SMALL_WINDOW_LIMIT_DEFAULT)));
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        this.savedLoader = loader;
        this.savedInstaller = installer;
        this.savedDeoptimize = deoptimize;
        preferences.registerOnSharedPreferenceChangeListener(changes);
        if (limitEnabled) installHooks();
    }

    private synchronized void installHooks() throws ReflectiveOperationException {
        if (hooksInstalled || savedLoader == null) return;
        hooksInstalled = true;
        ClassLoader loader = savedLoader;
        SignalHooks.Installer installer = savedInstaller;
        Consumer<Method> deoptimize = savedDeoptimize;
        Class<?> task = loader.loadClass(WM + "Task");
        Class<?> container = loader.loadClass(WM + "WindowContainer");
        Class<?> base = loader.loadClass(WM + "FlymeWindowControllerBase");
        Class<?> mini = loader.loadClass(WM + "FlymeMiniWindowControllerImpl");
        displayArea = base.getDeclaredField("mTaskDisplayArea"); displayArea.setAccessible(true);
        childCount = container.getMethod("getChildCount");
        childAt = container.getMethod("getChildAt", int.class);
        asTask = container.getMethod("asTask");
        parent = container.getMethod("getParent");
        rootTask = task.getMethod("getRootTask");
        Class<?> activity = loader.loadClass(WM + "ActivityRecord");
        rootActivity = task.getDeclaredMethod("getRootActivity");
        rootActivity.setAccessible(true);
        topNonFinishingActivity = optionalMethod(task, "getTopNonFinishingActivity");
        activityComponent = activity.getDeclaredField("mActivityComponent");
        activityComponent.setAccessible(true);
        launchedFromPackage = activity.getDeclaredField("launchedFromPackage");
        launchedFromPackage.setAccessible(true);
        for (Class<?> type = task; type != null; type = type.getSuperclass()) {
            try { taskSupervisor = type.getDeclaredField("mTaskSupervisor"); break; }
            catch (NoSuchFieldException ignored) { }
        }
        if (taskSupervisor == null) throw new NoSuchFieldException("Task.mTaskSupervisor");
        taskSupervisor.setAccessible(true);
        removeTask = loader.loadClass(WM + "ActivityTaskSupervisor")
                .getDeclaredMethod("removeTask", task, boolean.class, boolean.class, String.class);
        removeTask.setAccessible(true);
        mode = task.getMethod("getWindowingMode");
        home = task.getMethod("isActivityTypeHome");
        activityCount = task.getMethod("getNonFinishingActivityCount");
        deferBack = loader.loadClass(WM + "FlymeTaskExt").getDeclaredMethod("isDeferBack", task);
        deferBack.setAccessible(true);
        Class<?> areaClass = loader.loadClass(WM + "TaskDisplayArea");
        position = areaClass.getMethod("positionChildAt", int.class, container, boolean.class);
        position.setAccessible(true);
        for (Method method : new Method[]{childCount, childAt, asTask, parent, rootTask,
                mode, home, activityCount}) method.setAccessible(true);
        String[] predicates = {"FlymeWindowControllerBase", "FlymeMiniWindowControllerImpl",
                "FlymeFreeFormWindowControllerImpl", "FlymeWeltWindowControllerImpl"};
        for (String name : predicates) loader.loadClass(WM + name).getDeclaredMethod("needPositionTaskAtBottom", task, task);
        Method move = base.getDeclaredMethod("moveTasksToOtherWindowInner", task, int.class, int.class, boolean.class, boolean.class);
        moveWindow = move; moveWindow.setAccessible(true);
        Method under = base.getDeclaredMethod("moveUnderWindowTaskToBack", task);
        Method miniUnder = mini.getDeclaredMethod("moveUnderTaskToBack", task);
        mini.getDeclaredMethod("positionWindowTaskAtBottom", task, boolean.class);
        Method shouldBack = mini.getDeclaredMethod("shouldToBack", task, task);
        Method front = loader.loadClass(WM + "FlymeFreeFormWindowControllerImpl")
                .getDeclaredMethod("onTaskMoveToFront", String.class, task);
        Method switchFront = null;
        for (Method m : mini.getDeclaredMethods()) {
            if ("postSwitchTasksByNewFrontTask".equals(m.getName())) {
                switchFront = m;
                break;
            }
        }
        Class<?> factory = loader.loadClass(WM + "FlymeFeatureFactory");
        Method invisible = factory.getDeclaredMethod("isWindowContainerWillInvisible", container, container);
        Class<?> resultOne = StepOsCompat.tryLoadClass(loader, "flyme.hook.Inject$ResultOne");
        Class<?> inject = StepOsCompat.tryLoadClass(loader, WM + "FlymeWindowManagerInjectImpl");
        Method injectInvisible = null;
        Method pausing = mini.getDeclaredMethod("onTaskStartPausing", task, activity);
        installer.hook(factory.getName(), "isWindowContainerWillInvisible", chain -> {
            if (enabled() && retainedPair(chain.getArg(0), chain.getArg(1))) return false;
            return chain.proceed();
        }, container, container);

        if (resultOne != null && inject != null) {
            Field visibilityResult = resultOne.getField("arg1");
            injectInvisible = inject.getDeclaredMethod("isWindowContainerWillInvisible", resultOne, container, container);
            installer.hook(inject.getName(), "isWindowContainerWillInvisible", chain -> {
                Object result = chain.proceed();
                if (enabled() && retainedPair(chain.getArg(1), chain.getArg(2)))
                    visibilityResult.set(chain.getArg(0), false);
                return result;
            }, resultOne, container, container);
        }
        for (String name : new String[]{"FlymeMiniWindowControllerImpl", "FlymeFreeFormWindowControllerImpl",
                "FlymeWindowControllerBase"}) {
            Method target = optionalMethod(loader.loadClass(WM + name), "shouldToBack", task, task);
            if (target == null) continue;
            installer.hook(WM + name, "shouldToBack", chain -> {
                Object result = chain.proceed();
                Object incoming = chain.getArg(0), old = chain.getArg(1);
                if (Boolean.TRUE.equals(result) && enabled() && isFloating(incoming) && isFloating(old)
                        && !isMoreApps(old)
                        && !Boolean.TRUE.equals(deferBack.invoke(null, old))
                        && ((Number) activityCount.invoke(old)).intValue() > 0
                        && keep(chain.getThisObject(), incoming, old)) return false;
                return result;
            }, task, task);
            deoptimize.accept(target);
        }

        for (String name : new String[]{"FlymeMiniWindowControllerImpl", "FlymeFreeFormWindowControllerImpl"}) {
            installer.hook(WM + name, "onTaskMoveToFront", chain -> {
                Object result = chain.proceed();
                collapseOtherExpanded(chain.getThisObject(), chain.getArg(1));
                return result;
            }, String.class, task);
        }
        Method update = mini.getDeclaredMethod("updateWindowModeInfo", task, int.class, boolean.class, boolean.class);
        installer.hook(mini.getName(), update.getName(), chain -> {
            Object result = chain.proceed();
            if (Boolean.TRUE.equals(chain.getArg(2))) collapseOtherExpanded(chain.getThisObject(), chain.getArg(0));
            return result;
        }, task, int.class, boolean.class, boolean.class);
        for (String[] entry : new String[][]{
                {mini.getName(), "enterMiniWindowWithoutWindowMode"},
                {WM + "FlymeFreeFormWindowControllerImpl", "enterFreeWindowWithoutWindowModeChange"}}) {
            Method enter = loader.loadClass(entry[0]).getDeclaredMethod(entry[1], task, boolean.class);
            installer.hook(entry[0], entry[1], chain -> {
                Object result = chain.proceed();
                if (Boolean.TRUE.equals(result)) collapseOtherExpanded(chain.getThisObject(), chain.getArg(0));
                return result;
            }, task, boolean.class);
            deoptimize.accept(enter);
        }
        deoptimize.accept(update);
        deoptimize.accept(mini.getDeclaredMethod("onTaskMoveToFront", String.class, task));
        for (String name : predicates) {
            installer.hook(WM + name, "needPositionTaskAtBottom", chain -> {
                Object result = chain.proceed();
                Trim trim = trimming.get();
                if (trim == null || !trim.floatingDestination
                        || trim.controller != chain.getThisObject() || trim.incoming != chain.getArg(0) || !enabled()) return result;
                Object candidate = chain.getArg(1);
                if (candidate == trim.incoming) return false;

                if (isFloating(candidate) && !Boolean.TRUE.equals(home.invoke(candidate)))
                    return !keep(trim.controller, trim.incoming, candidate);
                return result;
            }, task, task);
        }
        installer.hook(base.getName(), "moveTasksToOtherWindowInner", chain -> {
            Trim previous = trimming.get();
            trimming.set(new Trim(chain.getThisObject(), chain.getArg(0), false,
                    floatingMode(((Number) chain.getArg(1)).intValue())));
            try { return chain.proceed(); }
            finally { if (previous == null) trimming.remove(); else trimming.set(previous); }
        }, task, int.class, int.class, boolean.class, boolean.class);
        installer.hook(base.getName(), "moveUnderWindowTaskToBack", chain -> {
            Trim previous = trimming.get();
            if (previous == null) {
                Object incoming = chain.getArg(0);
                trimming.set(new Trim(chain.getThisObject(), incoming, false,
                        incoming != null && floatingMode(((Number) mode.invoke(incoming)).intValue())));
            }
            try { return chain.proceed(); }
            finally { if (previous == null) trimming.remove(); else trimming.set(previous); }
        }, task);
        installer.hook(mini.getName(), "moveUnderTaskToBack", chain -> {
            Trim previous = trimming.get();
            trimming.set(new Trim(chain.getThisObject(), chain.getArg(0), true, true));
            try { return chain.proceed(); }
            finally { if (previous == null) trimming.remove(); else trimming.set(previous); }
        }, task);
        installer.hook(mini.getName(), "positionWindowTaskAtBottom", chain -> {
            Trim trim = trimming.get();
            if (trim != null && trim.privatePath && trim.controller == chain.getThisObject() && enabled()
                    && keep(trim.controller, trim.incoming, chain.getArg(0))) return false;
            return chain.proceed();
        }, task, boolean.class);
        deoptimize.accept(move); deoptimize.accept(under); deoptimize.accept(miniUnder);
        deoptimize.accept(shouldBack); deoptimize.accept(front);
        if (switchFront != null) deoptimize.accept(switchFront);
        deoptimize.accept(invisible);
        if (injectInvisible != null) deoptimize.accept(injectInvisible);
        deoptimize.accept(pausing);
        deoptimize.accept(loader.loadClass(WM + "TaskFragment").getDeclaredMethod("getVisibility", activity));
        for (Method method : loader.loadClass(WM + "FlymeFreeFormWindowControllerImpl").getDeclaredMethods())
            if (method.getName().equals("onTaskStartPausing")) deoptimize.accept(method);
        deoptimize.accept(mini.getDeclaredMethod("enterMiniWindowWithoutWindowMode", task, boolean.class));
        deoptimize.accept(mini.getDeclaredMethod("moveWindowTaskToBackIfNeed"));
        deoptimize.accept(loader.loadClass(WM + "FlymeWeltWindowControllerImpl")
                .getDeclaredMethod("moveWindowTaskToBackIfNeed"));
        installPlacement(loader, installer, deoptimize);
        log.accept("Flyme small-window limit hooks registered: native pin ordering, per-task placement, and auxiliary picker exclusion active", null);
    }

    private void installPlacement(ClassLoader loader, SignalHooks.Installer installer,
                                  Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> task = loader.loadClass(WM + "Task");
        Class<?> pin = loader.loadClass(WM + "FlymePinWindowControllerImpl");
        Class<?> info = loader.loadClass(WM + "FlymePinWindowInfo");
        Class<?> window = loader.loadClass(WM + "FlymeWindowInfo");
        Method getInfo = loader.loadClass(WM + "FlymeTaskExt").getDeclaredMethod("getWindowInfo", task);
        getInfo.setAccessible(true);
        Method visible = window.getMethod("getVisibleBound"); visible.setAccessible(true);
        Method drag = info.getDeclaredMethod("getDragBound"); drag.setAccessible(true);
        Method move = info.getDeclaredMethod("updatePosition", int.class, int.class, boolean.class); move.setAccessible(true);
        Method hidden = loader.loadClass(WM + "FlymeFloatWindowInfo").getDeclaredMethod("isHidden"); hidden.setAccessible(true);
        Method getDisplay = task.getMethod("getDisplayContent"); getDisplay.setAccessible(true);
        Method metrics = loader.loadClass(WM + "DisplayContent").getMethod("getDisplayMetrics"); metrics.setAccessible(true);
        ThreadLocal<Object> entering = new ThreadLocal<>();
        installer.hook(pin.getName(), "updateWindowModeInfo", chain -> {
            Object targetTask = chain.getArg(0);
            boolean enter = Boolean.TRUE.equals(chain.getArg(2));
            if (enabled() && !enter && targetTask != null) {
                try {
                    Object existing = getInfo.invoke(null, targetTask);
                    if (info.isInstance(existing) && !Boolean.TRUE.equals(hidden.invoke(existing))) {
                        Rect current = (Rect) visible.invoke(existing);
                        Rect safe = (Rect) drag.invoke(existing);
                        if (current != null && !current.isEmpty() && safe != null && Rect.intersects(current, safe)) {
                            rememberedPinPositions.put(targetTask, new Point(current.left, current.top));
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException error) { reportCountingError(error); }
            }
            Object previous = entering.get();
            if (enabled() && enter && ((Number) chain.getArg(1)).intValue() != 12)
                entering.set(targetTask);
            try { return chain.proceed(); }
            finally { if (previous == null) entering.remove(); else entering.set(previous); }
        }, task, int.class, boolean.class, boolean.class);
        installer.hook(pin.getName(), "createWindowInfo", chain -> {
            Object result = chain.proceed(), incoming = chain.getArg(0);
            if (!enabled() || entering.get() != incoming || !info.isInstance(result)) return result;
            try {
                Rect bounds = (Rect) visible.invoke(result);
                Rect safe = (Rect) drag.invoke(result);
                if (bounds == null || bounds.isEmpty() || safe == null || safe.isEmpty()) return result;
                Object area = displayArea.get(chain.getThisObject());
                List<Rect> occupied = new ArrayList<>();
                for (int i = ((Number) childCount.invoke(area)).intValue() - 1; i >= 0; i--) {
                    Object other = asTask.invoke(childAt.invoke(area, i));
                    if (other == null || other == incoming || ((Number) mode.invoke(other)).intValue() != 12) continue;
                    Object old = getInfo.invoke(null, other);
                    if (!info.isInstance(old) || Boolean.TRUE.equals(hidden.invoke(old))) continue;
                    Rect last = (Rect) visible.invoke(old);
                    if (last == null || last.isEmpty() || !Rect.intersects(last, safe)) continue;
                    rememberedPinPositions.put(other, new Point(last.left, last.top));
                    occupied.add(new Rect(last));
                }
                Point remembered = rememberedPinPositions.get(incoming);
                float density = ((android.util.DisplayMetrics) metrics.invoke(getDisplay.invoke(incoming))).density;
                int gap = Math.round(8 * density);
                int[] target = choosePinPosition(bounds, remembered == null ? 0 : remembered.x,
                        remembered == null ? 0 : remembered.y, remembered != null, occupied, safe, gap);
                if (target[0] != bounds.left || target[1] != bounds.top) {
                    move.invoke(result, target[0], target[1], true);
                }
                rememberedPinPositions.put(incoming, new Point(target[0], target[1]));
            } catch (ReflectiveOperationException | RuntimeException error) { reportCountingError(error); }
            return result;
        }, task, int.class, int.class, int.class);
        deoptimize.accept(pin.getDeclaredMethod("updateWindowModeInfo", task, int.class, boolean.class, boolean.class));
    }

    static int[] choosePinPosition(Rect nativeBounds, int rememberedX, int rememberedY, boolean hasRemembered,
                                   List<Rect> occupied, Rect safe, int gap) {
        List<SmallWindowPolicy.Box> boxes = new ArrayList<>(occupied.size());
        for (Rect r : occupied) boxes.add(new SmallWindowPolicy.Box(r.left, r.top, r.right, r.bottom));
        return SmallWindowPolicy.choosePinPosition(
                new SmallWindowPolicy.Box(nativeBounds.left, nativeBounds.top, nativeBounds.right, nativeBounds.bottom),
                rememberedX, rememberedY, hasRemembered, boxes,
                new SmallWindowPolicy.Box(safe.left, safe.top, safe.right, safe.bottom), gap);
    }

    static int nextPinTop(int previousBottom, int height, int top, int bottom, int gap) {
        return SmallWindowPolicy.nextPinTop(previousBottom, height, top, bottom, gap);
    }

    private void collapseOtherExpanded(Object controller, Object incoming) {
        if (!enabled() || Boolean.TRUE.equals(collapsing.get()) || incoming == null) return;
        try {
            incoming = rootTask.invoke(incoming);
            if (incoming == null || !expandedMode(((Number) mode.invoke(incoming)).intValue())) return;
            Object area = displayArea.get(controller);
            if (parent.invoke(incoming) != area) return;
            // Snapshot first: native mode changes can reorder the display area's children.
            List<Object> expanded = new ArrayList<>();
            for (int i = ((Number) childCount.invoke(area)).intValue() - 1; i >= 0; i--) {
                Object candidate = asTask.invoke(childAt.invoke(area, i));
                if (candidate != null && candidate != incoming
                        && (expandedMode(((Number) mode.invoke(candidate)).intValue())
                            || (isFloating(candidate) && isMoreApps(candidate)))
                        && !Boolean.TRUE.equals(deferBack.invoke(null, candidate))
                        && ((Number) activityCount.invoke(candidate)).intValue() > 0)
                    expanded.add(candidate);
            }
            collapsing.set(true);
            try {
                for (Object candidate : expanded) {
                    if (isMoreApps(candidate)) {
                        removeTask.invoke(taskSupervisor.get(candidate), candidate, false, true,
                                "flyme-mod-more-apps-selected");
                    } else moveWindow.invoke(controller, candidate, 12, 0, true, true);
                }
                // Shrinking can reorder children. Reapply native ordering with native priorities
                // (pin windows remain above the expanded window).
                position.invoke(area, Integer.MAX_VALUE, incoming, false);
            } finally { collapsing.remove(); }
        } catch (ReflectiveOperationException | RuntimeException error) {
            reportCountingError(error);
        }
    }

    static boolean expandedMode(int mode) { return SmallWindowPolicy.expandedMode(mode); }

    private boolean isMoreApps(Object task) throws ReflectiveOperationException {
        if (task == null) return false;
        if (isMoreAppsActivity(rootActivity.invoke(task))) return true;
        if (topNonFinishingActivity != null) {
            return isMoreAppsActivity(topNonFinishingActivity.invoke(task));
        }
        return false;
    }

    private boolean isMoreAppsActivity(Object activity) throws IllegalAccessException {
        if (activity == null) return false;
        ComponentName component = (ComponentName) activityComponent.get(activity);
        return component != null && isMoreAppsComponent(component.getPackageName(), component.getClassName(),
                (String) launchedFromPackage.get(activity));
    }

    static boolean isMoreAppsComponent(String packageName, String className, String launchedFrom) {
        return SmallWindowPolicy.isMoreAppsComponent(packageName, className, launchedFrom);
    }

    private boolean enabled() {
        return limitEnabled;
    }

    private boolean isFloating(Object task) throws ReflectiveOperationException {
        return task != null && floatingMode(((Number) mode.invoke(task)).intValue());
    }

    private boolean keep(Object controller, Object incoming, Object candidate) {
        try {
            return keepInArea(displayArea.get(controller), incoming, candidate);
        } catch (ReflectiveOperationException | RuntimeException error) {
            reportCountingError(error);
            return false;
        }
    }

    private boolean retainedPair(Object lower, Object upper) {
        try {
            if (lower == null || upper == null) return false;
            Object lowerTask = asTask.invoke(lower), upperTask = asTask.invoke(upper);
            if (lowerTask == null || upperTask == null) return false;
            Object old = rootTask.invoke(lowerTask), incoming = rootTask.invoke(upperTask);
            if (old == incoming || !isFloating(old) || !isFloating(incoming)
                    || isMoreApps(old)
                    || Boolean.TRUE.equals(deferBack.invoke(null, old))) return false;
            Object area = parent.invoke(old);
            return area != null && area == parent.invoke(incoming) && keepInArea(area, incoming, old);
        } catch (ReflectiveOperationException | RuntimeException error) {
            reportCountingError(error);
            return false;
        }
    }

    private void reportCountingError(Throwable error) {
        if (!errorLogged) { errorLogged = true; log.accept("Cannot count Flyme window-mode tasks", error); }
    }

    private boolean keepInArea(Object area, Object incoming, Object candidate) throws ReflectiveOperationException {
        int count = ((Number) childCount.invoke(area)).intValue();
        List<Object> ordered = new ArrayList<>(count);
        for (int i = count - 1; i >= 0; i--) {
            Object child = asTask.invoke(childAt.invoke(area, i));
            if (child != null) ordered.add(child);
        }
        int limit = limitCount;
        return retain(ordered, incoming, candidate, limit, value -> {
            try { return ((Number) mode.invoke(value)).intValue(); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }, value -> {
            try { return (Boolean) home.invoke(value); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }, value -> {
            try { return isMoreApps(value); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        });
    }

    static boolean floatingMode(int mode) { return SmallWindowPolicy.floatingMode(mode); }

    static boolean retain(List<Object> ordered, Object incoming, Object candidate, int limit,
                          ToIntFunction<Object> mode, Predicate<Object> home) {
        return retain(ordered, incoming, candidate, limit, mode, home, ignored -> false);
    }

    static boolean retain(List<Object> ordered, Object incoming, Object candidate, int limit,
                          ToIntFunction<Object> mode, Predicate<Object> home,
                          Predicate<Object> auxiliary) {
        return SmallWindowPolicy.retain(ordered, incoming, candidate, limit, mode, home, auxiliary);
    }

    private static Method optionalMethod(Class<?> type, String name, Class<?>... params) {
        try {
            Method m = type.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}
