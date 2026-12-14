package dev.rikumi.flymemod;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class CameraFilterStrengthHooks {
    private static final String PREFS_FILE = "flymemod_filter_strength";
    private static final String PREF_REMEMBER = "remember";
    private static final String PREF_STRENGTH = "strength";
    private static final String UNIFORM_STRENGTH = "mzFilterStrength";
    private static final String NONE = "Mznone";
    private static final String NULL_NAME = "null";
    private static final int DEFAULT_ACCENT_YELLOW = 0xFFFCC927;
    private static final int TRACK_BG_COLOR = 0x661C1C1E;
    private static final int TRACK_STROKE_COLOR = 0x33FFFFFF;
    private static final long THUMBNAIL_REFRESH_MIN_INTERVAL_MS = 32L;

    private static final String SHADER_B_3D =
            "#extension GL_OES_EGL_image_external : require\n"
            + "#extension GL_OES_texture_3D : enable\n"
            + "#ifdef USE_NORMAL_TEXTURE\n"
            + "uniform sampler2D tex_sampler;\n"
            + "#else\n"
            + "uniform samplerExternalOES tex_sampler;\n"
            + "#endif\n"
            + "precision mediump float;\n"
            + "uniform mediump sampler3D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform float alphaValue;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  vec4 s = texture2D(tex_sampler, v_texcoord);\n"
            + "  vec3 mzOrig = s.rgb;\n"
            + "  s.r = clamp(s.r, 0.0, 0.996);\n"
            + "  s.g = clamp(s.g, 0.0, 0.996);\n"
            + "  s.b = clamp(s.b, 0.0, 0.996);\n"
            + "  vec4 mzLut = texture3D(lut_tab, vec3(s.b, s.g, s.r));\n"
            + "  gl_FragColor = vec4(mix(mzOrig, mzLut.rgb, " + UNIFORM_STRENGTH + "), alphaValue);\n"
            + "}\n";

    private static final String SHADER_B_2D =
            "#ifdef USE_NORMAL_TEXTURE\n"
            + "uniform sampler2D tex_sampler;\n"
            + "#else\n"
            + "#extension GL_OES_EGL_image_external : require\n"
            + "uniform samplerExternalOES tex_sampler;\n"
            + "#endif\n"
            + "precision mediump float;\n"
            + "uniform sampler2D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform float alphaValue;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  vec4 color = texture2D(tex_sampler, v_texcoord);\n"
            + "  vec3 mzOrig = color.rgb;\n"
            + "  color.r = clamp(color.r, 0.0, 0.996);\n"
            + "  color.g = clamp(color.g, 0.0, 0.996);\n"
            + "  color.b = clamp(color.b, 0.0, 0.996);\n"
            + "  int r_val = int(color.r * 63.0);\n"
            + "  int g_val = int(color.g * 63.0) + 1;\n"
            + "  g_val = g_val < 0 ? 0 : g_val > 62 ? 62 : g_val;\n"
            + "  int offset = r_val * 64 + g_val;\n"
            + "  float u_off = color.b;\n"
            + "  float v_off = float(offset) / 4096.0;\n"
            + "  vec4 mzLut = texture2D(lut_tab, vec2(u_off, v_off));\n"
            + "  gl_FragColor = vec4(mix(mzOrig, mzLut.rgb, " + UNIFORM_STRENGTH + "), alphaValue);\n"
            + "}\n";

    private static final String SHADER_J_3D =
            "#extension GL_OES_EGL_image_external : require\n"
            + "#extension GL_OES_texture_3D : enable\n"
            + "precision mediump float;\n"
            + "uniform sampler2D tex_sampler;\n"
            + "uniform mediump sampler3D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform float alphaValue;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  vec4 s = texture2D(tex_sampler, v_texcoord);\n"
            + "  vec3 mzOrig = s.rgb;\n"
            + "  s.r = clamp(s.r, 0.0, 0.996);\n"
            + "  s.g = clamp(s.g, 0.0, 0.996);\n"
            + "  s.b = clamp(s.b, 0.0, 0.996);\n"
            + "  vec4 mzLut = texture3D(lut_tab, vec3(s.b, s.g, s.r));\n"
            + "  gl_FragColor = vec4(mix(mzOrig, mzLut.rgb, " + UNIFORM_STRENGTH + "), alphaValue);\n"
            + "}\n";

    private static final String SHADER_J_2D =
            "precision mediump float;\n"
            + "uniform sampler2D tex_sampler;\n"
            + "uniform sampler2D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform float alphaValue;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  vec4 color = texture2D(tex_sampler, v_texcoord);\n"
            + "  vec3 mzOrig = color.rgb;\n"
            + "  color.r = clamp(color.r, 0.0, 0.996);\n"
            + "  color.g = clamp(color.g, 0.0, 0.996);\n"
            + "  color.b = clamp(color.b, 0.0, 0.996);\n"
            + "  int r_val = int(color.r * 63.0);\n"
            + "  int g_val = int(color.g * 63.0) + 1;\n"
            + "  g_val = g_val < 0 ? 0 : g_val > 62 ? 62 : g_val;\n"
            + "  int offset = r_val * 64 + g_val;\n"
            + "  float u_off = color.b;\n"
            + "  float v_off = float(offset) / 4096.0;\n"
            + "  vec4 mzLut = texture2D(lut_tab, vec2(u_off, v_off));\n"
            + "  gl_FragColor = vec4(mix(mzOrig, mzLut.rgb, " + UNIFORM_STRENGTH + "), alphaValue);\n"
            + "}\n";

    private static final String SHADER_G_3D =
            "#extension GL_OES_EGL_image_external : require\n"
            + "#extension GL_OES_texture_3D : enable\n"
            + "#ifdef USE_NORMAL_TEXTURE\n"
            + "uniform sampler2D tex_sampler;\n"
            + "#else\n"
            + "uniform samplerExternalOES tex_sampler;\n"
            + "#endif\n"
            + "precision mediump float;\n"
            + "uniform mediump sampler3D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform float alphaValue;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  float y, u, v;\n"
            + "  vec4 s = texture2D(tex_sampler, v_texcoord);\n"
            + "  vec3 mzOrig = s.rgb;\n"
            + "  s.r = clamp(s.r, 0.0, 0.996);\n"
            + "  s.g = clamp(s.g, 0.0, 0.996);\n"
            + "  s.b = clamp(s.b, 0.0, 0.996);\n"
            + "  vec4 temp_rgb = texture3D(lut_tab, vec3(s.b, s.g, s.r));\n"
            + "  temp_rgb.rgb = mix(mzOrig, temp_rgb.rgb, " + UNIFORM_STRENGTH + ");\n"
            + "  temp_rgb.a = alphaValue;\n"
            + "  y = 0.299 * (temp_rgb.r) + 0.587 * (temp_rgb.g) + 0.114 * (temp_rgb.b);\n"
            + "  u = -0.1687 * (temp_rgb.r) - 0.3313 * (temp_rgb.g) + 0.5 * (temp_rgb.b) + 0.5;\n"
            + "  v = 0.5 * (temp_rgb.r) - 0.4187 * (temp_rgb.g) - 0.0813 * (temp_rgb.b) + 0.5;\n"
            + "  gl_FragColor = vec4(y, u, v, 1.0);\n"
            + "}\n";

    private static final String SHADER_G_2D =
            "#ifdef USE_NORMAL_TEXTURE\n"
            + "uniform sampler2D tex_sampler;\n"
            + "#else\n"
            + "#extension GL_OES_EGL_image_external : require\n"
            + "uniform samplerExternalOES tex_sampler;\n"
            + "#endif\n"
            + "precision mediump float;\n"
            + "uniform sampler2D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform float alphaValue;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  float y, u, v;\n"
            + "  vec4 color = texture2D(tex_sampler, v_texcoord);\n"
            + "  vec3 mzOrig = color.rgb;\n"
            + "  color.r = clamp(color.r, 0.0, 0.996);\n"
            + "  color.g = clamp(color.g, 0.0, 0.996);\n"
            + "  color.b = clamp(color.b, 0.0, 0.996);\n"
            + "  int r_val = int(color.r * 63.0);\n"
            + "  int g_val = int(color.g * 63.0) + 1;\n"
            + "  g_val = g_val < 0 ? 0 : g_val > 62 ? 62 : g_val;\n"
            + "  int offset = r_val * 64 + g_val;\n"
            + "  float u_off = color.b;\n"
            + "  float v_off = float(offset) / 4096.0;\n"
            + "  vec4 temp_rgb = texture2D(lut_tab, vec2(u_off, v_off));\n"
            + "  temp_rgb.rgb = mix(mzOrig, temp_rgb.rgb, " + UNIFORM_STRENGTH + ");\n"
            + "  temp_rgb.a = alphaValue;\n"
            + "  y = 0.299 * (temp_rgb.r) + 0.587 * (temp_rgb.g) + 0.114 * (temp_rgb.b);\n"
            + "  u = -0.1687 * (temp_rgb.r) - 0.3313 * (temp_rgb.g) + 0.5 * (temp_rgb.b) + 0.5;\n"
            + "  v = 0.5 * (temp_rgb.r) - 0.4187 * (temp_rgb.g) - 0.0813 * (temp_rgb.b) + 0.5;\n"
            + "  gl_FragColor = vec4(y, u, v, 1.0);\n"
            + "}\n";

    private static final String SHADER_LUT =
            "#extension GL_OES_EGL_image_external : require\n"
            + "#extension GL_OES_texture_3D : enable\n"
            + "#ifdef USE_NORMAL_TEXTURE\n"
            + "uniform sampler2D tex_sampler;\n"
            + "#else\n"
            + "uniform samplerExternalOES tex_sampler;\n"
            + "#endif\n"
            + "precision mediump float;\n"
            + "uniform mediump sampler3D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform float alphaValue;\n"
            + "uniform bool b_IsCube;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  float r, g, b;\n"
            + "  vec4 color = texture2D(tex_sampler, v_texcoord);\n"
            + "  vec3 mzOrig = color.rgb;\n"
            + "  r = clamp(color.r, 0.0, 0.996);\n"
            + "  g = clamp(color.g, 0.0, 0.996);\n"
            + "  b = clamp(color.b, 0.0, 0.996);\n"
            + "  vec4 mzLut = texture3D(lut_tab, vec3(r, g, b));\n"
            + "  gl_FragColor = vec4(mix(mzOrig, mzLut.rgb, " + UNIFORM_STRENGTH + "), alphaValue);\n"
            + "}\n";

    private static final String SHADER_K =
            "#extension GL_OES_EGL_image_external : require\n"
            + "#extension GL_OES_texture_3D : enable\n"
            + "precision mediump float;\n"
            + "uniform sampler2D tex_sampler;\n"
            + "uniform mediump sampler3D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform float alphaValue;\n"
            + "uniform bool b_IsCube;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  float r, g, b;\n"
            + "  vec4 color = texture2D(tex_sampler, v_texcoord);\n"
            + "  vec3 mzOrig = color.rgb;\n"
            + "  r = clamp(color.r, 0.0, 0.996);\n"
            + "  g = clamp(color.g, 0.0, 0.996);\n"
            + "  b = clamp(color.b, 0.0, 0.996);\n"
            + "  vec4 temprgb = texture3D(lut_tab, vec3(r, g, b));\n"
            + "  temprgb.r = clamp(temprgb.r, 0.0, 1.0);\n"
            + "  temprgb.g = clamp(temprgb.g, 0.0, 1.0);\n"
            + "  temprgb.b = clamp(temprgb.b, 0.0, 1.0);\n"
            + "  gl_FragColor = vec4(mix(mzOrig, temprgb.rgb, " + UNIFORM_STRENGTH + "), temprgb.a);\n"
            + "}\n";

    private static final String SHADER_H =
            "#extension GL_OES_EGL_image_external : require\n"
            + "#extension GL_OES_texture_3D : enable\n"
            + "#ifdef USE_NORMAL_TEXTURE\n"
            + "uniform sampler2D tex_sampler;\n"
            + "#else\n"
            + "uniform samplerExternalOES tex_sampler;\n"
            + "#endif\n"
            + "precision mediump float;\n"
            + "uniform mediump sampler3D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  float r, g, b, y, u, v;\n"
            + "  vec4 color = texture2D(tex_sampler, v_texcoord);\n"
            + "  vec3 mzOrig = color.rgb;\n"
            + "  r = clamp(color.r, 0.0, 0.996);\n"
            + "  g = clamp(color.g, 0.0, 0.996);\n"
            + "  b = clamp(color.b, 0.0, 0.996);\n"
            + "  vec4 temp_rgb = texture3D(lut_tab, vec3(r, g, b));\n"
            + "  temp_rgb.r = clamp(temp_rgb.r, 0.0, 1.0);\n"
            + "  temp_rgb.g = clamp(temp_rgb.g, 0.0, 1.0);\n"
            + "  temp_rgb.b = clamp(temp_rgb.b, 0.0, 1.0);\n"
            + "  temp_rgb.rgb = mix(mzOrig, temp_rgb.rgb, " + UNIFORM_STRENGTH + ");\n"
            + "  y = 0.299 * (temp_rgb.r) + 0.587 * (temp_rgb.g) + 0.114 * (temp_rgb.b);\n"
            + "  u = -0.1687 * (temp_rgb.r) - 0.3313 * (temp_rgb.g) + 0.5 * (temp_rgb.b) + 0.5;\n"
            + "  v = 0.5 * (temp_rgb.r) - 0.4187 * (temp_rgb.g) - 0.0813 * (temp_rgb.b) + 0.5;\n"
            + "  gl_FragColor = vec4(y, u, v, 1.0);\n"
            + "}\n";

    private static final String SHADER_EFFECT_PROGRAM =
            "#extension GL_OES_EGL_image_external : require\n"
            + "#extension GL_OES_texture_3D : enable\n"
            + "precision mediump float;\n"
            + "uniform sampler2D textureY;\n"
            + "uniform sampler2D textureUV;\n"
            + "uniform mediump sampler3D lut_tab;\n"
            + "varying vec2 v_texcoord;\n"
            + "uniform bool boolIsCube;\n"
            + "uniform float " + UNIFORM_STRENGTH + ";\n"
            + "void main() {\n"
            + "  float r, g, b, y, u, v;\n"
            + "  float y2, u2, v2;\n"
            + "  y = texture2D(textureY, v_texcoord).r;\n"
            + "  u = texture2D(textureUV, v_texcoord).a - 0.5;\n"
            + "  v = texture2D(textureUV, v_texcoord).r - 0.5;\n"
            + "  if (" + UNIFORM_STRENGTH + " <= 0.001) {\n"
            + "    gl_FragColor = vec4(y, u + 0.5, v + 0.5, 1.0);\n"
            + "    return;\n"
            + "  }\n"
            + "  r = y + 1.402 * v;\n"
            + "  g = y - 0.34414 * u - 0.71414 * v;\n"
            + "  b = y + 1.772 * u;\n"
            + "  r = clamp(r, 0.0, 1.0);\n"
            + "  g = clamp(g, 0.0, 1.0);\n"
            + "  b = clamp(b, 0.0, 1.0);\n"
            + "  vec4 temprgb = boolIsCube\n"
            + "    ? texture3D(lut_tab, vec3(r, g, b))\n"
            + "    : texture3D(lut_tab, vec3(b, g, r));\n"
            + "  vec3 mixedRgb = mix(vec3(r, g, b), temprgb.rgb, " + UNIFORM_STRENGTH + ");\n"
            + "  y2 = 0.299 * mixedRgb.r + 0.587 * mixedRgb.g + 0.114 * mixedRgb.b;\n"
            + "  u2 = -0.1687 * mixedRgb.r - 0.3313 * mixedRgb.g + 0.5 * mixedRgb.b + 0.5;\n"
            + "  v2 = 0.5 * mixedRgb.r - 0.4187 * mixedRgb.g - 0.0813 * mixedRgb.b + 0.5;\n"
            + "  gl_FragColor = vec4(y2, u2, v2, 1.0);\n"
            + "}\n";

    private final SharedPreferences settings;
    private final BiConsumer<String, Throwable> log;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Object, Integer> capturedStrengths = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<ViewGroup, BarController> controllers = new WeakHashMap<>();
    private final ThreadLocal<Integer> effectRenderStrength = new ThreadLocal<>();
    private final ThreadLocal<Integer> xmpStrength = new ThreadLocal<>();

    private volatile boolean enabled;
    private volatile boolean remember = true;
    private volatile int strength = ModuleSettings.CAMERA_FILTER_STRENGTH_DEFAULT;
    private volatile boolean localLoaded;
    private volatile SharedPreferences localPrefs;
    private long lastThumbnailRefreshMs;
    private boolean thumbnailRefreshPending;

    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> {
        if (key == null || ModuleSettings.CAMERA_FILTER_STRENGTH_ENABLED.equals(key)) {
            refreshSettings();
        }
    };

    CameraFilterStrengthHooks(SharedPreferences settings, BiConsumer<String, Throwable> log) {
        this.settings = settings;
        this.log = log;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        readSettings();
        try {
            settings.registerOnSharedPreferenceChangeListener(listener);
        } catch (RuntimeException error) {
            log.accept("Cannot observe camera filter strength settings", error);
        }
        installLifecycleHooks(loader, installer);
        installPreviewRenderHooks(loader, installer, deoptimize);
        installThumbnailHooks(loader, installer, deoptimize);
        installCaptureAndXmpHooks(loader, installer, deoptimize);
        installFilterSelectionHooks(loader, installer, deoptimize);
        installFilterUiHooks(loader, installer);
        log.accept("Camera filter strength hooks registered (enabled=" + enabled + ")", null);
    }

    private void readSettings() {
        try {
            enabled = settings.getBoolean(ModuleSettings.CAMERA_FILTER_STRENGTH_ENABLED, false);
        } catch (RuntimeException error) {
            log.accept("Cannot read camera filter strength setting", error);
        }
    }

    private void refreshSettings() {
        boolean prev = enabled;
        readSettings();
        if (prev == enabled) return;
        log.accept("Camera filter strength toggled: enabled=" + enabled, null);
        main.post(() -> {
            for (BarController controller : controllers.values()) {
                controller.onFeatureEnabledChanged(enabled);
            }
            refreshThumbnailsNow();
        });
    }

    private void ensureLocalLoaded(Context context) {
        if (localLoaded || context == null) return;
        synchronized (this) {
            if (localLoaded) return;
            try {
                SharedPreferences sp = context.getApplicationContext()
                        .getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
                localPrefs = sp;
                boolean savedRemember = sp.getBoolean(PREF_REMEMBER, true);
                remember = savedRemember;
                if (savedRemember) {
                    strength = ModuleSettings.cameraFilterStrength(
                            sp.getInt(PREF_STRENGTH, ModuleSettings.CAMERA_FILTER_STRENGTH_DEFAULT));
                } else {
                    strength = ModuleSettings.CAMERA_FILTER_STRENGTH_DEFAULT;
                }
                localLoaded = true;
                log.accept("Camera filter strength state loaded: remember=" + remember + ", strength=" + strength + "%", null);
            } catch (RuntimeException error) {
                log.accept("Cannot load local camera filter strength", error);
            }
        }
    }

    private void persistState() {
        SharedPreferences sp = localPrefs;
        if (sp == null) return;
        SharedPreferences.Editor editor = sp.edit().putBoolean(PREF_REMEMBER, remember);
        if (remember) {
            editor.putInt(PREF_STRENGTH, strength);
        }
        editor.apply();
    }

    private int effectiveStrength() {
        return enabled ? strength : 100;
    }

    private float effectiveStrengthFloat() {
        return effectiveStrength() / 100.0f;
    }

    private void setStrengthFromUser(int value, boolean commit) {
        int clamped = ModuleSettings.cameraFilterStrength(value);
        boolean changed = strength != clamped;
        strength = clamped;
        if (commit && remember) {
            persistState();
        }
        if (changed) {
            syncAllControllers();
            scheduleThumbnailRefresh(commit);
        } else if (commit) {
            scheduleThumbnailRefresh(true);
        }
    }

    private void setRememberFromUser(boolean nextRemember) {
        if (remember == nextRemember) return;
        remember = nextRemember;
        persistState();
        syncAllControllers();
    }

    private void resetStrengthToDefault() {
        int def = ModuleSettings.CAMERA_FILTER_STRENGTH_DEFAULT;
        if (strength == def) return;
        strength = def;
        main.post(() -> {
            syncAllControllers();
            refreshThumbnailsNow();
        });
    }

    private void syncAllControllers() {
        for (BarController controller : controllers.values()) {
            controller.syncState(strength, remember);
        }
    }

    private void scheduleThumbnailRefresh(boolean immediate) {
        long now = SystemClock.uptimeMillis();
        long elapsed = now - lastThumbnailRefreshMs;
        if (immediate || elapsed >= THUMBNAIL_REFRESH_MIN_INTERVAL_MS) {
            thumbnailRefreshPending = false;
            lastThumbnailRefreshMs = now;
            refreshThumbnailsNow();
            return;
        }
        if (thumbnailRefreshPending) return;
        thumbnailRefreshPending = true;
        main.postDelayed(() -> {
            thumbnailRefreshPending = false;
            lastThumbnailRefreshMs = SystemClock.uptimeMillis();
            refreshThumbnailsNow();
        }, THUMBNAIL_REFRESH_MIN_INTERVAL_MS - elapsed);
    }

    private void refreshThumbnailsNow() {
        for (BarController controller : controllers.values()) {
            controller.refreshVisibleFilterThumbnails();
        }
    }

    private void installLifecycleHooks(ClassLoader loader, SignalHooks.Installer installer) {
        try {
            installer.hook("com.meizu.media.camera.app.CameraApp", "onCreate", chain -> {
                Object result = chain.proceed();
                Object app = chain.getThisObject();
                if (app instanceof Context ctx) ensureLocalLoaded(ctx);
                return result;
            });
        } catch (RuntimeException | LinkageError error) {
            log.accept("Cannot hook CameraApp.onCreate for filter strength", error);
        }
    }

    private void installFilterSelectionHooks(ClassLoader loader, SignalHooks.Installer installer,
            Consumer<Method> deoptimize) {
        try {
            Class<?> manager = loader.loadClass("com.meizu.media.camera.filter.h");
            Field contextField = manager.getField("a");
            Field currentField = manager.getField("b");

            for (String method : new String[]{"F", "J"}) {
                manager.getDeclaredMethod(method, int.class);
                installer.hook(manager.getName(), method, chain -> {
                    Object target = chain.getThisObject();
                    try {
                        Object ctx = contextField.get(target);
                        if (ctx instanceof Context c) ensureLocalLoaded(c);
                    } catch (ReflectiveOperationException ignored) {
                    }
                    String before = null;
                    try {
                        before = (String) currentField.get(target);
                    } catch (ReflectiveOperationException ignored) {
                    }
                    Object result = chain.proceed();
                    if (!enabled) return result;
                    try {
                        String after = (String) currentField.get(target);
                        if (after != null && !after.equals(before)
                                && !NONE.equals(after) && !NULL_NAME.equals(after)
                                && !remember) {
                            resetStrengthToDefault();
                        }
                    } catch (ReflectiveOperationException ignored) {
                    }
                    return result;
                }, int.class);
            }
            for (String method : new String[]{"q", "r"}) {
                deoptimizeSafely(deoptimize, manager, method, int.class);
            }
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera filter selection hooks", error);
        }
    }

    private void installFilterUiHooks(ClassLoader loader, SignalHooks.Installer installer) {
        hookFilterUiClass(loader, installer, "com.meizu.media.camera.ui.MzFilterUI", false);
        hookFilterUiClass(loader, installer, "com.meizu.media.camera.ui.MzLutFilterUI", true);
    }

    private void hookFilterUiClass(ClassLoader loader, SignalHooks.Installer installer,
            String className, boolean isLut) {
        try {
            Class<?> uiClass = loader.loadClass(className);
            Field controlField = uiClass.getDeclaredField("mFilterControl");
            controlField.setAccessible(true);
            Method dataUpdateMethod = uiClass.getDeclaredMethod("onFilterDataUpdate");

            installer.hook(className, "showFilterMenu", chain -> {
                Object result = chain.proceed();
                Object ui = chain.getThisObject();
                boolean isSwitch = (Boolean) chain.getArgs().get(0);
                onFilterUiChanged(ui, controlField, dataUpdateMethod, isLut, true, true, isSwitch);
                return result;
            }, boolean.class);

            installer.hook(className, "hideFilterMenu", chain -> {
                Object result = chain.proceed();
                Object ui = chain.getThisObject();
                boolean needAnim = (Boolean) chain.getArgs().get(0);
                boolean isSwitch = (Boolean) chain.getArgs().get(2);
                onFilterUiChanged(ui, controlField, dataUpdateMethod, isLut, false, needAnim, isSwitch);
                return result;
            }, boolean.class, boolean.class, boolean.class);

            installer.hook(className, "handleCountDownStatus", chain -> {
                Object result = chain.proceed();
                Object ui = chain.getThisObject();
                boolean countDown = (Boolean) chain.getArgs().get(0);
                try {
                    View control = (View) controlField.get(ui);
                    BarController controller = findController(control);
                    if (controller != null) controller.setCountDown(countDown);
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log.accept("Cannot sync filter strength bar countdown", error);
                }
                return result;
            }, boolean.class);

            installer.hook(className, "onDestroy", chain -> {
                Object ui = chain.getThisObject();
                try {
                    View control = (View) controlField.get(ui);
                    BarController controller = findController(control);
                    if (controller != null) controller.detachUi(ui, isLut);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
                return chain.proceed();
            });
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera filter UI hooks for " + className, error);
        }
    }

    private BarController findController(View control) {
        if (control == null) return null;
        ViewParent parent = control.getParent();
        if (!(parent instanceof ViewGroup group)) return null;
        return controllers.get(group);
    }

    private BarController obtainController(View control) {
        if (control == null) return null;
        ViewParent parent = control.getParent();
        if (!(parent instanceof ViewGroup group)) return null;
        ensureLocalLoaded(group.getContext());
        BarController controller = controllers.get(group);
        if (controller == null) {
            controller = new BarController(group);
            controllers.put(group, controller);
        }
        return controller;
    }

    private void onFilterUiChanged(Object ui, Field controlField, Method dataUpdateMethod,
            boolean isLut, boolean show, boolean needAnim, boolean isSwitch) {
        try {
            View control = (View) controlField.get(ui);
            BarController controller = show ? obtainController(control) : findController(control);
            if (controller == null) return;
            controller.bindUi(ui, control, dataUpdateMethod, isLut);
            controller.setShowing(isLut, show, needAnim, isSwitch);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot update filter strength bar visibility", error);
        }
    }

    private void installPreviewRenderHooks(ClassLoader loader, SignalHooks.Installer installer,
            Consumer<Method> deoptimize) {
        try {
            Class<?> renderA = loader.loadClass("com.meizu.camera.effectlib.effects.renders.a");
            Class<?> renderB = loader.loadClass("com.meizu.camera.effectlib.effects.renders.b");
            Class<?> renderG = loader.loadClass("com.meizu.camera.effectlib.effects.renders.g");
            Class<?> renderJ = loader.loadClass("com.meizu.camera.effectlib.effects.renders.j");
            Class<?> renderLut = loader.loadClass("com.meizu.camera.effectlib.effects.renders.LutRender");
            Class<?> renderH = loader.loadClass("com.meizu.camera.effectlib.effects.renders.h");
            Class<?> renderK = loader.loadClass("com.meizu.camera.effectlib.effects.renders.k");
            Class<?> renderD = loader.loadClass("com.meizu.camera.effectlib.effects.renders.d");
            Class<?> renderL = loader.loadClass("com.meizu.camera.effectlib.effects.renders.l");
            Class<?> baseProgram = loader.loadClass("com.meizu.camera.effectlib.effects.program.BaseRenderProgram");

            Field shaderProgramField = renderA.getDeclaredField("mShaderProgram");
            shaderProgramField.setAccessible(true);
            Field contextField = renderA.getDeclaredField("mContext");
            contextField.setAccessible(true);
            Method setHostFloat = baseProgram.getDeclaredMethod("setHostFloatValue", String.class, float.class);

            installer.hook(renderB.getName(), "b", chain -> SHADER_B_3D);
            installer.hook(renderB.getName(), "getFragmentShader", chain -> SHADER_B_2D);
            installer.hook(renderJ.getName(), "b", chain -> SHADER_J_3D);
            installer.hook(renderJ.getName(), "getFragmentShader", chain -> SHADER_J_2D);
            installer.hook(renderG.getName(), "b", chain -> SHADER_G_3D);
            installer.hook(renderG.getName(), "getFragmentShader", chain -> SHADER_G_2D);
            installer.hook(renderLut.getName(), "getFragmentShader", chain -> SHADER_LUT);
            installer.hook(renderK.getName(), "getFragmentShader", chain -> SHADER_K);
            installer.hook(renderH.getName(), "getFragmentShader", chain -> SHADER_H);

            installer.hook(renderD.getName(), "getFragmentShader", chain ->
                    patchAssetFilterShader((String) chain.proceed(), "centralColor"));
            installer.hook(renderL.getName(), "getFragmentShader", chain ->
                    patchAssetFilterShader((String) chain.proceed(), "deltaColor"));

            installer.hook(renderA.getName(), "updateParameters", chain -> {
                Object result = chain.proceed();
                Object target = chain.getThisObject();
                if (renderB.isInstance(target) || renderLut.isInstance(target)
                        || renderD.isInstance(target) || renderL.isInstance(target)) {
                    try {
                        if (!localLoaded) {
                            Object ctx = contextField.get(target);
                            if (ctx instanceof Context c) ensureLocalLoaded(c);
                        }
                        Object program = shaderProgramField.get(target);
                        if (program != null) {
                            setHostFloat.invoke(program, UNIFORM_STRENGTH, effectiveStrengthFloat());
                        }
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        log.accept("Cannot upload preview filter strength", error);
                    }
                }
                return result;
            });

            deoptimizeSafely(deoptimize, baseProgram, "drawTexture",
                    int.class, int.class, int.class, int.class, int.class, int.class, float[].class, float[].class);
            deoptimizeSafely(deoptimize, renderA, "setupGraphics", boolean.class);
            deoptimizeSafely(deoptimize, renderA, "getCommonFragmentShader", boolean.class);
            deoptimizeSafely(deoptimize, renderB, "setupGraphics", boolean.class);
            deoptimizeSafely(deoptimize, renderB, "a", boolean.class);
            deoptimizeSafely(deoptimize, renderLut, "setupGraphics", boolean.class);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera preview filter strength hooks", error);
        }
    }

    private static String patchAssetFilterShader(String shader, String origVar) {
        if (shader == null || shader.contains(UNIFORM_STRENGTH)) return shader;
        String patched = shader;
        if (patched.contains("uniform bool boolIsCube;")) {
            patched = patched.replace("uniform bool boolIsCube;",
                    "uniform bool boolIsCube;\nuniform float " + UNIFORM_STRENGTH + ";");
        } else if (patched.contains("void main()")) {
            patched = patched.replace("void main()",
                    "uniform float " + UNIFORM_STRENGTH + ";\nvoid main()");
        } else {
            return shader;
        }
        String replacement = "gl_FragColor = vec4(mix(clamp(" + origVar
                + ".rgb, 0.0, 1.0), clamp(temprgb.rgb, 0.0, 1.0), " + UNIFORM_STRENGTH + "), " + origVar + ".a);";
        if (patched.contains("gl_FragColor = temprgb;")) {
            return patched.replace("gl_FragColor = temprgb;", replacement);
        }
        return shader;
    }

    private void installThumbnailHooks(ClassLoader loader, SignalHooks.Installer installer,
            Consumer<Method> deoptimize) {
        try {
            Class<?> filterToolkit = loader.loadClass("com.meizu.media.toolkit.FilterToolkit");
            Class<?> toolkit = loader.loadClass("com.meizu.media.toolkit.Toolkit");
            Class<?> rgba3d = loader.loadClass("com.meizu.media.toolkit.Rgba3dArray");
            Class<?> range2d = loader.loadClass("com.meizu.media.toolkit.Range2d");

            Field rgbaBytesField = filterToolkit.getDeclaredField("mRgbaBytes");
            rgbaBytesField.setAccessible(true);
            Field filterRgbaBytesField = filterToolkit.getDeclaredField("mFilterRgbaBytes");
            filterRgbaBytesField.setAccessible(true);

            installer.hook(toolkit.getName(), "lut3d", chain -> {
                int s = effectiveStrength();
                if (s >= 100) return chain.proceed();
                byte[] outputArray = (byte[]) chain.getArgs().get(1);
                int width = (Integer) chain.getArgs().get(2);
                int height = (Integer) chain.getArgs().get(3);
                byte[] filterOut = (byte[]) filterRgbaBytesField.get(null);
                byte[] origRgba = (byte[]) rgbaBytesField.get(null);
                int len = width * height * 4;
                if (outputArray == null || outputArray != filterOut || origRgba == null
                        || origRgba.length < len || outputArray.length < len) {
                    return chain.proceed();
                }
                if (s <= 0) {
                    System.arraycopy(origRgba, 0, outputArray, 0, len);
                    return null;
                }
                Object result = chain.proceed();
                int inv = 100 - s;
                for (int i = 0; i < len; i += 4) {
                    outputArray[i] = (byte) (((origRgba[i] & 0xFF) * inv + (outputArray[i] & 0xFF) * s + 50) / 100);
                    outputArray[i + 1] = (byte) (((origRgba[i + 1] & 0xFF) * inv + (outputArray[i + 1] & 0xFF) * s + 50) / 100);
                    outputArray[i + 2] = (byte) (((origRgba[i + 2] & 0xFF) * inv + (outputArray[i + 2] & 0xFF) * s + 50) / 100);
                    outputArray[i + 3] = origRgba[i + 3];
                }
                return result;
            }, byte[].class, byte[].class, int.class, int.class, rgba3d, range2d);

            deoptimizeSafely(deoptimize, filterToolkit, "doFilter", String.class, boolean.class, boolean.class);
            deoptimizeSafely(deoptimize, toolkit, "lut3d$default",
                    toolkit, byte[].class, byte[].class, int.class, int.class, rgba3d, range2d, int.class, Object.class);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera filter thumbnail strength hooks", error);
        }
    }

    private void installCaptureAndXmpHooks(ClassLoader loader, SignalHooks.Installer installer,
            Consumer<Method> deoptimize) {
        try {
            Class<?> baseParamData = loader.loadClass("com.meizu.camera.effectlib.utils.BaseParamData");
            installer.hook(baseParamData.getName(), "setFilterEffect", chain -> {
                Object result = chain.proceed();
                capturedStrengths.put(chain.getThisObject(), effectiveStrength());
                return result;
            }, String.class);

            Class<?> effectProgram = loader.loadClass("com.meizu.camera.effectlib.effects.program.EffectRenderProgram");
            Class<?> baseProgram = loader.loadClass("com.meizu.camera.effectlib.effects.program.BaseRenderProgram");
            Method getProgram = baseProgram.getDeclaredMethod("getProgram");

            installer.hook(effectProgram.getName(), "getFragmentShader", chain -> SHADER_EFFECT_PROGRAM, Context.class);
            installer.hook(effectProgram.getName(), "draw", chain -> {
                try {
                    int program = (Integer) getProgram.invoke(chain.getThisObject());
                    if (program != 0) {
                        int loc = GLES20.glGetUniformLocation(program, UNIFORM_STRENGTH);
                        if (loc >= 0) {
                            Integer snapshot = effectRenderStrength.get();
                            int s = snapshot != null ? snapshot : effectiveStrength();
                            GLES20.glUniform1f(loc, s / 100.0f);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log.accept("Cannot upload capture filter strength", error);
                }
                return chain.proceed();
            }, float[].class, float[].class);

            Class<?> cameraEffectRender = loader.loadClass(
                    "com.meizu.camera.effectlib.effects.filters.EffectRenderEngine$CameraEffectRender");
            installer.hook(cameraEffectRender.getName(), "drawFrame", chain -> {
                Object paramData = chain.getArgs().get(1);
                Integer snapshot = paramData != null ? capturedStrengths.get(paramData) : null;
                effectRenderStrength.set(snapshot != null ? snapshot : effectiveStrength());
                try {
                    return chain.proceed();
                } finally {
                    effectRenderStrength.remove();
                }
            }, byte[].class, baseParamData);

            deoptimizeSafely(deoptimize, baseProgram, "initProgram", boolean.class, Context.class);
            deoptimizeSafely(deoptimize, effectProgram, "doEffect",
                    int.class, int.class, int.class, int.class, int.class, float[].class, float[].class, boolean.class);
            deoptimizeSafely(deoptimize, loader.loadClass(
                    "com.meizu.camera.effectlib.effects.filters.EffectRenderEngine$CameraEffectRender$init$1"),
                    "handleMessage", android.os.Message.class);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera capture filter strength hooks", error);
        }

        try {
            Class<?> reEditHelper = loader.loadClass("com.meizu.media.camera.reedit.ReEditXmpHelper");
            Class<?> reEditFilterInfo = loader.loadClass("com.meizu.media.camera.reedit.ReEditXmpHelper$ReEditFilterInfo");
            Class<?> paramDataClass = loader.loadClass("com.meizu.media.camera.data.ParamData");
            Method setLevel = reEditFilterInfo.getDeclaredMethod("setLevel", int.class);

            installer.hook(reEditHelper.getName(), "fillBaseXmpMeta", chain -> {
                Object paramData = chain.getArgs().get(0);
                Integer snapshot = paramData != null ? capturedStrengths.get(paramData) : null;
                xmpStrength.set(snapshot != null ? snapshot : effectiveStrength());
                try {
                    return chain.proceed();
                } finally {
                    xmpStrength.remove();
                }
            }, paramDataClass);

            installer.hook(reEditFilterInfo.getName(), "setUri", chain -> {
                Object result = chain.proceed();
                try {
                    Integer snapshot = xmpStrength.get();
                    int s = snapshot != null ? snapshot : effectiveStrength();
                    setLevel.invoke(chain.getThisObject(), s);
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log.accept("Cannot write filter strength to ReEdit XMP", error);
                }
                return result;
            }, String.class);

            deoptimizeSafely(deoptimize, reEditHelper, "fillBaseXmpMeta", paramDataClass);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera ReEdit XMP filter strength hooks", error);
        }
    }

    private void deoptimizeSafely(Consumer<Method> deoptimize, Class<?> clazz, String name, Class<?>... params) {
        try {
            deoptimize.accept(clazz.getDeclaredMethod(name, params));
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private static int resolveCameraAccentYellow(Context context) {
        try {
            int id = context.getResources().getIdentifier(
                    "mz_settting_item_select_color", "color", context.getPackageName());
            if (id != 0) return context.getColor(id);
        } catch (RuntimeException ignored) {
        }
        return DEFAULT_ACCENT_YELLOW;
    }

    private static int dp(Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    private final class BarController {
        private final ViewGroup parent;
        private final LinearLayout bar;
        private final FluixCameraSliderView slider;
        private final TextView valueLabel;
        private final FluixCameraSwitchView rememberSwitch;
        private final View.OnLayoutChangeListener anchorListener =
                (v, l, t, r, b, ol, ot, or, ob) -> updatePosition();

        private Object classicUi;
        private Object lutUi;
        private View classicControl;
        private View lutControl;
        private Method classicUpdate;
        private Method lutUpdate;
        private boolean classicShowing;
        private boolean lutShowing;
        private boolean countDown;
        private boolean barVisible;
        private AnimatorSet animSet;
        private Runnable pendingHide;

        BarController(ViewGroup parent) {
            this.parent = parent;
            Context context = parent.getContext();
            int accent = resolveCameraAccentYellow(context);

            bar = new LinearLayout(context);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setVisibility(View.GONE);
            bar.setClipChildren(false);
            bar.setClipToPadding(false);
            bar.setElevation(dp(context, 4));
            bar.setClickable(true);

            valueLabel = new TextView(context);
            valueLabel.setTextColor(0xF2FFFFFF);
            valueLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            valueLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            valueLabel.setFontFeatureSettings("tnum");
            valueLabel.setShadowLayer(dp(context, 1.5f), 0f, dp(context, 0.75f), 0x99000000);
            valueLabel.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            valueLabel.setSingleLine(true);

            slider = new FluixCameraSliderView(context, accent,
                    ModuleSettings.CAMERA_FILTER_STRENGTH_DEFAULT,
                    (val, commit) -> {
                        valueLabel.setText(val + "%");
                        setStrengthFromUser(val, commit);
                    });
            LinearLayout.LayoutParams sliderLp = new LinearLayout.LayoutParams(
                    0, dp(context, 36), 1f);
            bar.addView(slider, sliderLp);

            LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(
                    dp(context, 36), ViewGroup.LayoutParams.WRAP_CONTENT);
            valueLp.setMarginStart(dp(context, 6));
            bar.addView(valueLabel, valueLp);

            LinearLayout rememberGroup = new LinearLayout(context);
            rememberGroup.setOrientation(LinearLayout.HORIZONTAL);
            rememberGroup.setGravity(Gravity.CENTER_VERTICAL);
            rememberGroup.setClickable(true);
            rememberGroup.setFocusable(false);
            LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 36));
            groupLp.setMarginStart(dp(context, 12));

            rememberSwitch = new FluixCameraSwitchView(context, accent);
            rememberGroup.addView(rememberSwitch, new LinearLayout.LayoutParams(
                    dp(context, 36), dp(context, 22)));

            TextView rememberText = new TextView(context);
            rememberText.setText("记忆");
            rememberText.setTextColor(Color.WHITE);
            rememberText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            rememberText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            rememberText.setShadowLayer(dp(context, 2f), 0f, dp(context, 1f), 0x99000000);
            rememberText.setSingleLine(true);
            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            textLp.setMarginStart(dp(context, 6));
            rememberGroup.addView(rememberText, textLp);

            rememberGroup.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                setRememberFromUser(!remember);
            });
            bar.addView(rememberGroup, groupLp);

            FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 36), Gravity.BOTTOM);
            int hMargin = dp(context, 20);
            barLp.leftMargin = hMargin;
            barLp.rightMargin = hMargin;
            barLp.bottomMargin = dp(context, 218);
            parent.addView(bar, barLp);

            syncState(strength, remember);
        }

        void bindUi(Object ui, View control, Method updateMethod, boolean isLut) {
            if (isLut) {
                if (lutControl != control) {
                    if (lutControl != null) lutControl.removeOnLayoutChangeListener(anchorListener);
                    lutControl = control;
                    if (lutControl != null) lutControl.addOnLayoutChangeListener(anchorListener);
                }
                lutUi = ui;
                lutUpdate = updateMethod;
            } else {
                if (classicControl != control) {
                    if (classicControl != null) classicControl.removeOnLayoutChangeListener(anchorListener);
                    classicControl = control;
                    if (classicControl != null) classicControl.addOnLayoutChangeListener(anchorListener);
                }
                classicUi = ui;
                classicUpdate = updateMethod;
            }
        }

        void detachUi(Object ui, boolean isLut) {
            if (isLut && lutUi == ui) {
                if (lutControl != null) lutControl.removeOnLayoutChangeListener(anchorListener);
                lutUi = null;
                lutControl = null;
                lutShowing = false;
            } else if (!isLut && classicUi == ui) {
                if (classicControl != null) classicControl.removeOnLayoutChangeListener(anchorListener);
                classicUi = null;
                classicControl = null;
                classicShowing = false;
            }
            if (lutUi == null && classicUi == null) {
                cancelAnimations();
                bar.setVisibility(View.GONE);
                barVisible = false;
            }
        }

        void syncState(int value, boolean rememberChecked) {
            slider.setValue(value);
            valueLabel.setText(value + "%");
            rememberSwitch.setChecked(rememberChecked, barVisible && bar.getVisibility() == View.VISIBLE);
        }

        void onFeatureEnabledChanged(boolean isEnabled) {
            if (!isEnabled) {
                cancelAnimations();
                bar.setVisibility(View.GONE);
                barVisible = false;
            } else if ((classicShowing || lutShowing) && !countDown) {
                syncState(strength, remember);
                updatePosition();
                animateBar(true, true);
            }
        }

        void setShowing(boolean isLut, boolean show, boolean needAnim, boolean isSwitch) {
            if (isLut) lutShowing = show;
            else classicShowing = show;

            if (pendingHide != null) {
                bar.removeCallbacks(pendingHide);
                pendingHide = null;
            }

            boolean shouldShow = enabled && (classicShowing || lutShowing) && !countDown;
            if (shouldShow) {
                syncState(strength, remember);
                updatePosition();
                bar.bringToFront();
                if (!barVisible) {
                    animateBar(true, needAnim && !isSwitch);
                } else {
                    bar.setVisibility(View.VISIBLE);
                    bar.setAlpha(1f);
                    bar.setTranslationY(0f);
                }
                return;
            }

            if (isSwitch && barVisible) {
                pendingHide = () -> {
                    pendingHide = null;
                    if (!(enabled && (classicShowing || lutShowing) && !countDown)) {
                        animateBar(false, needAnim);
                    }
                };
                bar.post(pendingHide);
                return;
            }

            animateBar(false, needAnim);
        }

        void setCountDown(boolean isCountDown) {
            countDown = isCountDown;
            if (!enabled || !(classicShowing || lutShowing)) return;
            if (countDown) {
                cancelAnimations();
                bar.setVisibility(View.INVISIBLE);
            } else {
                updatePosition();
                bar.setVisibility(View.VISIBLE);
                bar.setAlpha(1f);
                bar.setTranslationY(0f);
            }
        }

        void refreshVisibleFilterThumbnails() {
            if (!enabled) return;
            try {
                if (lutShowing && lutUi != null && lutUpdate != null) {
                    lutUpdate.invoke(lutUi);
                } else if (classicShowing && classicUi != null && classicUpdate != null) {
                    classicUpdate.invoke(classicUi);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }

        private View activeAnchor() {
            if (lutShowing && lutControl != null) return lutControl;
            if (classicShowing && classicControl != null) return classicControl;
            return classicControl != null ? classicControl : lutControl;
        }

        private void updatePosition() {
            View anchor = activeAnchor();
            if (anchor == null) return;
            ViewGroup.LayoutParams rawLp = bar.getLayoutParams();
            if (!(rawLp instanceof FrameLayout.LayoutParams barLp)) return;

            int gap = dp(bar.getContext(), 12);
            int targetBottomMargin;
            int parentHeight = parent.getHeight();
            int anchorTop = anchor.getTop();
            if (parentHeight > 0 && anchorTop > 0) {
                targetBottomMargin = Math.max(dp(bar.getContext(), 120), parentHeight - anchorTop + gap);
            } else {
                int anchorBottom = 0;
                if (anchor.getLayoutParams() instanceof ViewGroup.MarginLayoutParams anchorLp) {
                    anchorBottom = anchorLp.bottomMargin;
                }
                int anchorHeight = anchor.getHeight() > 0 ? anchor.getHeight() : dp(bar.getContext(), 81);
                targetBottomMargin = anchorBottom + anchorHeight + gap;
            }
            if (barLp.bottomMargin != targetBottomMargin) {
                barLp.bottomMargin = targetBottomMargin;
                bar.setLayoutParams(barLp);
            }
        }

        private void cancelAnimations() {
            if (animSet != null) {
                animSet.cancel();
                animSet = null;
            }
            bar.clearAnimation();
        }

        private void animateBar(boolean show, boolean needAnim) {
            cancelAnimations();
            barVisible = show;
            if (!needAnim) {
                bar.setTranslationY(0f);
                bar.setAlpha(show ? 1f : 0f);
                bar.setVisibility(show ? View.VISIBLE : View.GONE);
                return;
            }
            AnimatorSet set = new AnimatorSet();
            ObjectAnimator alpha = ObjectAnimator.ofFloat(bar, View.ALPHA, show ? 0f : bar.getAlpha(), show ? 1f : 0f);
            alpha.setDuration(show ? 300L : 200L);
            alpha.setStartDelay(show ? 150L : 0L);
            alpha.setInterpolator(new PathInterpolator(0.33f, 0f, 0.67f, 1f));

            ObjectAnimator ty = ObjectAnimator.ofFloat(bar, View.TRANSLATION_Y, show ? 30f : 0f, show ? 0f : 30f);
            ty.setDuration(300L);
            ty.setStartDelay(show ? 150L : 0L);
            ty.setInterpolator(new PathInterpolator(0.25f, 0f, 0.25f, 1f));

            set.playTogether(alpha, ty);
            set.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationStart(Animator animation) {
                    if (show) {
                        bar.setAlpha(0.01f);
                        bar.setVisibility(View.VISIBLE);
                    }
                }

                @Override public void onAnimationEnd(Animator animation) {
                    if (show) {
                        bar.setAlpha(1f);
                        bar.setTranslationY(0f);
                        bar.setVisibility(View.VISIBLE);
                    } else {
                        bar.setVisibility(View.GONE);
                        bar.setTranslationY(0f);
                    }
                }
            });
            animSet = set;
            set.start();
        }
    }

    private interface SliderChangeListener {
        void onChanged(int value, boolean commit);
    }

    private static final class FluixCameraSliderView extends View {
        private final int accentColor;
        private final int referenceValue;
        private final SliderChangeListener listener;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float trackH;
        private final float thumbR;
        private final float keyPointR;
        private int value = ModuleSettings.CAMERA_FILTER_STRENGTH_DEFAULT;
        private int lastHapticValue = -1;

        FluixCameraSliderView(Context context, int accentColor, int referenceValue,
                SliderChangeListener listener) {
            super(context);
            this.accentColor = accentColor;
            this.referenceValue = referenceValue;
            this.listener = listener;
            float density = context.getResources().getDisplayMetrics().density;
            trackH = 20f * density;
            thumbR = 7f * density; // FLUIX_SLIDER_THUMB_R (10dp) - FLUIX_SLIDER_GAP (3dp)
            keyPointR = 2.75f * density;

            trackPaint.setColor(TRACK_BG_COLOR);
            trackPaint.setStyle(Paint.Style.FILL);
            strokePaint.setColor(TRACK_STROKE_COLOR);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(0.75f * density);
            activePaint.setColor(accentColor);
            activePaint.setStyle(Paint.Style.FILL);
            dotPaint.setStyle(Paint.Style.FILL);
            thumbPaint.setColor(Color.WHITE);
            thumbPaint.setStyle(Paint.Style.FILL);
        }

        void setValue(int next) {
            int clamped = ModuleSettings.cameraFilterStrength(next);
            if (value != clamped) {
                value = clamped;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= trackH || h <= 0f) return;

            float cy = h / 2f;
            float barR = trackH / 2f;
            float usable = w - trackH;
            float fraction = value / 100f;
            float cx = barR + usable * fraction;

            rect.set(0f, cy - barR, w, cy + barR);
            canvas.drawRoundRect(rect, barR, barR, trackPaint);
            float halfStroke = strokePaint.getStrokeWidth() / 2f;
            rect.set(halfStroke, cy - barR + halfStroke, w - halfStroke, cy + barR - halfStroke);
            canvas.drawRoundRect(rect, barR - halfStroke, barR - halfStroke, strokePaint);

            rect.set(0f, cy - barR, cx + barR, cy + barR);
            canvas.drawRoundRect(rect, barR, barR, activePaint);

            float refX = barR + usable * (referenceValue / 100f);
            dotPaint.setColor(refX <= cx + barR ? 0xE6FFFFFF : 0x59FFFFFF);
            canvas.drawCircle(refX, cy, keyPointR, dotPaint);

            canvas.drawCircle(cx, cy, thumbR, thumbPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float w = getWidth();
            if (w <= trackH) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    ViewParent parent = getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                    lastHapticValue = value;
                    updateFromX(event.getX(), false);
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    updateFromX(event.getX(), false);
                    return true;
                }
                case MotionEvent.ACTION_UP -> {
                    updateFromX(event.getX(), true);
                    return true;
                }
                case MotionEvent.ACTION_CANCEL -> {
                    listener.onChanged(value, true);
                    return true;
                }
                default -> {
                    return super.onTouchEvent(event);
                }
            }
        }

        private void updateFromX(float x, boolean commit) {
            float barR = trackH / 2f;
            float usable = Math.max(1f, getWidth() - trackH);
            float ratio = Math.max(0f, Math.min(1f, (x - barR) / usable));
            int next = ModuleSettings.cameraFilterStrength(Math.round(ratio * 100f));
            if (next != value) {
                value = next;
                invalidate();
                if ((next == 0 || next == referenceValue || next == 100) && lastHapticValue != next) {
                    lastHapticValue = next;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                listener.onChanged(next, commit);
            } else if (commit) {
                listener.onChanged(value, true);
            }
        }
    }

    private static final class FluixCameraSwitchView extends View {
        private final int accentColor;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final ArgbEvaluator colorEvaluator = new ArgbEvaluator();
        private final float cornerRadius;
        private final float thumbR;
        private boolean checked = true;
        private float progress = 1f;
        private ValueAnimator animator;

        FluixCameraSwitchView(Context context, int accentColor) {
            super(context);
            this.accentColor = accentColor;
            float density = context.getResources().getDisplayMetrics().density;
            cornerRadius = 12f * density;
            thumbR = 8f * density;

            trackPaint.setStyle(Paint.Style.FILL);
            strokePaint.setColor(TRACK_STROKE_COLOR);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(0.75f * density);
            thumbPaint.setColor(Color.WHITE);
            thumbPaint.setStyle(Paint.Style.FILL);
        }

        void setChecked(boolean next, boolean animate) {
            if (checked == next && (animator == null || !animator.isRunning())) {
                progress = next ? 1f : 0f;
                invalidate();
                return;
            }
            checked = next;
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            float target = next ? 1f : 0f;
            if (!animate) {
                progress = target;
                invalidate();
                return;
            }
            animator = ValueAnimator.ofFloat(progress, target);
            animator.setDuration(180L);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(a -> {
                progress = (Float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;

            int trackColor = (Integer) colorEvaluator.evaluate(progress, TRACK_BG_COLOR, accentColor);
            trackPaint.setColor(trackColor);
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, trackPaint);

            if (progress < 0.99f) {
                strokePaint.setAlpha(Math.round(0x33 * (1f - progress)));
                float hs = strokePaint.getStrokeWidth() / 2f;
                rect.set(hs, hs, w - hs, h - hs);
                canvas.drawRoundRect(rect, cornerRadius - hs, cornerRadius - hs, strokePaint);
            }

            float pad = (h - 2f * thumbR) / 2f;
            float offX = pad + thumbR;
            float onX = w - pad - thumbR;
            float cx = offX + (onX - offX) * progress;
            canvas.drawCircle(cx, h / 2f, thumbR, thumbPaint);
        }
    }
}
