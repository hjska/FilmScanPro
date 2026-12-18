package com.filmscan.pro;

/**
 * Shared, user-adjustable parameters for both the live preview and the still-photo path.
 * The photo review screen uses its own copy of these values so cancelling does not affect
 * the live camera settings.
 */
public class FilmParams {
    public static final int CAPTURE_JPEG = 0;
    public static final int CAPTURE_RAW = 1;
    public static final int CAPTURE_RAW_JPEG = 2;

    public static final float DEFAULT_MASK_R = 1.0f;
    public static final float DEFAULT_MASK_G = 184f / 255f;
    public static final float DEFAULT_MASK_B = 118f / 255f;

    public volatile int captureMode = CAPTURE_JPEG;
    public volatile float gamma = 1.0f;
    public volatile float filmCurve = 1.0f;
    public volatile float black = 0.0f;
    public volatile float white = 1.0f;
    public volatile float saturation = 1.0f;
    public volatile boolean filterEnabled = true;
    public volatile boolean autoTone = true;
    public volatile boolean fitPreview = true;
    public volatile boolean monochrome = false;

    public volatile float maskR = DEFAULT_MASK_R;
    public volatile float maskG = DEFAULT_MASK_G;
    public volatile float maskB = DEFAULT_MASK_B;
    /** Per-photo geometry. The main live parameters keep the neutral default. */
    public volatile float[] cropQuad = ScanGeometry.defaultQuad();
    public volatile int cropAspect = ScanGeometry.ASPECT_ORIGINAL;
    public volatile boolean cropApplied = false;
    /** Final white-balance/cast correction from the quick grey-card calibration. */
    public volatile float calR = 1.0f;
    public volatile float calG = 1.0f;
    public volatile float calB = 1.0f;

    // Automatically estimated values used by the lightweight GL live preview.
    public volatile float liveMaskR = DEFAULT_MASK_R;
    public volatile float liveMaskG = DEFAULT_MASK_G;
    public volatile float liveMaskB = DEFAULT_MASK_B;
    public volatile float liveGainR = 1.0f;
    public volatile float liveGainG = 1.0f;
    public volatile float liveGainB = 1.0f;
    public volatile float liveGammaR = 1.0f;
    public volatile float liveGammaG = 1.0f;
    public volatile float liveGammaB = 1.0f;
    public volatile float liveLowR = 0.0f;
    public volatile float liveLowG = 0.0f;
    public volatile float liveLowB = 0.0f;
    public volatile float liveHighR = 1.0f;
    public volatile float liveHighG = 1.0f;
    public volatile float liveHighB = 1.0f;

    public FilmParams copy() {
        FilmParams c = new FilmParams();
        c.captureMode = captureMode;
        c.gamma = gamma;
        c.filmCurve = filmCurve;
        c.black = black;
        c.white = white;
        c.saturation = saturation;
        c.filterEnabled = filterEnabled;
        c.autoTone = autoTone;
        c.fitPreview = fitPreview;
        c.monochrome = monochrome;
        c.maskR = maskR;
        c.maskG = maskG;
        c.maskB = maskB;
        c.cropQuad = ScanGeometry.copyQuad(cropQuad);
        c.cropAspect = cropAspect;
        c.cropApplied = cropApplied;
        c.calR = calR;
        c.calG = calG;
        c.calB = calB;
        c.liveMaskR = liveMaskR;
        c.liveMaskG = liveMaskG;
        c.liveMaskB = liveMaskB;
        c.liveGainR = liveGainR;
        c.liveGainG = liveGainG;
        c.liveGainB = liveGainB;
        c.liveGammaR = liveGammaR;
        c.liveGammaG = liveGammaG;
        c.liveGammaB = liveGammaB;
        c.liveLowR = liveLowR;
        c.liveLowG = liveLowG;
        c.liveLowB = liveLowB;
        c.liveHighR = liveHighR;
        c.liveHighG = liveHighG;
        c.liveHighB = liveHighB;
        return c;
    }

    /** Resets the manual tone sliders but keeps the sampled film-base mask. */
    public void resetAdjustments() {
        gamma = 1.0f;
        filmCurve = 1.0f;
        black = 0.0f;
        white = 1.0f;
        saturation = 1.0f;
        monochrome = false;
    }

    /** Manual mode for the live path: use the user's mask directly, no auto white balance. */
    public void applyManualLiveTone() {
        liveMaskR = maskR;
        liveMaskG = maskG;
        liveMaskB = maskB;
        liveGainR = 1f;
        liveGainG = 1f;
        liveGainB = 1f;
        liveGammaR = 1f;
        liveGammaG = 1f;
        liveGammaB = 1f;
        liveLowR = 0f;
        liveLowG = 0f;
        liveLowB = 0f;
        liveHighR = 1f;
        liveHighG = 1f;
        liveHighB = 1f;
    }

    public void syncManualMaskToLive() {
        liveMaskR = maskR;
        liveMaskG = maskG;
        liveMaskB = maskB;
    }
}
