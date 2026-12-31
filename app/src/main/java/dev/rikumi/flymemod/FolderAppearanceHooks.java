package dev.rikumi.flymemod;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.View;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

final class FolderAppearanceHooks {
    private static final String PREVIEW = "com.android.launcher3.folder.PreviewBackground";
    private static final String BLUR_UTILS = "com.meizu.flyme.launcher.utils.BackgroundBlurUtils";
    // 15% white, including when night mode is active.
    private static final int PREVIEW_BACKGROUND_COLOR = 0x26FFFFFF;
    private static final float PREVIEW_SMOOTHNESS = 0.3f;
    private final Consumer<Context> settings;
    private final BooleanSupplier restoreColor, customRadius;
    private final IntSupplier radiusDp;
    private final BiConsumer<String, Throwable> log;
    private boolean failed;
    private final Class<?> previewClass, blurClass, folderIcon;
    private final Field context, delegate, color, radius, blur, smoothness, blurView, managerIcon, iconBackground;
    private final Method bounds;
    private final Map<Object, SavedAppearance> saved = new WeakHashMap<>();

    FolderAppearanceHooks(ClassLoader loader, Consumer<Context> settings,
                          BooleanSupplier restoreColor, BooleanSupplier customRadius, IntSupplier radiusDp, BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        this.settings = settings; this.restoreColor = restoreColor;
        this.customRadius = customRadius; this.radiusDp = radiusDp; this.log = log;
        previewClass = loader.loadClass(PREVIEW);
        blurClass = loader.loadClass(BLUR_UTILS);
        folderIcon = loader.loadClass("com.android.launcher3.folder.FolderIcon");
        context = field(previewClass, "mContext"); delegate = field(previewClass, "mInvalidateDelegate");
        color = field(previewClass, "mBgColor"); radius = field(previewClass, "mBackgroundCornerRadius");
        blur = field(previewClass, "mBlurUtils");
        smoothness = field(blurClass, "mSmoothness");
        blurView = optionalField(blurClass, "mView");
        bounds = previewClass.getMethod("getBackgroundBounds");
        Class<?> manager = loader.loadClass("com.android.launcher3.folder.PreviewItemManager");
        manager.getDeclaredMethod("draw", Canvas.class);
        managerIcon = field(manager, "mIcon");
        iconBackground = field(folderIcon, "mBackground");
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        installer.hook(PREVIEW, "drawBackground", chain -> {
            if (failed) return chain.proceed();
            Object preview = chain.getThisObject();
            try {
                syncPreview(preview);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                restoreEntry(preview, saved.remove(preview));
                failed = true;
                log.accept("Disabled folder appearance override after preparation failed", error);
            }
            return chain.proceed();
        }, Canvas.class);
        for (Method method : previewClass.getDeclaredMethods()) {
            String name = method.getName();
            if (name.equals("drawBackground")) {
                deoptimize.accept(method);
            } else if ((name.equals("setBgColor") || name.equals("setBackgroundColor"))
                    && method.getParameterCount() == 1 && method.getParameterTypes()[0] == int.class) {
                installer.hook(PREVIEW, name, chain -> {
                    Object result = chain.proceed();
                    if (!failed && (restoreColor.getAsBoolean() || customRadius.getAsBoolean())) {
                        try { syncPreview(chain.getThisObject()); }
                        catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                    }
                    return result;
                }, int.class);
                deoptimize.accept(method);
            } else if ((name.equals("updateBlur") || name.equals("updateBlurBackground")
                    || name.equals("updateBackgroundColor")) && method.getParameterCount() == 0) {
                installer.hook(PREVIEW, name, chain -> {
                    if (!failed && (restoreColor.getAsBoolean() || customRadius.getAsBoolean())) {
                        try { syncPreview(chain.getThisObject()); }
                        catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                    }
                    Object result = chain.proceed();
                    if (!failed && (restoreColor.getAsBoolean() || customRadius.getAsBoolean())) {
                        try { syncPreview(chain.getThisObject()); }
                        catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                    }
                    return result;
                });
                deoptimize.accept(method);
            }
        }
        if (blurView != null) {
            for (Method method : blurClass.getDeclaredMethods()) {
                String name = method.getName();
                Class<?>[] params = method.getParameterTypes();
                if ((name.equals("setVisible") && params.length == 1 && params[0] == boolean.class)
                        || (name.equals("setAlpha") && params.length == 1 && params[0] == float.class)) {
                    installer.hook(BLUR_UTILS, name, chain -> {
                        if (!failed) {
                            try {
                                Object host = blurView.get(chain.getThisObject());
                                if (folderIcon.isInstance(host)) {
                                    Object preview = iconBackground.get(host);
                                    if (preview != null) syncPreview(preview);
                                }
                            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                        }
                        return chain.proceed();
                    }, params);
                    deoptimize.accept(method);
                } else if (name.equals("setCornerRadius") && params.length == 1 && params[0] == float.class) {
                    installer.hook(BLUR_UTILS, name, chain -> {
                        if (!failed && customRadius.getAsBoolean()) {
                            try {
                                Object host = blurView.get(chain.getThisObject());
                                if (folderIcon.isInstance(host)) {
                                    Object preview = iconBackground.get(host);
                                    if (preview != null) {
                                        Context ctx = (Context) context.get(preview);
                                        Rect rect = (Rect) bounds.invoke(preview);
                                        if (ctx != null && rect != null && rect.width() > 0 && rect.height() > 0) {
                                            settings.accept(ctx);
                                            if (customRadius.getAsBoolean()) {
                                                float r = boundedRadius(radiusDp.getAsInt(),
                                                        ctx.getResources().getDisplayMetrics().density,
                                                        rect.width(), rect.height());
                                                return chain.proceed(new Object[]{r});
                                            }
                                        }
                                    }
                                }
                            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                        }
                        return chain.proceed();
                    }, float.class);
                    deoptimize.accept(method);
                } else if (params.length == 1 && params[0] == int.class && isBlurColorSetter(name)) {
                    installer.hook(BLUR_UTILS, name, chain -> {
                        if (!failed && restoreColor.getAsBoolean()) {
                            try {
                                Object host = blurView.get(chain.getThisObject());
                                if (folderIcon.isInstance(host)) {
                                    Object preview = iconBackground.get(host);
                                    Context ctx = preview == null ? null : (Context) context.get(preview);
                                    if (ctx != null) settings.accept(ctx);
                                    if (restoreColor.getAsBoolean()) {
                                        int overridden = overrideBlurColor((Integer) chain.getArg(0));
                                        return chain.proceed(new Object[]{overridden});
                                    }
                                }
                            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                        }
                        return chain.proceed();
                    }, int.class);
                    deoptimize.accept(method);
                }
            }
        }
        installer.hook("com.android.launcher3.folder.PreviewItemManager", "draw", chain -> {
            if (failed || (!restoreColor.getAsBoolean() && !customRadius.getAsBoolean())) return chain.proceed();
            Rect rect = null;
            float scale = 1f;
            try {
                Object icon = managerIcon.get(chain.getThisObject());
                Object preview = iconBackground.get(icon);
                Context ctx = (Context) context.get(preview);
                if (ctx != null) {
                    settings.accept(ctx);
                    rect = (Rect) bounds.invoke(preview);
                    if (rect != null) {
                        float effectiveRadius = customRadius.getAsBoolean()
                                ? boundedRadius(radiusDp.getAsInt(), ctx.getResources().getDisplayMetrics().density,
                                        rect.width(), rect.height()) : radius.getFloat(preview);
                        scale = previewScale(effectiveRadius, rect.width(), rect.height());
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                failed = true;
                log.accept("Disabled folder appearance override after preview preparation failed", error);
                return chain.proceed();
            }
            if (scale == 1f) return chain.proceed();
            Canvas canvas = (Canvas) chain.getArg(0);
            int save = canvas.save();
            try {
                canvas.scale(scale, scale, rect.exactCenterX(), rect.exactCenterY());
                return chain.proceed();
            } finally {
                canvas.restoreToCount(save);
            }
        }, Canvas.class);
    }

    void refresh() {
        if (failed || saved.isEmpty()) return;
        for (Object preview : new ArrayList<>(saved.keySet())) {
            if (preview == null) continue;
            try {
                syncPreview(preview);
                Object host = delegate.get(preview);
                if (host instanceof View view) view.invalidate();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                restoreEntry(preview, saved.remove(preview));
                if (!failed) log.accept("Cannot refresh folder appearance fields", error);
                failed = true;
                break;
            }
        }
    }

    private void syncPreview(Object preview) throws ReflectiveOperationException {
        Object hostObj = delegate.get(preview);
        Context ctx = (Context) context.get(preview);
        if (!folderIcon.isInstance(hostObj) || ctx == null) return;
        settings.accept(ctx);
        boolean wantColor = restoreColor.getAsBoolean();
        boolean wantRadius = customRadius.getAsBoolean();
        SavedAppearance entry = saved.get(preview);
        if (!wantColor && !wantRadius) {
            if (entry != null) {
                saved.remove(preview);
                restoreEntry(preview, entry);
            }
            return;
        }
        if (entry == null) {
            entry = new SavedAppearance();
            saved.put(preview, entry);
        }
        Object blurUtils = blur.get(preview);
        if (blurUtils != null) entry.blurRef = new WeakReference<>(blurUtils);
        if (wantColor) {
            int currentColor = color.getInt(preview);
            if (currentColor != PREVIEW_BACKGROUND_COLOR) {
                entry.originalColor = currentColor;
                entry.hasOriginalColor = true;
            }
            if (currentColor != PREVIEW_BACKGROUND_COLOR) {
                color.setInt(preview, PREVIEW_BACKGROUND_COLOR);
            }
            if (blurUtils != null) {
                float currentSmoothness = smoothness.getFloat(blurUtils);
                if (Math.abs(currentSmoothness - PREVIEW_SMOOTHNESS) > 0.0001f) {
                    entry.originalSmoothness = currentSmoothness;
                    entry.hasOriginalSmoothness = true;
                    smoothness.setFloat(blurUtils, PREVIEW_SMOOTHNESS);
                }
            }
        } else {
            restoreColorFields(preview, entry);
        }
        if (wantRadius) {
            Rect rect = (Rect) bounds.invoke(preview);
            if (rect != null && rect.width() > 0 && rect.height() > 0) {
                float targetRadius = boundedRadius(radiusDp.getAsInt(),
                        ctx.getResources().getDisplayMetrics().density, rect.width(), rect.height());
                float currentRadius = radius.getFloat(preview);
                if (Float.isNaN(entry.lastAppliedRadius) || Math.abs(currentRadius - entry.lastAppliedRadius) > 0.01f) {
                    entry.originalRadius = currentRadius;
                    entry.hasOriginalRadius = true;
                }
                if (Math.abs(currentRadius - targetRadius) > 0.01f) {
                    radius.setFloat(preview, targetRadius);
                }
                entry.lastAppliedRadius = targetRadius;
            }
        } else {
            restoreRadiusField(preview, entry);
        }
    }

    private void restoreColorFields(Object preview, SavedAppearance entry) throws ReflectiveOperationException {
        if (entry.hasOriginalColor && color.getInt(preview) == PREVIEW_BACKGROUND_COLOR) {
            color.setInt(preview, entry.originalColor);
        }
        entry.hasOriginalColor = false;
        Object blurUtils = entry.blurRef == null ? null : entry.blurRef.get();
        if (blurUtils == null) blurUtils = blur.get(preview);
        if (entry.hasOriginalSmoothness && blurUtils != null
                && Math.abs(smoothness.getFloat(blurUtils) - PREVIEW_SMOOTHNESS) <= 0.0001f) {
            smoothness.setFloat(blurUtils, entry.originalSmoothness);
        }
        entry.hasOriginalSmoothness = false;
    }

    private void restoreRadiusField(Object preview, SavedAppearance entry) throws ReflectiveOperationException {
        if (entry.hasOriginalRadius && !Float.isNaN(entry.lastAppliedRadius)
                && Math.abs(radius.getFloat(preview) - entry.lastAppliedRadius) <= 0.01f) {
            radius.setFloat(preview, entry.originalRadius);
        }
        entry.hasOriginalRadius = false;
        entry.lastAppliedRadius = Float.NaN;
    }

    private void restoreEntry(Object preview, SavedAppearance entry) {
        if (preview == null || entry == null) return;
        try {
            restoreColorFields(preview, entry);
            restoreRadiusField(preview, entry);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            if (!failed) log.accept("Cannot restore native folder appearance fields", error);
            failed = true;
        }
    }

    static boolean isBlurColorSetter(String methodName) {
        return "setColor".equals(methodName) || "setBgColor".equals(methodName)
                || "setBackgroundColor".equals(methodName) || "setBlurColor".equals(methodName)
                || "setBackgroundBlurColor".equals(methodName);
    }

    static int overrideBlurColor(int incomingColor) {
        return (incomingColor >>> 24) == 0 ? 0 : PREVIEW_BACKGROUND_COLOR;
    }

    static float boundedRadius(int dp, float density, int width, int height) {
        float requested = Math.max(0, Math.min(ModuleSettings.FOLDER_RADIUS_MAX, dp)) * density;
        return Math.min(requested, Math.max(0, Math.min(width, height)) / 2f);
    }

    static float previewScale(float radius, int width, int height) {
        int side = Math.min(width, height);
        if (side <= 0) return 1f;
        // At most 10% smaller; use relative radius so normal and large folders agree.
        return 1f - 0.1f * Math.max(0f, Math.min(1f, radius * 2f / side));
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name); field.setAccessible(true); return field;
    }

    private static Field optionalField(Class<?> type, String name) {
        try { return field(type, name); }
        catch (NoSuchFieldException ignored) { return null; }
    }

    private static final class SavedAppearance {
        boolean hasOriginalColor;
        int originalColor;
        boolean hasOriginalRadius;
        float originalRadius;
        float lastAppliedRadius = Float.NaN;
        boolean hasOriginalSmoothness;
        float originalSmoothness;
        WeakReference<Object> blurRef;
    }
}
