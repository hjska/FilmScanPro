package com.filmscan.pro;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Saves images into shared MediaStore collections (Android 10+). */
final class MediaStoreSaver {
    private static final int JPEG_QUALITY = 95;

    private MediaStoreSaver() {
    }

    static String newBaseName() {
        return "FilmScan_" + timestamp();
    }

    static String newJpegName() {
        return newBaseName() + ".jpg";
    }

    static Uri saveDng(Context context, File dngFile, String displayName) throws IOException {
        if (dngFile == null || !dngFile.exists()) {
            throw new IOException("DNG file missing");
        }
        return saveImageFile(context, dngFile, displayName, "image/x-adobe-dng");
    }

    static void deleteUri(Context context, Uri uri) {
        if (uri == null) return;
        try {
            context.getContentResolver().delete(uri, null, null);
        } catch (Exception ignored) {
        }
    }

    private static String timestamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
    }

    static Uri saveBitmapAsJpeg(Context context, Bitmap bitmap, int orientationDegrees,
                                String displayName) throws IOException {
        File temp = new File(context.getCacheDir(), "export_" + System.nanoTime() + ".jpg");
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    throw new IOException("JPEG compression failed");
                }
            }
            setExifOrientation(temp, orientationDegrees);
            return saveImageFile(context, temp, displayName);
        } finally {
            // Keep the temporary file removal explicit; the caller may have already deleted it.
            if (temp.exists()) temp.delete();
        }
    }

    static Uri saveRawJpeg(Context context, byte[] jpegBytes, int orientationDegrees,
                           String displayName) throws IOException {
        File temp = new File(context.getCacheDir(), "raw_" + System.nanoTime() + ".jpg");
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(jpegBytes);
            }
            setExifOrientation(temp, orientationDegrees);
            return saveImageFile(context, temp, displayName);
        } finally {
            if (temp.exists()) temp.delete();
        }
    }

    private static void setExifOrientation(File file, int rotationDegrees) throws IOException {
        int orientation;
        int normalized = ((rotationDegrees % 360) + 360) % 360;
        switch (normalized) {
            case 90:
                orientation = ExifInterface.ORIENTATION_ROTATE_90;
                break;
            case 180:
                orientation = ExifInterface.ORIENTATION_ROTATE_180;
                break;
            case 270:
                orientation = ExifInterface.ORIENTATION_ROTATE_270;
                break;
            case 0:
            default:
                orientation = ExifInterface.ORIENTATION_NORMAL;
                break;
        }
        ExifInterface exif = new ExifInterface(file.getAbsolutePath());
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(orientation));
        exif.saveAttributes();
    }

    private static Uri saveImageFile(Context context, File file, String displayName)
            throws IOException {
        return saveImageFile(context, file, displayName, "image/jpeg");
    }

    private static Uri saveImageFile(Context context, File file, String displayName,
                                     String mimeType) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
        values.put(MediaStore.Images.Media.MIME_TYPE, mimeType);
        values.put(MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/FilmScan");
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("MediaStore insert failed");
        try {
            try (InputStream in = new FileInputStream(file);
                 OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException("MediaStore output failed");
                copy(in, out);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            return uri;
        } catch (IOException | RuntimeException e) {
            try {
                resolver.delete(uri, null, null);
            } catch (Exception ignored) {
            }
            throw e;
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[32 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
    }
}
