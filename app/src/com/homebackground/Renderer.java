package com.homebackground;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.ExifInterface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Turns a picture into the home screen backgrounds, the same way tools/make_backgrounds.py does:
 * cover-crop to 1920x720, soften contrast, darken, desaturate a little, shade the top and
 * bottom edges. Page 1 uses the whole 1920x720; pages 2-3 use its lower 630 rows (they sit
 * under the 90 px status bar), so the picture lines up between pages.
 */
final class Renderer {
    static final int W = 1920, H = 720, STATUS = 90, GRID_H = 630, MAP_W = 837;
    static final float CONTRAST = 0.8f, SATURATION = 0.85f;

    static final String MAP = "home_bg_weather_map.webp";
    static final String MAP_DEFAULT = "home_bg_weather_map_default.webp";
    static final String WEATHER = "home_bg_weather.png";
    static final String GRID = "home_bg.png";

    /** ccNC theme wallpaper: the name its theme format requires, and its size cap. */
    static final String WALLPAPER = "wallpaper.jpg";
    static final int WALLPAPER_MAX = 2 * 1024 * 1024;

    private Renderer() {}

    /** Rotation in degrees from the JPEG EXIF orientation (phone photos), else 0. */
    static int rotation(String path) {
        try {
            switch (new ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                case ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case ExifInterface.ORIENTATION_ROTATE_270: return 270;
                default: return 0;
            }
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /**
     * Decodes {@code path} upright, subsampled as far as possible while still covering
     * outW x outH. Returns null if it is not a picture Android can read.
     */
    static Bitmap decode(String path, int outW, int outH) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int rot = rotation(path);
        int w = rot % 180 == 0 ? o.outWidth : o.outHeight;
        int h = rot % 180 == 0 ? o.outHeight : o.outWidth;
        float scale = Math.max((float) outW / w, (float) outH / h);
        // Halve while the halved picture still covers outW x outH without enlarging.
        int sample = 1;
        while (scale * sample * 2 <= 1f) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b;
        try {
            b = BitmapFactory.decodeFile(path, o);
        } catch (OutOfMemoryError e) {
            o.inSampleSize = sample * 2;
            b = BitmapFactory.decodeFile(path, o);
        }
        if (b == null || rot == 0) return b;
        Matrix m = new Matrix();
        m.postRotate(rot);
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    /** The part of {@code src} shown at outW x outH; {@code focus} 0..1 moves it along the axis with room. */
    static Rect crop(Bitmap src, int outW, int outH, float focus) {
        int sw = src.getWidth(), sh = src.getHeight();
        float scale = Math.max((float) outW / sw, (float) outH / sh);
        int cw = Math.min(sw, Math.round(outW / scale));
        int ch = Math.min(sh, Math.round(outH / scale));
        int slackX = sw - cw, slackY = sh - ch;
        int left, top;
        if (slackY >= slackX) {
            left = slackX / 2;
            top = Math.round(slackY * focus);
        } else {
            left = Math.round(slackX * focus);
            top = slackY / 2;
        }
        return new Rect(left, top, left + cw, top + ch);
    }

    /** Mean luminance (0..255) of the cropped area, like PIL's ImageEnhance.Contrast uses. */
    private static float meanLuma(Bitmap src, Rect c) {
        Bitmap s = Bitmap.createBitmap(64, 24, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        new Canvas(s).drawBitmap(src, c, new Rect(0, 0, 64, 24), p);
        int[] px = new int[64 * 24];
        s.getPixels(px, 0, 64, 0, 0, 64, 24);
        s.recycle();
        double sum = 0;
        for (int v : px) sum += (299 * ((v >> 16) & 255) + 587 * ((v >> 8) & 255) + 114 * (v & 255)) / 1000.0;
        return (float) (sum / px.length);
    }

    /** The darkened picture at outW x outH (1920x720 for real, smaller for the preview). */
    static Bitmap render(Bitmap src, int outW, int outH, float focus, float brightness) {
        Rect c = crop(src, outW, outH, focus);
        float m = meanLuma(src, c);

        ColorMatrix cm = new ColorMatrix(new float[] {
                CONTRAST, 0, 0, 0, (1 - CONTRAST) * m,
                0, CONTRAST, 0, 0, (1 - CONTRAST) * m,
                0, 0, CONTRAST, 0, (1 - CONTRAST) * m,
                0, 0, 0, 1, 0});
        ColorMatrix b = new ColorMatrix();
        b.setScale(brightness, brightness, brightness, 1);
        cm.postConcat(b);
        ColorMatrix s = new ColorMatrix();
        s.setSaturation(SATURATION);
        cm.postConcat(s);

        Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        cv.drawColor(0xff000000);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        cv.drawBitmap(src, c, new RectF(0, 0, outW, outH), p);

        // Edges darkened to 72 %, easing to none a quarter of the way in.
        Paint v = new Paint(Paint.DITHER_FLAG);
        v.setShader(new LinearGradient(0, 0, 0, outH,
                new int[] {0x47000000, 0, 0, 0x47000000}, new float[] {0f, 0.25f, 0.75f, 1f},
                Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, outW, outH, v);
        out.setHasAlpha(false);
        return out;
    }

    /** Writes the files hb-apply expects for the chosen pages into {@code dir}. */
    static void write(Bitmap full, File dir, boolean page1, boolean grid) throws IOException {
        if (full.getWidth() != W || full.getHeight() != H) throw new IOException("picture is not 1920x720");
        if (page1) {
            save(full, new File(dir, MAP), Bitmap.CompressFormat.WEBP, 95);
            Bitmap right = Bitmap.createBitmap(full, W - MAP_W, 0, MAP_W, H);
            save(right, new File(dir, MAP_DEFAULT), Bitmap.CompressFormat.WEBP, 95);
            right.recycle();
            save(full, new File(dir, WEATHER), Bitmap.CompressFormat.PNG, 100);
        }
        if (grid) {
            Bitmap lower = Bitmap.createBitmap(full, 0, STATUS, W, GRID_H);
            save(lower, new File(dir, GRID), Bitmap.CompressFormat.PNG, 100);
            lower.recycle();
        }
    }

    /**
     * Writes wallpaper.jpg for a ccNC theme. ccNC takes one full 1920x720 picture, so none
     * of the launcher's crops apply here: no 630-row grid slice, no 837 px map panel.
     * Its format requires JPEG at most 2 MB, hence the quality step-down - a photo at this
     * size lands around 300-600 KB at quality 92, so the loop rarely runs twice.
     */
    static void writeWallpaper(Bitmap full, File dir) throws IOException {
        if (full.getWidth() != W || full.getHeight() != H) throw new IOException("picture is not 1920x720");
        File f = new File(dir, WALLPAPER);
        int q = 92;
        while (true) {
            save(full, f, Bitmap.CompressFormat.JPEG, q);
            if (f.length() <= WALLPAPER_MAX || q <= 40) break;
            q -= 12;
        }
        if (f.length() > WALLPAPER_MAX) throw new IOException("the picture will not fit in ccNC's 2 MB wallpaper limit");
    }

    private static void save(Bitmap b, File f, Bitmap.CompressFormat fmt, int quality) throws IOException {
        FileOutputStream out = new FileOutputStream(f);
        try {
            if (!b.compress(fmt, quality, out)) throw new IOException("could not encode " + f.getName());
            out.getFD().sync();
        } finally {
            out.close();
        }
        if (f.length() == 0) throw new IOException("empty " + f.getName());
    }
}
