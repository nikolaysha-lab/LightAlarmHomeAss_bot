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
    static volatile long shownAt; // когда круг последний раз показался на экране
    Face face;

    @Override protected void onResume() {
        super.onResume();
        shownAt = System.currentTimeMillis();
        // круг на экране — всплывающее уведомление больше не нужно поверх: переложить его в список тихо
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        if (nm == null) return;
        for (android.service.notification.StatusBarNotification sb : nm.getActiveNotifications()) {
            android.app.Notification n = sb.getNotification();
            if (!"alerts".equals(n.getChannelId())) continue;
            android.os.Bundle x = n.extras;
            android.app.Notification q = new android.app.Notification.Builder(this, "log")
                    .setSmallIcon(R.drawable.ic_notif).setColor(n.color)
                    .setContentTitle(x.getCharSequence(android.app.Notification.EXTRA_TITLE))
                    .setContentText(x.getCharSequence(android.app.Notification.EXTRA_TEXT))
                    .setContentIntent(n.contentIntent).setAutoCancel(true).build();
            nm.cancel(sb.getId());
            nm.notify(sb.getId(), q);
        }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        face = new Face(this);
        face.setOnClickListener(v -> finish());
        setContentView(face);
        load();
        // первый запуск: без разрешения на уведомления часы не смогут всплывать
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
            return; // экран не закрываем, пока человек отвечает
        }
        face.postDelayed(() -> finish(), 15_000); // через 15 с круг закрывается сам, уведомление остаётся в списке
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
            float R = getWidth() / 2f, dy = Math.abs(y - p.getTextSize() * 0.35f - getHeight() / 2f);
            float max = 2f * (float) Math.sqrt(Math.max(0, R * R - dy * dy)) * 0.8f; // ширина круга на этой высоте
            while (p.measureText(t) > max && p.getTextSize() > size * 0.5f) p.setTextSize(p.getTextSize() - 1);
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
            String lines = d.optString("w_lines");
            if (soc < 0 && !lines.isEmpty()) { // график ДТЭК: полное синее кольцо и список отключений
                p.setStyle(Paint.Style.STROKE); p.setColor(col); cv.drawArc(o, 0, 360, false, p);
                text(cv, head.replace("Появился график", "График"), cx, cy - h * 0.22f, w * 0.07f, col, true);
                String[] L = lines.split("\n");
                float y = cy - h * 0.12f;
                for (int i = 0; i < L.length && i < 5; i++) {
                    String t = L[i].replaceAll("^[^\\p{L}\\p{N}]+", "").replace("  ", " ");
                    if (i > 0) t = t.replaceAll(" · .*$", ""); // на часах только время отключения
                    if (t.startsWith("было")) { // прежний график — мелко и серым, чтобы влез в круг
                        text(cv, t, cx, y, w * 0.045f, 0xFF888888, false);
                        y += h * 0.08f;
                        continue;
                    }
                    boolean first = i == 0;
                    text(cv, t, cx, y, w * (first ? 0.056f : 0.07f), first ? 0xFFBBBBBB : 0xFFFFFFFF, !first);
                    y += h * (first ? 0.11f : 0.095f);
                }
                if (L.length > 5) text(cv, "ещё " + (L.length - 5) + " — в телефоне", cx, y, w * 0.05f, 0xFF888888, false);
                return;
            }
            text(cv, "● " + head, cx, cy - h * 0.2f, w * 0.068f, col, true); // заголовок — только здесь, у графика свой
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
