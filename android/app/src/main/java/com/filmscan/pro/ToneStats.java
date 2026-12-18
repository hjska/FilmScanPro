package com.filmscan.pro;

/** Per-channel film-base / tone statistics used by both preview and still processing. */
public final class ToneStats {
    public final float maskR;
    public final float maskG;
    public final float maskB;
    public final float lowR;
    public final float lowG;
    public final float lowB;
    public final float highR;
    public final float highG;
    public final float highB;
    public final float gainR;
    public final float gainG;
    public final float gainB;
    public final float gammaR;
    public final float gammaG;
    public final float gammaB;

    public ToneStats(float maskR, float maskG, float maskB,
                     float lowR, float lowG, float lowB,
                     float highR, float highG, float highB,
                     float gainR, float gainG, float gainB,
                     float gammaR, float gammaG, float gammaB) {
        this.maskR = maskR;
        this.maskG = maskG;
        this.maskB = maskB;
        this.lowR = lowR;
        this.lowG = lowG;
        this.lowB = lowB;
        this.highR = highR;
        this.highG = highG;
        this.highB = highB;
        this.gainR = gainR;
        this.gainG = gainG;
        this.gainB = gainB;
        this.gammaR = gammaR;
        this.gammaG = gammaG;
        this.gammaB = gammaB;
    }
}
