package com.filmscan.pro;

import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.media.ExifInterface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.util.SizeF;
import android.view.Display;
import android.view.Surface;

import androidx.camera.camera2.interop.Camera2CameraControl;
import androidx.camera.camera2.interop.Camera2CameraInfo;
import androidx.camera.camera2.interop.Camera2Interop;
import androidx.camera.camera2.interop.CaptureRequestOptions;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraInfo;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.DisplayOrientedMeteringPointFactory;
import androidx.camera.core.FocusMeteringAction;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.MeteringPoint;
import androidx.camera.core.Preview;
import androidx.camera.core.ResolutionInfo;
import androidx.camera.core.SurfaceRequest;
import androidx.camera.core.resolutionselector.AspectRatioStrategy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.lifecycle.LifecycleOwner;

import com.google.common.util.concurrent.ListenableFuture;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * CameraX wrapper: 4:3 preview into the GL SurfaceTexture, highest standard 4:3 still capture,
 * YUV analysis for film-base sampling / live tone statistics, and lens selection.
 */
final class CameraController {
    private static final String TAG = "CameraController";
    private static final long LIVE_TONE_INTERVAL_MS = 180L;

    interface Listener {
        void onPreviewGeometry(int width, int height, int rotationDegrees,
                               boolean hasCameraTransform);

        void onMaskSampled(int r, int g, int b);

        void onLensOptionsChanged(List<String> labels, int selectedIndex);

        void onCalibrationDone(float r, float g, float b);

        void onCalibrationFailed(String message);

        void onCaptureModeSupport(boolean rawSupported);

        void onCaptureModeFallback(String message);

        void onCameraError(String message);
    }

    interface PhotoCallback {
        void onSuccess(byte[] jpegBytes, int rotationDegrees, File dngFile);

        void onError(String message);
    }

    private final LifecycleOwner lifecycleOwner;
    private final Context context;
    private final FilmParams params;
    private final Listener listener;
    private final int preferredLensIndex;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService analysisExecutor = Executors.newSingleThreadExecutor(
            r -> new Thread(r, "film-analysis"));
    private final ExecutorService captureExecutor = Executors.newSingleThreadExecutor(
            r -> new Thread(r, "film-capture"));

    private ProcessCameraProvider cameraProvider;
    private Preview preview;
    private ImageCapture imageCapture;
    private ImageAnalysis analysis;
    private Camera camera;
    private SurfaceTextureHolder surfaceTextureHolder;

    private final List<LensOption> lenses = new ArrayList<>();
    private int lensIndex = 0;
    private boolean wantCamera;
    private boolean started;
    private SurfaceTextureHolder boundTexture;
    private int boundLensIndex = -1;
    private int boundCaptureMode = -1;
    private boolean rawSupported;
    private boolean aeAwbLocked;
    private final AtomicBoolean pendingMaskSample = new AtomicBoolean(false);
    private final AtomicBoolean pendingCalibration = new AtomicBoolean(false);
    private long lastLiveToneAt = 0L;
    private boolean released;

    /** Small holder so we do not keep a stale Android SurfaceTexture class directly in fields. */
    private static final class SurfaceTextureHolder {
        final android.graphics.SurfaceTexture texture;

        SurfaceTextureHolder(android.graphics.SurfaceTexture texture) {
            this.texture = texture;
        }
    }

    private static final class LensOption {
        final String label;
        final CameraSelector selector;
        final String physicalId;

        LensOption(String label, CameraSelector selector, String physicalId) {
            this.label = label;
            this.selector = selector;
            this.physicalId = physicalId;
        }
    }

    private static final class SizeChoice {
        final float equivalentFocalLength;
        final CameraSelector selector;
        final String physicalId;
        final String parentId;

        SizeChoice(float equivalentFocalLength, CameraSelector selector, String physicalId,
                   String parentId) {
            this.equivalentFocalLength = equivalentFocalLength;
            this.selector = selector;
            this.physicalId = physicalId;
            this.parentId = parentId;
        }
    }

    CameraController(LifecycleOwner lifecycleOwner, Context context, FilmParams params,
                     Listener listener, int preferredLensIndex) {
        this.lifecycleOwner = lifecycleOwner;
        this.context = context;
        this.params = params;
        this.listener = listener;
        this.preferredLensIndex = preferredLensIndex;

        ListenableFuture<ProcessCameraProvider> future =
                ProcessCameraProvider.getInstance(context);
        future.addListener(() -> {
            if (released) return;
            try {
                cameraProvider = future.get();
                discoverLenses();
                if (wantCamera && surfaceTextureHolder != null) {
                    bindWithFallback();
                }
            } catch (Exception e) {
                Log.e(TAG, "CameraX provider init failed", e);
                listener.onCameraError("相机初始化失败：" + e.getMessage());
            }
        }, context.getMainExecutor());
    }

    /** Must be called on the main thread. Idempotent for the same texture and lens. */
    void start(android.graphics.SurfaceTexture texture) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> start(texture));
            return;
        }
        if (released || texture == null) return;
        wantCamera = true;
        SurfaceTextureHolder holder = new SurfaceTextureHolder(texture);
        surfaceTextureHolder = holder;
        if (cameraProvider == null) return;
        if (started && boundTexture != null && boundTexture.texture == texture
                && boundLensIndex == lensIndex
                && boundCaptureMode == params.captureMode) {
            return;
        }
        bindWithFallback();
    }

    void stop() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(this::stop);
            return;
        }
        wantCamera = false;
        unbindAll();
        surfaceTextureHolder = null;
        pendingMaskSample.set(false);
        pendingCalibration.set(false);
    }

    private void unbindAll() {
        try {
            if (cameraProvider != null) cameraProvider.unbindAll();
        } catch (Exception e) {
            Log.w(TAG, "unbindAll failed", e);
        }
        camera = null;
        preview = null;
        imageCapture = null;
        analysis = null;
        started = false;
        boundTexture = null;
        boundLensIndex = -1;
        boundCaptureMode = -1;
    }

    private void bindWithFallback() {
        if (cameraProvider == null || surfaceTextureHolder == null) return;
        int requestedMode = params.captureMode;
        if (tryBind(requestedMode)) return;
        if (requestedMode != FilmParams.CAPTURE_JPEG) {
            params.captureMode = FilmParams.CAPTURE_JPEG;
            listener.onCaptureModeFallback("当前设备/镜头不支持 RAW，已切回 JPG");
            if (tryBind(FilmParams.CAPTURE_JPEG)) return;
        }
        listener.onCameraError("相机启动失败，点击重试");
    }

    private boolean tryBind(int mode) {
        int requestedLens = lensIndex;
        int[] lensOrder = requestedLens == 0 ? new int[]{0} : new int[]{requestedLens, 0};
        Size[] captureTargets = {new Size(4096, 3072), new Size(1920, 1440)};
        for (int lensTry : lensOrder) {
            for (Size captureTarget : captureTargets) {
                unbindAll();
                try {
                    bindInternal(lensTry, captureTarget, mode);
                    lensIndex = lensTry;
                    started = true;
                    boundTexture = surfaceTextureHolder;
                    boundLensIndex = lensTry;
                    boundCaptureMode = mode;
                    params.captureMode = mode;
                    LensOption boundLens = lenses.isEmpty() ? null : lenses.get(lensTry);
                    Log.d(TAG, "Bound lens=" + (boundLens == null ? "default" : boundLens.label)
                            + " physical=" + (boundLens == null ? "null" : boundLens.physicalId)
                            + " cameraId=" + cameraId(camera.getCameraInfo())
                            + " eq=" + equivalentFocalLength(camera.getCameraInfo()));
                    notifyLensSelection();
                    if (aeAwbLocked) applyAeAwbLock(true);
                    ResolutionInfo info = imageCapture.getResolutionInfo();
                    if (info != null) {
                        Log.d(TAG, "Still capture resolution: "
                                + info.getResolution().getWidth() + "x"
                                + info.getResolution().getHeight());
                    }
                    queryRawSupport(mode);
                    return true;
                } catch (Exception e) {
                    Log.e(TAG, "Bind failed lens=" + lensTry + " capture=" + captureTarget
                            + " mode=" + mode + ": " + e.getMessage());
                    unbindAll();
                }
            }
        }
        return false;
    }

    private void queryRawSupport(int mode) {
        boolean supported = false;
        try {
            Set<Integer> formats = ImageCapture.getImageCaptureCapabilities(
                    camera.getCameraInfo()).getSupportedOutputFormats();
            Log.d(TAG, "ImageCapture output formats: " + formats);
            supported = formats.contains(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
                    || formats.contains(ImageCapture.OUTPUT_FORMAT_RAW);
        } catch (Exception e) {
            Log.w(TAG, "RAW capability query failed", e);
        }
        // A successful bind with RAW_JPEG is itself proof that this lens/camera combo works.
        if (mode != FilmParams.CAPTURE_JPEG) supported = true;
        rawSupported = supported;
        listener.onCaptureModeSupport(rawSupported);
    }

    boolean isRawSupported() {
        return rawSupported;
    }

    void setCaptureMode(int mode) {
        if (mode != FilmParams.CAPTURE_JPEG && mode != FilmParams.CAPTURE_RAW
                && mode != FilmParams.CAPTURE_RAW_JPEG) {
            return;
        }
        if (params.captureMode == mode) return;
        if (mode != FilmParams.CAPTURE_JPEG && started && !rawSupported) {
            listener.onCaptureModeFallback("当前设备/镜头不支持 RAW");
            return;
        }
        params.captureMode = mode;
        if (!started || cameraProvider == null || surfaceTextureHolder == null) return;
        bindWithFallback();
    }

    private void bindInternal(int lensChoice, Size captureTarget, int mode) {
        CameraSelector selector = lenses.isEmpty()
                ? CameraSelector.DEFAULT_BACK_CAMERA
                : lenses.get(lensChoice).selector;
        String physicalId = lenses.isEmpty() ? null : lenses.get(lensChoice).physicalId;

        ResolutionSelector previewSelector = new ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(new ResolutionStrategy(new Size(1440, 1080),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build();
        Preview.Builder previewBuilder = new Preview.Builder()
                .setResolutionSelector(previewSelector)
                .setTargetRotation(Surface.ROTATION_0);
        if (physicalId != null) {
            new Camera2Interop.Extender<>(previewBuilder).setPhysicalCameraId(physicalId);
        }
        preview = previewBuilder.build();
        preview.setSurfaceProvider(this::onSurfaceRequested);

        ResolutionSelector captureSelector = new ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(new ResolutionStrategy(captureTarget,
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build();
        int outputFormat = mode == FilmParams.CAPTURE_JPEG
                ? ImageCapture.OUTPUT_FORMAT_JPEG
                : ImageCapture.OUTPUT_FORMAT_RAW_JPEG;
        ImageCapture.Builder captureBuilder = new ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setJpegQuality(100)
                .setOutputFormat(outputFormat)
                .setTargetRotation(Surface.ROTATION_0)
                .setResolutionSelector(captureSelector);
        if (physicalId != null) {
            new Camera2Interop.Extender<>(captureBuilder).setPhysicalCameraId(physicalId);
        }
        imageCapture = captureBuilder.build();

        ResolutionSelector analysisSelector = new ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(new ResolutionStrategy(new Size(640, 480),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build();
        ImageAnalysis.Builder analysisBuilder = new ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setTargetRotation(Surface.ROTATION_0)
                .setResolutionSelector(analysisSelector);
        if (physicalId != null) {
            new Camera2Interop.Extender<>(analysisBuilder).setPhysicalCameraId(physicalId);
        }
        analysis = analysisBuilder.build();
        analysis.setAnalyzer(analysisExecutor, this::analyze);

        camera = cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture,
                analysis);
    }

    private void onSurfaceRequested(SurfaceRequest request) {
        SurfaceTextureHolder holder = surfaceTextureHolder;
        if (holder == null) {
            request.willNotProvideSurface();
            return;
        }
        Size resolution = request.getResolution();
        holder.texture.setDefaultBufferSize(resolution.getWidth(), resolution.getHeight());
        Surface surface = new Surface(holder.texture);
        listener.onPreviewGeometry(resolution.getWidth(), resolution.getHeight(), 0, true);
        request.setTransformationInfoListener(context.getMainExecutor(), info ->
                listener.onPreviewGeometry(resolution.getWidth(), resolution.getHeight(),
                        info.getRotationDegrees(), info.hasCameraTransform()));
        request.provideSurface(surface, context.getMainExecutor(), result ->
                surface.release());
    }

    private void discoverLenses() {
        lenses.clear();
        try {
            List<CameraInfo> available = cameraProvider.getAvailableCameraInfos();
            List<CameraInfo> defaultBacks = CameraSelector.DEFAULT_BACK_CAMERA.filter(available);
            CameraInfo mainInfo = defaultBacks.isEmpty() ? null : defaultBacks.get(0);
            CameraSelector mainSelector = mainInfo != null
                    ? mainInfo.getCameraSelector()
                    : CameraSelector.DEFAULT_BACK_CAMERA;
            lenses.add(new LensOption("主摄", mainSelector, null));

            CameraInfo bestTele = null;
            CameraSelector bestTeleSelector = null;
            String bestTelePhysicalId = null;
            String bestTeleParentId = null;
            float mainEquivalent = mainInfo != null ? equivalentFocalLength(mainInfo) : 0f;
            float bestEquivalent = mainEquivalent;

            if (mainInfo != null) {
                try {
                    Set<CameraInfo> physicals = mainInfo.getPhysicalCameraInfos();
                    for (CameraInfo physical : physicals) {
                        float eq = equivalentFocalLength(physical);
                        Log.d(TAG, "physical id=" + cameraId(physical) + " eq=" + eq);
                        if (eq > bestEquivalent * 1.35f) {
                            bestEquivalent = eq;
                            bestTele = physical;
                            bestTelePhysicalId = cameraId(physical);
                            bestTeleParentId = cameraId(mainInfo);
                        }
                    }
                } catch (Exception e) {
                    Log.d(TAG, "No physical camera info: " + e.getMessage());
                }
            }

            for (CameraInfo info : available) {
                try {
                    if (info == mainInfo || info.getLensFacing() != CameraSelector.LENS_FACING_BACK) {
                        continue;
                    }
                    // Physical camera infos are not independently bindable; only top-level
                    // (standalone logical) cameras are considered here.
                    info.getIntrinsicZoomRatio();
                    float eq = equivalentFocalLength(info);
                    Log.d(TAG, "back camera id=" + cameraId(info) + " eq=" + eq
                            + " intrinsic=" + info.getIntrinsicZoomRatio());
                    if (eq > bestEquivalent * 1.35f) {
                        bestEquivalent = eq;
                        bestTele = info;
                        bestTeleSelector = info.getCameraSelector();
                        bestTelePhysicalId = null;
                        bestTeleParentId = null;
                    }
                } catch (Exception e) {
                    Log.d(TAG, "skip camera info: " + e.getMessage());
                }
            }

            if (bestTele != null) {
                if (bestTelePhysicalId != null) {
                    final String parentId = bestTeleParentId;
                    final String physicalId = bestTelePhysicalId;
                    CameraSelector selector = new CameraSelector.Builder()
                            .addCameraFilter(cameraInfos -> {
                                List<CameraInfo> result = new ArrayList<>();
                                for (CameraInfo info : cameraInfos) {
                                    try {
                                        if (parentId != null) {
                                            if (parentId.equals(cameraId(info))) result.add(info);
                                        } else if (info.getLensFacing()
                                                == CameraSelector.LENS_FACING_BACK) {
                                            result.add(info);
                                        }
                                    } catch (Exception ignored) {
                                    }
                                }
                                return result;
                            })
                            .setPhysicalCameraId(physicalId)
                            .build();
                    lenses.add(new LensOption("长焦", selector, physicalId));
                } else if (bestTeleSelector != null) {
                    lenses.add(new LensOption("长焦", bestTeleSelector, null));
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Lens discovery failed", e);
        }
        if (lensIndex >= lenses.size()) lensIndex = 0;
        if (preferredLensIndex >= 0 && preferredLensIndex < lenses.size()) {
            lensIndex = preferredLensIndex;
        }
        if (lenses.isEmpty()) {
            lenses.add(new LensOption("主摄", CameraSelector.DEFAULT_BACK_CAMERA, null));
        }
        notifyLensSelection();
    }

    private float equivalentFocalLength(CameraInfo info) {
        try {
            Camera2CameraInfo camera2Info = Camera2CameraInfo.from(info);
            float[] focalLengths = camera2Info.getCameraCharacteristic(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            SizeF sensorSize = camera2Info.getCameraCharacteristic(
                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            if (focalLengths == null || focalLengths.length == 0 || sensorSize == null) return 0f;
            float maxFocal = 0f;
            for (float f : focalLengths) maxFocal = Math.max(maxFocal, f);
            float diagonal = (float) Math.sqrt(sensorSize.getWidth() * sensorSize.getWidth()
                    + sensorSize.getHeight() * sensorSize.getHeight());
            if (diagonal <= 0f) return 0f;
            return maxFocal * 43.27f / diagonal;
        } catch (Exception e) {
            return 0f;
        }
    }

    private String cameraId(CameraInfo info) {
        try {
            return Camera2CameraInfo.from(info).getCameraId();
        } catch (Exception e) {
            return "?";
        }
    }

    private void notifyLensSelection() {
        List<String> labels = new ArrayList<>();
        for (LensOption lens : lenses) labels.add(lens.label);
        listener.onLensOptionsChanged(Collections.unmodifiableList(labels), lensIndex);
    }

    void selectNextLens() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(this::selectNextLens);
            return;
        }
        if (lenses.size() < 2) return;
        lensIndex = (lensIndex + 1) % lenses.size();
        if (!started || cameraProvider == null || surfaceTextureHolder == null) {
            notifyLensSelection();
            return;
        }
        bindWithFallback();
    }

    List<String> getLensLabels() {
        List<String> labels = new ArrayList<>();
        for (LensOption lens : lenses) labels.add(lens.label);
        return labels;
    }

    void sampleMask() {
        pendingMaskSample.set(true);
    }

    /**
     * Samples the next analysis frame's centre as a grey card and derives a final per-channel
     * white-balance correction. The calibration is applied after the normal colour pipeline.
     */
    void sampleCalibration() {
        pendingCalibration.set(true);
    }

    /**
     * Tap-to-focus on the displayed preview. The caller provides the tap position in the
     * camera's full display-oriented FOV coordinate space (not the letterboxed view). This lets
     * the caller compensate for fit/fill scaling without duplicating CameraX's sensor mapping.
     */
    void focusAt(Display display, float imageX, float imageY, float fovWidth, float fovHeight) {
        Camera current = camera;
        if (current == null || display == null) return;
        try {
            DisplayOrientedMeteringPointFactory factory = new DisplayOrientedMeteringPointFactory(
                    display, current.getCameraInfo(), fovWidth, fovHeight);
            MeteringPoint point = factory.createPoint(imageX, imageY);
            FocusMeteringAction action = new FocusMeteringAction.Builder(
                    point, FocusMeteringAction.FLAG_AF).build();
            current.getCameraControl().startFocusAndMetering(action);
        } catch (Exception e) {
            Log.w(TAG, "focusAt failed", e);
        }
    }

    void resetLiveToneTiming() {
        lastLiveToneAt = 0L;
    }

    void setAeAwbLocked(boolean locked) {
        aeAwbLocked = locked;
        applyAeAwbLock(locked);
    }

    private void applyAeAwbLock(boolean locked) {
        Camera current = camera;
        if (current == null) return;
        try {
            CaptureRequestOptions options = new CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, locked)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, locked)
                    .build();
            Camera2CameraControl.from(current.getCameraControl())
                    .setCaptureRequestOptions(options);
        } catch (Exception e) {
            Log.w(TAG, "AE/AWB lock failed", e);
        }
    }

    void takePhoto(PhotoCallback callback) {
        ImageCapture capture = imageCapture;
        if (capture == null) {
            mainHandler.post(() -> callback.onError("相机未就绪"));
            return;
        }
        int mode = params.captureMode;
        if (boundCaptureMode != mode) {
            mainHandler.post(() -> callback.onError("保存格式正在切换，请稍后重试"));
            return;
        }
        if (mode != FilmParams.CAPTURE_JPEG) {
            takeRawJpegPhoto(capture, callback);
            return;
        }
        final long startedAt = SystemClock.elapsedRealtime();
        try {
            capture.takePicture(captureExecutor, new ImageCapture.OnImageCapturedCallback() {
                @Override
                public void onCaptureSuccess(ImageProxy image) {
                    try {
                        byte[] jpeg = copyJpeg(image);
                        int rotation = image.getImageInfo().getRotationDegrees();
                        Log.d("FilmPerf", "JPEG capture latency "
                                + (SystemClock.elapsedRealtime() - startedAt) + "ms, "
                                + jpeg.length + " bytes");
                        mainHandler.post(() -> callback.onSuccess(jpeg, rotation, null));
                    } catch (Exception e) {
                        mainHandler.post(() -> callback.onError("照片读取失败：" + e.getMessage()));
                    } finally {
                        image.close();
                    }
                }

                @Override
                public void onError(ImageCaptureException exception) {
                    mainHandler.post(() -> callback.onError("拍照失败：" + exception.getMessage()));
                }
            });
        } catch (Exception e) {
            mainHandler.post(() -> callback.onError("拍照失败：" + e.getMessage()));
        }
    }

    /**
     * RAW / dual-format capture. CameraX requires file outputs for RAW_JPEG; the JPEG file is
     * still needed for the in-app positive preview, while the DNG file is the archival output.
     */
    private void takeRawJpegPhoto(ImageCapture capture, PhotoCallback callback) {
        String stamp = String.valueOf(System.nanoTime());
        File jpegFile = new File(context.getCacheDir(), "capture_" + stamp + ".jpg");
        File dngFile = new File(context.getCacheDir(), "capture_" + stamp + ".dng");
        ImageCapture.OutputFileOptions rawOptions =
                new ImageCapture.OutputFileOptions.Builder(dngFile).build();
        ImageCapture.OutputFileOptions jpegOptions =
                new ImageCapture.OutputFileOptions.Builder(jpegFile).build();
        final long startedAt = SystemClock.elapsedRealtime();
        AtomicInteger pending = new AtomicInteger(2);
        AtomicBoolean failed = new AtomicBoolean(false);
        try {
            capture.takePicture(rawOptions, jpegOptions, captureExecutor,
                    new ImageCapture.OnImageSavedCallback() {
                        @Override
                        public void onImageSaved(ImageCapture.OutputFileResults results) {
                            if (failed.get()) return;
                            if (pending.decrementAndGet() != 0) return;
                            try {
                                byte[] jpeg = Files.readAllBytes(jpegFile.toPath());
                                int rotation = rotationFromJpegExif(jpegFile);
                                Log.d("FilmPerf", "RAW+JPEG capture latency "
                                        + (SystemClock.elapsedRealtime() - startedAt) + "ms, DNG="
                                        + dngFile.length() + " bytes, JPEG=" + jpeg.length
                                        + " bytes");
                                // The JPEG temp file only feeds the preview pipeline; the DNG file
                                // stays alive until the confirmation screen closes.
                                if (!jpegFile.delete()) {
                                    Log.w(TAG, "Could not delete temp RAW JPEG");
                                }
                                mainHandler.post(() -> callback.onSuccess(jpeg, rotation, dngFile));
                            } catch (Exception e) {
                                failed.set(true);
                                deleteQuietly(jpegFile);
                                deleteQuietly(dngFile);
                                mainHandler.post(() ->
                                        callback.onError("RAW 文件读取失败：" + e.getMessage()));
                            }
                        }

                        @Override
                        public void onError(ImageCaptureException exception) {
                            if (!failed.compareAndSet(false, true)) return;
                            deleteQuietly(jpegFile);
                            deleteQuietly(dngFile);
                            mainHandler.post(() ->
                                    callback.onError("RAW 拍照失败：" + exception.getMessage()));
                        }
                    });
        } catch (Exception e) {
            deleteQuietly(jpegFile);
            deleteQuietly(dngFile);
            mainHandler.post(() -> callback.onError("RAW 拍照失败：" + e.getMessage()));
        }
    }

    private int rotationFromJpegExif(File jpegFile) {
        try {
            ExifInterface exif = new ExifInterface(jpegFile.getAbsolutePath());
            int orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            switch (orientation) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    return 90;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    return 180;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    return 270;
                default:
                    return 0;
            }
        } catch (IOException e) {
            Log.w(TAG, "Unable to read JPEG rotation", e);
            return 0;
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private byte[] copyJpeg(ImageProxy image) {
        ImageProxy.PlaneProxy[] planes = image.getPlanes();
        if (planes == null || planes.length == 0) throw new IllegalStateException("Empty image");
        ByteBuffer buffer = planes[0].getBuffer();
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }

    private void analyze(ImageProxy image) {
        try {
            if (image.getFormat() != ImageFormat.YUV_420_888) return;
            ImageProxy.PlaneProxy[] planes = image.getPlanes();
            if (planes.length < 3) return;
            YuvSource source = new YuvSource(planes, image.getWidth(), image.getHeight());

            if (pendingMaskSample.getAndSet(false)) {
                sampleMask(source);
            }
            if (pendingCalibration.getAndSet(false)) {
                sampleCalibration(source);
            }
            if (params.filterEnabled && params.autoTone) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastLiveToneAt >= LIVE_TONE_INTERVAL_MS) {
                    lastLiveToneAt = now;
                    updateLiveTone(source);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "analysis failed", e);
        } finally {
            image.close();
        }
    }

    private void sampleCalibration(YuvSource source) {
        if (!params.filterEnabled) {
            mainHandler.post(() -> listener.onCalibrationFailed("请先打开滤镜再校准"));
            return;
        }
        if (params.autoTone) {
            updateLiveTone(source);
        }
        int width = source.width;
        int height = source.height;
        int sample = Math.min(20, Math.min(width, height));
        int startX = Math.max(0, width / 2 - sample / 2);
        int startY = Math.max(0, height / 2 - sample / 2);
        double outR = 0;
        double outG = 0;
        double outB = 0;
        int count = 0;
        for (int y = startY; y < startY + sample; y += 2) {
            for (int x = startX; x < startX + sample; x += 2) {
                int rgb = source.getRgb(x, y);
                float[] processed = liveProcessPixel(
                        ((rgb >> 16) & 0xff) / 255f,
                        ((rgb >> 8) & 0xff) / 255f,
                        (rgb & 0xff) / 255f);
                outR += processed[0];
                outG += processed[1];
                outB += processed[2];
                count++;
            }
        }
        if (count == 0) {
            mainHandler.post(() -> listener.onCalibrationFailed("没有采集到画面"));
            return;
        }
        float r = (float) (outR / count);
        float g = (float) (outG / count);
        float b = (float) (outB / count);
        float luma = r * 0.299f + g * 0.587f + b * 0.114f;
        if (Math.min(r, Math.min(g, b)) < 0.02f || Math.max(r, Math.max(g, b)) > 0.98f
                || luma < 0.06f) {
            mainHandler.post(() -> listener.onCalibrationFailed(
                    "画面太暗或过曝，请让灰卡居中后再试"));
            return;
        }
        float gainR = clamp01Range(luma / Math.max(r, 0.001f), 0.5f, 2f);
        float gainG = clamp01Range(luma / Math.max(g, 0.001f), 0.5f, 2f);
        float gainB = clamp01Range(luma / Math.max(b, 0.001f), 0.5f, 2f);
        mainHandler.post(() -> listener.onCalibrationDone(gainR, gainG, gainB));
    }

    private float[] liveProcessPixel(float r, float g, float b) {
        float mr = Math.max(params.liveMaskR, 0.02f);
        float mg = Math.max(params.liveMaskG, 0.02f);
        float mb = Math.max(params.liveMaskB, 0.02f);
        float vr = ColorPipeline.clamp01(1f - Math.max(r, 0.002f) / mr);
        float vg = ColorPipeline.clamp01(1f - Math.max(g, 0.002f) / mg);
        float vb = ColorPipeline.clamp01(1f - Math.max(b, 0.002f) / mb);
        vr = ColorPipeline.clamp01(vr * params.liveGainR);
        vg = ColorPipeline.clamp01(vg * params.liveGainG);
        vb = ColorPipeline.clamp01(vb * params.liveGainB);
        vr = (float) Math.pow(vr, 1f / Math.max(params.liveGammaR, 0.1f));
        vg = (float) Math.pow(vg, 1f / Math.max(params.liveGammaG, 0.1f));
        vb = (float) Math.pow(vb, 1f / Math.max(params.liveGammaB, 0.1f));
        vr = ColorPipeline.clamp01((vr - params.liveLowR)
                / Math.max(params.liveHighR - params.liveLowR, 0.08f));
        vg = ColorPipeline.clamp01((vg - params.liveLowG)
                / Math.max(params.liveHighG - params.liveLowG, 0.08f));
        vb = ColorPipeline.clamp01((vb - params.liveLowB)
                / Math.max(params.liveHighB - params.liveLowB, 0.08f));
        vr = (float) Math.pow(vr, params.filmCurve);
        vg = (float) Math.pow(vg, params.filmCurve);
        vb = (float) Math.pow(vb, params.filmCurve);
        float denom = Math.max(params.white - params.black, 0.01f);
        vr = ColorPipeline.clamp01((vr - params.black) / denom);
        vg = ColorPipeline.clamp01((vg - params.black) / denom);
        vb = ColorPipeline.clamp01((vb - params.black) / denom);
        vr = (float) Math.pow(vr, 1f / Math.max(params.gamma, 0.1f));
        vg = (float) Math.pow(vg, 1f / Math.max(params.gamma, 0.1f));
        vb = (float) Math.pow(vb, 1f / Math.max(params.gamma, 0.1f));
        float luma = vr * 0.299f + vg * 0.587f + vb * 0.114f;
        // Measure the chromatic balance with full saturation; a monochrome preview must not
        // make the grey-card calibration collapse to neutral gains.
        float sat = 1f;
        return new float[]{
                ColorPipeline.clamp01(luma + (vr - luma) * sat),
                ColorPipeline.clamp01(luma + (vg - luma) * sat),
                ColorPipeline.clamp01(luma + (vb - luma) * sat)
        };
    }

    private static float clamp01Range(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private void sampleMask(YuvSource source) {
        int width = source.width;
        int height = source.height;
        int sample = Math.min(20, Math.min(width, height));
        int startX = Math.max(0, width / 2 - sample / 2);
        int startY = Math.max(0, height / 2 - sample / 2);
        long red = 0;
        long green = 0;
        long blue = 0;
        int count = 0;
        for (int y = startY; y < startY + sample; y += 2) {
            for (int x = startX; x < startX + sample; x += 2) {
                int rgb = source.getRgb(x, y);
                red += (rgb >> 16) & 0xff;
                green += (rgb >> 8) & 0xff;
                blue += rgb & 0xff;
                count++;
            }
        }
        if (count == 0) return;
        int rAvg = Math.round(red / (float) count);
        int gAvg = Math.round(green / (float) count);
        int bAvg = Math.round(blue / (float) count);
        int rMask = Math.min(255, Math.max(80, rAvg));
        int gMask = Math.min(245, Math.max(60, gAvg));
        int bMask = Math.min(230, Math.max(45, bAvg));
        if (rMask < gMask + 8) rMask = Math.min(255, gMask + 8);
        if (gMask < bMask + 8) gMask = Math.min(245, bMask + 8);
        params.maskR = rMask / 255f;
        params.maskG = gMask / 255f;
        params.maskB = bMask / 255f;
        if (!params.autoTone) {
            params.liveMaskR = params.maskR;
            params.liveMaskG = params.maskG;
            params.liveMaskB = params.maskB;
        }
        final int fr = rAvg;
        final int fg = gAvg;
        final int fb = bAvg;
        mainHandler.post(() -> listener.onMaskSampled(fr, fg, fb));
    }

    private void updateLiveTone(YuvSource source) {
        RgbSamples samples = ImageSampler.sample(source, source.width, source.height, 4000, 3200);
        ToneStats tone = ColorPipeline.estimateToneStats(samples,
                Math.max(params.maskR, 0.05f), Math.max(params.maskG, 0.05f),
                Math.max(params.maskB, 0.05f), 0.65f, 12, 0.004f, 0.996f);
        if (!params.autoTone) return;
        float smooth = 0.18f;
        params.liveMaskR = mix(params.liveMaskR, tone.maskR, smooth);
        params.liveMaskG = mix(params.liveMaskG, tone.maskG, smooth);
        params.liveMaskB = mix(params.liveMaskB, tone.maskB, smooth);
        params.liveGainR = mix(params.liveGainR, tone.gainR, smooth);
        params.liveGainG = mix(params.liveGainG, tone.gainG, smooth);
        params.liveGainB = mix(params.liveGainB, tone.gainB, smooth);
        params.liveGammaR = mix(params.liveGammaR, tone.gammaR, smooth);
        params.liveGammaG = mix(params.liveGammaG, tone.gammaG, smooth);
        params.liveGammaB = mix(params.liveGammaB, tone.gammaB, smooth);
        params.liveLowR = mix(params.liveLowR, tone.lowR, smooth);
        params.liveLowG = mix(params.liveLowG, tone.lowG, smooth);
        params.liveLowB = mix(params.liveLowB, tone.lowB, smooth);
        params.liveHighR = mix(params.liveHighR, tone.highR, smooth);
        params.liveHighG = mix(params.liveHighG, tone.highG, smooth);
        params.liveHighB = mix(params.liveHighB, tone.highB, smooth);
    }

    private static float mix(float a, float b, float amount) {
        return a + (b - a) * amount;
    }

    void release() {
        released = true;
        stop();
        analysisExecutor.shutdown();
        captureExecutor.shutdown();
        try {
            analysisExecutor.awaitTermination(500, TimeUnit.MILLISECONDS);
            captureExecutor.awaitTermination(500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Random-access RGB reader for a YUV_420_888 image, including non-contiguous strides. */
    private static final class YuvSource implements RgbSource {
        final int width;
        final int height;
        private final ByteBuffer yBuffer;
        private final ByteBuffer uBuffer;
        private final ByteBuffer vBuffer;
        private final int yRowStride;
        private final int yPixelStride;
        private final int uRowStride;
        private final int uPixelStride;
        private final int vRowStride;
        private final int vPixelStride;

        YuvSource(ImageProxy.PlaneProxy[] planes, int width, int height) {
            this.width = width;
            this.height = height;
            yBuffer = planes[0].getBuffer();
            uBuffer = planes[1].getBuffer();
            vBuffer = planes[2].getBuffer();
            yRowStride = planes[0].getRowStride();
            yPixelStride = planes[0].getPixelStride();
            uRowStride = planes[1].getRowStride();
            uPixelStride = planes[1].getPixelStride();
            vRowStride = planes[2].getRowStride();
            vPixelStride = planes[2].getPixelStride();
        }

        @Override
        public int getRgb(int x, int y) {
            int yIndex = y * yRowStride + x * yPixelStride;
            int uvRow = y >> 1;
            int uvCol = x >> 1;
            int uIndex = uvRow * uRowStride + uvCol * uPixelStride;
            int vIndex = uvRow * vRowStride + uvCol * vPixelStride;
            int yValue = yBuffer.get(yIndex) & 0xff;
            int u = (uBuffer.get(uIndex) & 0xff) - 128;
            int v = (vBuffer.get(vIndex) & 0xff) - 128;
            int c = yValue - 16;
            int r = clamp((298 * c + 409 * v + 128) >> 8);
            int g = clamp((298 * c - 100 * u - 208 * v + 128) >> 8);
            int b = clamp((298 * c + 516 * u + 128) >> 8);
            return (r << 16) | (g << 8) | b;
        }

        private static int clamp(int value) {
            if (value < 0) return 0;
            if (value > 255) return 255;
            return value;
        }
    }
}
