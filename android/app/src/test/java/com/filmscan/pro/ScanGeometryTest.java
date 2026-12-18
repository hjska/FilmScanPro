package com.filmscan.pro;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ScanGeometryTest {
    @Test
    public void defaultQuadIsValidAndFull() {
        float[] quad = ScanGeometry.defaultQuad();
        assertTrue(ScanGeometry.isValidQuad(quad));
        assertTrue(ScanGeometry.isFullQuad(quad));
    }

    @Test
    public void crossedQuadIsInvalid() {
        float[] quad = {0.1f, 0.1f, 0.9f, 0.9f, 0.9f, 0.1f, 0.1f, 0.9f};
        assertFalse(ScanGeometry.isValidQuad(quad));
    }

    @Test
    public void fullFrameTargetSizes() {
        float[] quad = ScanGeometry.defaultQuad();
        assertArrayEquals(new int[]{4000, 3000},
                ScanGeometry.targetSize(quad, ScanGeometry.ASPECT_ORIGINAL, 4000, 3000, 0));
        assertArrayEquals(new int[]{4000, 2667},
                ScanGeometry.targetSize(quad, ScanGeometry.ASPECT_3_2, 4000, 3000, 0));
        assertArrayEquals(new int[]{4000, 3000},
                ScanGeometry.targetSize(quad, ScanGeometry.ASPECT_4_3, 4000, 3000, 0));
    }

    @Test
    public void portraitFixedAspectFollowsFrameOrientation() {
        float[] quad = ScanGeometry.defaultQuad();
        int[] size = ScanGeometry.targetSize(quad, ScanGeometry.ASPECT_3_2, 3000, 4000, 0);
        assertEquals(2667, size[0]);
        assertEquals(4000, size[1]);
    }

    @Test
    public void fixedAspectFitsInsideCropWithoutUpscaling() {
        float[] quad = {0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.7f, 0.1f, 0.7f};
        int[] size = ScanGeometry.targetSize(quad, ScanGeometry.ASPECT_3_2, 1000, 1000, 0);
        assertEquals(800, size[0]);
        assertEquals(533, size[1]);
    }

    @Test
    public void rotateClockwiseMovesBottomLeftToTopLeft() {
        float[] quad = {0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.7f, 0.1f, 0.7f};
        float[] rotated = ScanGeometry.rotateQuadClockwise90(quad);
        assertArrayEquals(new float[]{0.3f, 0.1f, 0.9f, 0.1f, 0.9f, 0.9f, 0.3f, 0.9f},
                rotated, 1e-6f);
        assertTrue(ScanGeometry.isValidQuad(rotated));
    }

    @Test
    public void maxSideScalesOutput() {
        float[] quad = ScanGeometry.defaultQuad();
        int[] size = ScanGeometry.targetSize(quad, ScanGeometry.ASPECT_3_2, 4000, 3000, 1080);
        assertTrue(Math.max(size[0], size[1]) <= 1080);
        assertEquals(3f / 2f, size[0] / (float) size[1], 0.002f);
    }
}
