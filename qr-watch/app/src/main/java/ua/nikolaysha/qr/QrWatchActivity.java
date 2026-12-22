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

/** QR на часах: белый экран, максимальная яркость, код вписан в круг. Нажатие — закрыть. */
public class QrWatchActivity extends Activity {
    ImageView iv;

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
        int side = (int) (getResources().getDisplayMetrics().widthPixels * 0.70f); // квадрат, вписанный в круглый экран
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

    void show() {
        String t = getSharedPreferences("qr", 0).getString("text", "");
        if (t != null && !t.isEmpty()) {
            try {
                BitmapDrawable d = new BitmapDrawable(getResources(), plain(t, 400));
                d.setFilterBitmap(false); // края модулей резкие
                iv.setImageDrawable(d);
                return;
            } catch (Exception ignored) {}
        }
        iv.setImageResource(R.drawable.qr); // встроенный код
    }

    /** Чёткий QR: чёрные квадраты на белом, поле 2 модуля */
    static Bitmap plain(String text, int size) throws Exception {
        boolean[][] m = QrCore.matrix(text);
        int n = m.length, u = Math.max(1, size / (n + 4)), s = u * (n + 4);
        Bitmap bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(Color.WHITE);
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++)
            if (m[y][x]) for (int dy = 0; dy < u; dy++) for (int dx = 0; dx < u; dx++) bmp.setPixel((x + 2) * u + dx, (y + 2) * u + dy, Color.BLACK);
        return bmp;
    }
}
