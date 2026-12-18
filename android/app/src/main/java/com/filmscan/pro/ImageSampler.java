package com.filmscan.pro;

import android.graphics.Bitmap;

/**
 * Collects edge (film base) and central (image body) RGB samples on a regular grid.
 * Sampling only reads the supplied source; it never allocates full-size copies.
 */
public final class ImageSampler {
    private ImageSampler() {
    }

    public static RgbSamples sampleBitmap(Bitmap bitmap, int edgeCapacity, int bodyCapacity) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        final int[] src = pixels;
        RgbSamples samples = sample((x, y) -> src[y * width + x], width, height,
                edgeCapacity, bodyCapacity);
        return samples;
    }

    public static RgbSamples sample(RgbSource source, int width, int height,
                                    int edgeCapacity, int bodyCapacity) {
        RgbSamples samples = new RgbSamples(edgeCapacity, bodyCapacity);

        // Body: central 84% x 80% area.
        int bodyX0 = Math.round(width * 0.08f);
        int bodyX1 = Math.round(width * 0.92f);
        int bodyY0 = Math.round(height * 0.10f);
        int bodyY1 = Math.round(height * 0.90f);
        int bodyArea = Math.max(1, (bodyX1 - bodyX0) * (bodyY1 - bodyY0));
        int bodyStep = Math.max(1, (int) Math.sqrt(bodyArea / (float) Math.max(1, bodyCapacity)));
        for (int y = bodyY0; y < bodyY1 && samples.bodyCount < bodyCapacity; y += bodyStep) {
            for (int x = bodyX0; x < bodyX1 && samples.bodyCount < bodyCapacity; x += bodyStep) {
                int rgb = source.getRgb(x, y);
                samples.addBody(((rgb >> 16) & 0xff) / 255f,
                        ((rgb >> 8) & 0xff) / 255f,
                        (rgb & 0xff) / 255f);
            }
        }

        // Edge: 18% ring around the image; only film-base-like pixels are retained.
        int edgeStep = Math.max(1, (int) Math.sqrt((width * height)
                / (float) Math.max(1, edgeCapacity * 3)));
        for (int y = 0; y < height && samples.edgeCount < edgeCapacity; y += edgeStep) {
            boolean nearTopBottom = y < height * 0.18f || y > height * 0.82f;
            for (int x = 0; x < width && samples.edgeCount < edgeCapacity; x += edgeStep) {
                if (!nearTopBottom && x > width * 0.18f && x < width * 0.82f) continue;
                int rgb = source.getRgb(x, y);
                samples.addEdge(((rgb >> 16) & 0xff) / 255f,
                        ((rgb >> 8) & 0xff) / 255f,
                        (rgb & 0xff) / 255f);
            }
        }
        return samples;
    }
}
