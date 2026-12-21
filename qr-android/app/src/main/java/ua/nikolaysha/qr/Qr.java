package ua.nikolaysha.qr;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.net.Uri;

import java.io.InputStream;

/** Хранение кода и рисование: «мягкий» QR для виджета и чёткий чёрно-белый для сканера */
final class Qr {
    private Qr() {}

    private static SharedPreferences p(Context c) { return c.getSharedPreferences("qr", 0); }

    /** Текст выбранного кода или null — тогда показываем встроенный */
    static String text(Context c) { return p(c).getString("text", null); }
    static void save(Context c, String t) { p(c).edit().putString("text", t).apply(); }
    static void clear(Context c) { p(c).edit().remove("text").apply(); }

    /** Прочитать фото из галереи (уменьшив до 1600 px) и распознать код. null — кода не нашли. */
    static String decode(Context c, Uri uri) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
        int s = 1;
        while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= 1600) s *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = s;
        Bitmap b;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) { b = BitmapFactory.decodeStream(in, null, o2); }
        if (b == null) throw new Exception("не картинка");
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        return QrCore.decodeRobust(px, w, h);
    }

    /** Мягкий QR для виджета: точки сливаются в плавные линии, скруглённые «глазки», прозрачный фон (фон даёт плашка) */
    static Bitmap soft(String text, int size, int fg) throws Exception {
        boolean[][] m = QrCore.matrix(text);
        int n = m.length;
        float u = size / (float) (n + 2); // поле — 1 модуль с каждой стороны
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
        pt.setColor(fg);
        float o = u; // отступ
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
            if (!m[y][x] || QrCore.inFinder(x, y, n)) continue;
            float cx = o + x * u + u / 2, cy = o + y * u + u / 2;
            cv.drawCircle(cx, cy, u / 2, pt);
            if (x + 1 < n && m[y][x + 1] && !QrCore.inFinder(x + 1, y, n))
                cv.drawRect(cx, cy - u / 2, cx + u, cy + u / 2, pt);
            if (y + 1 < n && m[y + 1][x] && !QrCore.inFinder(x, y + 1, n))
                cv.drawRect(cx - u / 2, cy, cx + u / 2, cy + u, pt);
        }
        int[][] eyes = { {0, 0}, {n - 7, 0}, {0, n - 7} };
        for (int[] e : eyes) {
            float l = o + e[0] * u, t = o + e[1] * u;
            Path ring = new Path();
            ring.setFillType(Path.FillType.EVEN_ODD);
            ring.addRoundRect(new RectF(l, t, l + 7 * u, t + 7 * u), 2.3f * u, 2.3f * u, Path.Direction.CW);
            ring.addRoundRect(new RectF(l + u, t + u, l + 6 * u, t + 6 * u), 1.3f * u, 1.3f * u, Path.Direction.CW);
            cv.drawPath(ring, pt);
            cv.drawRoundRect(new RectF(l + 2 * u, t + 2 * u, l + 5 * u, t + 5 * u), 1.1f * u, 1.1f * u, pt);
        }
        return bmp;
    }

    /** Чёткий QR для сканера: чёрные квадраты на белом, поле 2 модуля */
    static Bitmap plain(String text, int size) throws Exception {
        boolean[][] m = QrCore.matrix(text);
        int n = m.length;
        int u = Math.max(1, size / (n + 4));
        int s = u * (n + 4);
        Bitmap bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(Color.WHITE);
        Canvas cv = new Canvas(bmp);
        Paint pt = new Paint();
        pt.setColor(Color.BLACK);
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++)
            if (m[y][x]) cv.drawRect((x + 2) * u, (y + 2) * u, (x + 3) * u, (y + 3) * u, pt);
        return bmp;
    }
}
