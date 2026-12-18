package com.filmscan.pro;

/**
 * Raw RGB samples collected from a still frame or an analysis frame.
 * Edge samples are candidate film-base (orange mask) pixels; body samples come from
 * the central image area and are used for white balance and tone statistics.
 */
public final class RgbSamples {
    public final float[] edgeR;
    public final float[] edgeG;
    public final float[] edgeB;
    public int edgeCount;

    public final float[] bodyR;
    public final float[] bodyG;
    public final float[] bodyB;
    public int bodyCount;

    public RgbSamples(int edgeCapacity, int bodyCapacity) {
        edgeR = new float[Math.max(1, edgeCapacity)];
        edgeG = new float[Math.max(1, edgeCapacity)];
        edgeB = new float[Math.max(1, edgeCapacity)];
        bodyR = new float[Math.max(1, bodyCapacity)];
        bodyG = new float[Math.max(1, bodyCapacity)];
        bodyB = new float[Math.max(1, bodyCapacity)];
    }

    public void clear() {
        edgeCount = 0;
        bodyCount = 0;
    }

    public void addEdge(float r, float g, float b) {
        if (edgeCount >= edgeR.length) return;
        if (!ColorPipeline.isFilmBaseCandidate(r, g, b)) return;
        edgeR[edgeCount] = r;
        edgeG[edgeCount] = g;
        edgeB[edgeCount] = b;
        edgeCount++;
    }

    public void addBody(float r, float g, float b) {
        if (bodyCount >= bodyR.length) return;
        bodyR[bodyCount] = r;
        bodyG[bodyCount] = g;
        bodyB[bodyCount] = b;
        bodyCount++;
    }
}
