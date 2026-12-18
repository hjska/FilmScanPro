package com.filmscan.pro;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/** ImageView with pinch-to-zoom, pan, and double-tap zoom for the photo review screen. */
public class ZoomImageView extends ImageView {
    private static final float MAX_ZOOM = 5f;
    private static final float DOUBLE_TAP_ZOOM = 2.5f;

    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;

    private float baseScale = 1f;
    private float minScale = 1f;
    private float lastX;
    private float lastY;

    public ZoomImageView(Context context) {
        this(context, null);
    }

    public ZoomImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        float current = currentScale();
                        if (current <= 0f) return false;
                        float target = clamp(current * detector.getScaleFactor(),
                                minScale, minScale * MAX_ZOOM);
                        float factor = target / current;
                        matrix.postScale(factor, factor, detector.getFocusX(),
                                detector.getFocusY());
                        constrain();
                        setImageMatrix(matrix);
                        return true;
                    }
                });
        gestureDetector = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        if (currentScale() > minScale * 1.05f) {
                            resetZoom();
                        } else {
                            zoomAt(e.getX(), e.getY(), minScale * DOUBLE_TAP_ZOOM);
                        }
                        return true;
                    }
                });
    }

    @Override
    public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        post(this::fitToView);
    }

    /** Replaces the bitmap without discarding the current zoom/pan (same-size comparison). */
    public void setBitmapKeepTransform(Bitmap bm) {
        matrix.getValues(values);
        super.setImageBitmap(bm);
        matrix.setValues(values);
        setImageMatrix(matrix);
    }

    public void resetZoom() {
        fitToView();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (getDrawable() != null) post(this::fitToView);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = event.getX();
                lastY = event.getY();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                break;
            case MotionEvent.ACTION_MOVE:
                if (!scaleDetector.isInProgress()) {
                    float dx = event.getX() - lastX;
                    float dy = event.getY() - lastY;
                    matrix.postTranslate(dx, dy);
                    constrain();
                    setImageMatrix(matrix);
                }
                lastX = event.getX();
                lastY = event.getY();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                break;
            default:
                break;
        }
        return true;
    }

    private void fitToView() {
        Drawable drawable = getDrawable();
        if (drawable == null || getWidth() <= 0 || getHeight() <= 0) return;
        float dw = drawable.getIntrinsicWidth();
        float dh = drawable.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;
        float scale = Math.min(getWidth() / dw, getHeight() / dh);
        baseScale = scale;
        minScale = scale;
        matrix.reset();
        matrix.postScale(scale, scale);
        matrix.postTranslate((getWidth() - dw * scale) / 2f,
                (getHeight() - dh * scale) / 2f);
        setImageMatrix(matrix);
    }

    private void zoomAt(float focusX, float focusY, float targetScale) {
        float current = currentScale();
        if (current <= 0f) return;
        float scale = targetScale / current;
        matrix.postScale(scale, scale, focusX, focusY);
        constrain();
        setImageMatrix(matrix);
    }

    private void constrain() {
        Drawable drawable = getDrawable();
        if (drawable == null || getWidth() <= 0 || getHeight() <= 0) return;
        matrix.getValues(values);
        float scaleX = values[Matrix.MSCALE_X];
        float scaleY = values[Matrix.MSCALE_Y];
        float dispW = drawable.getIntrinsicWidth() * scaleX;
        float dispH = drawable.getIntrinsicHeight() * scaleY;
        float transX = values[Matrix.MTRANS_X];
        float transY = values[Matrix.MTRANS_Y];
        if (dispW <= getWidth()) {
            transX = (getWidth() - dispW) / 2f;
        } else {
            transX = Math.min(0f, Math.max(getWidth() - dispW, transX));
        }
        if (dispH <= getHeight()) {
            transY = (getHeight() - dispH) / 2f;
        } else {
            transY = Math.min(0f, Math.max(getHeight() - dispH, transY));
        }
        values[Matrix.MTRANS_X] = transX;
        values[Matrix.MTRANS_Y] = transY;
        matrix.setValues(values);
    }

    private float currentScale() {
        matrix.getValues(values);
        return values[Matrix.MSCALE_X];
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
