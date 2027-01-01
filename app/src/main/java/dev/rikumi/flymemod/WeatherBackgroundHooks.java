package dev.rikumi.flymemod;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.RenderEffect;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;

final class WeatherBackgroundHooks {
    private static final String BACKGROUND = "com.hy.weather.mz.modules.home.weatherVideo.WeatherBackGroundView";
    private static final String WEATHER_BEAN = "com.hy.weather.mz.modules.home.page.view.main.bean.WeatherModelBean";
    private static final String SCROLL_LISTENER = BACKGROUND + "$i";
    private static final String BG_TYPE_HELPER = "l4.c";
    private static final int COLOROS_MASK_COLOR = 0x4D000000;

    private final Map<View, BackgroundState> backgrounds = new WeakHashMap<>();
    private final Map<SurfaceView, Video> videos = new WeakHashMap<>();
    private final Map<MediaPlayer, Video> players = new WeakHashMap<>();
    private final BiConsumer<String, Throwable> log;
    private final RenderEffect effect;
    private boolean enabled;
    private boolean colorOsEnabled;
    private boolean errorLogged;
    private ContentObserver observer;
    private Context observerContext;
    private Field surfaceField;
    private Field playerField;
    private Field maskField;
    private Field changeMaskField;
    private Field firstFrameMaskField;
    private Field scrollListenerOuterField;
    private Method currentBgCodeMethod;

    WeatherBackgroundHooks(BiConsumer<String, Throwable> log) {
        this.log = log;
        ColorMatrix color = new ColorMatrix();
        color.setSaturation(1.25f);
        float brightness = .68f;
        float contrast = 1.12f;
        float scale = brightness * contrast;
        float offset = 127.5f * (1f - contrast) * brightness;
        color.postConcat(new ColorMatrix(new float[]{
                scale, 0, 0, 0, offset, 0, scale, 0, 0, offset,
                0, 0, scale, 0, offset, 0, 0, 0, 1, 0}));
        effect = RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(color));
    }

    void install(ClassLoader classLoader, SignalHooks.Installer installer) throws ReflectiveOperationException {
        installer.hook(BACKGROUND, "onAttachedToWindow", chain -> {
            Object result = chain.proceed();
            View root = (View) chain.getThisObject();
            if (!isHome(root)) return result;
            resolveFields(root);
            read(root.getContext());
            BackgroundState state = backgrounds.get(root);
            boolean tracked = state != null;
            if (state == null) {
                state = new BackgroundState();
                backgrounds.put(root, state);
            }
            apply(root, state);
            if (!tracked) {
                root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override public void onViewAttachedToWindow(View view) {}
                    @Override public void onViewDetachedFromWindow(View view) {
                        releaseColorOs(view);
                        releaseVideo(view);
                        view.removeOnAttachStateChangeListener(this);
                        backgrounds.remove(view);
                    }
                });
            }
            if (observer == null) {
                Context context = root.getContext().getApplicationContext();
                observerContext = context;
                observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                    @Override public void onChange(boolean selfChange) {
                        read(context);
                        for (Map.Entry<View, BackgroundState> entry : new ArrayList<>(backgrounds.entrySet())) {
                            View view = entry.getKey();
                            if (view != null && view.isAttachedToWindow()) {
                                apply(view, entry.getValue());
                            }
                        }
                    }
                };
                context.getContentResolver().registerContentObserver(ModuleSettings.URI, false, observer);
            }
            return result;
        });

        // Track page switching, weather model updates, and video pause/resume for ColorOS 15 engine.
        hookOptional(installer, BACKGROUND, "G", chain -> {
            View root = (View) chain.getThisObject();
            BackgroundState state = backgrounds.get(root);
            if (state != null && chain.getArg(0) instanceof Integer idx) {
                state.pageIndex = idx;
            }
            return chain.proceed();
        }, int.class);

        installWeatherModelHook(classLoader, installer);

        hookOptional(installer, BACKGROUND, "v", chain -> {
            Object result = chain.proceed();
            View root = (View) chain.getThisObject();
            BackgroundState state = backgrounds.get(root);
            if (state != null) {
                if (chain.getArg(0) instanceof Integer bgCode) {
                    state.lastBgCode = bgCode;
                }
                if (colorOsEnabled) {
                    enforceColorOsMask(root, state);
                    if (state.colorOs != null && state.lastBean == null && state.lastBgCode >= 0) {
                        state.colorOs.updateFromMeizuBgCode(state.lastBgCode, state.pageIndex);
                    }
                }
            }
            return result;
        }, int.class);

        hookOptional(installer, BACKGROUND, "B", chain -> {
            Object result = chain.proceed();
            BackgroundState state = backgrounds.get((View) chain.getThisObject());
            if (state != null && state.colorOs != null) state.colorOs.pause();
            return result;
        });

        hookOptional(installer, BACKGROUND, "C", chain -> {
            Object result = chain.proceed();
            BackgroundState state = backgrounds.get((View) chain.getThisObject());
            if (state != null && state.colorOs != null) state.colorOs.resume();
            return result;
        });

        hookOptional(installer, SCROLL_LISTENER, "a", chain -> {
            Object result = chain.proceed();
            if (!colorOsEnabled) return result;
            Object listener = chain.getThisObject();
            View root = resolveOuterBackgroundView(listener);
            BackgroundState state = root != null ? backgrounds.get(root) : null;
            if (state != null && state.colorOs != null) {
                int i10 = chain.getArg(0) instanceof Integer v ? v : 0;
                int i11 = chain.getArg(1) instanceof Integer v ? v : 0;
                float fraction;
                if (i10 != 0) {
                    fraction = 1f;
                } else if (i11 >= 0) {
                    fraction = 0f;
                } else {
                    fraction = Math.min(1f, (-i11) / 900f);
                }
                state.colorOs.setScrollOffset(fraction);
            }
            return result;
        }, int.class, int.class, int.class, int.class, boolean.class);

        installer.hook("android.media.MediaPlayer", "setDisplay", chain -> {
            MediaPlayer player = (MediaPlayer) chain.getThisObject();
            SurfaceHolder holder = (SurfaceHolder) chain.getArg(0);
            Video video = null;
            if (holder != null) {
                synchronized (videos) {
                    for (Video candidate : videos.values()) {
                        if (candidate.original.getHolder() == holder) { video = candidate; break; }
                    }
                }
            } else {
                synchronized (players) { video = players.remove(player); }
                if (video != null) {
                    if (video.player != null && video.player.get() == player) video.player = null;
                    player.setSurface(null);
                }
                return chain.proceed();
            }
            if (video == null) return chain.proceed();
            synchronized (players) { players.put(player, video); }
            video.bind(player);
            return null;
        }, SurfaceHolder.class);
        installer.hook("android.media.MediaPlayer", "release", chain -> {
            MediaPlayer player = (MediaPlayer) chain.getThisObject();
            Video video;
            synchronized (players) { video = players.remove(player); }
            if (video != null && video.player != null && video.player.get() == player) video.player = null;
            return chain.proceed();
        });
        installer.hook("android.view.SurfaceView", "setAlpha", chain -> {
            Object result = chain.proceed();
            Video video = video((SurfaceView) chain.getThisObject());
            if (video != null) video.texture.setAlpha(video.original.getAlpha());
            return result;
        }, float.class);
        installer.hook("android.view.SurfaceView", "updateSurface", chain -> {
            Object result = chain.proceed();
            SurfaceView view = (SurfaceView) chain.getThisObject();
            if (video(view) != null || isCoveredByColorOs(view)) hideOriginal(view);
            return result;
        });

        for (String method : new String[]{"draw", "dispatchDraw"}) {
            installer.hook("android.view.SurfaceView", method, chain -> {
                SurfaceView view = (SurfaceView) chain.getThisObject();
                return (video(view) != null || isCoveredByColorOs(view)) ? null : chain.proceed();
            }, Canvas.class);
        }
    }

    private void installWeatherModelHook(ClassLoader classLoader, SignalHooks.Installer installer) {
        try {
            Class<?> beanCls = classLoader.loadClass(WEATHER_BEAN);
            Class<?> bgCls = classLoader.loadClass(BACKGROUND);
            String updateMethod = null;
            for (String candidate : new String[]{"H", "M"}) {
                try {
                    bgCls.getDeclaredMethod(candidate, beanCls);
                    updateMethod = candidate;
                    break;
                } catch (NoSuchMethodException ignored) {}
            }
            if (updateMethod == null) return;
            installer.hook(bgCls.getName(), updateMethod, chain -> {
                Object result = chain.proceed();
                View root = (View) chain.getThisObject();
                BackgroundState state = backgrounds.get(root);
                if (state != null) {
                    Object bean = chain.getArg(0);
                    state.lastBean = bean;
                    if (colorOsEnabled && state.colorOs != null && bean != null) {
                        state.colorOs.updateFromWeatherBean(bean, state.pageIndex);
                    }
                }
                return result;
            }, beanCls);
        } catch (Throwable t) {
            report("Cannot hook WeatherBackGroundView weather bean update", t);
        }
    }

    private void hookOptional(SignalHooks.Installer installer, String className, String method,
                              io.github.libxposed.api.XposedInterface.Hooker hooker, Class<?>... params) {
        try {
            installer.hook(className, method, hooker, params);
        } catch (Throwable t) {
            report("Cannot hook " + className + "#" + method, t);
        }
    }

    private void resolveFields(View root) {
        Class<?> cls = root.getClass();
        if (surfaceField == null) surfaceField = findField(cls, "a");
        if (playerField == null) playerField = findField(cls, "c");
        if (maskField == null) maskField = findField(cls, "d");
        if (changeMaskField == null) changeMaskField = findField(cls, "e");
        if (firstFrameMaskField == null) firstFrameMaskField = findField(cls, "f");
        if (currentBgCodeMethod == null) {
            try {
                Class<?> helper = cls.getClassLoader().loadClass(BG_TYPE_HELPER);
                Method m = helper.getDeclaredMethod("k");
                m.setAccessible(true);
                currentBgCodeMethod = m;
            } catch (Throwable ignored) {}
        }
    }

    private static Field findField(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private View resolveOuterBackgroundView(Object scrollListener) {
        if (scrollListener == null) return null;
        try {
            if (scrollListenerOuterField == null) {
                for (Field f : scrollListener.getClass().getDeclaredFields()) {
                    if (View.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        scrollListenerOuterField = f;
                        break;
                    }
                }
            }
            if (scrollListenerOuterField != null) {
                Object val = scrollListenerOuterField.get(scrollListener);
                if (val instanceof View v) return v;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private boolean isCoveredByColorOs(SurfaceView view) {
        if (!colorOsEnabled) return false;
        for (Map.Entry<View, BackgroundState> entry : backgrounds.entrySet()) {
            View root = entry.getKey();
            BackgroundState state = entry.getValue();
            if (root != null && state != null && state.colorOs != null) {
                View sv = getFieldView(root, surfaceField);
                if (sv == view) return true;
            }
        }
        return false;
    }

    private Video video(SurfaceView view) {
        synchronized (videos) { return videos.get(view); }
    }

    private Activity findActivity(View view) {
        Context context = view.getContext();
        while (context instanceof ContextWrapper wrapper && !(context instanceof Activity)) {
            Context base = wrapper.getBaseContext();
            if (base == context) break;
            context = base;
        }
        return context instanceof Activity a ? a : null;
    }

    private boolean isHome(View view) {
        Activity activity = findActivity(view);
        return activity != null
                && StepOsCompat.matchesClass(activity, "com.hy.weather.mz.modules.home.WeatherMainActivity");
    }

    private void apply(View root, BackgroundState state) {
        if (colorOsEnabled) {
            applyColorOs(root, state);
        } else {
            teardownColorOs(root, state);
            applyFrames(root, root);
        }
    }

    private void applyColorOs(View root, BackgroundState state) {
        View surfaceView = getFieldView(root, surfaceField);
        View maskView = getFieldView(root, maskField);
        View changeMask = getFieldView(root, changeMaskField);
        View firstFrameMask = getFieldView(root, firstFrameMaskField);

        if (state.colorOs == null) {
            ColorOsWeatherBackgroundController controller =
                    ColorOsWeatherBackgroundController.create(root.getContext(), findActivity(root), log);
            if (controller == null) {
                applyFrames(root, root);
                return;
            }
            ViewGroup host = maskView != null && maskView.getParent() instanceof ViewGroup p
                    ? p : (root instanceof ViewGroup g ? g : null);
            if (host == null) {
                controller.release();
                return;
            }
            int insertIndex = maskView != null && maskView.getParent() == host
                    ? host.indexOfChild(maskView) : host.getChildCount();
            host.addView(controller.view(), insertIndex, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            state.colorOs = controller;
        }

        if (surfaceView instanceof SurfaceView sv) {
            hideOriginal(sv);
            sv.setVisibility(View.INVISIBLE);
            Video video = video(sv);
            if (video != null) video.texture.setVisibility(View.INVISIBLE);
        }
        if (changeMask != null) changeMask.setVisibility(View.INVISIBLE);
        if (firstFrameMask != null) firstFrameMask.setVisibility(View.INVISIBLE);

        enforceColorOsMask(root, state);
        state.colorOs.setRenderEffect(enabled ? effect : null);

        if (state.lastBean != null) {
            state.colorOs.updateFromWeatherBean(state.lastBean, state.pageIndex);
        } else {
            int code = state.lastBgCode >= 0 ? state.lastBgCode : readCurrentBgCode();
            if (code >= 0) {
                state.colorOs.updateFromMeizuBgCode(code, state.pageIndex);
            } else {
                state.colorOs.updateFromMeizuBgCode(0, state.pageIndex);
            }
        }
        state.colorOs.resume();
    }

    private void enforceColorOsMask(View root, BackgroundState state) {
        View maskView = getFieldView(root, maskField);
        if (maskView == null) return;
        Drawable bg = maskView.getBackground();
        if (!(bg instanceof ColorDrawable cd && cd.getColor() == COLOROS_MASK_COLOR)) {
            if (!state.savedOriginalMask) {
                state.originalMaskBackground = bg;
                state.savedOriginalMask = true;
            }
            maskView.setBackground(new ColorDrawable(COLOROS_MASK_COLOR));
        }
        maskView.setRenderEffect(null);
    }

    private void teardownColorOs(View root, BackgroundState state) {
        if (state.colorOs != null) {
            state.colorOs.release();
            state.colorOs = null;
        }
        View surfaceView = getFieldView(root, surfaceField);
        View maskView = getFieldView(root, maskField);
        View changeMask = getFieldView(root, changeMaskField);
        View firstFrameMask = getFieldView(root, firstFrameMaskField);
        if (surfaceView instanceof SurfaceView sv) {
            sv.setVisibility(View.VISIBLE);
            Video video = video(sv);
            if (video != null) video.texture.setVisibility(View.VISIBLE);
        }
        if (changeMask != null) changeMask.setVisibility(View.VISIBLE);
        if (firstFrameMask != null) firstFrameMask.setVisibility(View.VISIBLE);
        if (maskView != null && state.savedOriginalMask) {
            maskView.setBackground(state.originalMaskBackground);
            state.originalMaskBackground = null;
            state.savedOriginalMask = false;
        }
    }

    private void releaseColorOs(View root) {
        BackgroundState state = backgrounds.get(root);
        if (state != null && state.colorOs != null) {
            state.colorOs.release();
            state.colorOs = null;
        }
    }

    private int readCurrentBgCode() {
        if (currentBgCodeMethod == null) return -1;
        try {
            Object val = currentBgCodeMethod.invoke(null);
            return val instanceof Integer i ? i : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static View getFieldView(View root, Field field) {
        if (field == null) return null;
        try {
            Object val = field.get(root);
            return val instanceof View v ? v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void applyFrames(View view, View root) {
        if (view instanceof SurfaceView original) {
            Video video = video(original);
            if (enabled && video == null && original.getParent() instanceof ViewGroup parent) {
                video = new Video(original);
                synchronized (videos) { videos.put(original, video); }
                // Insert below the existing transition masks, preserving their order.
                ViewGroup.LayoutParams layout = original.getLayoutParams();
                parent.addView(video.texture, parent.indexOfChild(original) + 1,
                        new ViewGroup.LayoutParams(layout.width, layout.height));
                original.addOnLayoutChangeListener(video.layout);
                try {
                    Object rawPlayer = playerField == null ? null : playerField.get(root);
                    MediaPlayer player = null;
                    if (rawPlayer instanceof MediaPlayer mp) {
                        player = mp;
                    } else if (rawPlayer != null) {
                        Field innerPlayer = findField(rawPlayer.getClass(), "a");
                        Object innerVal = innerPlayer == null ? null : innerPlayer.get(rawPlayer);
                        if (innerVal instanceof MediaPlayer mp) player = mp;
                    }
                    if (player != null) {
                        synchronized (players) { players.put(player, video); }
                        video.bind(player);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    report("Cannot redirect weather video", e);
                }
                hideOriginal(original);
            }
            if (video != null) video.texture.setRenderEffect(enabled ? effect : null);
        } else if (view instanceof TextureView) {
            // The video texture was configured above, including when disabling.
        } else if (view instanceof ViewGroup group) {
            for (View child : children(group)) applyFrames(child, root);
        } else {
            view.setRenderEffect(enabled ? effect : null);
        }
    }

    private static ArrayList<View> children(ViewGroup group) {
        ArrayList<View> children = new ArrayList<>();
        for (int i = 0; i < group.getChildCount(); i++) children.add(group.getChildAt(i));
        return children;
    }

    private void hideOriginal(SurfaceView view) {
        SurfaceControl surface = view.getSurfaceControl();
        if (surface == null || !surface.isValid()) return;
        try (SurfaceControl.Transaction transaction = new SurfaceControl.Transaction()) {
            transaction.setVisibility(surface, false).apply();
        } catch (RuntimeException e) { report("Cannot hide redirected weather Surface", e); }
    }

    private void releaseVideo(View view) {
        if (view instanceof SurfaceView original) {
            Video video;
            synchronized (videos) { video = videos.remove(original); }
            if (video != null) video.close();
        } else if (view instanceof ViewGroup group) {
            for (View child : children(group)) releaseVideo(child);
        }
    }

    private static final class BackgroundState {
        ColorOsWeatherBackgroundController colorOs;
        Object lastBean;
        int lastBgCode = -1;
        int pageIndex;
        boolean savedOriginalMask;
        Drawable originalMaskBackground;
    }

    private final class Video implements TextureView.SurfaceTextureListener {
        final SurfaceView original;
        final TextureView texture;
        volatile WeakReference<MediaPlayer> player;
        Surface output;
        final View.OnLayoutChangeListener layout;

        Video(SurfaceView original) {
            this.original = original;
            texture = new TextureView(original.getContext());
            texture.setOpaque(false);
            texture.setAlpha(original.getAlpha());
            texture.setRenderEffect(effect);
            texture.setSurfaceTextureListener(this);
            layout = (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                ViewGroup.LayoutParams params = texture.getLayoutParams();
                int width = right - left, height = bottom - top;
                if (params != null && width > 0 && height > 0
                        && (params.width != width || params.height != height)) {
                    params.width = width;
                    params.height = height;
                    texture.setLayoutParams(params);
                }
            };
        }

        synchronized void bind(MediaPlayer target) {
            MediaPlayer previous = player == null ? null : player.get();
            if (previous != null && previous != target) {
                synchronized (players) { players.remove(previous); }
            }
            player = new WeakReference<>(target);
            // Null until TextureView is available: never display an unfiltered frame.
            target.setSurface(output);
        }

        @Override public synchronized void onSurfaceTextureAvailable(SurfaceTexture source, int width, int height) {
            if (output != null) output.release();
            output = new Surface(source);
            MediaPlayer target = player == null ? null : player.get();
            if (target != null) {
                try { target.setSurface(output); }
                catch (RuntimeException e) { report("Cannot attach weather video texture", e); }
            }
        }
        @Override public void onSurfaceTextureSizeChanged(SurfaceTexture source, int width, int height) {}
        @Override public void onSurfaceTextureUpdated(SurfaceTexture source) {}
        @Override public synchronized boolean onSurfaceTextureDestroyed(SurfaceTexture source) {
            detach();
            return true;
        }
        private void detach() {
            MediaPlayer target = player == null ? null : player.get();
            if (target != null) {
                try { target.setSurface(null); }
                catch (RuntimeException e) { report("Cannot detach weather video texture", e); }
            }
            if (output != null) { output.release(); output = null; }
        }
        synchronized void close() {
            original.removeOnLayoutChangeListener(layout);
            MediaPlayer target = player == null ? null : player.get();
            if (target != null) synchronized (players) { players.remove(target); }
            detach();
            player = null;
            texture.setSurfaceTextureListener(null);
            if (texture.getParent() instanceof ViewGroup parent) parent.removeView(texture);
        }
    }

    private void read(Context context) {
        try (Cursor cursor = context.getContentResolver().query(ModuleSettings.URI, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int darkCol = cursor.getColumnIndex(ModuleSettings.WEATHER_DARK_BACKGROUND);
                enabled = darkCol >= 0 && cursor.getInt(darkCol) != 0;
                int colorOsCol = cursor.getColumnIndex(ModuleSettings.WEATHER_COLOROS_BACKGROUND);
                colorOsEnabled = colorOsCol >= 0 && cursor.getInt(colorOsCol) != 0;
            }
        } catch (RuntimeException e) { report("Cannot read weather background preferences", e); }
    }

    private void report(String message, Throwable error) {
        if (!errorLogged) {
            errorLogged = true;
            log.accept(message, error);
        }
    }
}
