package dev.rikumi.flymemod;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Aligns fast-preview thumbnails with the actual frame delivered into post-processing
 * (eliminating preview/result frame mismatch) and keeps camera ZSL enabled on regular
 * still captures.
 */
final class CameraZeroShutterLagHooks {
    private static final int PREVIEW_MAX_EDGE_PX = 1080;
    private static final long MAX_PENDING_AGE_MS = 8_000L;
    private static final int MAX_PENDING_ENTRIES = 12;
    private static final long THUMB_SAVE_WAIT_MS = 450L;

    private final SharedPreferences settings;
    private final BiConsumer<String, Throwable> log;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ConcurrentHashMap<Long, PendingPreview> pendingPreviews = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, CountDownLatch> inFlightThumbSaves = new ConcurrentHashMap<>();

    private volatile boolean previewHookLogged;
    private volatile boolean previewPublishedLogged;
    private volatile boolean zslKeepLogged;

    private Field paramCaptureStartTimeField;
    private Field paramModeTypeField;
    private Field paramWidthField;
    private Field paramHeightField;
    private Field paramJpgRotationField;
    private Field paramIsFrontMirrorField;
    private Field paramIsFrontCameraField;
    private Field paramIsLivePhotoField;
    private Field paramIsSquareModeField;
    private Field paramIsVideoCaptureField;
    private Field paramNeedFastThumbnailField;
    private Field paramTitleField;
    private Field paramDataListField;
    private Method paramCloneMethod;

    private Method listenerGetCamModule;
    private Method moduleGetCommonUi;
    private Method moduleGetCameraId;
    private Method moduleGetPaused;
    private Method moduleGetOnMediaSavedListener;
    private Method moduleAnimateAfterShutter;

    private Method uiClearThumbnailCache;
    private Method uiSetNeedGetThumbnailFromData;
    private Method uiCreatePictureThumbnailFromPreview;
    private Method uiGetThumbnailMap;

    private Method storageGetStorage;
    private Method storageGenerateImagePath;
    private Method cameraUtilFormatTitle;

    private Field mediaEngineCompanionField;
    private Method mediaEngineGetInstance;
    private Method mediaEngineOfferImageTask;

    private Field offlineCompanionField;
    private Method offlineGetInstance;
    private Method offlineGetBytesFromHb;

    private Constructor<?> taskConstructor;
    private Method taskGetImage;
    private Method taskGetParamData;
    private Method taskIsThumbnailTask;
    private Field deviceWideGamutField;

    CameraZeroShutterLagHooks(SharedPreferences settings, BiConsumer<String, Throwable> log) {
        this.settings = settings;
        this.log = log;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize) {
        try {
            installPreviewAlignment(loader, installer, deoptimize);
        } catch (ReflectiveOperationException | LinkageError error) {
            log.accept("Cannot install camera true-frame preview alignment hooks", error);
        }
    }

    private boolean isEnabled() {
        try {
            return settings.getBoolean(ModuleSettings.CAMERA_ZERO_SHUTTER_LAG, false);
        } catch (RuntimeException error) {
            return false;
        }
    }

    private void installZslKeepHook(ClassLoader loader, SignalHooks.Installer installer,
                                    Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> controller = loader.loadClass("com.meizu.media.camera.camcontroller.i0");
        Method setParam = controller.getDeclaredMethod("H1", String.class, String.class, boolean[].class);
        Class<?> modeTypeHelper = loader.loadClass("com.meizu.media.camera.mode.CameraModeType");
        Method currentMode = modeTypeHelper.getDeclaredMethod("d");
        currentMode.setAccessible(true);

        installer.hook(controller.getName(), "H1", chain -> {
            if (isEnabled() && "zsl".equals(chain.getArg(0)) && "off".equals(chain.getArg(1))) {
                try {
                    Object mode = currentMode.invoke(null);
                    if (isEligibleForZslMode(mode)) {
                        if (!zslKeepLogged) {
                            zslKeepLogged = true;
                            log.accept("Camera ZSL kept enabled for mode=" + mode, null);
                        }
                        return chain.proceed(new Object[]{"zsl", "on", chain.getArg(2)});
                    }
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
            }
            return chain.proceed();
        }, String.class, String.class, boolean[].class);
        deoptimize.accept(setParam);
        log.accept("Camera ZSL keep hook registered", null);
    }

    private void installPreviewAlignment(ClassLoader loader, SignalHooks.Installer installer,
                                         Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> paramClass = loader.loadClass("com.meizu.media.camera.data.ParamData");
        paramCaptureStartTimeField = paramClass.getField("mCaptureStartTime");
        paramModeTypeField = paramClass.getField("mModeType");
        paramWidthField = paramClass.getField("mWidth");
        paramHeightField = paramClass.getField("mHeight");
        paramJpgRotationField = paramClass.getField("mJpgRotation");
        paramIsFrontMirrorField = paramClass.getField("mIsFrontMirror");
        paramIsFrontCameraField = paramClass.getField("mIsFrontCamera");
        paramIsLivePhotoField = paramClass.getField("mIsLivePhoto");
        paramIsSquareModeField = paramClass.getField("mIsSquareMode");
        paramIsVideoCaptureField = paramClass.getField("mIsVideoCapture");
        paramNeedFastThumbnailField = paramClass.getField("mNeedFastThumbnail");
        paramTitleField = paramClass.getField("mTitle");
        paramDataListField = paramClass.getField("mDataList");
        paramCloneMethod = resolveCloneMethod(paramClass);

        Class<?> listenerClass = loader.loadClass("com.meizu.media.camera.impl.CamModuleModeListenerImpl");
        listenerGetCamModule = listenerClass.getMethod("getMCamModule");

        Class<?> moduleClass = loader.loadClass("com.meizu.media.camera.MzCamModule");
        moduleGetCommonUi = moduleClass.getMethod("getMCommonUI");
        moduleGetCameraId = moduleClass.getMethod("getMCameraId");
        moduleGetPaused = moduleClass.getMethod("getMPaused");
        moduleGetOnMediaSavedListener = moduleClass.getMethod("getMOnMediaSavedListener");
        moduleAnimateAfterShutter = moduleClass.getMethod("animateAfterShutter", boolean.class);

        Class<?> uiClass = loader.loadClass("com.meizu.media.camera.MzUIController");
        uiClearThumbnailCache = uiClass.getMethod("clearThumbnailCache");
        uiSetNeedGetThumbnailFromData = uiClass.getMethod("setNeedGetThumbnailFromData", boolean.class);
        uiCreatePictureThumbnailFromPreview = uiClass.getMethod(
                "createPictureThumbnailFromPreview",
                Bitmap.class, int.class, boolean.class, boolean.class, boolean.class);
        uiGetThumbnailMap = uiClass.getMethod("getThumbnailMap");

        Class<?> storageClass = loader.loadClass("com.meizu.media.camera.Storage");
        storageGetStorage = storageClass.getMethod("getStorage");
        storageGenerateImagePath = storageClass.getMethod("generateImagePath",
                boolean.class, boolean.class, String.class);

        Class<?> cameraUtilClass = loader.loadClass("com.meizu.media.camera.util.CameraUtil");
        cameraUtilFormatTitle = cameraUtilClass.getMethod("X", long.class);

        Class<?> mediaEngineClass = loader.loadClass("com.meizu.media.camera.process.MediaTaskEngine");
        Class<?> mediaListenerClass = loader.loadClass("com.meizu.media.camera.process.MediaTaskEngine$OnMediaSavedListener");
        Class<?> taskClass = loader.loadClass("com.meizu.media.camera.process.Task");
        mediaEngineCompanionField = resolveCompanionField(mediaEngineClass);
        mediaEngineGetInstance = mediaEngineCompanionField.getType().getMethod("getInstance");
        mediaEngineOfferImageTask = mediaEngineClass.getMethod("offerImageTask", taskClass, mediaListenerClass);

        taskConstructor = resolveTaskConstructor(taskClass);
        taskGetImage = taskClass.getDeclaredMethod("getImage");
        taskGetParamData = taskClass.getDeclaredMethod("getParamData");
        taskIsThumbnailTask = taskClass.getDeclaredMethod("isThumbnailTask");

        try {
            Class<?> offlineClass = loader.loadClass("com.meizu.media.camera.offlinepostproc.OfflinePostProc");
            offlineCompanionField = resolveCompanionField(offlineClass);
            offlineGetInstance = offlineCompanionField.getType().getMethod("getInstance");
            offlineGetBytesFromHb = offlineClass.getMethod("getBytesFromHardwareBuffer",
                    HardwareBuffer.class, byte[].class);
        } catch (ReflectiveOperationException ignored) {
        }

        try {
            Class<?> deviceHelper = loader.loadClass("com.meizu.media.camera.util.DeviceHelper");
            deviceWideGamutField = deviceHelper.getDeclaredField("C7");
            deviceWideGamutField.setAccessible(true);
        } catch (ReflectiveOperationException ignored) {
        }

        installThumbSaveSyncHooks(loader, installer, deoptimize, mediaEngineClass, taskClass, mediaListenerClass);

        Method generateFastThumb = listenerClass.getDeclaredMethod("generateFastThumbnail", paramClass, boolean.class);
        installer.hook(listenerClass.getName(), "generateFastThumbnail", chain -> {
            if (!isEnabled()) {
                return chain.proceed();
            }
            Object listener = chain.getThisObject();
            Object data = chain.getArg(0);
            boolean delayShow = Boolean.TRUE.equals(chain.getArg(1));
            if (listener == null || data == null || !isEligibleForAlignedPreview(data)) {
                return chain.proceed();
            }
            try {
                long captureStartTime = paramCaptureStartTimeField.getLong(data);
                if (captureStartTime <= 0L) {
                    return chain.proceed();
                }
                Object cloned = cloneParamData(data);
                Object camModule = listenerGetCamModule.invoke(listener);
                boolean isFront = camModule != null && ((Integer) moduleGetCameraId.invoke(camModule)) == 1;
                Object commonUi = camModule == null ? null : moduleGetCommonUi.invoke(camModule);
                if (commonUi != null) {
                    uiClearThumbnailCache.invoke(commonUi);
                    uiSetNeedGetThumbnailFromData.invoke(commonUi, true);
                }
                if (!delayShow && camModule != null) {
                    runOnMain(() -> {
                        try {
                            moduleAnimateAfterShutter.invoke(camModule, false);
                        } catch (ReflectiveOperationException | RuntimeException ignored) {
                        }
                    });
                }
                prunePendingPreviews();
                pendingPreviews.put(captureStartTime,
                        new PendingPreview(listener, cloned, isFront, SystemClock.uptimeMillis()));
                if (!previewHookLogged) {
                    previewHookLogged = true;
                    log.accept("Camera true-frame preview alignment active: deferring preview until post-process frame arrives", null);
                }
                return null;
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot defer camera fast thumbnail; falling back to native", error);
                return chain.proceed();
            }
        }, paramClass, boolean.class);
        deoptimize.accept(generateFastThumb);
        try {
            deoptimize.accept(moduleClass.getDeclaredMethod("generateFastThumbnail", paramClass, boolean.class));
        } catch (ReflectiveOperationException ignored) {
        }

        Class<?> engineClass = loader.loadClass("com.meizu.media.camera.process.ProcessTaskEngine");
        Method handleTask = engineClass.getDeclaredMethod("handleTaskExecute", taskClass);
        installer.hook(engineClass.getName(), "handleTaskExecute", chain -> {
            if (isEnabled() && !pendingPreviews.isEmpty()) {
                try {
                    Object task = chain.getArg(0);
                    if (task != null) {
                        publishAlignedPreviewIfPending(task);
                    }
                } catch (Throwable error) {
                    log.accept("Cannot publish true-frame camera preview", error);
                }
            }
            return chain.proceed();
        }, taskClass);
        deoptimize.accept(handleTask);
        for (Method m : engineClass.getDeclaredMethods()) {
            if (m.getName().contains("handleTaskExecute")) {
                deoptimize.accept(m);
            }
        }
        try {
            Class<?> taskHandler = loader.loadClass("com.meizu.media.camera.process.ProcessTaskEngine$mTaskHandle$1");
            deoptimize.accept(taskHandler.getDeclaredMethod("handleMessage", android.os.Message.class));
        } catch (ReflectiveOperationException ignored) {
        }
        log.accept("Camera true-frame preview alignment hooks registered", null);
    }

    /**
     * Prevents the real image save from racing ahead of the deferred true-frame thumbnail save
     * (which would otherwise cause MediaTaskEngine.ImageSaveTask to delete the newly saved file).
     */
    private void installThumbSaveSyncHooks(ClassLoader loader, SignalHooks.Installer installer,
                                           Consumer<Method> deoptimize, Class<?> mediaEngineClass,
                                           Class<?> taskClass, Class<?> mediaListenerClass) {
        try {
            Class<?> saveTaskClass = loader.loadClass("com.meizu.media.camera.process.MediaTaskEngine$ImageSaveTask");
            Field saveTaskField = saveTaskClass.getDeclaredField("task");
            saveTaskField.setAccessible(true);
            Field saveParamField = saveTaskClass.getDeclaredField("paramData");
            saveParamField.setAccessible(true);
            Method doInBackground = saveTaskClass.getDeclaredMethod("doInBackground", Void[].class);
            installer.hook(saveTaskClass.getName(), "doInBackground", chain -> {
                try {
                    return chain.proceed();
                } finally {
                    try {
                        Object self = chain.getThisObject();
                        if (self != null) {
                            Object task = saveTaskField.get(self);
                            if (task != null && Boolean.TRUE.equals(taskIsThumbnailTask.invoke(task))) {
                                Object param = saveParamField.get(self);
                                if (param != null) {
                                    long captureStartTime = paramCaptureStartTimeField.getLong(param);
                                    CountDownLatch latch = inFlightThumbSaves.remove(captureStartTime);
                                    if (latch != null) {
                                        latch.countDown();
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, Void[].class);
            deoptimize.accept(doInBackground);
            for (Method m : saveTaskClass.getDeclaredMethods()) {
                if ("doInBackground".equals(m.getName())) {
                    deoptimize.accept(m);
                }
            }

            Method offerTask = mediaEngineClass.getDeclaredMethod("offerImageTask", taskClass, mediaListenerClass);
            installer.hook(mediaEngineClass.getName(), "offerImageTask", chain -> {
                if (!inFlightThumbSaves.isEmpty()) {
                    try {
                        Object task = chain.getArg(0);
                        if (task != null && !Boolean.TRUE.equals(taskIsThumbnailTask.invoke(task))) {
                            Object param = taskGetParamData.invoke(task);
                            if (param != null) {
                                long captureStartTime = paramCaptureStartTimeField.getLong(param);
                                CountDownLatch latch = inFlightThumbSaves.get(captureStartTime);
                                if (latch != null) {
                                    latch.await(THUMB_SAVE_WAIT_MS, TimeUnit.MILLISECONDS);
                                    inFlightThumbSaves.remove(captureStartTime, latch);
                                }
                            }
                        }
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    } catch (Throwable ignored) {
                    }
                }
                return chain.proceed();
            }, taskClass, mediaListenerClass);
            deoptimize.accept(offerTask);
            for (Method m : mediaEngineClass.getDeclaredMethods()) {
                if ("offerImageTask$default".equals(m.getName())) {
                    deoptimize.accept(m);
                }
            }
        } catch (ReflectiveOperationException error) {
            log.accept("Cannot install camera thumbnail save sync hooks", error);
        }
    }

    private void publishAlignedPreviewIfPending(Object task) throws ReflectiveOperationException {
        Object taskParam = taskGetParamData.invoke(task);
        if (taskParam == null || paramIsVideoCaptureField.getBoolean(taskParam)) return;
        long captureStartTime = paramCaptureStartTimeField.getLong(taskParam);
        PendingPreview pending = pendingPreviews.remove(captureStartTime);
        if (pending == null) return;

        Object listener = pending.listenerRef.get();
        if (listener == null) return;

        int rotation = paramJpgRotationField.getInt(taskParam);
        boolean frontMirror = paramIsFrontMirrorField.getBoolean(taskParam);
        boolean squareMode = paramIsSquareModeField.getBoolean(taskParam);
        boolean wideGamut = isWideGamutEnabled();

        Object rawImage = taskGetImage.invoke(task);
        Bitmap previewBitmap = null;
        if (rawImage instanceof Image image) {
            previewBitmap = buildPreviewBitmap(image, rotation, frontMirror, squareMode, wideGamut);
        } else {
            Object rawList = paramDataListField.get(taskParam);
            if (rawList instanceof byte[][] dataList && dataList.length > 0 && dataList[0] != null) {
                int w = paramWidthField.getInt(taskParam);
                int h = paramHeightField.getInt(taskParam);
                previewBitmap = decodeNv21Preview(dataList[0], w, h, rotation, frontMirror, squareMode, wideGamut);
            }
        }
        if (previewBitmap == null || previewBitmap.isRecycled()) return;

        Object camModule = listenerGetCamModule.invoke(listener);
        if (camModule == null) {
            previewBitmap.recycle();
            return;
        }
        Object commonUi = moduleGetCommonUi.invoke(camModule);
        boolean paused = Boolean.TRUE.equals(moduleGetPaused.invoke(camModule));
        Object savedListener = moduleGetOnMediaSavedListener.invoke(camModule);

        String title = (String) cameraUtilFormatTitle.invoke(null, captureStartTime);
        paramTitleField.set(pending.paramData, title);
        paramWidthField.setInt(pending.paramData, previewBitmap.getWidth());
        paramHeightField.setInt(pending.paramData, previewBitmap.getHeight());
        paramNeedFastThumbnailField.setBoolean(pending.paramData, true);

        boolean isLivePhoto = paramIsLivePhotoField.getBoolean(pending.paramData);
        boolean isFrontCamera = paramIsFrontCameraField.getBoolean(pending.paramData);
        Object storage = storageGetStorage.invoke(null);
        String imagePath = (String) storageGenerateImagePath.invoke(storage, isLivePhoto, isFrontCamera, title);

        if (commonUi != null) {
            // Always pass delayShow=false because the shutter callback has already elapsed
            // by the time the real capture frame reaches ProcessTaskEngine.
            uiCreatePictureThumbnailFromPreview.invoke(
                    commonUi, previewBitmap, 0, pending.isFrontCamera, paused, false);
            try {
                Object rawMap = uiGetThumbnailMap.invoke(commonUi);
                if (rawMap instanceof Map<?, ?>) {
                    @SuppressWarnings("unchecked")
                    Map<String, Bitmap> thumbMap = (Map<String, Bitmap>) rawMap;
                    thumbMap.put(imagePath, previewBitmap.asShared());
                }
            } catch (Throwable ignored) {
            }
            Object uiRef = commonUi;
            runOnMain(() -> {
                try {
                    uiSetNeedGetThumbnailFromData.invoke(uiRef, false);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
            });
        }

        CountDownLatch saveLatch = new CountDownLatch(1);
        inFlightThumbSaves.put(captureStartTime, saveLatch);
        try {
            Object thumbTask = taskConstructor.newInstance(
                    null, pending.paramData, null, previewBitmap, null, null, Boolean.TRUE, null);
            Object engine = mediaEngineGetInstance.invoke(mediaEngineCompanionField.get(null));
            mediaEngineOfferImageTask.invoke(engine, thumbTask, savedListener);
        } catch (Throwable error) {
            inFlightThumbSaves.remove(captureStartTime, saveLatch);
            saveLatch.countDown();
            throw error;
        }
        if (!previewPublishedLogged) {
            previewPublishedLogged = true;
            log.accept("Camera true-frame preview published: size="
                    + previewBitmap.getWidth() + "x" + previewBitmap.getHeight()
                    + ", rot=" + rotation + ", path=" + imagePath, null);
        }
    }

    private Bitmap buildPreviewBitmap(Image image, int rotation, boolean frontMirror,
                                      boolean squareMode, boolean wideGamut) {
        int format = image.getFormat();
        if (format == ImageFormat.JPEG) {
            return decodeJpegPreview(image, rotation, frontMirror, squareMode);
        }
        if (format == ImageFormat.YUV_420_888) {
            try {
                Bitmap bitmap = decodeYuv420Preview(image, rotation, frontMirror, squareMode, wideGamut);
                if (bitmap != null) {
                    return bitmap;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return decodeHardwareBufferPreview(image, rotation, frontMirror, squareMode, wideGamut);
    }

    private Bitmap decodeHardwareBufferPreview(Image image, int rotation, boolean frontMirror,
                                               boolean squareMode, boolean wideGamut) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P
                || offlineCompanionField == null
                || offlineGetInstance == null
                || offlineGetBytesFromHb == null) {
            return null;
        }
        try {
            HardwareBuffer buffer = image.getHardwareBuffer();
            if (buffer == null) return null;
            Object companion = offlineCompanionField.get(null);
            Object offline = companion == null ? null : offlineGetInstance.invoke(companion);
            if (offline == null) return null;
            Rect crop = image.getCropRect();
            int width = crop != null && crop.width() > 0 ? crop.width() : image.getWidth();
            int height = crop != null && crop.height() > 0 ? crop.height() : image.getHeight();
            if (width <= 0 || height <= 0) return null;
            byte[] nv21 = new byte[((width * height) * 3) / 2];
            offlineGetBytesFromHb.invoke(offline, buffer, nv21);
            return decodeNv21Preview(nv21, width, height, rotation, frontMirror, squareMode, wideGamut);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeYuv420Preview(Image image, int rotation, boolean frontMirror,
                                              boolean squareMode, boolean wideGamut) {
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) return null;
        int srcW = image.getWidth();
        int srcH = image.getHeight();
        if (srcW <= 0 || srcH <= 0) return null;

        ByteBuffer yBuf = planes[0].getBuffer();
        ByteBuffer uBuf = planes[1].getBuffer();
        ByteBuffer vBuf = planes[2].getBuffer();
        int yRowStride = planes[0].getRowStride();
        int yPixelStride = planes[0].getPixelStride();
        int uRowStride = planes[1].getRowStride();
        int uPixelStride = planes[1].getPixelStride();
        int vRowStride = planes[2].getRowStride();
        int vPixelStride = planes[2].getPixelStride();
        int yCap = yBuf.limit();
        int uCap = uBuf.limit();
        int vCap = vBuf.limit();

        int step = Math.max(1, Math.max(srcW, srcH) / PREVIEW_MAX_EDGE_PX);
        int rot = ((rotation % 360) + 360) % 360;
        int rotW = (rot == 90 || rot == 270) ? (srcH / step) : (srcW / step);
        int rotH = (rot == 90 || rot == 270) ? (srcW / step) : (srcH / step);
        if (rotW <= 0 || rotH <= 0) return null;

        int cropX = 0;
        int cropY = 0;
        int outW = rotW;
        int outH = rotH;
        if (squareMode && rotW != rotH) {
            int side = Math.min(rotW, rotH);
            cropX = (rotW - side) >> 1;
            cropY = (rotH - side) >> 1;
            outW = side;
            outH = side;
        }

        int[] pixels = new int[outW * outH];
        int maxSrcX = srcW - 1;
        int maxSrcY = srcH - 1;
        for (int dy = 0; dy < outH; dy++) {
            int ry = dy + cropY;
            int rowBase = dy * outW;
            for (int dx = 0; dx < outW; dx++) {
                int rx = (frontMirror ? (outW - 1 - dx) : dx) + cropX;
                int sx;
                int sy;
                if (rot == 90) {
                    sx = ry * step;
                    sy = (rotW - 1 - rx) * step;
                } else if (rot == 270) {
                    sx = (rotH - 1 - ry) * step;
                    sy = rx * step;
                } else if (rot == 180) {
                    sx = (rotW - 1 - rx) * step;
                    sy = (rotH - 1 - ry) * step;
                } else {
                    sx = rx * step;
                    sy = ry * step;
                }
                if (sx > maxSrcX) sx = maxSrcX;
                if (sy > maxSrcY) sy = maxSrcY;

                int yIdx = sy * yRowStride + sx * yPixelStride;
                int uvX = sx >> 1;
                int uvY = sy >> 1;
                int uIdx = uvY * uRowStride + uvX * uPixelStride;
                int vIdx = uvY * vRowStride + uvX * vPixelStride;

                int y = yIdx < yCap ? (yBuf.get(yIdx) & 0xFF) : 0;
                int u = (uIdx < uCap ? (uBuf.get(uIdx) & 0xFF) : 128) - 128;
                int v = (vIdx < vCap ? (vBuf.get(vIdx) & 0xFF) : 128) - 128;

                int r = y + ((359 * v) >> 8);
                int g = y - ((88 * u + 183 * v) >> 8);
                int b = y + ((454 * u) >> 8);
                if (r < 0) r = 0; else if (r > 255) r = 255;
                if (g < 0) g = 0; else if (g > 255) g = 255;
                if (b < 0) b = 0; else if (b > 255) b = 255;
                pixels[rowBase + dx] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }

        return wrapPreviewBitmap(pixels, outW, outH, wideGamut);
    }

    private static Bitmap decodeNv21Preview(byte[] nv21, int srcW, int srcH, int rotation,
                                            boolean frontMirror, boolean squareMode, boolean wideGamut) {
        if (nv21 == null || srcW <= 0 || srcH <= 0) return null;
        int frameSize = srcW * srcH;
        if (nv21.length < frameSize + (srcH >> 1) * srcW) return null;

        int step = Math.max(1, Math.max(srcW, srcH) / PREVIEW_MAX_EDGE_PX);
        int rot = ((rotation % 360) + 360) % 360;
        int rotW = (rot == 90 || rot == 270) ? (srcH / step) : (srcW / step);
        int rotH = (rot == 90 || rot == 270) ? (srcW / step) : (srcH / step);
        if (rotW <= 0 || rotH <= 0) return null;

        int cropX = 0;
        int cropY = 0;
        int outW = rotW;
        int outH = rotH;
        if (squareMode && rotW != rotH) {
            int side = Math.min(rotW, rotH);
            cropX = (rotW - side) >> 1;
            cropY = (rotH - side) >> 1;
            outW = side;
            outH = side;
        }

        int[] pixels = new int[outW * outH];
        int maxSrcX = srcW - 1;
        int maxSrcY = srcH - 1;
        for (int dy = 0; dy < outH; dy++) {
            int ry = dy + cropY;
            int rowBase = dy * outW;
            for (int dx = 0; dx < outW; dx++) {
                int rx = (frontMirror ? (outW - 1 - dx) : dx) + cropX;
                int sx;
                int sy;
                if (rot == 90) {
                    sx = ry * step;
                    sy = (rotW - 1 - rx) * step;
                } else if (rot == 270) {
                    sx = (rotH - 1 - ry) * step;
                    sy = rx * step;
                } else if (rot == 180) {
                    sx = (rotW - 1 - rx) * step;
                    sy = (rotH - 1 - ry) * step;
                } else {
                    sx = rx * step;
                    sy = ry * step;
                }
                if (sx > maxSrcX) sx = maxSrcX;
                if (sy > maxSrcY) sy = maxSrcY;

                int y = nv21[sy * srcW + sx] & 0xFF;
                int uvIdx = frameSize + (sy >> 1) * srcW + (sx & ~1);
                int v = (uvIdx < nv21.length ? (nv21[uvIdx] & 0xFF) : 128) - 128;
                int u = (uvIdx + 1 < nv21.length ? (nv21[uvIdx + 1] & 0xFF) : 128) - 128;

                int r = y + ((359 * v) >> 8);
                int g = y - ((88 * u + 183 * v) >> 8);
                int b = y + ((454 * u) >> 8);
                if (r < 0) r = 0; else if (r > 255) r = 255;
                if (g < 0) g = 0; else if (g > 255) g = 255;
                if (b < 0) b = 0; else if (b > 255) b = 255;
                pixels[rowBase + dx] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }

        return wrapPreviewBitmap(pixels, outW, outH, wideGamut);
    }

    private static Bitmap wrapPreviewBitmap(int[] pixels, int outW, int outH, boolean wideGamut) {
        Bitmap bitmap = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888);
        if (wideGamut && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                bitmap.setColorSpace(ColorSpace.get(ColorSpace.Named.DISPLAY_P3));
            } catch (RuntimeException ignored) {
            }
        }
        return bitmap;
    }

    private static Bitmap decodeJpegPreview(Image image, int rotation, boolean frontMirror, boolean squareMode) {
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length == 0) return null;
        ByteBuffer dup = planes[0].getBuffer().duplicate();
        byte[] bytes = new byte[dup.remaining()];
        dup.get(bytes);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 4;
        Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (decoded == null) return null;

        int rot = ((rotation % 360) + 360) % 360;
        if (rot == 0 && !frontMirror && !squareMode) {
            return decoded;
        }
        Matrix matrix = new Matrix();
        if (rot != 0) matrix.postRotate(rot);
        if (frontMirror) matrix.postScale(-1f, 1f);
        Bitmap transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), matrix, true);
        if (transformed != decoded) decoded.recycle();
        if (!squareMode || transformed.getWidth() == transformed.getHeight()) {
            return transformed;
        }
        int side = Math.min(transformed.getWidth(), transformed.getHeight());
        int x = (transformed.getWidth() - side) >> 1;
        int y = (transformed.getHeight() - side) >> 1;
        Bitmap cropped = Bitmap.createBitmap(transformed, x, y, side, side);
        if (cropped != transformed) transformed.recycle();
        return cropped;
    }

    private boolean isEligibleForAlignedPreview(Object paramData) throws IllegalAccessException {
        if (paramIsVideoCaptureField.getBoolean(paramData)) return false;
        Object mode = paramModeTypeField.get(paramData);
        if (mode == null) return true;
        String name = mode instanceof Enum<?> e ? e.name() : mode.toString();
        return !"VIDEO".equals(name)
                && !"SLOWMOTION".equals(name)
                && !"CINEMATIC".equals(name)
                && !"TIMELAPSE".equals(name)
                && !"PANORAMA".equals(name)
                && !"GIF".equals(name)
                && !"TOF".equals(name)
                && !"STREAMER_SHUTTER".equals(name);
    }

    private static boolean isEligibleForZslMode(Object mode) {
        if (mode == null) return true;
        String name = mode instanceof Enum<?> e ? e.name() : mode.toString();
        return "AUTO".equals(name)
                || "PORTRAIT".equals(name)
                || "SQUARE".equals(name)
                || "LIVE_PHOTO".equals(name)
                || "MOVEMENT_SNAPSHOT".equals(name);
    }

    private boolean isWideGamutEnabled() {
        try {
            return deviceWideGamutField != null && deviceWideGamutField.getBoolean(null);
        } catch (IllegalAccessException ignored) {
            return false;
        }
    }

    private Object cloneParamData(Object data) throws ReflectiveOperationException {
        if (paramCloneMethod != null) {
            Object cloned = paramCloneMethod.invoke(data);
            if (cloned != null) return cloned;
        }
        return data;
    }

    private void prunePendingPreviews() {
        long now = SystemClock.uptimeMillis();
        Iterator<Map.Entry<Long, PendingPreview>> it = pendingPreviews.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, PendingPreview> entry = it.next();
            PendingPreview value = entry.getValue();
            if (value == null || now - value.createdAtMs > MAX_PENDING_AGE_MS || value.listenerRef.get() == null) {
                it.remove();
            }
        }
        if (pendingPreviews.size() > MAX_PENDING_ENTRIES) {
            pendingPreviews.clear();
        }
    }

    private void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            mainHandler.post(action);
        }
    }

    private static Field resolveCompanionField(Class<?> owner) throws NoSuchFieldException {
        try {
            return owner.getField("Companion");
        } catch (NoSuchFieldException ignored) {
            return owner.getField("INSTANCE");
        }
    }

    private static Method resolveCloneMethod(Class<?> paramClass) {
        for (Method method : paramClass.getDeclaredMethods()) {
            if (method.getParameterCount() == 0
                    && (method.getName().equals("clone") || method.getName().endsWith("clone"))
                    && paramClass.isAssignableFrom(method.getReturnType())) {
                method.setAccessible(true);
                return method;
            }
        }
        try {
            Method clone = Object.class.getDeclaredMethod("clone");
            clone.setAccessible(true);
            return clone;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static Constructor<?> resolveTaskConstructor(Class<?> taskClass) throws NoSuchMethodException {
        for (Constructor<?> ctor : taskClass.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length == 8
                    && params[0] == Image.class
                    && params[2] == byte[].class
                    && params[3] == Bitmap.class
                    && params[6] == boolean.class) {
                ctor.setAccessible(true);
                return ctor;
            }
        }
        throw new NoSuchMethodException("Cannot find Task 8-arg constructor");
    }

    private static final class PendingPreview {
        final WeakReference<Object> listenerRef;
        final Object paramData;
        final boolean isFrontCamera;
        final long createdAtMs;

        PendingPreview(Object listener, Object paramData, boolean isFrontCamera, long createdAtMs) {
            this.listenerRef = new WeakReference<>(listener);
            this.paramData = paramData;
            this.isFrontCamera = isFrontCamera;
            this.createdAtMs = createdAtMs;
        }
    }
}
