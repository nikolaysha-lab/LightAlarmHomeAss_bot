package ua.nikolaysha.qr;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.google.android.gms.wearable.DataItem;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.Wearable;

/** QR на часах. Сначала мягкий код на белом, как виджет телефона, с обычной яркостью
 *  (на максимальной камера сканера пересвечивается и мягкий код не читает).
 *  Нажатие — запасной чёткий чёрно-белый код на максимальной яркости, ещё нажатие — закрыть.
 *  Сам закрывается через 30 секунд. */
public class QrWatchActivity extends Activity {
    static final int BG = Color.WHITE, FG = 0xFF36312B; // белый фон, цвет кода — как на виджете телефона
    static final String BUILT_IN = "RMV1616";          // код по умолчанию, пока на телефоне не выбрали свой
    FrameLayout root;
    ImageView iv;
    int side;
    boolean plain; // показан запасной чёткий код

    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable close = this::finish;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription("QR-код");
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        side = (int) (Math.min(dm.widthPixels, dm.heightPixels) * 0.705f); // самый большой квадрат, который влезает в круг
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(side, side);
        p.gravity = android.view.Gravity.CENTER;
        root.addView(iv, p);
        root.setOnClickListener(v -> { if (plain) finish(); else { plain = true; show(); restart(); } });
        setContentView(root);
        show();
        // на случай, если код поменяли, пока приложение на часах не работало — спросим у телефона
        try {
            Wearable.getDataClient(this).getDataItems(Uri.parse("wear://*/qr")).addOnSuccessListener(buf -> {
                for (DataItem it : buf) {
                    String t = DataMapItem.fromDataItem(it).getDataMap().getString("text", "");
                    getSharedPreferences("qr", 0).edit().putString("text", t).apply();
                }
                buf.release();
                show();
            });
        } catch (Throwable ignored) {}
    }

    void restart() { h.removeCallbacks(close); h.postDelayed(close, 30_000); }
    @Override protected void onResume() { super.onResume(); restart(); }
    @Override protected void onPause() { h.removeCallbacks(close); super.onPause(); finish(); } // ушёл с экрана — не держим

    void show() {
        String t = getSharedPreferences("qr", 0).getString("text", "");
        if (t == null || t.isEmpty()) t = BUILT_IN;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = plain ? 1f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(lp);
        root.setBackgroundColor(plain ? Color.WHITE : BG);
        try {
            BitmapDrawable d = new BitmapDrawable(getResources(), plain ? plain(t, side) : soft(t, side));
            d.setFilterBitmap(!plain); // у чёткого края модулей резкие
            iv.setImageDrawable(d);
        } catch (Exception ignored) {}
    }

    /** Мягкий QR, как на виджете: поле 1 модуль, точки сливаются в линии, «глазки» скруглены */
    static Bitmap soft(String text, int size) throws Exception {
        boolean[][] m = QrCore.matrix(text);
        int n = m.length;
        float u = size / (float) (n + 2), o = u;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
        pt.setColor(FG);
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
            if (!m[y][x] || finder(x, y, n)) continue;
            float cx = o + x * u + u / 2, cy = o + y * u + u / 2;
            cv.drawCircle(cx, cy, u / 2, pt);
            if (x + 1 < n && m[y][x + 1] && !finder(x + 1, y, n)) cv.drawRect(cx, cy - u / 2, cx + u, cy + u / 2, pt);
            if (y + 1 < n && m[y + 1][x] && !finder(x, y + 1, n)) cv.drawRect(cx - u / 2, cy, cx + u / 2, cy + u, pt);
        }
        for (int[] e : new int[][]{{0, 0}, {n - 7, 0}, {0, n - 7}}) {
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
    static boolean finder(int x, int y, int n) { return (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7); }

    /** Чёткий QR без рамки: белое поле вокруг даёт сам белый экран. Модуль — целое число пикселей. */
    static Bitmap plain(String text, int size) throws Exception {
        boolean[][] m = QrCore.matrix(text);
        int n = m.length, u = Math.max(1, size / n), s = u * n;
        int[] px = new int[s * s];
        java.util.Arrays.fill(px, Color.WHITE);
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++)
            if (m[y][x]) for (int dy = 0; dy < u; dy++) java.util.Arrays.fill(px, (y * u + dy) * s + x * u, (y * u + dy) * s + x * u + u, Color.BLACK);
        return Bitmap.createBitmap(px, s, s, Bitmap.Config.ARGB_8888);
    }
}
