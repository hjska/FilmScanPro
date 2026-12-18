package com.filmscan.pro;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** FilmScan Pro main screen and photo review flow. */
public class MainActivity extends ComponentActivity {
    private static final int REQ_CAMERA = 10;

    private final FilmParams params = new FilmParams();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ExecutorService photoExecutor;

    private FrameLayout root;
    private FilmView filmView;
    private CameraController cameraController;
    private TextView status;
    private Button filterButton;
    private Button lensButton;
    private Button lockButton;
    private Button formatButton;
    private boolean rawSupported;
    private Button autoToneButton;
    private Button fitButton;
    private Button presetButton;
    private int presetIndex;
    private LinearLayout controls;
    private LinearLayout controlsContent;

    private boolean controlsVisible;
    private boolean activityResumed;
    private boolean paused = true;
    private boolean cameraScreenBuilt;
    private boolean destroying;
    private boolean aeAwbLocked;
    private List<String> lensLabels = new ArrayList<>();
    private int lensIndex;
    private int preferredLensIndex;

    private boolean photoStarting;
    private boolean photoSaving;
    private boolean photoResetZoomOnNextRender;
    private int photoRequestGeneration;
    private FrameLayout overlay;
    private ZoomImageView photoImageView;
    private Bitmap photoRendered;
    private Bitmap photoOriginal;
    private HistogramView photoHistogram;
    private PhotoSession photoSession;
    private LinearLayout photoPreviewControls;
    private LinearLayout photoSliderContent;
    private Button photoAutoToneButton;
    private Button photoTuneButton;
    private boolean photoPanelVisible;
    private int photoRenderGeneration;
    private boolean pendingPhotoToneDirty;
    private final Runnable photoRenderRunnable = this::dispatchPhotoRender;

    private LinearLayout cropOverlay;
    private CropOverlayView cropView;
    private Bitmap cropSourceBitmap;
    private float[] cropWorkingQuad;
    private int cropAspectMode;
    private Button cropAspectButton;
    private int cropRenderGeneration;
    private GuideView guideView;
    private Button guideButton;
    private int guideMode;

    private FrameLayout busyOverlay;
    private CameraController.Listener cameraListener;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        photoExecutor = Executors.newSingleThreadExecutor(
                r -> new Thread(r, "film-photo"));
        Prefs.load(this, params);
        preferredLensIndex = Prefs.getLensIndex(this);
        guideMode = Prefs.getGuideMode(this);
        presetIndex = detectPresetIndex();
        cameraListener = createCameraListener();

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            applyRootInsets(insets);
            return insets;
        });
        // Android 17's PhoneWindow#getInsetsController() dereferences the decor view; make sure
        // the content/decor exists before configuring the window. Configuring before
        // setContentView() caused an immediate NullPointerException on Android 17.
        configureWindow();
        root.requestApplyInsets();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleBack();
            }
        });

        cleanupCache();
        if (hasCameraPermission()) {
            showCameraScreen();
        } else {
            showPermissionScreen();
            requestCameraPermission();
        }
    }

    private CameraController.Listener createCameraListener() {
        return new CameraController.Listener() {
            @Override
            public void onPreviewGeometry(int width, int height, int rotationDegrees,
                                          boolean hasCameraTransform) {
                mainHandler.post(() -> {
                    if (filmView != null) {
                        filmView.setPreviewGeometry(width, height, rotationDegrees,
                                hasCameraTransform);
                    }
                    if (guideView != null) {
                        guideView.setPreviewGeometry(width, height, rotationDegrees);
                    }
                    setStatusNormal();
                });
            }

            @Override
            public void onMaskSampled(int r, int g, int b) {
                mainHandler.post(() -> {
                    Prefs.save(MainActivity.this, params);
                    Toast.makeText(MainActivity.this,
                            "已采集中心色罩 RGB " + r + "/" + g + "/" + b,
                            Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onLensOptionsChanged(List<String> labels, int selectedIndex) {
                mainHandler.post(() -> {
                    lensLabels = new ArrayList<>(labels);
                    lensIndex = selectedIndex;
                    updateLensButton();
                    Prefs.saveLensIndex(MainActivity.this, selectedIndex);
                });
            }

            @Override
            public void onCalibrationDone(float r, float g, float b) {
                mainHandler.post(() -> {
                    params.calR = r;
                    params.calG = g;
                    params.calB = b;
                    Prefs.save(MainActivity.this, params);
                    if (filmView != null) filmView.requestRender();
                    Toast.makeText(MainActivity.this,
                            "白平衡已校准；长按“校准”可清除", Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onCalibrationFailed(String message) {
                mainHandler.post(() -> Toast.makeText(MainActivity.this, message,
                        Toast.LENGTH_SHORT).show());
            }

            @Override
            public void onCaptureModeSupport(boolean supported) {
                mainHandler.post(() -> {
                    rawSupported = supported;
                    updateFormatButton();
                    Prefs.save(MainActivity.this, params);
                });
            }

            @Override
            public void onCaptureModeFallback(String message) {
                mainHandler.post(() -> {
                    updateFormatButton();
                    Prefs.save(MainActivity.this, params);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onCameraError(String message) {
                mainHandler.post(() -> showCameraError(message));
            }
        };
    }

    // ---------------------------------------------------------------------------------------
    // Window / insets
    // ---------------------------------------------------------------------------------------

    private void configureWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setNavigationBarContrastEnforced(false);
        }
        hideSystemBars();
    }

    private void hideSystemBars() {
        Window window = getWindow();
        if (window == null || window.peekDecorView() == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.statusBars()
                        | WindowInsets.Type.navigationBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    private void applyRootInsets(WindowInsets insets) {
        int top;
        int bottom;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.graphics.Insets i = insets.getInsets(
                    WindowInsets.Type.systemBars()
                            | WindowInsets.Type.displayCutout()
                            | WindowInsets.Type.systemGestures());
            top = i.top;
            bottom = i.bottom;
        } else {
            top = Math.max(insets.getSystemWindowInsetTop(), insets.getStableInsetTop());
            bottom = Math.max(insets.getSystemWindowInsetBottom(), insets.getStableInsetBottom());
            DisplayCutout cutout = insets.getDisplayCutout();
            if (cutout != null) {
                top = Math.max(top, cutout.getSafeInsetTop());
                bottom = Math.max(bottom, cutout.getSafeInsetBottom());
            }
        }
        if (root != null) root.setPadding(0, top, 0, bottom);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    // ---------------------------------------------------------------------------------------
    // Permissions and screens
    // ---------------------------------------------------------------------------------------

    private boolean hasCameraPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestCameraPermission() {
        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_CAMERA) return;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            if (!cameraScreenBuilt) {
                showCameraScreen();
            } else if (filmView != null) {
                filmView.requestSurfaceReady();
            }
        } else {
            showPermissionScreen();
        }
    }

    private void showPermissionScreen() {
        if (cameraController != null) cameraController.stop();
        if (filmView != null) {
            filmView.onPause();
            filmView = null;
        }
        cameraScreenBuilt = false;
        controlsVisible = false;
        discardOverlayForScreenChange();

        root.removeAllViews();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(32), dp(32), dp(32), dp(32));

        TextView title = new TextView(this);
        title.setText("FilmScan Pro");
        title.setTextColor(Color.WHITE);
        title.setTextSize(28);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView desc = new TextView(this);
        desc.setText("需要相机权限，用于实时预览底片并处理为正片效果。\n如果之前拒绝过，请在系统设置中允许相机权限。");
        desc.setTextColor(0xFFE0E0E0);
        desc.setTextSize(15);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
        descLp.topMargin = dp(16);
        box.addView(desc, descLp);

        Button grant = actionButton("授予相机权限");
        grant.setOnClickListener(v -> requestCameraPermission());
        LinearLayout.LayoutParams grantLp = new LinearLayout.LayoutParams(dp(220), dp(52));
        grantLp.topMargin = dp(28);
        grantLp.gravity = Gravity.CENTER;
        box.addView(grant, grantLp);

        Button settings = actionButton("打开系统设置");
        settings.setOnClickListener(v -> openAppSettings());
        LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(dp(220), dp(52));
        settingsLp.topMargin = dp(12);
        settingsLp.gravity = Gravity.CENTER;
        box.addView(settings, settingsLp);

        root.addView(box, new FrameLayout.LayoutParams(-1, -1));
    }

    private void openAppSettings() {
        Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        startActivity(intent);
    }

    private void showCameraScreen() {
        if (cameraScreenBuilt) {
            if (filmView != null && activityResumed) {
                filmView.onResume();
                filmView.requestSurfaceReady();
            }
            return;
        }
        if (!hasCameraPermission()) {
            showPermissionScreen();
            return;
        }
        if (cameraController == null) {
            cameraController = new CameraController(this, this, params, cameraListener,
                    preferredLensIndex);
        }

        root.removeAllViews();
        filmView = new FilmView(this, params);
        filmView.setSurfaceReadyListener(this::onFilmSurfaceReady);
        filmView.setTapListener(this::onPreviewTap);
        root.addView(filmView, new FrameLayout.LayoutParams(-1, -1));

        guideView = new GuideView(this);
        guideView.setPreviewGeometry(1080, 1440, 0);
        guideView.setFitPreview(params.fitPreview);
        guideView.setGuideMode(guideMode);
        root.addView(guideView, new FrameLayout.LayoutParams(-1, -1));

        ReticleView reticle = new ReticleView(this);
        root.addView(reticle, new FrameLayout.LayoutParams(-1, -1));

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(13);
        status.setPadding(dp(10), dp(9), dp(10), dp(9));
        status.setBackground(makeRound(0x77000000, dp(12)));
        status.setText("FilmScan Pro\n4:3 清晰模式");
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(dp(120), -2);
        statusLp.leftMargin = dp(18);
        statusLp.topMargin = dp(14);
        root.addView(status, statusLp);
        setStatusNormal();

        // One compact horizontal row keeps all three tools inside the letterboxed top band
        // on a 4:3 fit preview (the old vertical stack overlapped the image).
        LinearLayout topTools = new LinearLayout(this);
        topTools.setOrientation(LinearLayout.HORIZONTAL);
        topTools.setGravity(Gravity.CENTER_VERTICAL);

        filterButton = smallButton("滤镜");
        filterButton.setTextSize(11);
        filterButton.setOnClickListener(v -> toggleFilter());
        topTools.addView(filterButton, topButtonLp());

        lensButton = smallButton("主摄");
        lensButton.setTextSize(11);
        lensButton.setOnClickListener(v -> switchLens());
        topTools.addView(lensButton, topButtonLp());

        lockButton = smallButton("锁定");
        lockButton.setTextSize(11);
        lockButton.setOnClickListener(v -> toggleLock());
        topTools.addView(lockButton, topButtonLp());

        formatButton = smallButton("JPG");
        formatButton.setTextSize(11);
        formatButton.setOnClickListener(v -> cycleCaptureMode());
        formatButton.setVisibility(View.GONE);
        topTools.addView(formatButton, topButtonLp());

        FrameLayout.LayoutParams toolsLp = new FrameLayout.LayoutParams(-2, -2);
        toolsLp.gravity = Gravity.RIGHT | Gravity.TOP;
        toolsLp.rightMargin = dp(18);
        toolsLp.topMargin = dp(14);
        root.addView(topTools, toolsLp);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setGravity(Gravity.CENTER);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(-1, dp(108));
        bottomLp.gravity = Gravity.BOTTOM;
        bottomLp.bottomMargin = dp(12);
        root.addView(bottom, bottomLp);

        Button sampleBottom = pillButton("采集色罩");
        sampleBottom.setOnClickListener(v -> sampleMask());
        sampleBottom.setOnLongClickListener(v -> {
            resetMaskToDefault();
            return true;
        });
        bottom.addView(sampleBottom);

        Button shutter = new Button(this);
        shutter.setText("");
        shutter.setBackground(makeCircle(0x55FFFFFF, 0xEEFFFFFF));
        LinearLayout.LayoutParams shutterLp = new LinearLayout.LayoutParams(dp(76), dp(76));
        shutterLp.leftMargin = dp(18);
        shutterLp.rightMargin = dp(18);
        shutter.setOnClickListener(v -> {
            if (canCapture()) takePhoto();
        });
        // Video recording was removed; consume long-presses so they do not take a photo either.
        shutter.setOnLongClickListener(v -> true);
        bottom.addView(shutter, shutterLp);

        Button paramsBottom = pillButton("参数");
        paramsBottom.setOnClickListener(v -> toggleControls());
        bottom.addView(paramsBottom);

        buildControlsPanel();
        root.addView(controls);

        updateFilterButton();
        updateMainToggles();
        updateLensButton();
        updateFormatButton();

        cameraScreenBuilt = true;
        if (activityResumed) {
            filmView.onResume();
            filmView.requestSurfaceReady();
        } else {
            filmView.requestSurfaceReady();
        }
    }

    private void onFilmSurfaceReady(android.graphics.SurfaceTexture surfaceTexture) {
        if (paused || destroying || !cameraScreenBuilt || cameraController == null) return;
        cameraController.start(surfaceTexture);
    }

    private void onPreviewTap(float viewX, float viewY) {
        if (paused || destroying || overlay != null || filmView == null
                || cameraController == null) {
            return;
        }
        int previewWidth = filmView.getPreviewWidth();
        int previewHeight = filmView.getPreviewHeight();
        if (previewWidth <= 0 || previewHeight <= 0) return;
        boolean swapped = filmView.getPreviewRotationDegrees() % 180 != 0;
        float fovWidth = swapped ? previewHeight : previewWidth;
        float fovHeight = swapped ? previewWidth : previewHeight;
        float viewWidth = filmView.getWidth();
        float viewHeight = filmView.getHeight();
        if (viewWidth <= 0f || viewHeight <= 0f) return;

        float scale = params.fitPreview
                ? Math.min(viewWidth / fovWidth, viewHeight / fovHeight)
                : Math.max(viewWidth / fovWidth, viewHeight / fovHeight);
        float displayWidth = fovWidth * scale;
        float displayHeight = fovHeight * scale;
        float offsetX = (viewWidth - displayWidth) / 2f;
        float offsetY = (viewHeight - displayHeight) / 2f;
        if (params.fitPreview) {
            if (viewX < offsetX || viewX > offsetX + displayWidth
                    || viewY < offsetY || viewY > offsetY + displayHeight) {
                return;
            }
        }
        float imageX = (viewX - offsetX) / scale;
        float imageY = (viewY - offsetY) / scale;
        imageX = Math.max(0f, Math.min(fovWidth, imageX));
        imageY = Math.max(0f, Math.min(fovHeight, imageY));
        Display display = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? getDisplay()
                : getWindowManager().getDefaultDisplay();
        cameraController.focusAt(display, imageX, imageY, fovWidth, fovHeight);
    }

    private void discardOverlayForScreenChange() {
        if (overlay != null) closePhotoOverlay();
        photoStarting = false;
        pictureRenderReset();
    }

    private void pictureRenderReset() {
        mainHandler.removeCallbacks(photoRenderRunnable);
        photoRenderGeneration++;
        pendingPhotoToneDirty = false;
    }

    // ---------------------------------------------------------------------------------------
    // Main controls
    // ---------------------------------------------------------------------------------------

    private void buildControlsPanel() {
        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(24), dp(16), dp(24), dp(12));
        controls.setBackground(makeRound(0xEE121216, dp(18)));
        controls.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(430));
        lp.gravity = Gravity.BOTTOM;
        lp.leftMargin = dp(18);
        lp.rightMargin = dp(18);
        lp.bottomMargin = dp(12);
        controls.setLayoutParams(lp);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("参数调节");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        title.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(42), 1));
        Button close = smallButton("关闭");
        close.setOnClickListener(v -> toggleControls(false));
        header.addView(close, new LinearLayout.LayoutParams(dp(78), dp(42)));
        controls.addView(header);

        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        autoToneButton = smallButton("自动:开");
        autoToneButton.setOnClickListener(v -> toggleAutoTone());
        quick.addView(autoToneButton, quickLp());
        fitButton = smallButton("适应");
        fitButton.setOnClickListener(v -> toggleFit());
        quick.addView(fitButton, quickLp());
        Button reset = smallButton("重置");
        reset.setOnClickListener(v -> resetMainParams());
        quick.addView(reset, quickLp());
        Button calibrate = smallButton("校准");
        calibrate.setOnClickListener(v -> startCalibration());
        calibrate.setOnLongClickListener(v -> {
            clearCalibration();
            return true;
        });
        quick.addView(calibrate, quickLp());
        controls.addView(quick, new LinearLayout.LayoutParams(-1, dp(44)));

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetButton = smallButton("预设: 标准");
        presetButton.setOnClickListener(v -> cyclePreset());
        presetRow.addView(presetButton, quickLp());
        Button resetMask = smallButton("重置色罩");
        resetMask.setOnClickListener(v -> resetMaskToDefault());
        presetRow.addView(resetMask, quickLp());
        guideButton = smallButton("构图框:关");
        guideButton.setOnClickListener(v -> cycleGuideMode());
        presetRow.addView(guideButton, quickLp());
        controls.addView(presetRow, new LinearLayout.LayoutParams(-1, dp(44)));
        updatePresetButton();
        updateGuideButton();

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        controlsContent = new LinearLayout(this);
        controlsContent.setOrientation(LinearLayout.VERTICAL);
        controlsContent.setPadding(0, dp(4), 0, dp(20));
        scroll.addView(controlsContent, new ScrollView.LayoutParams(-1, -2));
        controls.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        rebuildMainSliders();
    }

    private void rebuildMainSliders() {
        if (controlsContent == null) return;
        controlsContent.removeAllViews();
        addSlider(controlsContent, "Gamma / 曝光", 5, 35, Math.round(params.gamma * 10), true,
                v -> params.gamma = v / 10f, () -> onLiveParamChanged(false));
        addSlider(controlsContent, "Film Curve / 曲线", 10, 30,
                Math.round(params.filmCurve * 10), true,
                v -> params.filmCurve = v / 10f, () -> onLiveParamChanged(false));
        addSlider(controlsContent, "Black / 暗部", 0, 50, Math.round(params.black * 100), false,
                v -> params.black = v / 100f, () -> onLiveParamChanged(false));
        addSlider(controlsContent, "White / 亮部", 50, 100, Math.round(params.white * 100), false,
                v -> params.white = v / 100f, () -> onLiveParamChanged(false));
        addSlider(controlsContent, "Saturation / 饱和度", 0, 20,
                Math.round(params.saturation * 10), true,
                v -> params.saturation = v / 10f, () -> onLiveParamChanged(false));
        addSlider(controlsContent, "Mask Red / 红", 10, 255, Math.round(params.maskR * 255), false,
                v -> params.maskR = v / 255f, () -> onLiveParamChanged(true));
        addSlider(controlsContent, "Mask Green / 绿", 10, 255, Math.round(params.maskG * 255),
                false, v -> params.maskG = v / 255f, () -> onLiveParamChanged(true));
        addSlider(controlsContent, "Mask Blue / 蓝", 10, 255, Math.round(params.maskB * 255), false,
                v -> params.maskB = v / 255f, () -> onLiveParamChanged(true));
    }

    private void onLiveParamChanged(boolean maskChanged) {
        if (!maskChanged) markPresetCustom();
        if (maskChanged) {
            if (params.autoTone) {
                if (cameraController != null) cameraController.resetLiveToneTiming();
            } else {
                params.syncManualMaskToLive();
            }
        }
        if (filmView != null) filmView.requestRender();
    }

    private void markPresetCustom() {
        if (presetIndex != -1) {
            presetIndex = -1;
            updatePresetButton();
        }
    }

    private void updatePresetButton() {
        if (presetButton == null) return;
        String[] names = {"标准", "柔和", "黑白"};
        String name = presetIndex >= 0 && presetIndex < names.length
                ? names[presetIndex] : "自定义";
        presetButton.setText("预设: " + name);
    }

    private void cyclePreset() {
        applyPreset((presetIndex + 1) % 3);
    }

    private void applyPreset(int index) {
        switch (index) {
            case 0:
                params.gamma = 1.0f;
                params.filmCurve = 1.0f;
                params.black = 0.0f;
                params.white = 1.0f;
                params.saturation = 1.0f;
                params.monochrome = false;
                params.autoTone = true;
                break;
            case 1:
                params.gamma = 0.95f;
                params.filmCurve = 1.05f;
                params.black = 0.02f;
                params.white = 0.98f;
                params.saturation = 0.85f;
                params.monochrome = false;
                params.autoTone = true;
                break;
            case 2:
            default:
                params.gamma = 1.0f;
                params.filmCurve = 1.05f;
                params.black = 0.01f;
                params.white = 0.99f;
                params.saturation = 0.0f;
                params.monochrome = true;
                params.autoTone = true;
                break;
        }
        presetIndex = index;
        updatePresetButton();
        updateMainToggles();
        rebuildMainSliders();
        if (cameraController != null) cameraController.resetLiveToneTiming();
        Prefs.save(this, params);
        if (filmView != null) filmView.requestRender();
        String[] names = {"标准", "柔和", "黑白"};
        Toast.makeText(this, "已应用预设：" + names[index], Toast.LENGTH_SHORT).show();
    }

    private int detectPresetIndex() {
        if (!params.autoTone) return -1;
        if (near(params.gamma, 1f) && near(params.filmCurve, 1f)
                && near(params.black, 0f) && near(params.white, 1f)
                && near(params.saturation, 1f) && !params.monochrome) {
            return 0;
        }
        if (near(params.gamma, 0.95f) && near(params.filmCurve, 1.05f)
                && near(params.black, 0.02f) && near(params.white, 0.98f)
                && near(params.saturation, 0.85f) && !params.monochrome) {
            return 1;
        }
        if (near(params.gamma, 1f) && near(params.filmCurve, 1.05f)
                && near(params.black, 0.01f) && near(params.white, 0.99f)
                && near(params.saturation, 0f) && params.monochrome) {
            return 2;
        }
        return -1;
    }

    private static boolean near(float value, float expected) {
        return Math.abs(value - expected) < 0.006f;
    }

    private void toggleFilter() {
        params.filterEnabled = !params.filterEnabled;
        updateFilterButton();
        if (params.filterEnabled && cameraController != null) {
            cameraController.resetLiveToneTiming();
        }
        if (filmView != null) filmView.requestRender();
    }

    private void updateFilterButton() {
        if (filterButton != null) filterButton.setText(params.filterEnabled ? "滤镜" : "原片");
    }

    private void toggleAutoTone() {
        params.autoTone = !params.autoTone;
        markPresetCustom();
        if (params.autoTone) {
            if (cameraController != null) cameraController.resetLiveToneTiming();
        } else {
            params.applyManualLiveTone();
        }
        updateMainToggles();
        if (filmView != null) filmView.requestRender();
    }

    private void toggleFit() {
        params.fitPreview = !params.fitPreview;
        updateMainToggles();
        if (guideView != null) {
            guideView.setFitPreview(params.fitPreview);
        }
        if (filmView != null) filmView.requestRender();
    }

    private void resetMainParams() {
        params.resetAdjustments();
        presetIndex = detectPresetIndex();
        updatePresetButton();
        updateMainToggles();
        rebuildMainSliders();
        if (filmView != null) filmView.requestRender();
    }

    private void toggleLock() {
        aeAwbLocked = !aeAwbLocked;
        if (cameraController != null) cameraController.setAeAwbLocked(aeAwbLocked);
        if (lockButton != null) lockButton.setText(aeAwbLocked ? "已锁" : "锁定");
    }

    private void switchLens() {
        if (cameraController == null) return;
        int next = lensLabels.size() >= 2 ? (lensIndex + 1) % lensLabels.size() : lensIndex;
        String nextLabel = lensLabels.size() >= 2 ? lensLabels.get(next) : "";
        cameraController.selectNextLens();
        if ("长焦".equals(nextLabel)) {
            Toast.makeText(this,
                    "已切换到长焦：请拉远一点，再点击画面重新对焦", Toast.LENGTH_SHORT).show();
        } else if (!nextLabel.isEmpty()) {
            Toast.makeText(this, "已切换到" + nextLabel, Toast.LENGTH_SHORT).show();
        }
    }

    private void updateLensButton() {
        if (lensButton == null) return;
        if (lensLabels.size() < 2) {
            lensButton.setVisibility(View.GONE);
        } else {
            lensButton.setVisibility(View.VISIBLE);
            int index = Math.max(0, Math.min(lensIndex, lensLabels.size() - 1));
            lensButton.setText(lensLabels.get(index));
        }
    }

    private void updateFormatButton() {
        if (formatButton == null) return;
        formatButton.setVisibility(rawSupported ? View.VISIBLE : View.GONE);
        switch (params.captureMode) {
            case FilmParams.CAPTURE_RAW:
                formatButton.setText("RAW");
                break;
            case FilmParams.CAPTURE_RAW_JPEG:
                formatButton.setText("J+R");
                break;
            case FilmParams.CAPTURE_JPEG:
            default:
                formatButton.setText("JPG");
                break;
        }
    }

    private void cycleCaptureMode() {
        if (cameraController == null) return;
        if (photoStarting || photoSaving) {
            Toast.makeText(this, "处理照片时不能切换保存格式", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!rawSupported) {
            Toast.makeText(this, "当前设备/镜头不支持 RAW", Toast.LENGTH_SHORT).show();
            return;
        }
        int next;
        switch (params.captureMode) {
            case FilmParams.CAPTURE_JPEG:
                next = FilmParams.CAPTURE_RAW;
                break;
            case FilmParams.CAPTURE_RAW:
                next = FilmParams.CAPTURE_RAW_JPEG;
                break;
            default:
                next = FilmParams.CAPTURE_JPEG;
                break;
        }
        cameraController.setCaptureMode(next);
        updateFormatButton();
        String message;
        if (next == FilmParams.CAPTURE_RAW) {
            message = "保存格式：RAW（仅 DNG）";
        } else if (next == FilmParams.CAPTURE_RAW_JPEG) {
            message = "保存格式：JPG + DNG（双格式）";
        } else {
            message = "保存格式：JPG";
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void updateMainToggles() {
        if (autoToneButton != null) autoToneButton.setText(params.autoTone ? "自动:开" : "自动:关");
        if (fitButton != null) fitButton.setText(params.fitPreview ? "适应" : "铺满");
    }

    private void cycleGuideMode() {
        guideMode = (guideMode + 1) % 5;
        updateGuideButton();
        if (guideView != null) guideView.setGuideMode(guideMode);
        Prefs.saveGuideMode(this, guideMode);
    }

    private void updateGuideButton() {
        if (guideButton == null) return;
        guideButton.setText("构图框:" + guideModeLabel(guideMode));
    }

    private static String guideModeLabel(int mode) {
        switch (mode) {
            case 1:
                return "3:2横";
            case 2:
                return "3:2竖";
            case 3:
                return "4:3横";
            case 4:
                return "4:3竖";
            default:
                return "关";
        }
    }

    private void toggleControls() {
        toggleControls(!controlsVisible);
    }

    private void toggleControls(boolean visible) {
        controlsVisible = visible;
        if (controls != null) controls.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void sampleMask() {
        if (cameraController == null || overlay != null) return;
        cameraController.sampleMask();
        Toast.makeText(this, "对准片基，正在采集色罩", Toast.LENGTH_SHORT).show();
    }

    private void resetMaskToDefault() {
        params.maskR = FilmParams.DEFAULT_MASK_R;
        params.maskG = FilmParams.DEFAULT_MASK_G;
        params.maskB = FilmParams.DEFAULT_MASK_B;
        params.liveMaskR = FilmParams.DEFAULT_MASK_R;
        params.liveMaskG = FilmParams.DEFAULT_MASK_G;
        params.liveMaskB = FilmParams.DEFAULT_MASK_B;
        if (cameraController != null) cameraController.resetLiveToneTiming();
        rebuildMainSliders();
        Prefs.save(this, params);
        if (filmView != null) filmView.requestRender();
        Toast.makeText(this,
                "色罩已恢复默认；请重新对准空白片基采集", Toast.LENGTH_SHORT).show();
    }

    private void startCalibration() {
        if (cameraController == null || overlay != null) return;
        if (!params.filterEnabled) {
            Toast.makeText(this, "请先打开滤镜再校准", Toast.LENGTH_SHORT).show();
            return;
        }
        cameraController.sampleCalibration();
        toggleControls(false);
        Toast.makeText(this, "请让灰卡/白纸居中，正在采样白平衡", Toast.LENGTH_SHORT).show();
    }

    private void clearCalibration() {
        // Long-press "校准" clears the grey-card correction.
        params.calR = 1f;
        params.calG = 1f;
        params.calB = 1f;
        Prefs.save(this, params);
        if (filmView != null) filmView.requestRender();
        Toast.makeText(this, "白平衡校准已清除", Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------------------------------
    // Photo flow
    // ---------------------------------------------------------------------------------------

    private boolean canCapture() {
        return !paused && !destroying && cameraScreenBuilt && filmView != null
                && overlay == null && !photoStarting && !photoSaving;
    }

    private void takePhoto() {
        if (cameraController == null) return;
        photoStarting = true;
        final int requestId = ++photoRequestGeneration;
        final FilmParams snapshot = params.copy();
        cameraController.takePhoto(new CameraController.PhotoCallback() {
            @Override
            public void onSuccess(byte[] jpegBytes, int rotationDegrees, File dngFile) {
                mainHandler.post(() -> {
                    if (requestId != photoRequestGeneration) {
                        if (dngFile != null && dngFile.exists()) {
                            //noinspection ResultOfMethodCallIgnored
                            dngFile.delete();
                        }
                        return;
                    }
                    onPhotoCaptured(jpegBytes, rotationDegrees, snapshot, requestId, dngFile);
                });
            }

            @Override
            public void onError(String message) {
                mainHandler.post(() -> {
                    if (requestId != photoRequestGeneration) return;
                    photoStarting = false;
                    setStatusNormal();
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void onPhotoCaptured(byte[] jpegBytes, int rotationDegrees, FilmParams snapshot,
                                 int requestId, File dngFile) {
        if (requestId != photoRequestGeneration || paused || !cameraScreenBuilt
                || destroying || overlay != null) {
            if (dngFile != null && dngFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dngFile.delete();
            }
            photoStarting = false;
            setStatusNormal();
            return;
        }
        final PhotoSession session = new PhotoSession(jpegBytes, rotationDegrees, snapshot,
                dngFile);
        photoExecutor.execute(() -> {
            try {
                long prepareStart = System.nanoTime();
                session.prepare();
                long prepareDone = System.nanoTime();
                Bitmap rendered = session.renderPreview(session.getParams().copy(), true);
                long renderDone = System.nanoTime();
                Bitmap original = session.isApplyFilter()
                        ? session.copyOriginalPreview(session.getParams().copy(), true) : null;
                long copyDone = System.nanoTime();
                android.util.Log.d("FilmPerf", String.format(Locale.US,
                        "photo prepare=%.1fms previewRender=%.1fms originalCopy=%.1fms",
                        (prepareDone - prepareStart) / 1e6,
                        (renderDone - prepareDone) / 1e6,
                        (copyDone - renderDone) / 1e6));
                mainHandler.post(() -> {
                    if (requestId != photoRequestGeneration || paused || !cameraScreenBuilt
                            || destroying || overlay != null) {
                        if (rendered != null) rendered.recycle();
                        if (original != null) original.recycle();
                        photoStarting = false;
                        photoExecutor.execute(session::close);
                        return;
                    }
                    photoStarting = false;
                    setStatusNormal();
                    if (rendered == null) {
                        if (original != null) original.recycle();
                        photoExecutor.execute(session::close);
                        Toast.makeText(MainActivity.this, "照片处理失败", Toast.LENGTH_LONG).show();
                        return;
                    }
                    showPhotoOverlay(session, rendered, original);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    photoStarting = false;
                    setStatusNormal();
                    photoExecutor.execute(session::close);
                    Toast.makeText(MainActivity.this, "照片处理失败：" + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void showPhotoOverlay(PhotoSession session, Bitmap rendered, Bitmap original) {
        if (paused || overlay != null || !cameraScreenBuilt) {
            rendered.recycle();
            if (original != null) original.recycle();
            photoExecutor.execute(session::close);
            return;
        }

        overlay = new FrameLayout(this);
        overlay.setBackgroundColor(Color.BLACK);

        photoImageView = new ZoomImageView(this);
        photoImageView.setImageBitmap(rendered);
        overlay.addView(photoImageView, new FrameLayout.LayoutParams(-1, -1));

        photoSession = session;
        photoRendered = rendered;
        photoOriginal = original;
        photoSaving = false;
        photoPanelVisible = false;

        photoPreviewControls = buildPhotoPanel(session);
        photoPreviewControls.setVisibility(View.GONE);
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(-1, dp(380));
        panelLp.gravity = Gravity.BOTTOM;
        panelLp.leftMargin = dp(18);
        panelLp.rightMargin = dp(18);
        panelLp.bottomMargin = dp(100);
        overlay.addView(photoPreviewControls, panelLp);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(10), dp(12), dp(10), dp(12));
        bar.setBackgroundColor(0xAA000000);

        Button back = actionButton("重拍");
        back.setTextSize(14);
        back.setOnClickListener(v -> {
            if (!photoSaving) closePhotoOverlay();
        });
        bar.addView(back, actionLp());

        if (session.isSaveJpeg()) {
            Button rotate = actionButton("旋转");
            rotate.setTextSize(14);
            rotate.setOnClickListener(v -> rotatePhoto());
            bar.addView(rotate, actionLp());

            Button crop = actionButton("裁切");
            crop.setTextSize(14);
            crop.setOnClickListener(v -> enterCropMode());
            bar.addView(crop, actionLp());
        }

        if (session.isSaveJpeg() && session.isApplyFilter()) {
            photoTuneButton = actionButton("调参");
            photoTuneButton.setTextSize(14);
            photoTuneButton.setOnClickListener(v -> togglePhotoPanel());
            bar.addView(photoTuneButton, actionLp());
        } else {
            photoTuneButton = null;
        }

        if (session.isApplyFilter() && original != null) {
            Button compare = actionButton("对比");
            compare.setTextSize(14);
            compare.setOnTouchListener((v, event) -> {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.setPressed(true);
                        showPhotoOriginal();
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        showPhotoProcessed();
                        return true;
                    default:
                        return false;
                }
            });
            bar.addView(compare, actionLp());
        }

        Button save = actionButton("保存");
        save.setTextSize(14);
        save.setOnClickListener(v -> confirmPhotoSave());
        bar.addView(save, actionLp());

        TextView formatNote = new TextView(this);
        formatNote.setTextColor(Color.WHITE);
        formatNote.setTextSize(12);
        formatNote.setPadding(dp(10), dp(7), dp(10), dp(7));
        formatNote.setBackground(makeRound(0xAA000000, dp(10)));
        if (session.isSaveDng() && session.isSaveJpeg()) {
            formatNote.setText("保存 JPG + DNG；DNG 保留原始数据，不应用旋转/裁切/调参");
        } else if (session.isSaveDng()) {
            formatNote.setText("仅保存 DNG；预览来自 JPG，DNG 不应用旋转/裁切/调参");
        } else {
            formatNote.setText("保存 JPG");
        }
        boolean showHistogram = session.isApplyFilter();
        FrameLayout.LayoutParams noteLp = new FrameLayout.LayoutParams(
                showHistogram ? dp(210) : dp(300), -2);
        noteLp.gravity = Gravity.TOP | Gravity.LEFT;
        noteLp.leftMargin = dp(18);
        noteLp.topMargin = dp(14);
        overlay.addView(formatNote, noteLp);

        if (showHistogram) {
            photoHistogram = new HistogramView(this);
            photoHistogram.updateFrom(rendered);
            FrameLayout.LayoutParams histLp = new FrameLayout.LayoutParams(dp(100), dp(64));
            histLp.gravity = Gravity.TOP | Gravity.RIGHT;
            histLp.rightMargin = dp(18);
            histLp.topMargin = dp(14);
            overlay.addView(photoHistogram, histLp);
        } else {
            photoHistogram = null;
        }

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(-1, dp(92));
        barLp.gravity = Gravity.BOTTOM;
        overlay.addView(bar, barLp);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
    }

    private LinearLayout buildPhotoPanel(PhotoSession session) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(16), dp(24), dp(12));
        panel.setBackground(makeRound(0xEE121216, dp(18)));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("确认前调参");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(42), 1));
        Button close = smallButton("收起");
        close.setOnClickListener(v -> {
            if (photoPreviewControls != null) photoPreviewControls.setVisibility(View.GONE);
            photoPanelVisible = false;
            if (photoTuneButton != null) photoTuneButton.setText("调参");
        });
        header.addView(close, new LinearLayout.LayoutParams(dp(78), dp(42)));
        panel.addView(header);

        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        photoAutoToneButton = smallButton(session.getParams().autoTone ? "自动:开" : "自动:关");
        photoAutoToneButton.setOnClickListener(v -> togglePhotoAutoTone());
        quick.addView(photoAutoToneButton, quickLp());
        Button reset = smallButton("重置");
        reset.setOnClickListener(v -> resetPhotoParams());
        quick.addView(reset, quickLp());
        panel.addView(quick, new LinearLayout.LayoutParams(-1, dp(44)));

        ScrollView scroll = new ScrollView(this);
        photoSliderContent = new LinearLayout(this);
        photoSliderContent.setOrientation(LinearLayout.VERTICAL);
        photoSliderContent.setPadding(0, dp(4), 0, dp(20));
        scroll.addView(photoSliderContent, new ScrollView.LayoutParams(-1, -2));
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        rebuildPhotoSliders(session);
        return panel;
    }

    private void rebuildPhotoSliders(PhotoSession session) {
        if (photoSliderContent == null || session == null) return;
        photoSliderContent.removeAllViews();
        FilmParams p = session.getParams();
        addSlider(photoSliderContent, "Gamma / 曝光", 5, 35, Math.round(p.gamma * 10), true,
                v -> p.gamma = v / 10f, () -> schedulePhotoRender(false));
        addSlider(photoSliderContent, "Film Curve / 曲线", 10, 30, Math.round(p.filmCurve * 10),
                true, v -> p.filmCurve = v / 10f, () -> schedulePhotoRender(false));
        addSlider(photoSliderContent, "Black / 暗部", 0, 50, Math.round(p.black * 100), false,
                v -> p.black = v / 100f, () -> schedulePhotoRender(false));
        addSlider(photoSliderContent, "White / 亮部", 50, 100, Math.round(p.white * 100), false,
                v -> p.white = v / 100f, () -> schedulePhotoRender(false));
        addSlider(photoSliderContent, "Saturation / 饱和度", 0, 20,
                Math.round(p.saturation * 10), true, v -> p.saturation = v / 10f,
                () -> schedulePhotoRender(false));
        addSlider(photoSliderContent, "Mask Red / 红", 10, 255, Math.round(p.maskR * 255), false,
                v -> p.maskR = v / 255f, () -> schedulePhotoRender(true));
        addSlider(photoSliderContent, "Mask Green / 绿", 10, 255, Math.round(p.maskG * 255),
                false, v -> p.maskG = v / 255f, () -> schedulePhotoRender(true));
        addSlider(photoSliderContent, "Mask Blue / 蓝", 10, 255, Math.round(p.maskB * 255), false,
                v -> p.maskB = v / 255f, () -> schedulePhotoRender(true));
    }

    private void togglePhotoPanel() {
        if (photoPreviewControls == null) return;
        photoPanelVisible = !photoPanelVisible;
        photoPreviewControls.setVisibility(photoPanelVisible ? View.VISIBLE : View.GONE);
        if (photoTuneButton != null) photoTuneButton.setText(photoPanelVisible ? "收起" : "调参");
    }

    private void togglePhotoAutoTone() {
        if (photoSession == null) return;
        FilmParams p = photoSession.getParams();
        p.autoTone = !p.autoTone;
        if (photoAutoToneButton != null) {
            photoAutoToneButton.setText(p.autoTone ? "自动:开" : "自动:关");
        }
        schedulePhotoRender(true);
    }

    private void resetPhotoParams() {
        if (photoSession == null) return;
        photoSession.getParams().resetAdjustments();
        rebuildPhotoSliders(photoSession);
        schedulePhotoRender(false);
    }

    private void schedulePhotoRender(boolean toneDirty) {
        if (photoSession == null || photoSaving) return;
        pendingPhotoToneDirty |= toneDirty;
        mainHandler.removeCallbacks(photoRenderRunnable);
        mainHandler.postDelayed(photoRenderRunnable, 60);
    }

    private void dispatchPhotoRender() {
        final PhotoSession session = photoSession;
        if (session == null || photoSaving) return;
        final boolean toneDirty = pendingPhotoToneDirty;
        pendingPhotoToneDirty = false;
        final FilmParams snapshot = session.getParams().copy();
        final int generation = ++photoRenderGeneration;
        photoExecutor.execute(() -> {
            Bitmap rendered = session.renderPreview(snapshot, toneDirty);
            mainHandler.post(() -> {
                if (generation != photoRenderGeneration || photoSession != session) {
                    if (rendered != null) rendered.recycle();
                    return;
                }
                setPhotoRendered(rendered);
            });
        });
    }

    private void rotatePhoto() {
        final PhotoSession session = photoSession;
        if (session == null || photoSaving) return;
        pictureRenderReset();
        final int generation = ++photoRenderGeneration;
        photoExecutor.execute(() -> {
            session.rotate90();
            FilmParams rotatedSnapshot = session.getParams().copy();
            Bitmap rendered = session.renderPreview(rotatedSnapshot, false);
            Bitmap original = session.isApplyFilter()
                    ? session.copyOriginalPreview(rotatedSnapshot, true) : null;
            mainHandler.post(() -> {
                if (generation != photoRenderGeneration || photoSession != session) {
                    if (rendered != null) rendered.recycle();
                    if (original != null) original.recycle();
                    return;
                }
                setPhotoRendered(rendered);
                setPhotoOriginal(original);
                if (photoImageView != null) photoImageView.resetZoom();
            });
        });
    }

    private void enterCropMode() {
        if (photoSaving || photoSession == null || !photoSession.isSaveJpeg()
                || cropOverlay != null) {
            return;
        }
        if (photoPanelVisible) togglePhotoPanel();

        FilmParams p = photoSession.getParams();
        cropWorkingQuad = ScanGeometry.copyQuad(p.cropQuad);
        cropAspectMode = p.cropAspect;
        cropSourceBitmap = null;

        cropOverlay = new LinearLayout(this);
        cropOverlay.setOrientation(LinearLayout.VERTICAL);
        cropOverlay.setBackgroundColor(Color.BLACK);
        cropOverlay.setClickable(true);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(18), dp(14), dp(18), dp(6));
        TextView title = new TextView(this);
        title.setText("裁切 / 透视校正");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        header.addView(title);
        TextView hint = new TextView(this);
        hint.setText("拖动四个角，对齐胶片画面的四个边；比例在下方选择");
        hint.setTextColor(0xFFB8B8C0);
        hint.setTextSize(12);
        hint.setPadding(0, dp(4), 0, 0);
        header.addView(hint);
        cropOverlay.addView(header, new LinearLayout.LayoutParams(-1, -2));

        cropView = new CropOverlayView(this);
        cropView.setQuad(cropWorkingQuad);
        cropView.setAspectMode(cropAspectMode);
        cropOverlay.addView(cropView, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(10), dp(12), dp(10), dp(12));
        bar.setBackgroundColor(0xAA000000);

        Button cancel = actionButton("取消");
        cancel.setTextSize(14);
        cancel.setOnClickListener(v -> closeCropOverlay());
        bar.addView(cancel, actionLp());

        cropAspectButton = actionButton(cropAspectLabel(cropAspectMode));
        cropAspectButton.setTextSize(14);
        cropAspectButton.setOnClickListener(v -> cycleCropAspect());
        bar.addView(cropAspectButton, actionLp());

        Button reset = actionButton("重置角点");
        reset.setTextSize(14);
        reset.setOnClickListener(v -> cropView.resetQuad());
        bar.addView(reset, actionLp());

        Button done = actionButton("完成");
        done.setTextSize(14);
        done.setOnClickListener(v -> confirmCrop());
        bar.addView(done, actionLp());

        cropOverlay.addView(bar, new LinearLayout.LayoutParams(-1, dp(92)));
        root.addView(cropOverlay, new FrameLayout.LayoutParams(-1, -1));

        cropRenderGeneration++;
        final PhotoSession session = photoSession;
        final FilmParams snapshot = session.getParams().copy();
        final int generation = cropRenderGeneration;
        photoExecutor.execute(() -> {
            Bitmap full = session.renderPreview(snapshot, true, false);
            mainHandler.post(() -> {
                if (generation != cropRenderGeneration || photoSession != session
                        || cropOverlay == null) {
                    if (full != null) full.recycle();
                    return;
                }
                if (full == null) {
                    closeCropOverlay();
                    Toast.makeText(MainActivity.this, "裁切预览生成失败", Toast.LENGTH_LONG).show();
                    return;
                }
                cropSourceBitmap = full;
                cropView.setImageBitmap(full, cropWorkingQuad, cropAspectMode);
            });
        });
    }

    private void cycleCropAspect() {
        cropAspectMode = (cropAspectMode + 1) % 3;
        if (cropAspectButton != null) cropAspectButton.setText(cropAspectLabel(cropAspectMode));
        if (cropView != null) cropView.setAspectMode(cropAspectMode);
    }

    private static String cropAspectLabel(int mode) {
        if (mode == ScanGeometry.ASPECT_3_2) return "3:2";
        if (mode == ScanGeometry.ASPECT_4_3) return "4:3";
        return "原比例";
    }

    private void confirmCrop() {
        if (photoSession == null || cropView == null || photoSaving) return;
        float[] quad = cropView.getQuadCopy();
        if (!ScanGeometry.isValidQuad(quad)) {
            Toast.makeText(this, "裁切角点无效，请调整后再完成", Toast.LENGTH_SHORT).show();
            return;
        }
        FilmParams p = photoSession.getParams();
        p.cropQuad = quad;
        p.cropAspect = cropAspectMode;
        p.cropApplied = !ScanGeometry.isFullQuad(quad)
                || cropAspectMode != ScanGeometry.ASPECT_ORIGINAL;
        closeCropOverlay();
        photoResetZoomOnNextRender = true;
        schedulePhotoRender(false);
        refreshPhotoOriginal();
    }

    private void closeCropOverlay() {
        cropRenderGeneration++;
        if (cropOverlay != null) root.removeView(cropOverlay);
        cropOverlay = null;
        cropView = null;
        cropAspectButton = null;
        if (cropSourceBitmap != null) {
            cropSourceBitmap.recycle();
            cropSourceBitmap = null;
        }
        cropWorkingQuad = null;
    }

    private void refreshPhotoOriginal() {
        final PhotoSession session = photoSession;
        if (session == null || !session.isApplyFilter()) return;
        final FilmParams snapshot = session.getParams().copy();
        photoExecutor.execute(() -> {
            Bitmap original = session.copyOriginalPreview(snapshot, true);
            mainHandler.post(() -> {
                if (photoSession == session) {
                    setPhotoOriginal(original);
                } else if (original != null) {
                    original.recycle();
                }
            });
        });
    }

    private void setPhotoRendered(Bitmap rendered) {
        if (rendered == null) return;
        Bitmap old = photoRendered;
        photoRendered = rendered;
        if (photoImageView != null) photoImageView.setBitmapKeepTransform(rendered);
        if (photoHistogram != null) photoHistogram.updateFrom(rendered);
        if (old != null && old != rendered) old.recycle();
        if (photoResetZoomOnNextRender && photoImageView != null) {
            photoImageView.resetZoom();
            photoResetZoomOnNextRender = false;
        }
    }

    private void setPhotoOriginal(Bitmap original) {
        Bitmap old = photoOriginal;
        photoOriginal = original;
        if (old != null && old != original) old.recycle();
    }

    private void showPhotoOriginal() {
        if (photoImageView == null || photoOriginal == null) return;
        photoImageView.setBitmapKeepTransform(photoOriginal);
        if (photoHistogram != null) photoHistogram.updateFrom(photoOriginal);
    }

    private void showPhotoProcessed() {
        if (photoImageView == null || photoRendered == null) return;
        photoImageView.setBitmapKeepTransform(photoRendered);
        if (photoHistogram != null) photoHistogram.updateFrom(photoRendered);
    }

    private void confirmPhotoSave() {
        if (photoSaving || photoSession == null) return;
        photoSaving = true;
        showBusy("正在保存…");
        final PhotoSession session = photoSession;
        final FilmParams snapshot = session.getParams().copy();
        final boolean saveDng = session.isSaveDng();
        final boolean saveJpeg = session.isSaveJpeg();
        photoExecutor.execute(() -> {
            try {
                long saveStart = System.nanoTime();
                session.export(getApplicationContext(), snapshot);
                String mode = saveDng && saveJpeg ? "JPG+DNG" : saveDng ? "DNG" : "JPG";
                android.util.Log.d("FilmPerf", String.format(Locale.US,
                        "photo export %.1fms (mode=%s)", (System.nanoTime() - saveStart) / 1e6,
                        mode));
                mainHandler.post(() -> {
                    if (photoSession != session) {
                        return;
                    }
                    String message;
                    if (saveDng && saveJpeg) {
                        message = "JPG + DNG 已保存";
                    } else if (saveDng) {
                        message = "DNG 已保存";
                    } else {
                        message = "图片已保存";
                    }
                    closePhotoOverlay();
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (photoSession != session) return;
                    photoSaving = false;
                    hideBusy();
                    Toast.makeText(MainActivity.this, "保存失败：" + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void closePhotoOverlay() {
        closeCropOverlay();
        pictureRenderReset();
        photoResetZoomOnNextRender = false;
        if (overlay != null) root.removeView(overlay);
        overlay = null;
        if (photoImageView != null) photoImageView.setImageBitmap(null);
        photoImageView = null;
        if (photoRendered != null) {
            photoRendered.recycle();
            photoRendered = null;
        }
        if (photoOriginal != null) {
            photoOriginal.recycle();
            photoOriginal = null;
        }
        photoHistogram = null;
        PhotoSession session = photoSession;
        photoSession = null;
        if (session != null) photoExecutor.execute(session::close);
        photoPreviewControls = null;
        photoSliderContent = null;
        photoAutoToneButton = null;
        photoTuneButton = null;
        photoPanelVisible = false;
        photoSaving = false;
        hideBusy();
    }



    private void handleBack() {
        if (busyOverlay != null) return;
        if (cropOverlay != null) {
            closeCropOverlay();
            return;
        }
        if (overlay != null) {
            if (photoSession != null) {
                if (photoPanelVisible) {
                    togglePhotoPanel();
                } else if (!photoSaving) {
                    closePhotoOverlay();
                }
            } else {
                closePhotoOverlay();
            }
            return;
        }
        if (controlsVisible) {
            toggleControls(false);
            return;
        }
        finish();
    }

    // ---------------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------------

    @Override
    protected void onPause() {
        paused = true;
        activityResumed = false;
        Prefs.save(this, params);
        photoRequestGeneration++;
        if (photoStarting) {
            photoStarting = false;
            setStatusNormal();
        }
        if (cameraController != null) cameraController.stop();
        mainHandler.removeCallbacks(photoRenderRunnable);
        if (filmView != null) filmView.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        paused = false;
        if (!hasCameraPermission()) {
            showPermissionScreen();
            return;
        }
        if (!cameraScreenBuilt) {
            showCameraScreen();
            return;
        }
        if (filmView != null) {
            filmView.onResume();
            filmView.requestSurfaceReady();
        }
    }

    @Override
    protected void onDestroy() {
        destroying = true;
        closeCropOverlay();
        mainHandler.removeCallbacksAndMessages(null);
        if (cameraController != null) {
            cameraController.release();
            cameraController = null;
        }
        PhotoSession session = photoSession;
        photoSession = null;
        if (session != null && photoExecutor != null) {
            photoExecutor.execute(session::close);
        }
        if (photoRendered != null) {
            photoRendered.recycle();
            photoRendered = null;
        }
        if (photoOriginal != null) {
            photoOriginal.recycle();
            photoOriginal = null;
        }
        if (photoExecutor != null) photoExecutor.shutdown();
        super.onDestroy();
    }

    private void cleanupCache() {
        File[] files = getCacheDir().listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (!file.isFile()) continue;
            if (name.startsWith("export_") || name.startsWith("raw_")
                    || name.startsWith("capture_")) {
                file.delete();
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Small UI helpers
    // ---------------------------------------------------------------------------------------

    private void setStatusNormal() {
        if (status == null) return;
        status.setText("FilmScan Pro\n4:3 清晰模式");
        status.setOnClickListener(null);
        status.setClickable(false);
    }

    private void showCameraError(String message) {
        if (status != null) {
            status.setText("相机启动失败\n点击重试");
            status.setClickable(true);
            status.setOnClickListener(v -> {
                setStatusNormal();
                if (cameraController != null) cameraController.stop();
                if (filmView != null) filmView.requestSurfaceReady();
            });
        }
        if (!destroying) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }
    }

    private void showBusy(String text) {
        hideBusy();
        FrameLayout busy = new FrameLayout(this);
        busy.setBackgroundColor(0x99000000);
        busy.setOnTouchListener((v, event) -> true);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(17);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(makeRound(0xCC121216, dp(14)));
        tv.setPadding(dp(24), dp(16), dp(24), dp(16));
        busy.addView(tv, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addView(busy, new FrameLayout.LayoutParams(-1, -1));
        busyOverlay = busy;
    }

    private void hideBusy() {
        if (busyOverlay != null && root != null) {
            root.removeView(busyOverlay);
        }
        busyOverlay = null;
    }

    private void addSlider(LinearLayout parent, String label, int min, int max, int initial,
                           boolean decimal, ValueSetter setter, Runnable onChanged) {
        int value = Math.max(min, Math.min(max, initial));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView labelView = new TextView(this);
        labelView.setText(label);
        labelView.setTextColor(0xFFE8E8EC);
        labelView.setTextSize(14);
        row.addView(labelView, new LinearLayout.LayoutParams(0, -2, 1));

        TextView valueView = new TextView(this);
        valueView.setTextColor(0xFFB8B8C0);
        valueView.setTextSize(14);
        valueView.setGravity(Gravity.END);
        updateValueText(valueView, value, decimal);
        row.addView(valueView, new LinearLayout.LayoutParams(-2, -2));
        parent.addView(row);

        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(value - min);
        bar.setPadding(dp(14), 0, dp(14), 0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int actual = progress + min;
                setter.apply(actual);
                updateValueText(valueView, actual, decimal);
                if (fromUser) onChanged.run();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        parent.addView(bar, new LinearLayout.LayoutParams(-1, dp(40)));
    }

    private void updateValueText(TextView view, int value, boolean decimal) {
        if (decimal) {
            view.setText(String.format(Locale.US, "%.1f", value / 10f));
        } else {
            view.setText(String.valueOf(value));
        }
    }

    private LinearLayout.LayoutParams quickLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1);
        lp.leftMargin = dp(3);
        lp.rightMargin = dp(3);
        return lp;
    }

    private LinearLayout.LayoutParams topButtonLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(38));
        lp.leftMargin = dp(4);
        return lp;
    }

    private LinearLayout.LayoutParams actionLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(54), 1);
        lp.leftMargin = dp(5);
        lp.rightMargin = dp(5);
        return lp;
    }

    private Button smallButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setTextSize(12);
        button.setAllCaps(false);
        button.setBackground(makeRound(0x99000000, dp(16)));
        button.setPadding(dp(4), 0, dp(4), 0);
        return button;
    }

    private Button actionButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setTextSize(15);
        button.setAllCaps(false);
        button.setPadding(dp(4), 0, dp(4), 0);
        button.setBackground(makeRound(0xDD24242B, dp(22)));
        return button;
    }

    private Button pillButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setTextSize(15);
        button.setAllCaps(false);
        button.setBackground(makeRound(0x99000000, dp(26)));
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(120), dp(54)));
        return button;
    }

    private GradientDrawable makeRound(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(radius);
        return bg;
    }

    private GradientDrawable makeCircle(int color, int strokeColor) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        bg.setStroke(dp(5), strokeColor);
        return bg;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private interface ValueSetter {
        void apply(int value);
    }

    static class ReticleView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ReticleView(android.content.Context context) {
            super(context);
            setWillNotDraw(false);
            paint.setColor(0xFF37E86F);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(5f);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float radius = 20f * getResources().getDisplayMetrics().density;
            canvas.drawCircle(cx, cy, radius, paint);
            canvas.drawLine(cx - radius * 1.9f, cy, cx - radius * 0.8f, cy, paint);
            canvas.drawLine(cx + radius * 0.8f, cy, cx + radius * 1.9f, cy, paint);
            canvas.drawLine(cx, cy - radius * 1.9f, cx, cy - radius * 0.8f, paint);
            canvas.drawLine(cx, cy + radius * 0.8f, cx, cy + radius * 1.9f, paint);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx, cy, 3f * getResources().getDisplayMetrics().density, paint);
            paint.setStyle(Paint.Style.STROKE);
        }
    }
}
