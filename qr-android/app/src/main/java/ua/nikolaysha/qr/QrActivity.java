package ua.nikolaysha.qr;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** QR на весь экран: белый фон, максимальная яркость, нажатие — закрыть */
public class QrActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 1f;
        getWindow().setAttributes(lp);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        ImageView iv = new ImageView(this);
        String t = Qr.text(this);
        boolean ok = false;
        if (t != null) {
            try {
                int w = getResources().getDisplayMetrics().widthPixels;
                BitmapDrawable d = new BitmapDrawable(getResources(), Qr.plain(t, w));
                d.setFilterBitmap(false); // края модулей остаются резкими при растяжении
                iv.setImageDrawable(d);
                ok = true;
            } catch (Exception ignored) {}
        }
        if (!ok) iv.setImageResource(R.drawable.qr);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription("QR-код");

        root.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        root.setOnClickListener(x -> finish());
        iv.setOnClickListener(x -> finish());
        setContentView(root);
    }
}
