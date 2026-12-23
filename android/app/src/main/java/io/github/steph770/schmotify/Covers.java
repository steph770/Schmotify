package io.github.steph770.schmotify;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;

/** Cover der Warteschlange als Dateien, damit Widget und Benachrichtigung sie auch ohne offene App zeigen. */
final class Covers {
    private static final int KEEP = 160;
    private static String cachedKey;
    private static Bitmap cached;

    private Covers() {}

    private static File dir(Context c) { File d = new File(c.getFilesDir(), "covers"); d.mkdirs(); return d; }
    static File file(Context c, String key) { return new File(dir(c), key.replaceAll("[^A-Za-z0-9_-]", "_")); }
    static Uri uri(Context c, String key) { return Uri.fromFile(file(c, key)); }

    static boolean put(Context c, String key, byte[] data) {
        File f = file(c, key), t = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(t)) { o.write(data); } catch (Exception e) { t.delete(); return false; }
        boolean ok = t.renameTo(f);
        synchronized (Covers.class) { if (key.equals(cachedKey)) cachedKey = null; }
        File[] all = dir(c).listFiles();
        if (all != null && all.length > KEEP) {
            Arrays.sort(all, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < all.length - KEEP; i++) all[i].delete();
        }
        return ok;
    }

    /** Quadratisch zugeschnitten, höchstens 640 Pixel (Widgets dürfen nicht beliebig groß werden). */
    static synchronized Bitmap load(Context c, String key) {
        if (key == null || key.isEmpty()) return null;
        if (key.equals(cachedKey)) return cached;
        File f = file(c, key);
        if (!f.exists()) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int side = Math.min(o.outWidth, o.outHeight);
        if (side <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = Math.max(1, Integer.highestOneBit(side / 640));
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null) return null;
        int s = Math.min(b.getWidth(), b.getHeight());
        b = Bitmap.createBitmap(b, (b.getWidth() - s) / 2, (b.getHeight() - s) / 2, s, s);
        if (s > 640) b = Bitmap.createScaledBitmap(b, 640, 640, true);
        b.setDensity(96); // gilt damit als groß genug, das Layout verkleinert es auf den vorhandenen Platz
        cachedKey = key; cached = b;
        return b;
    }

    /** Dunkler Grundton aus dem Cover, auf dem weiße Schrift immer lesbar ist. */
    static int tone(Bitmap b) {
        if (b == null) return 0xFF17181B;
        Bitmap s = Bitmap.createScaledBitmap(b, 16, 16, true);
        float x = 0, y = 0, sat = 0, sum = 0;
        float[] h = new float[3];
        for (int i = 0; i < 256; i++) {
            Color.colorToHSV(s.getPixel(i % 16, i / 16), h);
            float w = h[1] * h[2] + 0.02f;
            double a = Math.toRadians(h[0]);
            x += Math.cos(a) * w; y += Math.sin(a) * w; sat += h[1] * w; sum += w;
        }
        float hue = (float) Math.toDegrees(Math.atan2(y, x));
        if (hue < 0) hue += 360;
        float strength = (float) Math.hypot(x, y) / sum; // widersprechen sich die Farben, bleibt der Grund grau
        return Color.HSVToColor(new float[]{hue, Math.min(0.62f, sat / sum * strength), 0.24f});
    }
}
