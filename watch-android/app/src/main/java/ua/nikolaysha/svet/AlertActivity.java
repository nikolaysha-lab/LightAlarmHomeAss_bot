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
        android.content.SharedPreferences sp = getSharedPreferences("w", 0);
        try { face.d = new JSONObject(sp.getString("last", "{}")); } catch (Exception e) { face.d = new JSONObject(); }
        face.at = sp.getLong("at", 0);
        face.invalidate();
    }

    static class Face extends View {
        JSONObject d = new JSONObject();
        long at; // когда пришло событие — чтобы понять, «сегодня» в графике это ещё сегодня или уже нет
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

        /** «08:00 – 12:00» → {480, 720}; все интервалы из строки */
        static java.util.List<int[]> slots(String t) {
            java.util.List<int[]> r = new java.util.ArrayList<>();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,2}):(\\d{2})\\s*[–-]\\s*(\\d{1,2}):(\\d{2})").matcher(t);
            while (m.find()) r.add(new int[]{Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)) * 60 + Integer.parseInt(m.group(4))});
            return r;
        }

        void arcs(Canvas cv, RectF o, java.util.List<int[]> L, int color) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.BUTT); p.setColor(color);
            for (int[] x : L) if (x[1] > x[0]) cv.drawArc(o, -90 + x[0] / 4f, (x[1] - x[0]) / 4f, false, p);
        }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2;
            if (d.length() == 0) { text(cv, "Пока ничего не приходило", cx, cy, w * 0.06f, 0xFFBBBBBB, false); return; }
            String type = d.optString("type");
            int col = WatchListener.color(type);
            int soc = -1; try { soc = Integer.parseInt(d.optString("c_soc")); } catch (Exception ignored) {}
            float sw = w * 0.045f, r = w / 2 - sw;
            RectF o = new RectF(cx - r, cy - r, cx + r, cy + r);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw); p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(0xFF2A2A2A); cv.drawArc(o, 0, 360, false, p);
            String head = d.optString("w_head");
            String lines = d.optString("w_lines");
            if (soc < 0 && !lines.isEmpty()) { schedule(cv, o, head, lines, col); return; }
            // кольцо — заряд батареи, засечки на 50, 20 и 10 %
            if (soc > 0) { p.setColor(col); cv.drawArc(o, -90, 3.6f * Math.min(100, soc), false, p); }
            p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeWidth(w * 0.012f); p.setColor(0xFF000000);
            for (int f : new int[]{50, 20, 10}) {
                double a = Math.toRadians(-90 + 3.6 * f);
                float c1 = (float) Math.cos(a), s1 = (float) Math.sin(a), r0 = r - sw * 0.8f, r2 = r + sw * 0.8f;
                cv.drawLine(cx + r0 * c1, cy + r0 * s1, cx + r2 * c1, cy + r2 * s1, p);
            }
            if ("battery".equals(type)) head = head.replaceAll("\\s*\\d+%$", ""); // процент и так крупно в центре
            if ("full".equals(type)) head = "Заряжена";
            text(cv, "● " + head, cx, cy - h * 0.23f, w * 0.068f, col, true);
            String next = d.optString("w_next"), was = "off".equals(type) ? "" : d.optString("w_was");
            if (soc >= 0) {
                text(cv, soc + "%", cx, cy + w * 0.06f, w * 0.23f, 0xFFFFFFFF, true);
                text(cv, d.optString("w_note"), cx, cy + h * 0.155f, w * 0.06f, 0xFFBBBBBB, false);
            } else {
                text(cv, d.optString("w_note"), cx, cy + w * 0.02f, w * 0.07f, 0xFFFFFFFF, true);
            }
            if (next.isEmpty()) { next = was; was = ""; } // «за 3:20» у «Заряжена» — второй строкой
            text(cv, next, cx, cy + h * 0.255f, w * 0.064f, 0xFFFFFFFF, false);
            text(cv, was, cx, cy + h * 0.335f, w * 0.05f, 0xFF888888, false);
        }

        static long day(java.util.Calendar c) {
            java.util.Calendar x = (java.util.Calendar) c.clone();
            x.set(java.util.Calendar.HOUR_OF_DAY, 12); x.set(java.util.Calendar.MINUTE, 0); x.set(java.util.Calendar.SECOND, 0); x.set(java.util.Calendar.MILLISECOND, 0);
            return x.getTimeInMillis();
        }

        /** график ДТЭК: кольцо — сутки (0 ч сверху), отключения закрашены, бледным — как было до изменения */
        void schedule(Canvas cv, RectF o, String head, String lines, int col) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2;
            java.util.List<int[]> now = new java.util.ArrayList<>(), old = new java.util.ArrayList<>();
            String sub = "", rest = "";
            for (String ln : lines.split("\n")) {
                String t = ln.replaceAll("^[^\\p{L}\\p{N}]+", "").trim();
                if (t.isEmpty()) continue;
                if (t.startsWith("было")) old.addAll(slots(t));
                else if (!slots(t).isEmpty() && !Character.isLetter(t.charAt(0))) now.addAll(slots(t));
                else if (sub.isEmpty()) sub = t; else if (rest.isEmpty()) rest = t;
            }
            head = head.replace("Появился график", "График").replace(" на ", " · ");
            if (now.isEmpty() && old.isEmpty()) { // экстренные и прочие сообщения ДТЭК без времени — просто текст
                p.setStyle(Paint.Style.STROKE); p.setColor(col); cv.drawArc(o, 0, 360, false, p);
                text(cv, head, cx, cy - h * 0.18f, w * 0.068f, col, true);
                text(cv, sub, cx, cy, w * 0.06f, 0xFFFFFFFF, false);
                text(cv, rest, cx, cy + h * 0.1f, w * 0.055f, 0xFFBBBBBB, false);
                return;
            }
            arcs(cv, o, old, (col & 0x00FFFFFF) | 0x4D000000);
            arcs(cv, o, now, col);
            // точка «сейчас», если график на сегодняшний день
            java.util.Calendar k = java.util.Calendar.getInstance(), got = java.util.Calendar.getInstance();
            got.setTimeInMillis(at);
            int days = (int) Math.round((day(k) - day(got)) / 86_400_000.0);
            if (at > 0 && (head.contains("сегодня") && days == 0 || head.contains("завтра") && days == 1)) {
                double a = Math.toRadians(-90 + (k.get(java.util.Calendar.HOUR_OF_DAY) * 60 + k.get(java.util.Calendar.MINUTE)) / 4.0);
                float rr = w / 2 - w * 0.045f, px = cx + rr * (float) Math.cos(a), py = cy + rr * (float) Math.sin(a);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFF000000); cv.drawCircle(px, py, w * 0.042f, p);
                p.setColor(0xFFFFFFFF); cv.drawCircle(px, py, w * 0.028f, p);
                if (head.contains("завтра")) head = head.replace("завтра", "сегодня");
            }
            float rl = w * 0.355f;
            String[] hrs = {"0", "6", "12", "18"};
            for (int i = 0; i < 4; i++) {
                double a = Math.toRadians(-90 + 90 * i);
                text(cv, hrs[i], cx + rl * (float) Math.cos(a), cy + rl * (float) Math.sin(a) + w * 0.02f, w * 0.05f, 0xFF666666, false);
            }
            text(cv, head, cx, cy - h * 0.15f, w * 0.062f, col, true);
            float y = cy - h * 0.03f;
            for (int i = 0; i < now.size() && i < 3; i++) {
                int[] x = now.get(i);
                text(cv, String.format(java.util.Locale.ROOT, "%02d:%02d–%02d:%02d", x[0] / 60, x[0] % 60, x[1] / 60, x[1] % 60),
                        cx, y, w * 0.075f, 0xFFFFFFFF, true);
                y += h * 0.095f;
            }
            if (now.isEmpty()) { text(cv, "свет весь день", cx, y, w * 0.07f, 0xFFFFFFFF, true); y += h * 0.095f; }
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("без света[^·]*").matcher(sub);
            String foot = now.size() > 3 ? "ещё " + (now.size() - 3) + " — в телефоне" : m.find() ? m.group().trim() : "";
            text(cv, foot, cx, y - h * 0.01f, w * 0.05f, 0xFF888888, false);
        }
    }
}
