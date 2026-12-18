package com.filmscan.pro;

import android.content.Context;
import android.content.SharedPreferences;

/** Persistent main-screen settings. Photo-review edits are intentionally session-local. */
final class Prefs {
    private static final String FILE = "filmscan_settings";

    private Prefs() {
    }

    static void load(Context context, FilmParams p) {
        SharedPreferences sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        p.captureMode = clampMode(sp.getInt("captureMode", FilmParams.CAPTURE_JPEG));
        p.gamma = sp.getFloat("gamma", 1.0f);
        p.filmCurve = sp.getFloat("filmCurve", 1.0f);
        p.black = sp.getFloat("black", 0.0f);
        p.white = sp.getFloat("white", 1.0f);
        p.saturation = sp.getFloat("saturation", 1.0f);
        p.filterEnabled = sp.getBoolean("filterEnabled", true);
        p.autoTone = sp.getBoolean("autoTone", true);
        p.fitPreview = sp.getBoolean("fitPreview", true);
        p.monochrome = sp.getBoolean("monochrome", false);
        p.maskR = sp.getFloat("maskR", FilmParams.DEFAULT_MASK_R);
        p.maskG = sp.getFloat("maskG", FilmParams.DEFAULT_MASK_G);
        p.maskB = sp.getFloat("maskB", FilmParams.DEFAULT_MASK_B);
        p.calR = sp.getFloat("calR", 1.0f);
        p.calG = sp.getFloat("calG", 1.0f);
        p.calB = sp.getFloat("calB", 1.0f);
    }

    static void save(Context context, FilmParams p) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt("captureMode", clampMode(p.captureMode))
                .putFloat("gamma", p.gamma)
                .putFloat("filmCurve", p.filmCurve)
                .putFloat("black", p.black)
                .putFloat("white", p.white)
                .putFloat("saturation", p.saturation)
                .putBoolean("filterEnabled", p.filterEnabled)
                .putBoolean("autoTone", p.autoTone)
                .putBoolean("fitPreview", p.fitPreview)
                .putBoolean("monochrome", p.monochrome)
                .putFloat("maskR", p.maskR)
                .putFloat("maskG", p.maskG)
                .putFloat("maskB", p.maskB)
                .putFloat("calR", p.calR)
                .putFloat("calG", p.calG)
                .putFloat("calB", p.calB)
                .apply();
    }

    static int getLensIndex(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getInt("lensIndex", 0);
    }

    static void saveLensIndex(Context context, int index) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt("lensIndex", Math.max(0, index)).apply();
    }

    static int getGuideMode(Context context) {
        int mode = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getInt("guideMode", 0);
        return mode >= 0 && mode <= 4 ? mode : 0;
    }

    static void saveGuideMode(Context context, int mode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putInt("guideMode", Math.max(0, Math.min(4, mode))).apply();
    }

    private static int clampMode(int mode) {
        if (mode == FilmParams.CAPTURE_RAW || mode == FilmParams.CAPTURE_RAW_JPEG) return mode;
        return FilmParams.CAPTURE_JPEG;
    }
}
