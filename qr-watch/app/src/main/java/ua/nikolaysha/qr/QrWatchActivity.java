package ua.nikolaysha.qr;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.google.android.gms.wearable.DataItem;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.Wearable;

/** QR на часах: белый экран, максимальная яркость, код вписан в круг. Нажатие — закрыть, сам закрывается через 30 секунд (экран на максимальной яркости садит батарею).
 *  Мягкий стиль, как на виджете телефона, сканер с часов не читает — здесь только чёткий код. */
public class QrWatchActivity extends Activity {
    ImageView iv;
    int side;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 1f;
        getWindow().setAttributes(lp);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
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
                BitmapDrawable d = new BitmapDrawable(getResources(), plain(t, side));
                d.setFilterBitmap(false); // края модулей резкие
                iv.setImageDrawable(d);
                iv.setLayoutParams(sized(side));
                return;
            } catch (Exception ignored) {}
        }
        // встроенный код нарисован с белым полем 3 модуля из 27 — растягиваем так, чтобы сам код занял весь квадрат
        iv.setImageResource(R.drawable.qr);
        iv.setLayoutParams(sized(side * 27 / 21));
    }

    FrameLayout.LayoutParams sized(int px) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(px, px);
        p.gravity = android.view.Gravity.CENTER;
        return p;
    }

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
