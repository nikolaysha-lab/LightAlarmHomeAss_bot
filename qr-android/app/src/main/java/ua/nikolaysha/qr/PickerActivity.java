package ua.nikolaysha.qr;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Главный экран: какой код сейчас в виджете + выбрать фото с QR из галереи */
public class PickerActivity extends Activity {
    private static final int PICK = 42;
    private ImageView preview;
    private TextView info;
    private Button pick, reset;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        float dp = getResources().getDisplayMetrics().density;
        int d16 = (int) (16 * dp);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(d16 + (int) (8 * dp), (int) (40 * dp), d16 + (int) (8 * dp), d16);

        TextView title = new TextView(this);
        title.setText("Мой QR");
        title.setTextSize(26);
        title.setGravity(Gravity.CENTER);
        root.addView(title, lp(-1, -2, d16));

        // превью как на рабочем столе: мягкий код на плашке
        FrameLayout card = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(getColor(R.color.qr_bg));
        bg.setCornerRadius(26 * dp);
        card.setBackground(bg);
        card.setPadding(d16, d16, d16, d16);
        preview = new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setContentDescription("QR-код в виджете");
        preview.setOnClickListener(v -> startActivity(new Intent(this, QrActivity.class)));
        card.addView(preview, new FrameLayout.LayoutParams(-1, (int) (240 * dp)));
        root.addView(card, lp((int) (272 * dp), -2, (int) (12 * dp)));

        info = new TextView(this);
        info.setGravity(Gravity.CENTER);
        info.setTextSize(14);
        root.addView(info, lp(-1, -2, (int) (24 * dp)));

        pick = new Button(this);
        pick.setText("Выбрать фото QR из галереи");
        pick.setAllCaps(false);
        pick.setTextSize(16);
        pick.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(i, "Фото с QR-кодом"), PICK);
        });
        root.addView(pick, lp(-1, -2, (int) (8 * dp)));

        reset = new Button(this);
        reset.setText("Вернуть встроенный код");
        reset.setAllCaps(false);
        reset.setOnClickListener(v -> { Qr.clear(this); refresh("Встроенный код восстановлен"); });
        root.addView(reset, lp(-1, -2, 0));

        TextView hint = new TextView(this);
        hint.setText("Подойдёт скриншот или фото кода. Приложение прочитает код и нарисует его заново — виджет обновится сам. Добавить виджет: долгое нажатие на рабочем столе → Виджеты → «Мой QR».");
        hint.setTextSize(13);
        hint.setAlpha(0.7f);
        hint.setGravity(Gravity.CENTER);
        root.addView(hint, lp(-1, -2, 0));

        setContentView(root);
        refresh(null);
    }

    private void refresh(String msg) {
        String t = Qr.text(this);
        boolean own = false;
        if (t != null) {
            try { preview.setImageBitmap(Qr.soft(t, 600, getColor(R.color.qr_fg))); own = true; }
            catch (Exception e) { Qr.clear(this); }
        }
        if (!own) preview.setImageResource(R.drawable.qr_mod);
        reset.setEnabled(own);
        String what = own ? "Код: " + shorten(t) : "Сейчас встроенный код";
        info.setText(msg != null ? msg + "\n" + what : what);
        QrWidget.renderAll(this);
        QrSync.push(this); // тот же код — на часы
    }

    private static String shorten(String s) { return s.length() > 60 ? s.substring(0, 57) + "…" : s; }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req != PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        pick.setEnabled(false);
        info.setText("Ищу код на фото…");
        new Thread(() -> {
            String t, err = null;
            try { t = Qr.decode(this, uri); } catch (Exception e) { t = null; err = e.getMessage(); }
            final String text = t, error = err;
            runOnUiThread(() -> {
                pick.setEnabled(true);
                if (text != null) { Qr.save(this, text); refresh("Код обновлён ✓"); }
                else refresh(error != null ? "Не удалось открыть фото: " + error
                        : "QR на фото не найден. Попробуй кадр, где код крупнее и ровнее.");
            });
        }).start();
    }

    private static LinearLayout.LayoutParams lp(int w, int h, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(0, 0, 0, bottom);
        return p;
    }
}
