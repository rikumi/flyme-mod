package dev.rikumi.flymemod;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.MeteringRectangle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.SurfaceView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Optimizes tap-to-meter exposure in Flyme Camera:
 * keeps HAL AE anchored to full-frame average metering (preserving tap-to-focus AF regions),
 * samples only the active viewfinder crop of CameraPreviewRenderView via PixelCopy,
 * stays aligned with global metering for normal tones, and applies gentle EV compensation
 * only when the tapped region is distinctly very bright or very dark relative to the scene.
 */
final class CameraSpotMeteringHooks {
    private static final int SAMPLE_MAX_EDGE = 120;
    private static final float LOCAL_RADIUS_FRACTION = 0.08f;
    private static final float LOCAL_SIGMA_RATIO = 0.55f;
    private static final float BORDER_MARGIN_FRACTION = 0.03f;
    private static final double MIN_LINEAR_LUMA = 0.008;

    // Conservative thresholds: stay at 0 EV (global metering) unless the tapped spot is
    // distinctly very bright or very dark in both absolute sRGB brightness and relative EV delta.
    private static final float DARK_SPOT_MAX_PERCEPTUAL = 0.30f;   // sRGB <= ~76/255
    private static final float BRIGHT_SPOT_MIN_PERCEPTUAL = 0.70f; // sRGB >= ~179/255
    private static final float BRIGHTEN_DEADZONE_EV = 1.10f;
    private static final float DARKEN_DEADZONE_EV = 0.90f;
    private static final float BRIGHTEN_GAIN = 0.45f;
    private static final float DARKEN_GAIN = 0.55f;
    private static final float MAX_BRIGHTEN_EV = 1.50f;
    private static final float MAX_DARKEN_EV = -1.80f;

    private static final float CLIP_HIGH_RATIO_THRESHOLD = 0.40f;
    private static final float CLIP_LOW_RATIO_THRESHOLD = 0.40f;
    private static final float CLIP_COMPENSATION_FACTOR = 0.50f;
    private static final long PREV_EV_CARRY_WINDOW_MS = 400L;

    private static final double[] SRGB_TO_LINEAR = buildSrgbLut();

    private final SharedPreferences settings;
    private final BiConsumer<String, Throwable> log;

    private final AtomicInteger tapGeneration = new AtomicInteger(0);
    private final AtomicInteger pendingInternalEvCount = new AtomicInteger(0);
    private volatile int expectedInternalEvIndex;
    private final ThreadLocal<Boolean> insideTapUp = new ThreadLocal<>();

    private HandlerThread workerThread;
    private Handler workerHandler;

    private Method currentModeMethod;
    private Method cameraControllerGetInstance;
    private Method cameraControllerGetMaxEv;
    private Method cameraControllerGetMinEv;
    private Method cameraControllerGetEvStep;
    private Method cameraControllerSetParam;

    private MeteringRectangle[] defaultAeRegions;

    private Field fomInitializedField;
    private Field fomFocusStateField;
    private Field fomPreviewWidthField;
    private Field fomPreviewHeightField;
    private Field fomOffsetYField;
    private Field fomListenerField;
    private Method listenerGetUiMethod;
    private Method uiFocusInGestureAreaMethod;
    private Method uiIsInLockAreaMethod;
    private Method uiGetRenderViewMethod;

    private volatile int activeSpotEvIndex;
    private volatile float activeSpotEvStops;
    private volatile float lastClearedEvStops;
    private volatile long lastClearedEvTimeMs;
    private volatile int userSliderEvIndex;
    private volatile boolean activeSpotMetering;
    private volatile boolean aeOverrideLogged;

    CameraSpotMeteringHooks(SharedPreferences settings, BiConsumer<String, Throwable> log) {
        this.settings = settings;
        this.log = log;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        try {
            installInternal(loader, installer, deoptimize);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera spot metering optimization hooks", error);
        }
    }

    private boolean isEnabled() {
        try {
            return settings.getBoolean(ModuleSettings.CAMERA_SPOT_METERING_OPTIMIZATION, false);
        } catch (RuntimeException error) {
            return false;
        }
    }

    private void installInternal(ClassLoader loader, SignalHooks.Installer installer,
                                 Consumer<Method> deoptimize) throws ReflectiveOperationException {
        try {
            Class<?> modeTypeHelper = loader.loadClass("com.meizu.media.camera.mode.CameraModeType");
            currentModeMethod = modeTypeHelper.getDeclaredMethod("d");
            currentModeMethod.setAccessible(true);
        } catch (ReflectiveOperationException error) {
            log.accept("SpotMetering: cannot resolve CameraModeType.d()", error);
        }

        Class<?> controllerBase = loader.loadClass("com.meizu.media.camera.camcontroller.CameraController");
        cameraControllerGetInstance = controllerBase.getDeclaredMethod("z");
        cameraControllerGetMaxEv = controllerBase.getDeclaredMethod("C");
        cameraControllerGetMinEv = controllerBase.getDeclaredMethod("G");
        cameraControllerGetEvStep = controllerBase.getDeclaredMethod("s");
        cameraControllerSetParam = controllerBase.getDeclaredMethod("v1", String.class, String.class, boolean[].class);

        Class<?> controllerImpl = loader.loadClass("com.meizu.media.camera.camcontroller.i0");
        Field defaultAeField = controllerImpl.getDeclaredField("E2");
        defaultAeField.setAccessible(true);
        defaultAeRegions = (MeteringRectangle[]) defaultAeField.get(null);

        Class<?> fomClass = loader.loadClass("com.meizu.media.camera.FocusOverlayManager");
        fomInitializedField = fomClass.getDeclaredField("mInitialized");
        fomInitializedField.setAccessible(true);
        fomFocusStateField = fomClass.getDeclaredField("focusState");
        fomFocusStateField.setAccessible(true);
        fomPreviewWidthField = fomClass.getDeclaredField("mPreviewWidth");
        fomPreviewWidthField.setAccessible(true);
        fomPreviewHeightField = fomClass.getDeclaredField("mPreviewHeight");
        fomPreviewHeightField.setAccessible(true);
        fomOffsetYField = fomClass.getDeclaredField("mOffsetY");
        fomOffsetYField.setAccessible(true);
        fomListenerField = fomClass.getDeclaredField("mListener");
        fomListenerField.setAccessible(true);

        Class<?> listenerClass = loader.loadClass("com.meizu.media.camera.FocusOverlayManager$Listener");
        listenerGetUiMethod = listenerClass.getMethod("getUI");

        Class<?> uiClass = loader.loadClass("com.meizu.media.camera.ui.MzCamUI");
        uiFocusInGestureAreaMethod = uiClass.getMethod("focusInGestureArea", int.class, int.class);
        uiIsInLockAreaMethod = uiClass.getMethod("isInLockArea", int.class, int.class);
        uiGetRenderViewMethod = uiClass.getMethod("getCameraPreviewRenderView");

        // 1. Keep HAL AE regions on full-frame default average metering (do not touch AF regions).
        Method applyAeRegions = controllerImpl.getDeclaredMethod("Y7", CaptureRequest.Builder.class);
        installer.hook(controllerImpl.getName(), "Y7", chain -> {
            if (isEnabled() && isModeEligible() && defaultAeRegions != null) {
                CaptureRequest.Builder builder = (CaptureRequest.Builder) chain.getArg(0);
                if (builder != null) {
                    try {
                        builder.set(CaptureRequest.CONTROL_AE_REGIONS, defaultAeRegions);
                        if (!aeOverrideLogged) {
                            aeOverrideLogged = true;
                            log.accept("SpotMetering: HAL AE_REGIONS anchored to full-frame average", null);
                        }
                        return null;
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            return chain.proceed();
        }, CaptureRequest.Builder.class);
        deoptimize.accept(applyAeRegions);
        try {
            deoptimize.accept(controllerImpl.getDeclaredMethod("mb", int.class));
        } catch (ReflectiveOperationException ignored) {
        }

        // Fallback guard in CaptureRequest.Builder.build() against any inlined Y7 call sites.
        installer.hook(CaptureRequest.Builder.class.getName(), "build", chain -> {
            if (isEnabled() && isModeEligible() && defaultAeRegions != null) {
                CaptureRequest.Builder builder = (CaptureRequest.Builder) chain.getThisObject();
                if (builder != null) {
                    try {
                        Integer aeMode = builder.get(CaptureRequest.CONTROL_AE_MODE);
                        if (aeMode == null || aeMode != CaptureRequest.CONTROL_AE_MODE_OFF) {
                            MeteringRectangle[] regions = builder.get(CaptureRequest.CONTROL_AE_REGIONS);
                            if (hasNonDefaultMeteringRegion(regions)) {
                                builder.set(CaptureRequest.CONTROL_AE_REGIONS, defaultAeRegions);
                            }
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            return chain.proceed();
        });

        // 2. Combine user slider exposure compensation with our spot-metering baseline EV.
        Method applyParam = controllerImpl.getDeclaredMethod("Ca", String.class, String.class, boolean.class);
        installer.hook(controllerImpl.getName(), "Ca", chain -> {
            String key = (String) chain.getArg(0);
            String val = (String) chain.getArg(1);
            if ("exposure-compensation".equals(key) && val != null && isEnabled() && isModeEligible()) {
                try {
                    int parsedIndex = Math.round(Float.parseFloat(val));
                    if (consumeInternalEvDispatch(parsedIndex)) {
                        return chain.proceed();
                    }
                    userSliderEvIndex = parsedIndex;
                    if (activeSpotMetering && activeSpotEvIndex != 0) {
                        int combined = clampToControllerRange(chain.getThisObject(), activeSpotEvIndex + parsedIndex);
                        return chain.proceed(new Object[]{key, Integer.toString(combined), chain.getArg(2)});
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            return chain.proceed();
        }, String.class, String.class, boolean.class);
        deoptimize.accept(applyParam);
        try {
            deoptimize.accept(controllerImpl.getDeclaredMethod("v1", String.class, String.class, boolean[].class));
        } catch (ReflectiveOperationException ignored) {
        }

        // 3. Capture tap coordinates and sample viewfinder brightness before new focus/exposure settles.
        Method onSingleTapUp = fomClass.getDeclaredMethod("onSingleTapUp", int.class, int.class);
        installer.hook(fomClass.getName(), "onSingleTapUp", chain -> {
            Object fom = chain.getThisObject();
            int x = (Integer) chain.getArg(0);
            int y = (Integer) chain.getArg(1);
            boolean triggerSpot = isEnabled() && isModeEligible() && shouldSampleOnTap(fom, x, y, true);
            if (triggerSpot) {
                insideTapUp.set(Boolean.TRUE);
                scheduleSpotMeteringSample(fom, x, y);
            }
            try {
                return chain.proceed();
            } finally {
                if (triggerSpot) {
                    insideTapUp.remove();
                }
            }
        }, int.class, int.class);
        deoptimize.accept(onSingleTapUp);

        Method onMeterTapUp = fomClass.getDeclaredMethod("onMeterTapUp", int.class, int.class);
        installer.hook(fomClass.getName(), "onMeterTapUp", chain -> {
            Object fom = chain.getThisObject();
            int x = (Integer) chain.getArg(0);
            int y = (Integer) chain.getArg(1);
            if (isEnabled() && isModeEligible() && shouldSampleOnTap(fom, x, y, false)) {
                scheduleSpotMeteringSample(fom, x, y);
            }
            return chain.proceed();
        }, int.class, int.class);
        deoptimize.accept(onMeterTapUp);

        // 4. Reset spot metering compensation whenever focus/exposure returns to default automatic mode.
        hookReset(fomClass, "resetTouchFocus", installer, deoptimize);
        hookReset(fomClass, "cancelAutoFocus", installer, deoptimize);
        hookReset(fomClass, "clearFocus", installer, deoptimize);
        try {
            Method autoCenter = fomClass.getDeclaredMethod("autoCenterFocus", boolean.class);
            installer.hook(fomClass.getName(), "autoCenterFocus", chain -> {
                clearSpotMetering(true);
                return chain.proceed();
            }, boolean.class);
            deoptimize.accept(autoCenter);
        } catch (ReflectiveOperationException ignored) {
        }

        try {
            Class<?> moduleClass = loader.loadClass("com.meizu.media.camera.MzCamModule");
            Method resetEv = moduleClass.getDeclaredMethod("resetExposureCompensation", boolean.class);
            installer.hook(moduleClass.getName(), "resetExposureCompensation", chain -> {
                if (!Boolean.TRUE.equals(insideTapUp.get())) {
                    clearSpotMetering(false);
                }
                return chain.proceed();
            }, boolean.class);
            deoptimize.accept(resetEv);
        } catch (ReflectiveOperationException ignored) {
        }

        log.accept("Camera spot metering optimization hooks registered", null);
    }

    private void hookReset(Class<?> fomClass, String methodName, SignalHooks.Installer installer,
                           Consumer<Method> deoptimize) {
        try {
            Method method = fomClass.getDeclaredMethod(methodName);
            installer.hook(fomClass.getName(), methodName, chain -> {
                if (!Boolean.TRUE.equals(insideTapUp.get())) {
                    clearSpotMetering(true);
                }
                return chain.proceed();
            });
            deoptimize.accept(method);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private boolean isModeEligible() {
        String mode = currentModeName();
        if (mode == null) return true;
        return !"MANUAL".equals(mode) && !"STREAMER_SHUTTER".equals(mode);
    }

    private String currentModeName() {
        Method method = currentModeMethod;
        if (method == null) return null;
        try {
            Object mode = method.invoke(null);
            if (mode instanceof Enum<?>) {
                return ((Enum<?>) mode).name();
            }
            return mode != null ? mode.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean hasNonDefaultMeteringRegion(MeteringRectangle[] regions) {
        if (regions == null || regions.length == 0) return false;
        for (MeteringRectangle rect : regions) {
            if (rect != null && rect.getMeteringWeight() > 0 && rect.getWidth() > 0 && rect.getHeight() > 0) {
                return true;
            }
        }
        return false;
    }

    private boolean shouldSampleOnTap(Object fom, int x, int y, boolean checkGestureAndLock) {
        if (fom == null) return false;
        try {
            if (!fomInitializedField.getBoolean(fom)) return false;
            if (fomFocusStateField.getInt(fom) == 2) return false;
            if (checkGestureAndLock) {
                Object listener = fomListenerField.get(fom);
                if (listener == null) return false;
                Object ui = listenerGetUiMethod.invoke(listener);
                if (ui == null) return false;
                if (!Boolean.TRUE.equals(uiFocusInGestureAreaMethod.invoke(ui, x, y))) return false;
                if (Boolean.TRUE.equals(uiIsInLockAreaMethod.invoke(ui, x, y))) return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void scheduleSpotMeteringSample(Object fom, int tapX, int tapY) {
        try {
            Object listener = fomListenerField.get(fom);
            if (listener == null) return;
            Object ui = listenerGetUiMethod.invoke(listener);
            if (ui == null) return;
            Object rvObj = uiGetRenderViewMethod.invoke(ui);
            if (!(rvObj instanceof SurfaceView)) return;
            SurfaceView surfaceView = (SurfaceView) rvObj;

            int viewW = surfaceView.getWidth();
            int viewH = surfaceView.getHeight();
            if (viewW <= 0 || viewH <= 0) return;
            if (surfaceView.getHolder() == null || !surfaceView.getHolder().getSurface().isValid()) return;

            int[] loc = new int[2];
            surfaceView.getLocationInWindow(loc);

            int previewW = fomPreviewWidthField.getInt(fom);
            int previewH = fomPreviewHeightField.getInt(fom);
            int offsetY = fomOffsetYField.getInt(fom);

            // Compute exact active viewfinder sub-rect inside SurfaceView so black letterbox bars
            // above/below the preview (e.g. 4:3 or 1:1 on a full-screen SurfaceView) are excluded.
            final Rect srcRect;
            final float normX;
            final float normY;
            if (previewW > 0 && previewH > 0) {
                int cropLeft = Math.max(0, Math.min(viewW - 1, -loc[0]));
                int cropTop = Math.max(0, Math.min(viewH - 1, offsetY - loc[1]));
                int cropRight = Math.max(cropLeft + 1, Math.min(viewW, cropLeft + previewW));
                int cropBottom = Math.max(cropTop + 1, Math.min(viewH, cropTop + previewH));
                srcRect = new Rect(cropLeft, cropTop, cropRight, cropBottom);
                int relX = tapX - loc[0] - cropLeft;
                int relY = tapY - loc[1] - cropTop;
                normX = clamp01(relX / (float) srcRect.width());
                normY = clamp01(relY / (float) srcRect.height());
            } else {
                srcRect = new Rect(0, 0, viewW, viewH);
                normX = clamp01((tapX - loc[0]) / (float) viewW);
                normY = clamp01((tapY - loc[1]) / (float) viewH);
            }

            int srcW = srcRect.width();
            int srcH = srcRect.height();
            int sampleW;
            int sampleH;
            if (srcW >= srcH) {
                sampleW = SAMPLE_MAX_EDGE;
                sampleH = Math.max(24, Math.round(SAMPLE_MAX_EDGE * (srcH / (float) srcW)));
            } else {
                sampleH = SAMPLE_MAX_EDGE;
                sampleW = Math.max(24, Math.round(SAMPLE_MAX_EDGE * (srcW / (float) srcH)));
            }

            final int gen = tapGeneration.incrementAndGet();
            final float prevAppliedEv;
            if (activeSpotMetering) {
                prevAppliedEv = activeSpotEvStops;
            } else if (SystemClock.uptimeMillis() - lastClearedEvTimeMs <= PREV_EV_CARRY_WINDOW_MS) {
                prevAppliedEv = lastClearedEvStops;
            } else {
                prevAppliedEv = 0f;
            }
            userSliderEvIndex = 0;

            final String geomInfo = String.format(java.util.Locale.US,
                    "view=%dx%d@(%d,%d) prev=%dx%d+%d src=[%d,%d-%d,%d]",
                    viewW, viewH, loc[0], loc[1], previewW, previewH, offsetY,
                    srcRect.left, srcRect.top, srcRect.right, srcRect.bottom);

            Bitmap bitmap = Bitmap.createBitmap(sampleW, sampleH, Bitmap.Config.ARGB_8888);
            Handler handler = ensureWorkerHandler();
            PixelCopy.request(surfaceView, srcRect, bitmap, copyResult -> {
                try {
                    if (copyResult != PixelCopy.SUCCESS || gen != tapGeneration.get() || !isEnabled()) {
                        return;
                    }
                    MeteringResult result = computeSpotMeteringDelta(bitmap, normX, normY, prevAppliedEv);
                    applySpotEvResult(gen, tapX, tapY, normX, normY, geomInfo, result);
                } catch (Throwable error) {
                    log.accept("SpotMetering: sample computation failed", error);
                } finally {
                    bitmap.recycle();
                }
            }, handler);
        } catch (Throwable error) {
            log.accept("SpotMetering: cannot schedule PixelCopy sample", error);
        }
    }

    private synchronized Handler ensureWorkerHandler() {
        if (workerHandler == null) {
            workerThread = new HandlerThread("FlymeMod-SpotMetering");
            workerThread.start();
            workerHandler = new Handler(workerThread.getLooper());
        }
        return workerHandler;
    }

    private void applySpotEvResult(int gen, int tapX, int tapY, float normX, float normY,
                                   String geomInfo, MeteringResult result) {
        if (gen != tapGeneration.get() || !isEnabled() || !isModeEligible()) return;
        try {
            Object controller = cameraControllerGetInstance.invoke(null);
            if (controller == null) return;
            float step = (Float) cameraControllerGetEvStep.invoke(controller);
            int minIdx = (Integer) cameraControllerGetMinEv.invoke(controller);
            int maxIdx = (Integer) cameraControllerGetMaxEv.invoke(controller);
            if (step <= 0.001f || maxIdx <= minIdx) return;

            int spotIdx = Math.round(result.targetEvStops / step);
            spotIdx = Math.max(minIdx, Math.min(maxIdx, spotIdx));

            if (gen != tapGeneration.get()) return;
            activeSpotEvIndex = spotIdx;
            activeSpotEvStops = spotIdx * step;
            activeSpotMetering = true;

            int totalIdx = Math.max(minIdx, Math.min(maxIdx, spotIdx + userSliderEvIndex));
            dispatchEvIndex(controller, totalIdx);

            log.accept(String.format(java.util.Locale.US,
                    "SpotMetering tap=(%d,%d) norm=(%.2f,%.2f) %s localV=%.2f localL=%.3f globalL=%.3f rawEv=%.2f -> ev=%.2f idx=%d",
                    tapX, tapY, normX, normY, geomInfo, result.localPerceptual,
                    result.localLuma, result.globalLuma, result.rawDeltaEv, result.targetEvStops, spotIdx), null);
        } catch (Throwable error) {
            log.accept("SpotMetering: cannot apply EV index", error);
        }
    }

    private void clearSpotMetering(boolean resetHalIfActive) {
        tapGeneration.incrementAndGet();
        boolean wasActive = activeSpotMetering && activeSpotEvIndex != 0;
        if (wasActive) {
            lastClearedEvStops = activeSpotEvStops;
            lastClearedEvTimeMs = SystemClock.uptimeMillis();
        }
        activeSpotMetering = false;
        activeSpotEvIndex = 0;
        activeSpotEvStops = 0f;
        userSliderEvIndex = 0;
        if (resetHalIfActive && wasActive && isEnabled() && isModeEligible()) {
            try {
                Object controller = cameraControllerGetInstance.invoke(null);
                if (controller != null) {
                    dispatchEvIndex(controller, 0);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean consumeInternalEvDispatch(int evIndex) {
        while (true) {
            int pending = pendingInternalEvCount.get();
            if (pending <= 0) {
                return false;
            }
            if (evIndex != expectedInternalEvIndex) {
                return false;
            }
            if (pendingInternalEvCount.compareAndSet(pending, pending - 1)) {
                return true;
            }
        }
    }

    private void dispatchEvIndex(Object controller, int evIndex) {
        expectedInternalEvIndex = evIndex;
        pendingInternalEvCount.incrementAndGet();
        try {
            cameraControllerSetParam.invoke(controller, "exposure-compensation",
                    Integer.toString(evIndex), new boolean[]{true});
        } catch (Throwable error) {
            pendingInternalEvCount.updateAndGet(v -> Math.max(0, v - 1));
            log.accept("SpotMetering: failed to dispatch exposure-compensation=" + evIndex, error);
        }
    }

    private int clampToControllerRange(Object controller, int value) {
        try {
            int minIdx = (Integer) cameraControllerGetMinEv.invoke(controller);
            int maxIdx = (Integer) cameraControllerGetMaxEv.invoke(controller);
            if (maxIdx > minIdx) {
                return Math.max(minIdx, Math.min(maxIdx, value));
            }
        } catch (Throwable ignored) {
        }
        return value;
    }

    static MeteringResult computeSpotMeteringDelta(Bitmap bitmap, float normX, float normY, float prevAppliedEv) {
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        int[] pixels = new int[w * h];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);

        int marginX = Math.max(1, Math.round(w * BORDER_MARGIN_FRACTION));
        int marginY = Math.max(1, Math.round(h * BORDER_MARGIN_FRACTION));
        int xStart = Math.min(marginX, w / 4);
        int xEnd = Math.max(xStart + 1, w - marginX);
        int yStart = Math.min(marginY, h / 4);
        int yEnd = Math.max(yStart + 1, h - marginY);

        // Trim any residual solid-black letterbox rows from top/bottom (e.g. 1:1 square mask).
        while (yStart < yEnd - 4 && isRowNearlyBlack(pixels, w, yStart, xStart, xEnd)) {
            yStart++;
        }
        while (yEnd > yStart + 4 && isRowNearlyBlack(pixels, w, yEnd - 1, xStart, xEnd)) {
            yEnd--;
        }

        // Compute trimmed linear luminance mean for the global scene (10%..90% percentiles)
        // so dark shadows or tiny specular highlights never skew the scene average.
        int maxCount = (yEnd - yStart) * (xEnd - xStart);
        float[] globalLumas = new float[maxCount];
        int globalCount = 0;
        for (int py = yStart; py < yEnd; py++) {
            int row = py * w;
            for (int px = xStart; px < xEnd; px++) {
                globalLumas[globalCount++] = (float) Math.max(linearLuma(pixels[row + px]), MIN_LINEAR_LUMA);
            }
        }
        double globalLuma = 0.18;
        if (globalCount > 0) {
            Arrays.sort(globalLumas, 0, globalCount);
            int lo = globalCount / 10;
            int hi = Math.max(lo + 1, globalCount - globalCount / 10);
            double sum = 0.0;
            for (int i = lo; i < hi; i++) {
                sum += globalLumas[i];
            }
            globalLuma = Math.max(MIN_LINEAR_LUMA, sum / (hi - lo));
        }

        float cx = clamp01(normX) * (w - 1);
        float cy = clamp01(normY) * (h - 1);
        float radius = Math.max(4f, Math.min(w, h) * LOCAL_RADIUS_FRACTION);
        float sigma = Math.max(2f, radius * LOCAL_SIGMA_RATIO);
        double invTwoSigmaSq = 1.0 / (2.0 * sigma * sigma);
        float radiusSq = radius * radius;

        int lx0 = Math.max(0, (int) Math.floor(cx - radius));
        int lx1 = Math.min(w - 1, (int) Math.ceil(cx + radius));
        int ly0 = Math.max(0, (int) Math.floor(cy - radius));
        int ly1 = Math.min(h - 1, (int) Math.ceil(cy + radius));

        double localLinearSum = 0.0;
        double localPerceptualSum = 0.0;
        double localWeightSum = 0.0;
        int localPixelCount = 0;
        int clippedHighCount = 0;
        int clippedLowCount = 0;

        for (int py = ly0; py <= ly1; py++) {
            float dy = py - cy;
            float dy2 = dy * dy;
            int row = py * w;
            for (int px = lx0; px <= lx1; px++) {
                float dx = px - cx;
                float d2 = dx * dx + dy2;
                if (d2 > radiusSq) continue;

                int argb = pixels[row + px];
                int r = (argb >> 16) & 0xFF;
                int g = (argb >> 8) & 0xFF;
                int b = argb & 0xFF;
                int maxC = Math.max(r, Math.max(g, b));
                if (maxC >= 248) clippedHighCount++;
                if (maxC <= 8) clippedLowCount++;
                localPixelCount++;

                double weight = Math.exp(-d2 * invTwoSigmaSq);
                double luma = Math.max(linearLuma(argb), MIN_LINEAR_LUMA);
                double perceptual = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0;
                localLinearSum += weight * luma;
                localPerceptualSum += weight * perceptual;
                localWeightSum += weight;
            }
        }

        double localLuma = localWeightSum > 0.0 ? Math.max(MIN_LINEAR_LUMA, localLinearSum / localWeightSum) : globalLuma;
        float localPerceptual = localWeightSum > 0.0 ? (float) (localPerceptualSum / localWeightSum) : 0.5f;

        double invLn2 = 1.0 / Math.log(2.0);
        float rawDeltaEv = (float) (Math.log(globalLuma / localLuma) * invLn2);

        if (localPixelCount > 0) {
            float highRatio = clippedHighCount / (float) localPixelCount;
            float lowRatio = clippedLowCount / (float) localPixelCount;
            if (highRatio >= CLIP_HIGH_RATIO_THRESHOLD && prevAppliedEv > 0.25f) {
                rawDeltaEv -= prevAppliedEv * CLIP_COMPENSATION_FACTOR;
            } else if (lowRatio >= CLIP_LOW_RATIO_THRESHOLD && prevAppliedEv < -0.25f) {
                rawDeltaEv -= prevAppliedEv * CLIP_COMPENSATION_FACTOR;
            }
        }

        // Only adjust exposure when the tapped region is genuinely very dark or very bright,
        // otherwise stay at 0 EV (consistent with full-frame global metering).
        float targetEv = 0f;
        if (rawDeltaEv > BRIGHTEN_DEADZONE_EV && localPerceptual <= DARK_SPOT_MAX_PERCEPTUAL) {
            float excess = rawDeltaEv - BRIGHTEN_DEADZONE_EV;
            // Smooth ramp as localPerceptual drops below DARK_SPOT_MAX_PERCEPTUAL
            float darknessFactor = clamp01((DARK_SPOT_MAX_PERCEPTUAL - localPerceptual) / 0.16f);
            targetEv = Math.min(MAX_BRIGHTEN_EV, excess * BRIGHTEN_GAIN * darknessFactor);
        } else if (rawDeltaEv < -DARKEN_DEADZONE_EV && localPerceptual >= BRIGHT_SPOT_MIN_PERCEPTUAL) {
            float excess = rawDeltaEv + DARKEN_DEADZONE_EV; // negative
            float brightnessFactor = clamp01((localPerceptual - BRIGHT_SPOT_MIN_PERCEPTUAL) / 0.18f);
            targetEv = Math.max(MAX_DARKEN_EV, excess * DARKEN_GAIN * brightnessFactor);
        }

        return new MeteringResult(
                localPerceptual,
                (float) localLuma,
                (float) globalLuma,
                rawDeltaEv,
                targetEv);
    }

    private static boolean isRowNearlyBlack(int[] pixels, int w, int py, int xStart, int xEnd) {
        int row = py * w;
        long sum = 0;
        int count = xEnd - xStart;
        if (count <= 0) return false;
        for (int px = xStart; px < xEnd; px++) {
            int argb = pixels[row + px];
            sum += ((argb >> 16) & 0xFF) + ((argb >> 8) & 0xFF) + (argb & 0xFF);
        }
        return (sum / (count * 3L)) <= 4L;
    }

    private static double linearLuma(int argb) {
        double r = SRGB_TO_LINEAR[(argb >> 16) & 0xFF];
        double g = SRGB_TO_LINEAR[(argb >> 8) & 0xFF];
        double b = SRGB_TO_LINEAR[argb & 0xFF];
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double[] buildSrgbLut() {
        double[] lut = new double[256];
        for (int i = 0; i < 256; i++) {
            double c = i / 255.0;
            lut[i] = c <= 0.04045 ? (c / 12.92) : Math.pow((c + 0.055) / 1.055, 2.4);
        }
        return lut;
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    static final class MeteringResult {
        final float localPerceptual;
        final float localLuma;
        final float globalLuma;
        final float rawDeltaEv;
        final float targetEvStops;

        MeteringResult(float localPerceptual, float localLuma, float globalLuma,
                       float rawDeltaEv, float targetEvStops) {
            this.localPerceptual = localPerceptual;
            this.localLuma = localLuma;
            this.globalLuma = globalLuma;
            this.rawDeltaEv = rawDeltaEv;
            this.targetEvStops = targetEvStops;
        }
    }
}
