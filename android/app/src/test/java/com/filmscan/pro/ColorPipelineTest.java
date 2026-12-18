package com.filmscan.pro;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ColorPipelineTest {
    private static final ToneStats TONE = new ToneStats(
            1.0f, 0.72f, 0.46f,
            0.02f, 0.03f, 0.04f,
            0.98f, 0.97f, 0.96f,
            1.10f, 0.95f, 1.20f,
            0.90f, 1.05f, 1.20f);

    @Test
    public void lutMatchesReferenceFormula() {
        float gamma = 1.3f;
        float filmCurve = 1.2f;
        float black = 0.05f;
        float white = 0.92f;
        float[][] lut = ColorPipeline.buildLut(TONE, gamma, filmCurve, black, white);

        for (int channel = 0; channel < 3; channel++) {
            float mask = channel == 0 ? TONE.maskR : channel == 1 ? TONE.maskG : TONE.maskB;
            float gain = channel == 0 ? TONE.gainR : channel == 1 ? TONE.gainG : TONE.gainB;
            float channelGamma = channel == 0 ? TONE.gammaR : channel == 1 ? TONE.gammaG
                    : TONE.gammaB;
            float low = channel == 0 ? TONE.lowR : channel == 1 ? TONE.lowG : TONE.lowB;
            float high = channel == 0 ? TONE.highR : channel == 1 ? TONE.highG : TONE.highB;
            for (int value = 0; value < 256; value++) {
                float pixel = Math.max(value / 255f, 0.001f);
                float v = ColorPipeline.clamp01(1f - pixel / mask) * gain;
                v = ColorPipeline.clamp01(v);
                v = (float) Math.pow(v, 1f / channelGamma);
                v = ColorPipeline.clamp01((v - low) / Math.max(0.08f, high - low));
                v = (float) Math.pow(v, filmCurve);
                v = ColorPipeline.clamp01((v - black) / (white - black));
                v = (float) Math.pow(v, 1f / gamma);
                assertEquals("channel " + channel + " value " + value,
                        v, lut[channel][value], 1e-5f);
            }
        }
    }

    @Test
    public void saturationZeroProducesGray() {
        ToneStats tone = ColorPipeline.manualTone(1f, 1f, 1f);
        float[][] lut = ColorPipeline.buildLut(tone, 1f, 1f, 0f, 1f);
        int[] row = {0xff000000, 0xff804020, 0xffffffff};
        ColorPipeline.applyLutRow(row, row.length, lut, 0f);
        for (int pixel : row) {
            int r = (pixel >> 16) & 0xff;
            int g = (pixel >> 8) & 0xff;
            int b = pixel & 0xff;
            assertTrue(Math.abs(r - g) <= 1);
            assertTrue(Math.abs(g - b) <= 1);
        }
    }

    @Test
    public void changingMaskChangesToneStats() {
        RgbSamples samples = new RgbSamples(16, 200);
        for (int i = 0; i < 150; i++) {
            samples.addBody(0.42f, 0.30f, 0.18f);
            samples.addBody(0.80f, 0.60f, 0.40f);
        }
        ToneStats first = ColorPipeline.estimateToneStats(samples, 1f, 0.72f, 0.46f,
                0.75f, 15, 0.001f, 0.999f);
        ToneStats second = ColorPipeline.estimateToneStats(samples, 0.8f, 0.55f, 0.35f,
                0.75f, 15, 0.001f, 0.999f);
        assertNotEquals(first.maskR, second.maskR, 1e-4f);
        assertNotEquals(first.maskG, second.maskG, 1e-4f);
        assertNotEquals(first.maskB, second.maskB, 1e-4f);
    }

    @Test
    public void tooFewSamplesFallsBackSafely() {
        RgbSamples samples = new RgbSamples(16, 8);
        samples.addBody(0.2f, 0.2f, 0.2f);
        ToneStats tone = ColorPipeline.estimateToneStats(samples, 1f, 0.72f, 0.46f,
                0.75f, 15, 0.001f, 0.999f);
        assertEquals(1f, tone.maskR, 1e-5f);
        assertEquals(0.02f, tone.lowR, 1e-5f);
        assertEquals(0.98f, tone.highR, 1e-5f);
        assertEquals(1f, tone.gainR, 1e-5f);
        assertEquals(1f, tone.gammaR, 1e-5f);
    }

    @Test
    public void calibrationGainsApplyAfterSaturation() {
        ToneStats tone = ColorPipeline.manualTone(1f, 1f, 1f);
        float[][] lut = ColorPipeline.buildLut(tone, 1f, 1f, 0f, 1f);
        int[] row = {0xff808080};
        ColorPipeline.applyLutRow(row, 1, lut, 1f, 1.5f, 1f, 0.5f, false);
        float base = 1f - 128f / 255f;
        int r = (row[0] >> 16) & 0xff;
        int g = (row[0] >> 8) & 0xff;
        int b = row[0] & 0xff;
        assertEquals(Math.round(base * 1.5f * 255f), r, 1);
        assertEquals(Math.round(base * 255f), g, 1);
        assertEquals(Math.round(base * 0.5f * 255f), b, 1);
    }

    @Test
    public void monochromeFinalStageProducesGray() {
        ToneStats tone = ColorPipeline.manualTone(1f, 1f, 1f);
        float[][] lut = ColorPipeline.buildLut(tone, 1f, 1f, 0f, 1f);
        int[] row = {0xff804020};
        ColorPipeline.applyLutRow(row, 1, lut, 1f, 1f, 1f, 1f, true);
        int r = (row[0] >> 16) & 0xff;
        int g = (row[0] >> 8) & 0xff;
        int b = row[0] & 0xff;
        assertTrue(Math.abs(r - g) <= 1);
        assertTrue(Math.abs(g - b) <= 1);
    }

    @Test
    public void manualToneWrapsLut() {
        ToneStats tone = ColorPipeline.manualTone(0.9f, 0.7f, 0.5f);
        float[][] lut = ColorPipeline.buildLut(tone, 1f, 1f, 0f, 1f);
        for (int value = 0; value < 256; value++) {
            float pixel = Math.max(value / 255f, 0.001f);
            float expected = ColorPipeline.clamp01(1f - pixel / 0.5f);
            assertEquals(expected, lut[2][value], 1e-5f);
        }
    }
}
