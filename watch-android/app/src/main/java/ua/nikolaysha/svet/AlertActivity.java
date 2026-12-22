package ua.nikolaysha.svet;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONObject;

/** Всплывающий экран в стиле плитки: кольцо заряда по краю, событие, крупный процент, когда хватит / когда включат.
 *  Нажатие или свайп — закрыть. Из списка приложений — последнее событие. */
public class AlertActivity extends Activity {
    Face face;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        face = new Face(this);
        face.setOnClickListener(v -> finish());
        setContentView(face);
        load();
        face.postDelayed(() -> finish(), 30_000); // через 30 с экран гаснет сам, уведомление остаётся
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); load(); }

    void load() {
        try { face.d = new JSONObject(getSharedPreferences("w", 0).getString("last", "{}")); } catch (Exception e) { face.d = new JSONObject(); }
        face.invalidate();
    }

    static class Face extends View {
        JSONObject d = new JSONObject();
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Face(Context c) { super(c); setBackgroundColor(0xFF000000); }

        void text(Canvas cv, String t, float x, float y, float size, int color, boolean bold) {
            if (t == null || t.isEmpty()) return;
            p.setStyle(Paint.Style.FILL); p.setColor(color); p.setTextSize(size); p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Typeface.create(Typeface.DEFAULT, bold ? Typeface.BOLD : Typeface.NORMAL));
            float max = getWidth() * 0.78f; // по краям круглого экрана места меньше — ужимаем длинные строки
            while (p.measureText(t) > max && p.getTextSize() > size * 0.7f) p.setTextSize(p.getTextSize() - 1);
            cv.drawText(t, x, y, p);
        }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2;
            if (d.length() == 0) { text(cv, "Пока ничего не приходило", cx, cy, w * 0.06f, 0xFFBBBBBB, false); return; }
            String type = d.optString("type");
            int col = WatchListener.color(type);
            int soc = -1; try { soc = Integer.parseInt(d.optString("c_soc")); } catch (Exception ignored) {}
            // кольцо по краю экрана: заряд батареи
            float sw = w * 0.045f, r = w / 2 - sw;
            RectF o = new RectF(cx - r, cy - r, cx + r, cy + r);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw); p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(0xFF2A2A2A); cv.drawArc(o, 0, 360, false, p);
            if (soc > 0) { p.setColor(col); cv.drawArc(o, -90, 3.6f * Math.min(100, soc), false, p); }
            String head = d.optString("w_head");
            text(cv, "● " + head, cx, cy - h * 0.2f, w * 0.068f, col, true);
            if (soc >= 0) {
                text(cv, soc + "%", cx, cy + w * 0.07f, w * 0.22f, 0xFFFFFFFF, true);
                text(cv, d.optString("w_note"), cx, cy + h * 0.15f, w * 0.06f, 0xFFBBBBBB, false);
            } else {
                text(cv, d.optString("w_note"), cx, cy + w * 0.02f, w * 0.07f, 0xFFFFFFFF, true);
            }
            text(cv, d.optString("w_next"), cx, cy + h * 0.25f, w * 0.064f, 0xFFFFFFFF, false);
            text(cv, d.optString("w_was"), cx, cy + h * 0.33f, w * 0.05f, 0xFF888888, false);
        }
    }
}
