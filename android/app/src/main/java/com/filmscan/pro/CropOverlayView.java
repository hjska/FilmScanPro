package com.filmscan.pro;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Shows the full processed photo and a draggable four-corner film frame. The crop is kept in
 * normalized image coordinates so the same corners can be used for the preview and the
 * full-resolution export.
 */
final class CropOverlayView extends View {
    interface Listener {
        void onQuadChanged(float[] quad);
    }

    private final float density;
    private final Paint imagePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF imageRect = new RectF();
    private final Path shadePath = new Path();
    private final Path quadPath = new Path();

    private Bitmap bitmap;
    private final float[] quad = ScanGeometry.defaultQuad();
    private int activeCorner = -1;
    private Listener listener;

    CropOverlayView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        shadePaint.setColor(0x88000000);
        shadePaint.setStyle(Paint.Style.FILL);
        framePaint.setColor(0xFFFFFFFF);
        framePaint.setStyle(Paint.Style.STROKE);
        framePaint.setStrokeWidth(2f * density);
        framePaint.setStrokeCap(Paint.Cap.ROUND);
        framePaint.setStrokeJoin(Paint.Join.ROUND);
        gridPaint.setColor(0x77FFFFFF);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1f * density);
        handleFill.setColor(Color.WHITE);
        handleFill.setStyle(Paint.Style.FILL);
        handleStroke.setColor(0xFF121216);
        handleStroke.setStyle(Paint.Style.STROKE);
        handleStroke.setStrokeWidth(2f * density);
        setWillNotDraw(false);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setImageBitmap(Bitmap bitmap, float[] quad, int aspectMode) {
        this.bitmap = bitmap;
        setQuad(quad);
        invalidate();
    }

    void setQuad(float[] source) {
        float[] copy = ScanGeometry.copyQuad(source);
        System.arraycopy(copy, 0, quad, 0, 8);
        invalidate();
    }

    float[] getQuadCopy() {
        return ScanGeometry.copyQuad(quad);
    }

    Bitmap getBitmap() {
        return bitmap;
    }

    void setAspectMode(int aspectMode) {
        invalidate();
    }

    void resetQuad() {
        System.arraycopy(ScanGeometry.defaultQuad(), 0, quad, 0, 8);
        if (listener != null) listener.onQuadChanged(getQuadCopy());
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(Color.BLACK);
        if (bitmap == null || bitmap.isRecycled()) return;

        float pad = 22f * density;
        float availableW = Math.max(1f, getWidth() - pad * 2f);
        float availableH = Math.max(1f, getHeight() - pad * 2f);
        float scale = Math.min(availableW / bitmap.getWidth(),
                availableH / bitmap.getHeight());
        float drawW = bitmap.getWidth() * scale;
        float drawH = bitmap.getHeight() * scale;
        float left = (getWidth() - drawW) / 2f;
        float top = (getHeight() - drawH) / 2f;
        imageRect.set(left, top, left + drawW, top + drawH);

        canvas.drawBitmap(bitmap, null, imageRect, imagePaint);

        float[] points = viewPoints();
        quadPath.reset();
        quadPath.moveTo(points[0], points[1]);
        quadPath.lineTo(points[2], points[3]);
        quadPath.lineTo(points[4], points[5]);
        quadPath.lineTo(points[6], points[7]);
        quadPath.close();

        shadePath.reset();
        shadePath.setFillType(Path.FillType.EVEN_ODD);
        shadePath.addRect(0f, 0f, getWidth(), getHeight(), Path.Direction.CW);
        shadePath.addPath(quadPath, 0f, 0f);
        canvas.drawPath(shadePath, shadePaint);

        canvas.drawPath(quadPath, framePaint);

        // One-third lines help align the film frame before applying the warp.
        for (int i = 1; i <= 2; i++) {
            float t = i / 3f;
            canvas.drawLine(
                    points[0] + (points[6] - points[0]) * t,
                    points[1] + (points[7] - points[1]) * t,
                    points[2] + (points[4] - points[2]) * t,
                    points[3] + (points[5] - points[3]) * t,
                    gridPaint);
            canvas.drawLine(
                    points[0] + (points[2] - points[0]) * t,
                    points[1] + (points[3] - points[1]) * t,
                    points[6] + (points[4] - points[6]) * t,
                    points[7] + (points[5] - points[7]) * t,
                    gridPaint);
        }

        for (int i = 0; i < 4; i++) {
            float cx = points[i * 2];
            float cy = points[i * 2 + 1];
            float radius = (i == activeCorner ? 11f : 9f) * density;
            canvas.drawCircle(cx, cy, radius, handleFill);
            canvas.drawCircle(cx, cy, radius, handleStroke);
            canvas.drawCircle(cx, cy, 2.5f * density, handleStroke);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (bitmap == null || bitmap.isRecycled()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                activeCorner = findCorner(event.getX(), event.getY());
                if (activeCorner >= 0) {
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    invalidate();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_MOVE:
                if (activeCorner < 0) return false;
                updateCorner(activeCorner, event.getX(), event.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (activeCorner >= 0) {
                    activeCorner = -1;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    invalidate();
                    return true;
                }
                return false;
            default:
                return true;
        }
    }

    private int findCorner(float x, float y) {
        if (imageRect.isEmpty()) return -1;
        float[] points = viewPoints();
        float radius = 30f * density;
        float best = radius * radius;
        int result = -1;
        for (int i = 0; i < 4; i++) {
            float dx = x - points[i * 2];
            float dy = y - points[i * 2 + 1];
            float distance = dx * dx + dy * dy;
            if (distance <= best) {
                best = distance;
                result = i;
            }
        }
        return result;
    }

    private void updateCorner(int index, float viewX, float viewY) {
        float imageW = Math.max(1f, imageRect.width());
        float imageH = Math.max(1f, imageRect.height());
        float u = clamp01((viewX - imageRect.left) / imageW);
        float v = clamp01((viewY - imageRect.top) / imageH);
        float[] candidate = ScanGeometry.copyQuad(quad);
        candidate[index * 2] = u;
        candidate[index * 2 + 1] = v;
        if (!ScanGeometry.isValidQuad(candidate)) return;
        System.arraycopy(candidate, 0, quad, 0, 8);
        if (listener != null) listener.onQuadChanged(getQuadCopy());
        invalidate();
    }

    private float[] viewPoints() {
        float[] result = new float[8];
        for (int i = 0; i < 4; i++) {
            result[i * 2] = imageRect.left + quad[i * 2] * imageRect.width();
            result[i * 2 + 1] = imageRect.top + quad[i * 2 + 1] * imageRect.height();
        }
        return result;
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
