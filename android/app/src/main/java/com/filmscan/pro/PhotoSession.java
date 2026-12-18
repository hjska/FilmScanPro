package com.filmscan.pro;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;

import java.io.File;
import java.io.IOException;

/**
 * A captured still photo. Keeps the original JPEG bytes for a full-resolution export and a
 * down-sampled, correctly oriented preview bitmap for the confirmation screen.
 *
 * <p>All methods except parameter accessors are called on the single photo background thread.
 */
final class PhotoSession {
    private static final int PREVIEW_MAX_SIDE = 1080;

    private final byte[] jpegBytes;
    private final int cameraRotationDegrees;
    private final boolean applyFilter;
    private final FilmParams params;
    private final File dngFile;
    private final boolean saveDng;
    private final boolean saveJpeg;
    private final String baseName;
    private int userRotationDegrees;
    private Bitmap previewSource;
    private RgbSamples samples;
    private ToneStats cachedTone;
    private boolean prepared;
    private boolean closed;

    PhotoSession(byte[] jpegBytes, int cameraRotationDegrees, FilmParams captureParams,
                 File dngFile) {
        this.jpegBytes = jpegBytes;
        this.cameraRotationDegrees = ((cameraRotationDegrees % 360) + 360) % 360;
        this.params = captureParams.copy();
        this.applyFilter = this.params.filterEnabled;
        this.dngFile = dngFile;
        this.saveDng = this.params.captureMode != FilmParams.CAPTURE_JPEG;
        this.saveJpeg = this.params.captureMode != FilmParams.CAPTURE_RAW;
        this.baseName = MediaStoreSaver.newBaseName();
        this.userRotationDegrees = 0;
    }

    FilmParams getParams() {
        return params;
    }

    boolean isApplyFilter() {
        return applyFilter;
    }

    boolean isSaveDng() {
        return saveDng;
    }

    boolean isSaveJpeg() {
        return saveJpeg;
    }

    boolean isPrepared() {
        return prepared;
    }

    Bitmap copyPreviewSource() {
        if (previewSource == null || closed) return null;
        return previewSource.copy(Bitmap.Config.ARGB_8888, false);
    }

    /** Unprocessed camera preview, optionally with the same crop/perspective as the result. */
    Bitmap copyOriginalPreview(FilmParams snapshot, boolean includeGeometry) {
        Bitmap copy = copyPreviewSource();
        if (copy == null) return null;
        if (includeGeometry && snapshot.cropApplied) {
            Bitmap warped = ScanGeometry.warp(copy, snapshot.cropQuad, snapshot.cropAspect,
                    PREVIEW_MAX_SIDE);
            if (warped != null) {
                copy.recycle();
                return warped;
            }
        }
        return copy;
    }

    int getTotalRotationDegrees() {
        return (cameraRotationDegrees + userRotationDegrees) % 360;
    }

    void prepare() throws IOException {
        if (prepared) return;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, bounds);
        int width = bounds.outWidth;
        int height = bounds.outHeight;
        if (width <= 0 || height <= 0) throw new IOException("Cannot decode captured photo");

        int maxSide = Math.max(width, height);
        int sampleSize = 1;
        while (maxSide / (sampleSize * 2) >= PREVIEW_MAX_SIDE) sampleSize *= 2;

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, options);
        if (decoded == null) throw new IOException("Cannot decode captured photo");

        if (applyFilter) {
            // Statistics are orientation-independent, so sample before rotating.
            samples = ImageSampler.sampleBitmap(decoded, 8000, 16000);
        }

        Bitmap scaled = scaleDown(decoded, PREVIEW_MAX_SIDE);
        if (scaled != decoded) decoded.recycle();
        Bitmap oriented = rotateBitmap(scaled, cameraRotationDegrees);
        if (oriented != scaled) scaled.recycle();
        previewSource = oriented;

        if (applyFilter) {
            cachedTone = null;
        }
        prepared = true;
    }

    Bitmap renderPreview(FilmParams snapshot, boolean toneDirty) {
        return renderPreview(snapshot, toneDirty, true);
    }

    Bitmap renderPreview(FilmParams snapshot, boolean toneDirty, boolean includeGeometry) {
        if (!prepared || closed || previewSource == null) return null;
        Bitmap result;
        if (!applyFilter) {
            result = previewSource.copy(Bitmap.Config.ARGB_8888, true);
        } else {
            ToneStats tone = toneFor(snapshot, toneDirty);
            float[][] lut = ColorPipeline.buildLut(tone, snapshot.gamma, snapshot.filmCurve,
                    snapshot.black, snapshot.white);
            result = applyLut(previewSource, lut, snapshot.saturation, snapshot.calR,
                    snapshot.calG, snapshot.calB, snapshot.monochrome);
        }
        if (result != null && includeGeometry && snapshot.cropApplied) {
            Bitmap warped = ScanGeometry.warp(result, snapshot.cropQuad, snapshot.cropAspect,
                    PREVIEW_MAX_SIDE);
            if (warped != null) {
                result.recycle();
                return warped;
            }
        }
        return result;
    }

    void rotate90() {
        if (!prepared || closed || previewSource == null) return;
        Bitmap rotated = rotateBitmap(previewSource, 90);
        if (rotated != previewSource) {
            previewSource.recycle();
            previewSource = rotated;
        }
        userRotationDegrees = (userRotationDegrees + 90) % 360;
        if (params.cropApplied) {
            params.cropQuad = ScanGeometry.rotateQuadClockwise90(params.cropQuad);
        }
    }

    void export(Context context, FilmParams snapshot) throws IOException {
        if (!prepared || closed) throw new IOException("Photo is not ready");
        int rotation = getTotalRotationDegrees();
        boolean crop = snapshot.cropApplied && ScanGeometry.isValidQuad(snapshot.cropQuad);
        Uri dngUri = null;
        try {
            if (saveDng) {
                if (dngFile == null) throw new IOException("DNG file missing");
                dngUri = MediaStoreSaver.saveDng(context, dngFile, baseName + ".dng");
            }
            if (!saveJpeg) return;
            if (!crop && !applyFilter) {
                MediaStoreSaver.saveRawJpeg(context, jpegBytes, rotation, baseName + ".jpg");
                return;
            }

            Bitmap source = decodeFullRes();
            Bitmap full = source;
            try {
                if (applyFilter) {
                    ToneStats tone = toneFor(snapshot, true);
                    float[][] lut = ColorPipeline.buildLut(tone, snapshot.gamma,
                            snapshot.filmCurve, snapshot.black, snapshot.white);
                    full = applyLut(source, lut, snapshot.saturation, snapshot.calR,
                            snapshot.calG, snapshot.calB, snapshot.monochrome);
                    source.recycle();
                    source = null;
                }
                if (!crop) {
                    MediaStoreSaver.saveBitmapAsJpeg(context, full, rotation, baseName + ".jpg");
                    return;
                }

                Bitmap upright = rotateBitmap(full, rotation);
                Bitmap cropped = ScanGeometry.warp(upright, snapshot.cropQuad,
                        snapshot.cropAspect, 0);
                if (upright != full) upright.recycle();
                if (cropped == null) throw new IOException("裁切/透视变换失败");
                try {
                    MediaStoreSaver.saveBitmapAsJpeg(context, cropped, 0, baseName + ".jpg");
                } finally {
                    cropped.recycle();
                }
            } finally {
                if (full != null) full.recycle();
                if (source != null && source != full) source.recycle();
            }
        } catch (IOException | RuntimeException e) {
            if (dngUri != null) MediaStoreSaver.deleteUri(context, dngUri);
            throw e;
        }
    }

    private Bitmap decodeFullRes() throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap source = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, options);
        if (source == null) throw new IOException("Cannot decode full-resolution photo");
        return source;
    }

    void close() {
        closed = true;
        if (previewSource != null) {
            previewSource.recycle();
            previewSource = null;
        }
        if (dngFile != null && dngFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dngFile.delete();
        }
        samples = null;
        cachedTone = null;
    }

    private ToneStats toneFor(FilmParams snapshot, boolean toneDirty) {
        if (!snapshot.autoTone) {
            return ColorPipeline.manualTone(snapshot.maskR, snapshot.maskG, snapshot.maskB);
        }
        if (toneDirty || cachedTone == null) {
            if (samples == null) {
                cachedTone = ColorPipeline.manualTone(snapshot.maskR, snapshot.maskG,
                        snapshot.maskB);
            } else {
                cachedTone = ColorPipeline.estimateToneStats(samples,
                        Math.max(snapshot.maskR, 0.001f),
                        Math.max(snapshot.maskG, 0.001f),
                        Math.max(snapshot.maskB, 0.001f),
                        0.75f, 15, 0.0001f, 0.9999f);
            }
        }
        return cachedTone;
    }

    private static Bitmap applyLut(Bitmap source, float[][] lut, float saturation,
                                   float calR, float calG, float calB, boolean monochrome) {
        int width = source.getWidth();
        int height = source.getHeight();
        Bitmap output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            source.getPixels(row, 0, width, 0, y, width, 1);
            ColorPipeline.applyLutRow(row, width, lut, saturation, calR, calG, calB,
                    monochrome);
            output.setPixels(row, 0, width, 0, y, width, 1);
        }
        return output;
    }

    private static Bitmap scaleDown(Bitmap source, int maxSide) {
        int width = source.getWidth();
        int height = source.getHeight();
        int longest = Math.max(width, height);
        if (longest <= maxSide) return source;
        float scale = maxSide / (float) longest;
        int outWidth = Math.max(1, Math.round(width * scale));
        int outHeight = Math.max(1, Math.round(height * scale));
        return Bitmap.createScaledBitmap(source, outWidth, outHeight, true);
    }

    private static Bitmap rotateBitmap(Bitmap source, int degrees) {
        int normalized = ((degrees % 360) + 360) % 360;
        if (normalized == 0) return source;
        Matrix matrix = new Matrix();
        matrix.postRotate(normalized);
        Bitmap rotated = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(),
                matrix, true);
        return rotated == null ? source : rotated;
    }
}
