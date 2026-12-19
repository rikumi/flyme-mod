package dev.rikumi.flymemod;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Point;
import android.graphics.PointF;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

@SuppressLint({"PrivateApi", "BlockedPrivateApi", "DiscouragedPrivateApi"})
final class AodMovementHooks {
    private static final String CENTRAL_SURFACES = "com.android.systemui.statusbar.phone.CentralSurfacesImpl";
    private static final String AOD_INTERACTOR = "com.flyme.aod.domain.interactor.AodInteractorImpl";
    private static final String BINDER = "com.flyme.systemui.keyguard.ui.binder.ClockContainerViewBinder";
    private static final String DATA = "com.flyme.systemui.keyguard.ui.binder.ClockContainerViewBinderData";
    private static final String[] CLOCK_VIEW_MODEL_CANDIDATES = {
            "com.flyme.systemui.keyguard.ui.viewmodel.ClockContainerViewModel",
            "com.flyme.keyguard.ui.viewmodel.ClockContainerViewModel",
            "com.flyme.aod.ui.viewmodel.ClockContainerViewModel",
            "com.flyme.systemui.clock.viewmodel.ClockContainerViewModel",
    };
    private static final String DISPLAY = "com.flyme.aod.view.AODDisplayView";
    private static final String ALGORITHM = "com.flyme.aod.algorithm.SnakeRandomPositionSimulateAlgorithm";
    private static final String COLORFUL = "com.flyme.systemui.plugins.clocks.colorful_paradise.ui.ColorfulParadiseClockViewModel";
    private static final String PHOTO = "com.flyme.systemui.plugins.clocks.photo_frame.ui.PhotoFrameClockViewModel";
    private static final String SELF = "com.flyme.systemui.plugins.clocks.distinctive_self.ui.DistinctiveSelfClockViewModel";

    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final IntSupplier rangeDp;
    private final Consumer<String> trace;
    private final Set<String> reported = new HashSet<>();
    private final ThreadLocal<View> layout = new ThreadLocal<>();
    private final Map<View, Position> positions = new WeakHashMap<>();
    private final MappedAxis interactorAxis = new MappedAxis();
    private final MappedAxis viewModelXAxis = new MappedAxis();
    private final MappedAxis viewModelYAxis = new MappedAxis();
    private final MappedAxis binderXAxis = new MappedAxis();
    private final MappedAxis binderYAxis = new MappedAxis();

    private volatile Context cachedContext;

    private Class<?> authController;
    private Field context, x, y, anchor, algorithm, legacyContent;
    private Field colorfulContext, contentOffset;
    private Field controllerContext;
    private Field[] colorfulOffsets;
    private Method colorfulLockscreenState;
    private Class<?> colorfulData, hostState;
    private Method burnInOffset;
    private Field photoContext, selfContext, timeTop;
    private Field photoTop, photoOffset;
    private Method lockscreenTop, selfLockscreenState;
    private Class<?> selfData, resourceState, photoData;

    private Field centralContextField;
    private Field interactorContextField;
    private Class<?> clockViewModelClass;
    private Field clockViewModelContextField;

    AodMovementHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
            IntSupplier rangeDp, Consumer<String> trace) {
        this.settings = settings;
        this.enabled = enabled;
        this.rangeDp = rangeDp;
        this.trace = trace;

        authController = tryLoadClass(loader, "com.android.systemui.biometrics.AuthController");
        Class<?> data = tryLoadClass(loader, DATA);
        if (data != null) {
            context = findField(data, "context");
            x = findField(data, "newClockAodXPosition");
            y = findField(data, "newClockAodYPosition");
        }
        Class<?> display = tryLoadClass(loader, DISPLAY);
        if (display != null) {
            anchor = findField(display, "mAliveDefaultTop");
            algorithm = findField(display, "mPositionSimulateAlgorithm");
            legacyContent = findField(display, "mContentView");
        }
        Class<?> baseController = tryLoadClass(loader, "com.flyme.systemui.clock.BaseClockController");
        if (baseController != null) {
            controllerContext = findField(baseController, "context");
        }
        hostState = tryLoadClass(loader, "com.flyme.systemui.plugins.clocks.core.data.HostState");
        if (hostState != null) {
            burnInOffset = findMethod(hostState, "getBurnInOffset");
        }
        Class<?> colorful = tryLoadClass(loader, COLORFUL);
        colorfulData = tryLoadClass(loader, "com.flyme.systemui.plugins.clocks.colorful_paradise.data.ColorfulParadisePluginData");
        Class<?> colorfulState = tryLoadClass(loader, "com.flyme.systemui.plugins.clocks.colorful_paradise.ui.state.ColorfulParadiseState");
        if (colorful != null && colorfulData != null && hostState != null && colorfulState != null) {
            colorfulContext = findField(colorful, "pluginContext");
            contentOffset = findField(colorfulState, "contentOffset");
            Field h1 = findField(colorfulState, "h1Offset");
            Field h2 = findField(colorfulState, "h2Offset");
            Field m1 = findField(colorfulState, "m1Offset");
            Field m2 = findField(colorfulState, "m2Offset");
            Field date = findField(colorfulState, "dateOffset");
            Field d1 = findField(colorfulState, "decor1Offset");
            Field d2 = findField(colorfulState, "decor2Offset");
            Field d3 = findField(colorfulState, "decor3Offset");
            if (h1 != null && h2 != null && m1 != null && m2 != null
                    && date != null && d1 != null && d2 != null && d3 != null) {
                colorfulOffsets = new Field[]{h1, h2, m1, m2, date, d1, d2, d3};
            }
            colorfulLockscreenState = findMethod(colorful, "createLockscreenState",
                    colorfulData, hostState, boolean.class);
        }
        Class<?> photo = tryLoadClass(loader, PHOTO);
        photoData = tryLoadClass(loader, "com.flyme.systemui.plugins.clocks.photo_frame.data.PhotoFramePluginData");
        Class<?> photoState = tryLoadClass(loader, "com.flyme.systemui.plugins.clocks.photo_frame.ui.state.PhotoFrameState");
        if (photo != null && photoData != null && photoState != null) {
            photoContext = findField(photo, "pluginContext");
            lockscreenTop = findMethod(photo, "getLockscreenDoubleLineTop");
            photoTop = findField(photoState, "doubleLineTop");
            photoOffset = findField(photoState, "contentOffset");
        }
        Class<?> self = tryLoadClass(loader, SELF);
        selfData = tryLoadClass(loader, "com.flyme.systemui.plugins.clocks.distinctive_self.data.DistinctiveSelfPluginData");
        resourceState = tryLoadClass(loader, "com.flyme.systemui.plugins.clocks.distinctive_self.data.DistinctiveSelfDataRepo$ResourceState");
        Class<?> selfState = tryLoadClass(loader, "com.flyme.systemui.plugins.clocks.distinctive_self.ui.state.DistinctiveSelfState");
        if (self != null && selfData != null && hostState != null && resourceState != null && selfState != null) {
            selfContext = findField(self, "pluginContext");
            timeTop = findField(selfState, "timeMarginTop");
            selfLockscreenState = findMethod(self, "createLockscreenState",
                    selfData, hostState, resourceState, Integer.class);
        }

        Class<?> central = tryLoadClass(loader, CENTRAL_SURFACES);
        if (central != null) {
            centralContextField = findField(central, "mContext");
        }
        Class<?> interactor = tryLoadClass(loader, AOD_INTERACTOR);
        if (interactor != null) {
            interactorContextField = findContextField(interactor);
        }
        clockViewModelClass = resolveClockViewModelClass(loader, central);
        if (clockViewModelClass != null) {
            clockViewModelContextField = findContextField(clockViewModelClass);
        }
    }

    void install(SignalHooks.Installer installer, ClassLoader loader, Consumer<Method> deoptimizer) {
        if (controllerContext != null) {
            installer.hook("com.flyme.systemui.clock.BaseClockController", "setBurnInOffset", chain -> {
                Context ctx = rememberContext((Context) controllerContext.get(chain.getThisObject()));
                if (ctx != null) settings.accept(ctx);
                if (!enabled.getAsBoolean() || ctx == null) return chain.proceed();
                int range = rangePx(ctx);
                if (needsReport("controller")) {
                    report("controller", "range=" + range + "px, input=" + chain.getArg(0) + "," + chain.getArg(1));
                }
                return chain.proceed(new Object[]{Math.max(-range, Math.min(range, (Float) chain.getArg(0))),
                        Math.max(-range, Math.min(range, (Float) chain.getArg(1)))});
            }, float.class, float.class);
        }

        if (context != null && x != null && y != null && authController != null) {
            installer.hook(DATA, "calculateBurnInOffset", chain -> {
                Object data = chain.getThisObject();
                Context ctx = rememberContext((Context) context.get(data));
                if (ctx != null) settings.accept(ctx);
                if (!enabled.getAsBoolean() || ctx == null) return chain.proceed();
                Object result = chain.proceed();
                int range = rangePx(ctx);

                int rawX = x.getInt(data);
                int rawY = y.getInt(data);
                x.setInt(data, binderXAxis.map(rawX, range));
                y.setInt(data, binderYAxis.map(rawY, range));
                if (needsReport("binder")) {
                    report("binder", "style=" + chain.getArg(0) + ", input=" + rawX + "," + rawY
                            + ", offset=" + x.getInt(data) + "," + y.getInt(data));
                }
                return result;
            }, int.class, int.class, authController, boolean.class);
        }

        // Follow-lock & full-screen AOD (legacy lockscreen clock path):
        // CentralSurfacesImpl#refreshAODDelay(boolean) -> AodInteractorImpl#updateAodPosition(int).
        Class<?> interactorClass = tryLoadClass(loader, AOD_INTERACTOR);
        if (interactorClass != null && findDeclaredMethod(interactorClass, "updateAodPosition", int.class) != null) {
            installer.hook(AOD_INTERACTOR, "updateAodPosition", chain -> {
                Context ctx = resolveContext(chain.getThisObject(), interactorContextField);
                if (ctx != null) settings.accept(ctx);
                if (!enabled.getAsBoolean() || ctx == null) return chain.proceed();
                int raw = (Integer) chain.getArg(0);
                if (raw == 0) {
                    interactorAxis.reset();
                    return chain.proceed();
                }
                int range = rangePx(ctx);
                int mapped = interactorAxis.map(raw, range);
                if (needsReport("interactor")) {
                    report("interactor", "range=" + range + "px, input=" + raw + ", output=" + mapped);
                }
                if (mapped == raw) return chain.proceed();
                return chain.proceed(new Object[]{mapped});
            }, int.class);
            deoptimizeCallers(interactorClass, deoptimizer);
            deoptimizeClassTree(loader, AOD_INTERACTOR + "$special$$inlined$combine$1", 6, deoptimizer);
        }

        Class<?> centralClass = tryLoadClass(loader, CENTRAL_SURFACES);
        if (centralClass != null && findDeclaredMethod(centralClass, "refreshAODDelay", boolean.class) != null) {
            installer.hook(CENTRAL_SURFACES, "refreshAODDelay", chain -> {
                Context ctx = resolveContext(chain.getThisObject(), centralContextField);
                if (ctx != null) settings.accept(ctx);
                return chain.proceed();
            }, boolean.class);
            deoptimizeCallers(centralClass, deoptimizer);
        }

        // New clock AOD path: remap ClockContainerViewModel#updateNewClockAodPosition(int, int) directly
        // so callers cannot bypass ClockContainerViewBinderData#calculateBurnInOffset via inlining or alternate updates.
        if (clockViewModelClass != null) {
            Method updateNewClock = findDeclaredMethod(clockViewModelClass, "updateNewClockAodPosition", int.class, int.class);
            if (updateNewClock != null) {
                installer.hook(clockViewModelClass.getName(), "updateNewClockAodPosition", chain -> {
                    Context ctx = resolveContext(chain.getThisObject(), clockViewModelContextField);
                    if (ctx != null) settings.accept(ctx);
                    if (!enabled.getAsBoolean() || ctx == null) return chain.proceed();
                    int rawX = (Integer) chain.getArg(0);
                    int rawY = (Integer) chain.getArg(1);
                    if (rawX == 0 && rawY == 0) {
                        viewModelXAxis.reset();
                        viewModelYAxis.reset();
                        return chain.proceed();
                    }
                    int range = rangePx(ctx);
                    int mappedX = viewModelXAxis.map(rawX, range);
                    int mappedY = viewModelYAxis.map(rawY, range);
                    if (needsReport("clock-viewmodel")) {
                        report("clock-viewmodel", "range=" + range + "px, input=" + rawX + "," + rawY
                                + ", output=" + mappedX + "," + mappedY);
                    }
                    if (mappedX == rawX && mappedY == rawY) return chain.proceed();
                    return chain.proceed(new Object[]{mappedX, mappedY});
                }, int.class, int.class);
            }
            deoptimizeCallers(clockViewModelClass, deoptimizer);
            for (Class<?> nested : clockViewModelClass.getDeclaredClasses()) {
                deoptimizeCallers(nested, deoptimizer);
            }
        }

        if (anchor != null && algorithm != null && legacyContent != null) {
            installer.hook(DISPLAY, "onLayout", chain -> {
                View view = (View) chain.getThisObject();
                Context ctx = rememberContext(view.getContext());
                settings.accept(ctx);
                if (!enabled.getAsBoolean()) return chain.proceed();
                View previous = layout.get();
                layout.set(view);
                try {
                    Object result = chain.proceed();

                    if (legacyContent.get(view) instanceof View content) {
                        int range = rangePx(ctx);
                        int anchorTop = anchor.getInt(view);
                        int top = anchorTop + clamp(content.getTop() - anchorTop, range);
                        int centerLeft = (view.getWidth() - content.getWidth()) / 2;
                        int left = centerLeft + clamp(content.getLeft() - centerLeft, range);
                        if (left != content.getLeft() || top != content.getTop()) {
                            if (needsReport("legacy-layout")) {
                                report("legacy-layout", "range=" + range + "px, input="
                                        + content.getLeft() + "," + content.getTop() + ", output=" + left + "," + top);
                            }
                            content.layout(left, top, left + content.getWidth(), top + content.getHeight());
                        }
                    }
                    return result;
                } finally {
                    if (previous == null) layout.remove();
                    else layout.set(previous);
                }
            }, boolean.class, int.class, int.class, int.class, int.class);

            installer.hook(ALGORITHM, "getYOffset", chain -> {
                View view = layout.get();
                if (view == null || algorithm.get(view) != chain.getThisObject()) return chain.proceed();
                int index = (Integer) chain.getArg(0);
                int range = rangePx(view.getContext());
                Position position = positions.get(view);
                if (position == null || position.index != index || position.range != range) {
                    position = new Position(index, range, randomOffset(range));
                    positions.put(view, position);
                }

                return anchor.getInt(view) + position.offset;
            }, int.class);
        }

        if (colorfulContext != null && contentOffset != null && colorfulOffsets != null
                && colorfulLockscreenState != null && burnInOffset != null) {
            installer.hook(COLORFUL, "createAodState", chain -> {
                Object state = chain.proceed();
                Context ctx = rememberContext((Context) colorfulContext.get(chain.getThisObject()));
                if (ctx != null) settings.accept(ctx);
                if (enabled.getAsBoolean() && ctx != null) {
                    Point offset = (Point) burnInOffset.invoke(chain.getArg(1));
                    int range = rangePx(ctx);

                    ((PointF) contentOffset.get(state)).set(clamp(offset.x, range), clamp(offset.y, range));
                    report("colorful", "range=" + range + "px, offset=" + contentOffset.get(state));

                    Object lockState = colorfulLockscreenState.invoke(chain.getThisObject(),
                            chain.getArg(0), chain.getArg(1), chain.getArg(2));
                    for (Field field : colorfulOffsets) {
                        PointF base = (PointF) field.get(lockState);
                        ((PointF) field.get(state)).set(base.x, base.y);
                    }
                }
                return state;
            }, colorfulData, hostState, boolean.class, boolean.class);
        }

        if (photoContext != null && lockscreenTop != null && photoTop != null && photoOffset != null
                && photoData != null && hostState != null && burnInOffset != null) {
            installer.hook(PHOTO, "getAodDoubleLineTop", chain -> {
                Object model = chain.getThisObject();
                Context ctx = rememberContext((Context) photoContext.get(model));
                if (ctx != null) settings.accept(ctx);
                // AOD has a separate, lower design top. Use the lockscreen anchor even on first load.
                return enabled.getAsBoolean() ? lockscreenTop.invoke(model) : chain.proceed();
            });
            installer.hook(PHOTO, "createAodState", chain -> {
                Object model = chain.getThisObject();
                Context ctx = rememberContext((Context) photoContext.get(model));
                if (ctx != null) settings.accept(ctx);
                Object state = chain.proceed();
                if (enabled.getAsBoolean() && ctx != null) {
                    int range = rangePx(ctx);
                    Point offset = (Point) burnInOffset.invoke(chain.getArg(1));
                    photoOffset.set(state, new Point(clamp(offset.x, range), clamp(offset.y, range)));
                    // Enforce the produced state, rather than relying on an inlinable getter.
                    photoTop.setFloat(state, ((Number) lockscreenTop.invoke(model)).floatValue());
                    report("photo", "range=" + range + "px, top=" + photoTop.getFloat(state)
                            + ", offset=" + photoOffset.get(state));
                }
                return state;
            }, photoData, hostState);
        }

        if (selfContext != null && timeTop != null && selfLockscreenState != null
                && selfData != null && hostState != null && resourceState != null && burnInOffset != null) {
            installer.hook(SELF, "createAodState", chain -> {
                Object state = chain.proceed();
                Context ctx = rememberContext((Context) selfContext.get(chain.getThisObject()));
                if (ctx != null) settings.accept(ctx);
                if (enabled.getAsBoolean() && ctx != null) {
                    Object lockState = selfLockscreenState.invoke(chain.getThisObject(),
                            chain.getArg(0), chain.getArg(1), chain.getArg(2), null);
                    Point offset = (Point) burnInOffset.invoke(chain.getArg(1));
                    timeTop.setInt(state, timeTop.getInt(lockState) + clamp(offset.y, rangePx(ctx)));
                    report("self", "range=" + rangePx(ctx) + "px, top=" + timeTop.getInt(state));
                }
                return state;
            }, selfData, hostState, resourceState);
        }

        deoptimizeByName(loader, DATA, deoptimizer);
        deoptimizeByName(loader, DISPLAY, deoptimizer);
        deoptimizeByName(loader, "com.flyme.systemui.clock.BaseClockController", deoptimizer);
        deoptimizeClockContainerBinder(loader, deoptimizer);
        for (String producer : new String[]{
                COLORFUL + "$colorfulParadiseState$1",
                PHOTO + "$photoFrameState$1",
                SELF + "$distinctiveSelfState$1"}) {
            deoptimizeByName(loader, producer, deoptimizer);
        }
        Class<?> photoClass = tryLoadClass(loader, PHOTO);
        if (photoClass != null && photoData != null && hostState != null) {
            Method createPhotoAod = findDeclaredMethod(photoClass, "createAodState", photoData, hostState);
            if (createPhotoAod != null) {
                try { deoptimizer.accept(createPhotoAod); } catch (RuntimeException ignored) {}
            }
        }
        trace.accept("AOD movement hooks registered: legacy layout, interactor, central, viewmodel, binder, controller, colorful, photo, self");
    }

    private Class<?> resolveClockViewModelClass(ClassLoader loader, Class<?> centralClass) {
        for (String candidate : CLOCK_VIEW_MODEL_CANDIDATES) {
            Class<?> cls = tryLoadClass(loader, candidate);
            if (cls != null && findDeclaredMethod(cls, "updateNewClockAodPosition", int.class, int.class) != null) {
                return cls;
            }
        }
        for (Class<?> owner : new Class<?>[]{centralClass, tryLoadClass(loader, BINDER)}) {
            if (owner == null) continue;
            for (Field field : owner.getDeclaredFields()) {
                Class<?> type = field.getType();
                if (type.isPrimitive() || type.getName().startsWith("java.") || type.getName().startsWith("android.")) {
                    continue;
                }
                if (findDeclaredMethod(type, "updateNewClockAodPosition", int.class, int.class) != null) {
                    return type;
                }
            }
        }
        return null;
    }

    private void deoptimizeClockContainerBinder(ClassLoader loader, Consumer<Method> deoptimizer) {
        Class<?> binderClass = tryLoadClass(loader, BINDER);
        if (binderClass != null) {
            deoptimizeCallers(binderClass, deoptimizer);
            for (Class<?> nested : binderClass.getDeclaredClasses()) {
                deoptimizeCallers(nested, deoptimizer);
            }
        }
        deoptimizeByName(loader, BINDER + "$bind$1", deoptimizer);
        deoptimizeByName(loader, BINDER + "$bind$1$1", deoptimizer);
        for (int index = 1; index <= 20; index++) {
            String branch = BINDER + "$bind$1$1$" + index;
            deoptimizeByName(loader, branch, deoptimizer);
            deoptimizeByName(loader, branch + "$1", deoptimizer);
            deoptimizeByName(loader, branch + "$2", deoptimizer);
            deoptimizeByName(loader, branch + "$3", deoptimizer);
        }
    }

    private static void deoptimizeClassTree(ClassLoader loader, String prefix, int maxSuffix,
            Consumer<Method> deoptimizer) {
        deoptimizeByName(loader, prefix, deoptimizer);
        for (int index = 1; index <= maxSuffix; index++) {
            deoptimizeByName(loader, prefix + "$" + index, deoptimizer);
        }
    }

    private static void deoptimizeByName(ClassLoader loader, String className, Consumer<Method> deoptimizer) {
        Class<?> type = tryLoadClass(loader, className);
        if (type != null) {
            deoptimizeCallers(type, deoptimizer);
        }
    }

    private Context rememberContext(Context ctx) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            cachedContext = app != null ? app : ctx;
        }
        return ctx;
    }

    private Context resolveContext(Object instance, Field contextField) {
        if (instance != null && contextField != null) {
            try {
                Object value = contextField.get(instance);
                if (value instanceof Context ctx) {
                    return rememberContext(ctx);
                }
            } catch (ReflectiveOperationException ignored) {}
        }
        Context existing = cachedContext;
        if (existing != null) return existing;
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object app = activityThread.getMethod("currentApplication").invoke(null);
            if (app instanceof Context ctx) {
                return rememberContext(ctx);
            }
        } catch (ReflectiveOperationException ignored) {}
        return null;
    }

    private boolean needsReport(String path) {
        synchronized (reported) { return !reported.contains(path); }
    }

    private void report(String path, String detail) {
        synchronized (reported) {
            if (reported.add(path)) trace.accept("AOD movement active [" + path + "]: " + detail);
        }
    }

    private static void deoptimizeCallers(Class<?> type, Consumer<Method> deoptimizer) {
        for (Method method : type.getDeclaredMethods()) {
            String name = method.getName();
            if (!Modifier.isAbstract(method.getModifiers()) && !Modifier.isNative(method.getModifiers())
                    && (name.equals("emit") || name.equals("invoke") || name.equals("invokeSuspend")
                    || name.equals("bind") || name.equals("accept") || name.equals("run")
                    || name.equals("refreshAODDelay") || name.equals("onLayout")
                    || name.equals("updateAodPosition") || name.equals("updateNewClockAodPosition")
                    || name.equals("calculateBurnInOffset") || name.equals("setBurnInOffset")
                    || name.contains("AodPosition") || name.contains("AODDelay") || name.contains("BurnIn"))) {
                try {
                    deoptimizer.accept(method);
                } catch (RuntimeException ignored) {}
            }
        }
    }

    private static Class<?> tryLoadClass(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException | LinkageError ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static Field findContextField(Class<?> type) {
        for (String name : new String[]{"mContext", "context", "applicationContext"}) {
            Field field = findField(type, name);
            if (field != null && Context.class.isAssignableFrom(field.getType())) {
                return field;
            }
        }
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (Context.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    return field;
                }
            }
        }
        return null;
    }

    private static Method findDeclaredMethod(Class<?> type, String name, Class<?>... params) {
        try {
            Method method = type.getDeclaredMethod(name, params);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... params) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            Method method = findDeclaredMethod(current, name, params);
            if (method != null) return method;
        }
        return null;
    }

    private int rangePx(Context context) {
        // Floor prevents rounding to an offset larger than the configured dp limit on fractional densities.
        int dp = ModuleSettings.limitAodMovementRangeDp(rangeDp.getAsInt());
        return Math.max(0, (int) (dp * context.getResources().getDisplayMetrics().density));
    }

    static int randomOffset(int range) {
        return ThreadLocalRandom.current().nextInt(-range, range + 1);
    }

    private static int nextDistinctOffset(int range, Integer previous) {
        if (range <= 0) return 0;
        int value = randomOffset(range);
        if (previous != null) {
            int minDelta = Math.max(1, range / 4);
            for (int attempt = 0; attempt < 8 && (value == previous || Math.abs(value - previous) < minDelta); attempt++) {
                value = randomOffset(range);
            }
            if (value == previous) {
                value = previous > 0 ? -range : range;
            }
        }
        return value;
    }

    private static int clamp(int offset, int range) {
        return Math.max(-range, Math.min(range, offset));
    }

    private static final class MappedAxis {
        private boolean hasLast;
        private int lastRaw;
        private int lastRange;
        private int lastMapped;

        synchronized void reset() {
            hasLast = false;
        }

        synchronized int map(int raw, int range) {
            if (raw == 0) {
                hasLast = false;
                return 0;
            }
            if (range <= 0) return 0;
            if (Math.abs(raw) <= range) {
                hasLast = true;
                lastRaw = raw;
                lastRange = range;
                lastMapped = raw;
                return raw;
            }
            if (hasLast && lastRaw == raw && lastRange == range) {
                return lastMapped;
            }
            int next = nextDistinctOffset(range, hasLast ? lastMapped : null);
            hasLast = true;
            lastRaw = raw;
            lastRange = range;
            lastMapped = next;
            return next;
        }
    }

    private static final class Position {
        final int index, range, offset;
        Position(int index, int range, int offset) {
            this.index = index;
            this.range = range;
            this.offset = offset;
        }
    }
}
