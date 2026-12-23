package ua.nikolaysha.qr;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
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

/** QR на часах: белый экран, мягкий код (как на виджете телефона) вписан в круг, максимальная яркость. Нажатие — закрыть, сам закрывается через 30 секунд (экран на максимальной яркости садит батарею). */
public class QrWatchActivity extends Activity {
    static final int BG = 0xFFFFFFFF, FG = 0xFF000000; // белый фон и чёрный код — сканер читает лучше всего
    ImageView iv;
    int side;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 1f;
        getWindow().setAttributes(lp);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG); // белое поле вокруг кода
        iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription("QR-код");
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        side = (int) (Math.min(dm.widthPixels, dm.heightPixels) * 0.705f); // самый большой квадрат, который влезает в круг
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(side, side);
        p.gravity = android.view.Gravity.CENTER;
        root.addView(iv, p);
        root.setOnClickListener(v -> finish());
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

    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable close = this::finish;
    @Override protected void onResume() { super.onResume(); h.removeCallbacks(close); h.postDelayed(close, 30_000); }
    @Override protected void onPause() { h.removeCallbacks(close); super.onPause(); finish(); } // ушёл с экрана — не держим

    void show() {
        String t = getSharedPreferences("qr", 0).getString("text", "");
        if (t != null && !t.isEmpty()) {
            try {
                BitmapDrawable d = new BitmapDrawable(getResources(), soft(t, side));
                iv.setImageDrawable(d);
                iv.setLayoutParams(sized(side));
                return;
            } catch (Exception ignored) {}
        }
        // встроенный код: уже с полем 1 модуль, как на виджете
        iv.setImageResource(R.drawable.qr_mod);
        iv.setLayoutParams(sized(side));
    }

    FrameLayout.LayoutParams sized(int px) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(px, px);
        p.gravity = android.view.Gravity.CENTER;
        return p;
    }

    /** Мягкий QR с полем 1 модуль, как на виджете (без поля углы кода упираются в чёрную рамку часов и сканер не находит «глазки»): точки сливаются в линии, «глазки» скруглены — как на виджете */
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
}
