package com.filmscan.pro;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.util.Log;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** GL surface that renders the CameraX preview texture with the negative-to-positive shader. */
final class FilmView extends GLSurfaceView implements GLSurfaceView.Renderer,
        SurfaceTexture.OnFrameAvailableListener {
    private static final String TAG = "FilmView";

    interface SurfaceReadyListener {
        void onSurfaceTextureReady(SurfaceTexture surfaceTexture);
    }

    interface TapListener {
        void onTap(float x, float y);
    }

    private final FilmParams params;
    private final int touchSlop;
    private SurfaceReadyListener surfaceReadyListener;
    private TapListener tapListener;
    private float downX;
    private float downY;
    private SurfaceTexture surfaceTexture;
    private int textureId;
    private final float[] texMatrix = new float[16];
    private final float[] vertexData = new float[16];
    private final FloatBuffer vertices = ByteBuffer.allocateDirect(16 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    private volatile int previewWidth = 1440;
    private volatile int previewHeight = 1080;
    private volatile int previewRotationDegrees = 0;
    private volatile boolean hasCameraTransform = true;

    private int viewWidth;
    private int viewHeight;
    private volatile boolean frameAvailable;

    private Program filterProgram;
    private Program normalProgram;

    FilmView(Context context, FilmParams params) {
        super(context);
        this.params = params;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClickable(true);
        setEGLContextClientVersion(2);
        // Keep 8-bit RGBA for the live preview; video recording no longer needs an
        // EGL_RECORDABLE_ANDROID config.
        setEGLConfigChooser(8, 8, 8, 8, 0, 0);
        setPreserveEGLContextOnPause(true);
        setRenderer(this);
        setRenderMode(RENDERMODE_WHEN_DIRTY);
    }

    void setSurfaceReadyListener(SurfaceReadyListener listener) {
        this.surfaceReadyListener = listener;
    }

    void setTapListener(TapListener listener) {
        this.tapListener = listener;
    }

    int getPreviewWidth() {
        return previewWidth;
    }

    int getPreviewHeight() {
        return previewHeight;
    }

    int getPreviewRotationDegrees() {
        return previewRotationDegrees;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                return true;
            case MotionEvent.ACTION_UP:
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (dx * dx + dy * dy <= touchSlop * touchSlop) {
                    TapListener listener = tapListener;
                    if (listener != null) listener.onTap(event.getX(), event.getY());
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_MOVE:
            default:
                return true;
        }
    }

    /**
     * Called by the camera when the preview surface request is resolved. The SurfaceTexture
     * transform matrix already contains the camera orientation, so only the image aspect ratio
     * and rotation are needed for fit/fill decisions.
     */
    void setPreviewGeometry(int width, int height, int rotationDegrees,
                            boolean hasCameraTransform) {
        if (width > 0 && height > 0) {
            previewWidth = width;
            previewHeight = height;
        }
        previewRotationDegrees = ((rotationDegrees % 360) + 360) % 360;
        this.hasCameraTransform = hasCameraTransform;
        requestRender();
    }

    /** Asks the render thread to report an existing SurfaceTexture to the camera. */
    void requestSurfaceReady() {
        queueEvent(() -> notifySurfaceReady(surfaceTexture));
    }

    private void notifySurfaceReady(SurfaceTexture texture) {
        if (texture == null) return;
        post(() -> {
            SurfaceReadyListener listener = surfaceReadyListener;
            if (listener != null) listener.onSurfaceTextureReady(texture);
        });
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        if (surfaceTexture != null) {
            surfaceTexture.release();
            surfaceTexture = null;
        }
        textureId = createExternalTexture();
        surfaceTexture = new SurfaceTexture(textureId);
        surfaceTexture.setOnFrameAvailableListener(this);
        filterProgram = buildProgram(VERTEX, FRAGMENT);
        normalProgram = buildProgram(VERTEX, NORMAL_FRAGMENT);
        android.opengl.Matrix.setIdentityM(texMatrix, 0);
        frameAvailable = false;
        post(() -> {
            SurfaceReadyListener listener = surfaceReadyListener;
            if (listener != null) listener.onSurfaceTextureReady(surfaceTexture);
        });
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        viewWidth = width;
        viewHeight = height;
        GLES20.glViewport(0, 0, width, height);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        if (surfaceTexture == null) return;
        if (frameAvailable) {
            surfaceTexture.updateTexImage();
            surfaceTexture.getTransformMatrix(texMatrix);
            frameAvailable = false;
        }

        drawScene(viewWidth, viewHeight);
    }

    private void drawScene(int targetWidth, int targetHeight) {
        if (targetWidth <= 0 || targetHeight <= 0 || surfaceTexture == null) return;
        GLES20.glViewport(0, 0, targetWidth, targetHeight);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

        boolean filtered = params.filterEnabled;
        Program current = filtered ? filterProgram : normalProgram;
        if (current == null || current.program == 0) {
            current = normalProgram;
            filtered = false;
        }
        if (current == null || current.program == 0) return;

        buildGeometry(targetWidth, targetHeight);

        GLES20.glUseProgram(current.program);
        vertices.position(0);
        GLES20.glVertexAttribPointer(current.position, 2, GLES20.GL_FLOAT, false, 16, vertices);
        GLES20.glEnableVertexAttribArray(current.position);
        vertices.position(2);
        GLES20.glVertexAttribPointer(current.texCoord, 2, GLES20.GL_FLOAT, false, 16, vertices);
        GLES20.glEnableVertexAttribArray(current.texCoord);

        GLES20.glUniformMatrix4fv(current.texMatrix, 1, false, texMatrix, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
        GLES20.glUniform1i(current.texture, 0);

        if (filtered) {
            GLES20.glUniform1f(current.gamma, params.gamma);
            GLES20.glUniform1f(current.filmCurve, params.filmCurve);
            GLES20.glUniform1f(current.black, params.black);
            GLES20.glUniform1f(current.white, params.white);
            GLES20.glUniform1f(current.saturation, params.saturation);
            GLES20.glUniform3f(current.mask, params.liveMaskR, params.liveMaskG,
                    params.liveMaskB);
            GLES20.glUniform3f(current.gain, params.liveGainR, params.liveGainG,
                    params.liveGainB);
            GLES20.glUniform3f(current.channelGamma, params.liveGammaR, params.liveGammaG,
                    params.liveGammaB);
            GLES20.glUniform3f(current.low, params.liveLowR, params.liveLowG,
                    params.liveLowB);
            GLES20.glUniform3f(current.high, params.liveHighR, params.liveHighG,
                    params.liveHighB);
            GLES20.glUniform3f(current.calGain, params.calR, params.calG, params.calB);
            GLES20.glUniform1f(current.monochrome, params.monochrome ? 1f : 0f);
        }

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    /**
     * Computes the quad position and texture coordinates. "Fit" keeps the entire 4:3 image
     * visible with black bars, "fill" crops the image to cover the target.
     */
    private void buildGeometry(int targetWidth, int targetHeight) {
        float imageAspect = (previewRotationDegrees % 180 != 0)
                ? previewHeight / (float) previewWidth
                : previewWidth / (float) previewHeight;
        float viewAspect = targetWidth / (float) targetHeight;
        if (!(imageAspect > 0f) || !(viewAspect > 0f)) {
            imageAspect = viewAspect = 1f;
        }

        float left = -1f, right = 1f, bottom = -1f, top = 1f;
        float u0 = 0f, u1 = 1f, v0 = 0f, v1 = 1f;
        if (params.fitPreview) {
            if (imageAspect > viewAspect) {
                float halfHeight = viewAspect / imageAspect;
                bottom = -halfHeight;
                top = halfHeight;
            } else {
                float halfWidth = imageAspect / viewAspect;
                left = -halfWidth;
                right = halfWidth;
            }
        } else {
            float cropFraction;
            boolean cropOrientedHorizontal;
            if (viewAspect > imageAspect) {
                // Target is wider than the image: crop vertically in the displayed image.
                cropFraction = imageAspect / viewAspect;
                cropOrientedHorizontal = false;
            } else {
                cropFraction = viewAspect / imageAspect;
                cropOrientedHorizontal = true;
            }
            boolean cropBufferHorizontal = (previewRotationDegrees % 180 != 0)
                    != cropOrientedHorizontal;
            cropFraction = Math.max(0f, Math.min(1f, cropFraction));
            float low = (1f - cropFraction) / 2f;
            float high = 1f - low;
            if (cropBufferHorizontal) {
                u0 = low;
                u1 = high;
            } else {
                v0 = low;
                v1 = high;
            }
        }

        vertexData[0] = left;
        vertexData[1] = bottom;
        vertexData[2] = u0;
        vertexData[3] = v0;
        vertexData[4] = right;
        vertexData[5] = bottom;
        vertexData[6] = u1;
        vertexData[7] = v0;
        vertexData[8] = left;
        vertexData[9] = top;
        vertexData[10] = u0;
        vertexData[11] = v1;
        vertexData[12] = right;
        vertexData[13] = top;
        vertexData[14] = u1;
        vertexData[15] = v1;
        vertices.clear();
        vertices.put(vertexData);
        vertices.position(0);
    }

    @Override
    public void onFrameAvailable(SurfaceTexture surfaceTexture) {
        frameAvailable = true;
        requestRender();
    }


    private int createExternalTexture() {
        int[] ids = new int[1];
        GLES20.glGenTextures(1, ids, 0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0]);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE);
        return ids[0];
    }

    private Program buildProgram(String vertexSource, String fragmentSource) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
        if (vs == 0 || fs == 0) return new Program(0);
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        if (status[0] == 0) {
            Log.e(TAG, "Shader link failed: " + GLES20.glGetProgramInfoLog(program));
            GLES20.glDeleteProgram(program);
            program = 0;
        }
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        return new Program(program);
    }

    private int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile failed: " + GLES20.glGetShaderInfoLog(shader));
            GLES20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private final class Program {
        final int program;
        final int position;
        final int texCoord;
        final int texMatrix;
        final int texture;
        final int gamma;
        final int filmCurve;
        final int black;
        final int white;
        final int saturation;
        final int mask;
        final int gain;
        final int channelGamma;
        final int low;
        final int high;
        final int calGain;
        final int monochrome;

        Program(int program) {
            this.program = program;
            position = program == 0 ? -1 : GLES20.glGetAttribLocation(program, "aPosition");
            texCoord = program == 0 ? -1 : GLES20.glGetAttribLocation(program, "aTexCoord");
            texMatrix = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uTexMatrix");
            texture = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uTexture");
            gamma = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uGamma");
            filmCurve = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uFilmCurve");
            black = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uBlack");
            white = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uWhite");
            saturation = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uSaturation");
            mask = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uMask");
            gain = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uGain");
            channelGamma = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uChannelGamma");
            low = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uLow");
            high = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uHigh");
            calGain = program == 0 ? -1 : GLES20.glGetUniformLocation(program, "uCalGain");
            monochrome = program == 0 ? -1
                    : GLES20.glGetUniformLocation(program, "uMonochrome");
        }
    }


    private static final String VERTEX =
            "attribute vec2 aPosition;\n" +
            "attribute vec2 aTexCoord;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main(){\n" +
            "  gl_Position = vec4(aPosition, 0.0, 1.0);\n" +
            "  vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;\n" +
            "}\n";

    private static final String FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "uniform float uGamma;\n" +
            "uniform float uFilmCurve;\n" +
            "uniform float uBlack;\n" +
            "uniform float uWhite;\n" +
            "uniform float uSaturation;\n" +
            "uniform vec3 uMask;\n" +
            "uniform vec3 uGain;\n" +
            "uniform vec3 uChannelGamma;\n" +
            "uniform vec3 uLow;\n" +
            "uniform vec3 uHigh;\n" +
            "uniform vec3 uCalGain;\n" +
            "uniform float uMonochrome;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main(){\n" +
            "  vec4 color = texture2D(uTexture, vTexCoord);\n" +
            "  vec3 pixel = max(color.rgb, vec3(0.002));\n" +
            "  vec3 mask = max(uMask, vec3(0.02));\n" +
            "  vec3 inverted = clamp(1.0 - pixel / mask, 0.0, 1.0);\n" +
            "  inverted = clamp(inverted * uGain, 0.0, 1.0);\n" +
            "  inverted = pow(inverted, vec3(1.0) / max(uChannelGamma, vec3(0.1)));\n" +
            "  inverted = clamp((inverted - uLow) / max(uHigh - uLow, vec3(0.08)), 0.0, 1.0);\n" +
            "  inverted = pow(inverted, vec3(uFilmCurve));\n" +
            "  vec3 leveled = clamp((inverted - uBlack) / (uWhite - uBlack), 0.0, 1.0);\n" +
            "  vec3 corrected = pow(leveled, vec3(1.0 / uGamma));\n" +
            "  float luma = dot(corrected, vec3(0.299, 0.587, 0.114));\n" +
            "  vec3 saturated = mix(vec3(luma), corrected, uSaturation);\n" +
            "  vec3 calibrated = clamp(saturated * uCalGain, 0.0, 1.0);\n" +
            "  if (uMonochrome > 0.5) {\n" +
            "    float mono = dot(calibrated, vec3(0.299, 0.587, 0.114));\n" +
            "    calibrated = vec3(mono);\n" +
            "  }\n" +
            "  gl_FragColor = vec4(calibrated, 1.0);\n" +
            "}\n";

    private static final String NORMAL_FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main(){\n" +
            "  gl_FragColor = texture2D(uTexture, vTexCoord);\n" +
            "}\n";
}
