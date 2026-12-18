package com.filmscan.pro;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Small RGB histogram over the confirmation preview. Sampling is done on a 64x64 grid. */
public class HistogramView extends View {
    private static final int BINS = 64;

    private final int[] red = new int[BINS];
    private final int[] green = new int[BINS];
    private final int[] blue = new int[BINS];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public HistogramView(Context context) {
        super(context);
        setBackgroundColor(0x88000000);
    }

    public void updateFrom(Bitmap bitmap) {
        for (int i = 0; i < BINS; i++) {
            red[i] = 0;
            green[i] = 0;
            blue[i] = 0;
        }
        if (bitmap != null && bitmap.getWidth() > 0 && bitmap.getHeight() > 0) {
            int width = bitmap.getWidth();
            int height = bitmap.getHeight();
            int stepX = Math.max(1, width / BINS);
            int stepY = Math.max(1, height / BINS);
            for (int y = 0; y < height; y += stepY) {
                for (int x = 0; x < width; x += stepX) {
                    int argb = bitmap.getPixel(x, y);
                    red[((argb >> 16) & 0xff) * BINS / 256]++;
                    green[((argb >> 8) & 0xff) * BINS / 256]++;
                    blue[(argb & 0xff) * BINS / 256]++;
                }
            }
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;
        int max = 1;
        for (int i = 0; i < BINS; i++) {
            max = Math.max(max, Math.max(red[i], Math.max(green[i], blue[i])));
        }
        float barWidth = width / (float) BINS;
        drawChannel(canvas, red, 0xCCFF5555, barWidth, height, max);
        drawChannel(canvas, green, 0xCC55FF77, barWidth, height, max);
        drawChannel(canvas, blue, 0xCC5599FF, barWidth, height, max);
    }

    private void drawChannel(Canvas canvas, int[] values, int color, float barWidth,
                             int height, int max) {
        paint.setColor(color);
        for (int i = 0; i < BINS; i++) {
            float h = height * (values[i] / (float) max);
            canvas.drawRect(i * barWidth, height - h, (i + 1) * barWidth, height, paint);
        }
    }
}
