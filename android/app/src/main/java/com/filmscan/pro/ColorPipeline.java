package com.filmscan.pro;

import java.util.Arrays;

/**
 * Pure-Java negative-film colour pipeline.
 *
 * <p>This class intentionally has no Android dependencies so it can be unit tested and shared
 * between the live GL preview statistics and the still-photo path.
 */
public final class ColorPipeline {
    private ColorPipeline() {
    }

    public static ToneStats estimateToneStats(RgbSamples samples,
                                              float fallbackR, float fallbackG, float fallbackB,
                                              float edgeMix, int overflowIterations,
                                              float lowPercentile, float highPercentile) {
        float[] mask = estimateFilmBase(samples, fallbackR, fallbackG, fallbackB, edgeMix);
        mask = controlMaskOverflow(samples, mask, overflowIterations);

        int count = 0;
        float[] reds = new float[Math.max(1, samples.bodyCount)];
        float[] greens = new float[Math.max(1, samples.bodyCount)];
        float[] blues = new float[Math.max(1, samples.bodyCount)];

        for (int i = 0; i < samples.bodyCount; i++) {
            float r = clamp01(1f - samples.bodyR[i] / mask[0]);
            float g = clamp01(1f - samples.bodyG[i] / mask[1]);
            float b = clamp01(1f - samples.bodyB[i] / mask[2]);
            float luma = r * 0.299f + g * 0.587f + b * 0.114f;
            if (luma > 0.01f && luma < 0.99f) {
                reds[count] = r;
                greens[count] = g;
                blues[count] = b;
                count++;
            }
        }

        if (count < 80) {
            return new ToneStats(mask[0], mask[1], mask[2],
                    0.02f, 0.02f, 0.02f, 0.98f, 0.98f, 0.98f,
                    1f, 1f, 1f, 1f, 1f, 1f);
        }

        float wpR = Math.max(percentile(reds, count, 0.99f), 0.01f);
        float wpG = Math.max(percentile(greens, count, 0.99f), 0.01f);
        float wpB = Math.max(percentile(blues, count, 0.99f), 0.01f);
        float gainR = 1f / wpR;
        float gainG = 1f / wpG;
        float gainB = 1f / wpB;
        float maxAfterWb = Math.max(wpR * gainR, Math.max(wpG * gainG, wpB * gainB));
        gainR /= Math.max(maxAfterWb, 0.001f);
        gainG /= Math.max(maxAfterWb, 0.001f);
        gainB /= Math.max(maxAfterWb, 0.001f);

        for (int i = 0; i < count; i++) {
            reds[i] = clamp01(reds[i] * gainR);
            greens[i] = clamp01(greens[i] * gainG);
            blues[i] = clamp01(blues[i] * gainB);
        }

        float midR = Math.max(percentile(reds, count, 0.50f), 0.01f);
        float midG = Math.max(percentile(greens, count, 0.50f), 0.01f);
        float midB = Math.max(percentile(blues, count, 0.50f), 0.01f);
        float targetMid = Math.max(0.08f, Math.min(0.92f, midG));
        float gammaR = alignmentGamma(midR, targetMid);
        float gammaG = alignmentGamma(midG, targetMid);
        float gammaB = alignmentGamma(midB, targetMid);

        for (int i = 0; i < count; i++) {
            reds[i] = (float) Math.pow(clamp01(reds[i]), 1f / gammaR);
            greens[i] = (float) Math.pow(clamp01(greens[i]), 1f / gammaG);
            blues[i] = (float) Math.pow(clamp01(blues[i]), 1f / gammaB);
        }

        float lowR = percentile(reds, count, lowPercentile);
        float lowG = percentile(greens, count, lowPercentile);
        float lowB = percentile(blues, count, lowPercentile);
        float highR = percentile(reds, count, highPercentile);
        float highG = percentile(greens, count, highPercentile);
        float highB = percentile(blues, count, highPercentile);

        return new ToneStats(mask[0], mask[1], mask[2],
                lowR, lowG, lowB, highR, highG, highB,
                gainR, gainG, gainB, gammaR, gammaG, gammaB);
    }

    /** Tone statistics for manual mode: no automatic film-base estimate, white balance or levels. */
    public static ToneStats manualTone(float maskR, float maskG, float maskB) {
        return new ToneStats(Math.max(maskR, 0.001f), Math.max(maskG, 0.001f), Math.max(maskB, 0.001f),
                0f, 0f, 0f, 1f, 1f, 1f,
                1f, 1f, 1f, 1f, 1f, 1f);
    }

    public static boolean isFilmBaseCandidate(float r, float g, float b) {
        float luma = r * 0.299f + g * 0.587f + b * 0.114f;
        return luma > 0.18f && r > g * 1.04f && g > b * 1.04f && r - b > 0.12f;
    }

    private static float[] estimateFilmBase(RgbSamples samples, float fallbackR, float fallbackG,
                                            float fallbackB, float mixAmount) {
        if (samples.edgeCount < 30) {
            return new float[]{fallbackR, fallbackG, fallbackB};
        }
        float sumR = 0f;
        float sumG = 0f;
        float sumB = 0f;
        for (int i = 0; i < samples.edgeCount; i++) {
            sumR += samples.edgeR[i];
            sumG += samples.edgeG[i];
            sumB += samples.edgeB[i];
        }
        float autoR = Math.max(0.18f, sumR / samples.edgeCount);
        float autoG = Math.max(0.12f, sumG / samples.edgeCount);
        float autoB = Math.max(0.08f, sumB / samples.edgeCount);
        return new float[]{
                mix(fallbackR, autoR, mixAmount),
                mix(fallbackG, autoG, mixAmount),
                mix(fallbackB, autoB, mixAmount)
        };
    }

    private static float[] controlMaskOverflow(RgbSamples samples, float[] sourceMask,
                                               int iterations) {
        float rMask = Math.max(sourceMask[0], 0.05f);
        float gMask = Math.max(sourceMask[1], 0.05f);
        float bMask = Math.max(sourceMask[2], 0.05f);
        if (samples.bodyCount == 0) {
            return new float[]{Math.min(rMask, 4f), Math.min(gMask, 4f), Math.min(bMask, 4f)};
        }
        for (int iter = 0; iter < iterations; iter++) {
            int overflow = 0;
            int total = 0;
            for (int i = 0; i < samples.bodyCount; i++) {
                if (samples.bodyR[i] / rMask > 1f) overflow++;
                if (samples.bodyG[i] / gMask > 1f) overflow++;
                if (samples.bodyB[i] / bMask > 1f) overflow++;
                total += 3;
            }
            if (total == 0 || overflow / (float) total <= 0.05f) break;
            rMask *= 1.05f;
            gMask *= 1.05f;
            bMask *= 1.05f;
        }
        return new float[]{Math.min(rMask, 4f), Math.min(gMask, 4f), Math.min(bMask, 4f)};
    }

    /**
     * Builds one lookup table per channel for the complete point-wise colour chain.
     * Saturation is intentionally not included because it mixes the three channels.
     */
    public static float[][] buildLut(ToneStats tone, float gamma, float filmCurve,
                                     float black, float white) {
        float safeWhite = Math.max(white, black + 0.01f);
        float safeGamma = Math.max(gamma, 0.1f);
        float safeCurve = Math.max(filmCurve, 0.1f);
        float[] mask = {
                Math.max(tone.maskR, 0.001f),
                Math.max(tone.maskG, 0.001f),
                Math.max(tone.maskB, 0.001f)
        };
        float[] gain = {tone.gainR, tone.gainG, tone.gainB};
        float[] channelGamma = {tone.gammaR, tone.gammaG, tone.gammaB};
        float[] low = {tone.lowR, tone.lowG, tone.lowB};
        float[] high = {tone.highR, tone.highG, tone.highB};

        float[][] lut = new float[3][256];
        for (int channel = 0; channel < 3; channel++) {
            for (int value = 0; value < 256; value++) {
                float pixel = Math.max(value / 255f, 0.001f);
                float v = clamp01(1f - pixel / mask[channel]) * gain[channel];
                v = clamp01(v);
                v = (float) Math.pow(v, 1f / Math.max(channelGamma[channel], 0.1f));
                v = normalizeDensity(v, low[channel], high[channel]);
                v = (float) Math.pow(clamp01(v), safeCurve);
                v = clamp01((v - black) / (safeWhite - black));
                v = (float) Math.pow(v, 1f / safeGamma);
                lut[channel][value] = clamp01(v);
            }
        }
        return lut;
    }

    /** Applies a pre-built LUT (and saturation) to one row of opaque ARGB pixels in place. */
    public static void applyLutRow(int[] row, int count, float[][] lut, float saturation) {
        applyLutRow(row, count, lut, saturation, 1f, 1f, 1f);
    }

    /**
     * Applies the LUT, saturation, then the final per-channel white-balance calibration.
     * Calibration is intentionally the last step so the grey-card workflow can measure the
     * complete processed output and store a simple residual channel gain.
     */
    public static void applyLutRow(int[] row, int count, float[][] lut, float saturation,
                                   float calR, float calG, float calB) {
        applyLutRow(row, count, lut, saturation, calR, calG, calB, false);
    }

    /** As above, with an optional final monochrome conversion for black-and-white negatives. */
    public static void applyLutRow(int[] row, int count, float[][] lut, float saturation,
                                   float calR, float calG, float calB, boolean monochrome) {
        float sat = Math.max(0f, saturation);
        float cr = clamp(calR, 0.25f, 4f);
        float cg = clamp(calG, 0.25f, 4f);
        float cb = clamp(calB, 0.25f, 4f);
        float[] lr = lut[0];
        float[] lg = lut[1];
        float[] lb = lut[2];
        for (int i = 0; i < count; i++) {
            int argb = row[i];
            float r = lr[(argb >> 16) & 0xff];
            float g = lg[(argb >> 8) & 0xff];
            float b = lb[argb & 0xff];
            if (sat != 1f) {
                float luma = r * 0.299f + g * 0.587f + b * 0.114f;
                r = luma + (r - luma) * sat;
                g = luma + (g - luma) * sat;
                b = luma + (b - luma) * sat;
            }
            r = clamp01(r * cr);
            g = clamp01(g * cg);
            b = clamp01(b * cb);
            if (monochrome) {
                float luma = r * 0.299f + g * 0.587f + b * 0.114f;
                r = luma;
                g = luma;
                b = luma;
            }
            row[i] = 0xff000000
                    | (clampByte(Math.round(r * 255f)) << 16)
                    | (clampByte(Math.round(g * 255f)) << 8)
                    | clampByte(Math.round(b * 255f));
        }
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    public static float clamp01(float value) {
        if (value < 0f) return 0f;
        if (value > 1f) return 1f;
        return value;
    }

    public static int clampInt(int value) {
        if (value < 0) return 0;
        if (value > 255) return 255;
        return value;
    }

    private static int clampByte(int value) {
        return clampInt(value);
    }

    private static float normalizeDensity(float value, float low, float high) {
        return clamp01((value - low) / Math.max(0.08f, high - low));
    }

    private static float alignmentGamma(float currentMid, float targetMid) {
        float cur = Math.max(0.01f, Math.min(0.99f, currentMid));
        float target = Math.max(0.01f, Math.min(0.99f, targetMid));
        float gamma = (float) (Math.log(cur) / Math.log(target));
        return Math.max(0.4f, Math.min(2.5f, gamma));
    }

    private static float percentile(float[] values, int count, float p) {
        float[] copy = Arrays.copyOf(values, count);
        Arrays.sort(copy);
        int index = Math.max(0, Math.min(count - 1, Math.round((count - 1) * p)));
        return copy[index];
    }

    private static float mix(float a, float b, float amount) {
        return a + (b - a) * amount;
    }
}
