package com.filmscan.pro;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Optional 3:2 / 4:3 framing guides over the live camera preview. */
final class GuideView extends View {
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;

    private int previewWidth = 1080;
    private int previewHeight = 1440;
    private int previewRotation;
    private boolean fitPreview = true;
    private int guideMode;

    GuideView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        shadow.setColor(0x99000000);
        shadow.setStyle(Paint.Style.STROKE);
        shadow.setStrokeWidth(4f * density);
        line.setColor(Color.WHITE);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.5f * density);
        setClickable(false);
        setFocusable(false);
    }

    void setPreviewGeometry(int width, int height, int rotationDegrees) {
        if (width > 0 && height > 0) {
            previewWidth = width;
            previewHeight = height;
            previewRotation = rotationDegrees;
            invalidate();
        }
    }

    void setFitPreview(boolean fit) {
        fitPreview = fit;
        invalidate();
    }

    void setGuideMode(int mode) {
        guideMode = mode;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (guideMode <= 0 || getWidth() <= 0 || getHeight() <= 0) return;

        float imageAspect = (previewRotation % 180 != 0)
                ? previewHeight / (float) previewWidth
                : previewWidth / (float) previewHeight;
        float viewAspect = getWidth() / (float) getHeight();
        if (!(imageAspect > 0f)) return;

        RectF content = new RectF();
        if (fitPreview) {
            if (imageAspect > viewAspect) {
                float h = getWidth() / imageAspect;
                float top = (getHeight() - h) / 2f;
                content.set(0f, top, getWidth(), top + h);
            } else {
                float w = getHeight() * imageAspect;
                float left = (getWidth() - w) / 2f;
                content.set(left, 0f, left + w, getHeight());
            }
        } else {
            content.set(0f, 0f, getWidth(), getHeight());
        }

        float aspect;
        switch (guideMode) {
            case 1:
                aspect = 3f / 2f;
                break;
            case 2:
                aspect = 2f / 3f;
                break;
            case 3:
                aspect = 4f / 3f;
                break;
            case 4:
                aspect = 3f / 4f;
                break;
            default:
                return;
        }

        float w = content.width();
        float h = w / aspect;
        if (h > content.height()) {
            h = content.height();
            w = h * aspect;
        }
        float left = content.centerX() - w / 2f;
        float top = content.centerY() - h / 2f;
        canvas.drawRect(left, top, left + w, top + h, shadow);
        canvas.drawRect(left, top, left + w, top + h, line);
    }
}
