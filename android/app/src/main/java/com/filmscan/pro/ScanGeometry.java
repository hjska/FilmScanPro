package com.filmscan.pro;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;

/**
 * Geometry for the manual film-frame crop / perspective correction.
 *
 * <p>Corners are stored as normalized image coordinates in clockwise order:
 * top-left, top-right, bottom-right, bottom-left. The same coordinates are used for the
 * preview and for the full-resolution export.
 */
final class ScanGeometry {
    static final int ASPECT_ORIGINAL = 0;
    static final int ASPECT_3_2 = 1;
    static final int ASPECT_4_3 = 2;

    private ScanGeometry() {
    }

    static float[] defaultQuad() {
        return new float[]{0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f};
    }

    static float[] copyQuad(float[] quad) {
        if (quad == null || quad.length != 8) return defaultQuad();
        float[] copy = new float[8];
        System.arraycopy(quad, 0, copy, 0, 8);
        return copy;
    }

    /**
     * Checks bounds, convexity and minimum area. Order must remain TL, TR, BR, BL.
     */
    static boolean isValidQuad(float[] quad) {
        if (quad == null || quad.length != 8) return false;
        for (float value : quad) {
            if (Float.isNaN(value) || value < -0.001f || value > 1.001f) return false;
        }
        float area = 0f;
        float[] cross = new float[4];
        for (int i = 0; i < 4; i++) {
            int next = (i + 1) % 4;
            float x0 = quad[i * 2];
            float y0 = quad[i * 2 + 1];
            float x1 = quad[next * 2];
            float y1 = quad[next * 2 + 1];
            area += x0 * y1 - x1 * y0;
            int next2 = (i + 2) % 4;
            float x2 = quad[next2 * 2];
            float y2 = quad[next2 * 2 + 1];
            cross[i] = (x1 - x0) * (y2 - y1) - (y1 - y0) * (x2 - x1);
        }
        if (Math.abs(area) < 0.002f) return false;
        boolean positive = cross[0] > 0f;
        for (int i = 1; i < 4; i++) {
            if (positive != (cross[i] > 0f) || Math.abs(cross[i]) < 1e-6f) return false;
        }
        return true;
    }

    static boolean isFullQuad(float[] quad) {
        if (quad == null || quad.length != 8) return false;
        float[] full = defaultQuad();
        for (int i = 0; i < 8; i++) {
            if (Math.abs(quad[i] - full[i]) > 0.004f) return false;
        }
        return true;
    }

    /**
     * Rotates the crop quad clockwise by 90 degrees, matching PhotoSession.rotate90().
     */
    static float[] rotateQuadClockwise90(float[] quad) {
        float[] q = copyQuad(quad);
        // old TL -> new TR, old TR -> new BR, old BR -> new BL, old BL -> new TL.
        // New order is old BL, old TL, old TR, old BR after mapping each point.
        float[] result = new float[8];
        int[] order = {6, 0, 2, 4};
        for (int i = 0; i < 4; i++) {
            float u = q[order[i]];
            float v = q[order[i] + 1];
            result[i * 2] = 1f - v;
            result[i * 2 + 1] = u;
        }
        return result;
    }

    /**
     * Output aspect ratio in pixel space. 3:2/4:3 follow the orientation of the drawn frame.
     */
    static float targetAspect(float[] quad, int aspectMode, int sourceWidth, int sourceHeight) {
        float[] edges = averageEdges(quad, sourceWidth, sourceHeight);
        float natural = edges[0] / Math.max(edges[1], 1e-5f);
        if (aspectMode == ASPECT_3_2) {
            return natural >= 1f ? 1.5f : (1f / 1.5f);
        }
        if (aspectMode == ASPECT_4_3) {
            return natural >= 1f ? (4f / 3f) : (3f / 4f);
        }
        return natural;
    }

    /**
     * Chooses output dimensions from the average crop edges. Fixed aspect ratios fit inside
     * the crop's average width/height so the result is not unnecessarily upscaled.
     */
    static int[] targetSize(float[] quad, int aspectMode, int sourceWidth, int sourceHeight,
                            int maxSide) {
        float[] edges = averageEdges(quad, sourceWidth, sourceHeight);
        float avgW = Math.max(edges[0], 1f);
        float avgH = Math.max(edges[1], 1f);
        float aspect = aspectMode == ASPECT_ORIGINAL
                ? avgW / avgH
                : targetAspect(quad, aspectMode, sourceWidth, sourceHeight);
        float outW;
        float outH;
        if (aspectMode == ASPECT_ORIGINAL) {
            outW = avgW;
            outH = avgH;
        } else if (avgW / avgH > aspect) {
            outH = avgH;
            outW = avgH * aspect;
        } else {
            outW = avgW;
            outH = avgW / aspect;
        }
        if (maxSide > 0 && Math.max(outW, outH) > maxSide) {
            float scale = maxSide / Math.max(outW, outH);
            outW *= scale;
            outH *= scale;
        }
        return new int[]{Math.max(1, Math.round(outW)), Math.max(1, Math.round(outH))};
    }

    /**
     * Warps the selected quadrilateral to an upright rectangle. Returns null if the quad or
     * matrix is invalid.
     */
    static Bitmap warp(Bitmap source, float[] quad, int aspectMode, int maxSide) {
        if (source == null || !isValidQuad(quad)) return null;
        int[] size = targetSize(quad, aspectMode, source.getWidth(), source.getHeight(), maxSide);
        int outW = size[0];
        int outH = size[1];
        if (outW <= 0 || outH <= 0) return null;
        float[] src = new float[8];
        for (int i = 0; i < 4; i++) {
            src[i * 2] = quad[i * 2] * source.getWidth();
            src[i * 2 + 1] = quad[i * 2 + 1] * source.getHeight();
        }
        float[] dst = {0f, 0f, outW, 0f, outW, outH, 0f, outH};
        Matrix matrix = new Matrix();
        if (!matrix.setPolyToPoly(src, 0, dst, 0, 4)) return null;
        Bitmap output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(output);
        canvas.drawColor(Color.BLACK);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(source, matrix, paint);
        return output;
    }

    private static float[] averageEdges(float[] quad, int sourceWidth, int sourceHeight) {
        float w = Math.max(sourceWidth, 1);
        float h = Math.max(sourceHeight, 1);
        float top = distance(quad[0] * w, quad[1] * h, quad[2] * w, quad[3] * h);
        float right = distance(quad[2] * w, quad[3] * h, quad[4] * w, quad[5] * h);
        float bottom = distance(quad[4] * w, quad[5] * h, quad[6] * w, quad[7] * h);
        float left = distance(quad[6] * w, quad[7] * h, quad[0] * w, quad[1] * h);
        return new float[]{(top + bottom) / 2f, (left + right) / 2f};
    }

    private static float distance(float x0, float y0, float x1, float y1) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }
}
