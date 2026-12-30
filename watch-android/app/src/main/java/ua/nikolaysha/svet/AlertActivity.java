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
            int col = WatchListener.color(d);
            int soc = -1; try { soc = Integer.parseInt(d.optString("c_soc")); } catch (Exception ignored) {}
            float dn = getResources().getDisplayMetrics().density;
            float sw = 3.5f * dn, r = w / 2 - 4 * dn - sw / 2; // тонкое кольцо 3,5 и отступ от края, как на плитке
            RectF o = new RectF(cx - r, cy - r, cx + r, cy + r);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw); p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(0xFF2A2A2A); cv.drawArc(o, 0, 360, false, p);
            String head = d.optString("w_head");
            String lines = d.optString("w_lines");
            if ("schedule".equals(type)) { schedule(cv, o, sw, head, lines); return; }
            if ("link".equals(type)) { link(cv, WatchListener.color(d)); return; }
            String until = d.optString("w_until");
            if ("off".equals(type) && !until.isEmpty()) { // аварийные по адресу
                String why = head.replaceFirst("^ДТЭК:\\s*", "");
                dtek(cv, o, sw, "Аварийные отключения", why.contains("новое время") ? "ДТЭК сообщил время" : why, "?".equals(until) ? "" : until);
                return;
            }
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
            // знак «Світлячок» над заголовком: дом горит / погас / светлячок краснеет (мало заряда)
            if ("off".equals(type) || "on".equals(type) || "battery".equals(type) || "critical".equals(type) || "full".equals(type)) {
                float ls = w * 0.15f;
                cv.save(); cv.translate(cx - ls / 2, cy - h * 0.41f);
                Logo.draw(cv, Logo.state(type), ls, false);
                cv.restore();
            }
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

        /** «Связь»: значок платы или облака, что случилось, крупно время, строка под ним */
        void link(Canvas cv, int col) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2;
            android.graphics.drawable.Drawable ic = getContext().getDrawable("cloud".equals(d.optString("w_what")) ? R.drawable.ic_cloud : R.drawable.ic_chip);
            if (ic != null) {
                int s = (int) (w * 0.15f);
                ic = ic.mutate(); ic.setTint(col);
                ic.setBounds((int) (cx - s / 2f), (int) (cy - h * 0.33f), (int) (cx + s / 2f), (int) (cy - h * 0.33f + s));
                ic.draw(cv);
            }
            String head = d.optString("w_head");
            int cut = head.indexOf(" не на связи") > 0 ? head.indexOf(" не на связи") : head.indexOf(" снова") > 0 ? head.indexOf(" снова")
                    : head.indexOf(" от ") > 0 ? head.indexOf(" от ") : -1;
            if (cut > 0) { // две строки, как на макете: «Плата у батареи / не на связи»
                text(cv, head.substring(0, cut).replace(" (SmartESS)", ""), cx, cy - h * 0.07f, w * 0.068f, 0xFFFFFFFF, false);
                text(cv, head.substring(cut + 1).replace("инвертора (SmartESS)", "SmartESS"), cx, cy + h * 0.005f, w * 0.068f, 0xFFFFFFFF, false);
            } else text(cv, head, cx, cy - h * 0.03f, w * 0.068f, 0xFFFFFFFF, false);
            text(cv, d.optString("w_dur"), cx, cy + h * 0.2f, w * 0.18f, col, false);
            text(cv, d.optString("w_note"), cx, cy + h * 0.3f, w * 0.058f, 0xFF9A9AA0, false);
        }

        static long day(java.util.Calendar c) {
            java.util.Calendar x = (java.util.Calendar) c.clone();
            x.set(java.util.Calendar.HOUR_OF_DAY, 12); x.set(java.util.Calendar.MINUTE, 0); x.set(java.util.Calendar.SECOND, 0); x.set(java.util.Calendar.MILLISECOND, 0);
            return x.getTimeInMillis();
        }

        static final int AMBER = 0xFFFFB547, BLUE = 0xFF4AA3FF;

        /** кольцо суток как на плитке: засечка каждый час, подписи 0, 3 … 21 в разрывах */
        void dayRing(Canvas cv, RectF o, float sw) {
            float w = getWidth(), cx = w / 2, cy = getHeight() / 2f, r = o.width() / 2;
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.BUTT);
            for (int hh = 0; hh < 24; hh++) {
                double a = Math.toRadians(-90 + 15 * hh);
                float c1 = (float) Math.cos(a), s1 = (float) Math.sin(a);
                if (hh % 3 != 0) {
                    p.setStyle(Paint.Style.STROKE); p.setColor(0xFF000000); p.setStrokeWidth(w * 0.006f);
                    cv.drawLine(cx + (r - sw * 0.9f) * c1, cy + (r - sw * 0.9f) * s1, cx + (r + sw * 0.9f) * c1, cy + (r + sw * 0.9f) * s1, p);
                } else {
                    p.setStyle(Paint.Style.FILL); p.setColor(0xFF000000);
                    cv.drawCircle(cx + r * c1, cy + r * s1, w * (hh > 9 ? 0.03f : 0.025f), p);
                    String t = String.valueOf(hh);
                    p.setTextSize(w * 0.04f); p.setTextAlign(Paint.Align.CENTER); p.setColor(hh % 6 == 0 ? 0xFFBDBDBD : 0xFF8A8A8A);
                    p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                    cv.drawText(t, cx + r * c1, cy + r * s1 + w * 0.014f, p);
                }
            }
            p.setStrokeWidth(sw);
        }

        /** белая чёрточка «сейчас» на кольце суток */
        void nowTick(Canvas cv, RectF o, float sw) {
            float w = getWidth(), cx = w / 2, cy = getHeight() / 2f, r = o.width() / 2;
            java.util.Calendar k = java.util.Calendar.getInstance();
            double a = Math.toRadians(-90 + (k.get(java.util.Calendar.HOUR_OF_DAY) * 60 + k.get(java.util.Calendar.MINUTE)) / 4.0);
            float c1 = (float) Math.cos(a), s1 = (float) Math.sin(a);
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.BUTT); p.setColor(0xFFFFFFFF); p.setStrokeWidth(w * 0.012f);
            cv.drawLine(cx + (r - sw * 0.9f) * c1, cy + (r - sw * 0.9f) * s1, cx + (r + sw * 0.9f) * c1, cy + (r + sw * 0.9f) * s1, p);
            p.setStrokeWidth(sw);
        }

        static int nowMin() { java.util.Calendar k = java.util.Calendar.getInstance(); return k.get(java.util.Calendar.HOUR_OF_DAY) * 60 + k.get(java.util.Calendar.MINUTE); }
        static int toMin(String hm) { String[] x = hm.split(":"); return Integer.parseInt(x[0]) * 60 + Integer.parseInt(x[1]); }
        static String find(String re, String s) { java.util.regex.Matcher m = java.util.regex.Pattern.compile(re).matcher(s); return m.find() ? m.group(1) : ""; }

        /** экстренные или аварийные от ДТЭК: график не действует — на кольце только жёлтый отрезок до обещанного времени */
        void dtek(Canvas cv, RectF o, float sw, String title, String reason, String until) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2;
            if (!until.isEmpty()) {
                int a = nowMin(), e = toMin(until); if (e <= a) e += 1440;
                p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.BUTT); p.setColor(AMBER);
                cv.drawArc(o, -90 + a / 4f, (e - a) / 4f, false, p);
            }
            dayRing(cv, o, sw); nowTick(cv, o, sw);
            text(cv, title, cx, cy - h * 0.19f, w * 0.062f, AMBER, true);
            text(cv, reason, cx, cy - h * 0.1f, w * 0.055f, 0xFF888888, false);
            if (until.isEmpty()) text(cv, "время не сообщили", cx, cy + h * 0.06f, w * 0.075f, 0xFFFFFFFF, true);
            else text(cv, "до " + (title.startsWith("Авар") ? "~" : "") + until, cx, cy + h * 0.07f, w * 0.12f, AMBER, true);
            String bat = d.optString("w_batt");
            text(cv, bat, cx, cy + h * 0.2f, w * 0.06f, 0xFFBBBBBB, false);
        }

        /** график ДТЭК: кольцо — сутки (как на плитке), отключения синим, прежнее время бледным */
        void schedule(Canvas cv, RectF o, float sw, String head, String lines) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2;
            if (head.toLowerCase(java.util.Locale.ROOT).contains("экстренн")) { // экстренные: график не действует
                String u = find("до (\\d{1,2}:\\d{2})", head);
                if (head.contains("отменены")) { /* отмена — обычный текстовый экран ниже */ }
                else { dtek(cv, o, sw, "Экстренные отключения", "график не действует", u); return; }
            }
            java.util.List<int[]> now = new java.util.ArrayList<>(), old = new java.util.ArrayList<>();
            String sub = "", rest = "";
            for (String ln : lines.split("\n")) {
                String t = ln.replaceAll("^[^\\p{L}\\p{N}]+", "").trim();
                if (t.isEmpty()) continue;
                if (t.startsWith("было")) old.addAll(slots(t));
                else if (!slots(t).isEmpty() && !Character.isLetter(t.charAt(0))) now.addAll(slots(t));
                else if (sub.isEmpty()) sub = t; else if (rest.isEmpty()) rest = t;
            }
            boolean changed = head.contains("изменился");
            String day = head.contains("завтра") ? "завтра" : head.contains("сегодня") ? "сегодня" : "";
            if (now.isEmpty() && old.isEmpty() && !sub.contains("свет весь день")) { // прочие сообщения ДТЭК — просто текст
                dayRing(cv, o, sw);
                text(cv, head, cx, cy - h * 0.15f, w * 0.062f, BLUE, true);
                text(cv, sub, cx, cy, w * 0.06f, 0xFFFFFFFF, false);
                text(cv, rest, cx, cy + h * 0.1f, w * 0.055f, 0xFFBBBBBB, false);
                return;
            }
            arcs(cv, o, old, 0x4D4AA3FF);
            arcs(cv, o, now, BLUE);
            dayRing(cv, o, sw);
            // «сейчас» — только если график на сегодня (или вчерашний «на завтра», открытый сегодня)
            java.util.Calendar k = java.util.Calendar.getInstance(), got = java.util.Calendar.getInstance();
            got.setTimeInMillis(at);
            int days = (int) Math.round((day(k) - day(got)) / 86_400_000.0);
            if (at > 0 && ("сегодня".equals(day) && days == 0 || "завтра".equals(day) && days == 1)) { nowTick(cv, o, sw); day = "сегодня"; }
            String hrs = find("без света ([\\d,.]+ ?ч)", sub);
            text(cv, changed ? "График изменился" : "Появился график", cx, cy - h * 0.2f, w * 0.062f, BLUE, true);
            text(cv, (day + (hrs.isEmpty() ? " · свет весь день" : " · без света " + hrs)).replaceFirst("^ · ", ""), cx, cy - h * 0.12f, w * 0.055f, 0xFF888888, false);
            float y = cy - h * 0.0f;
            for (int i = 0; i < now.size() && i < 3; i++) {
                int[] x = now.get(i);
                text(cv, String.format(java.util.Locale.ROOT, "%02d:%02d–%02d:%02d", x[0] / 60, x[0] % 60, x[1] / 60, x[1] % 60),
                        cx, y, w * (now.size() == 1 ? 0.11f : 0.09f), 0xFFFFFFFF, true);
                y += h * (now.size() == 1 ? 0.13f : 0.1f);
            }
            if (now.size() > 3) { text(cv, "ещё " + (now.size() - 3) + " — в телефоне", cx, y, w * 0.05f, 0xFF888888, false); y += h * 0.07f; }
            for (int i = 0; i < old.size() && i < 2; i++) { // прежнее время — мелко и серым
                int[] x = old.get(i);
                text(cv, String.format(java.util.Locale.ROOT, "было %02d:%02d–%02d:%02d", x[0] / 60, x[0] % 60, x[1] / 60, x[1] % 60),
                        cx, y, w * 0.055f, 0xFF666666, false);
                y += h * 0.07f;
            }
        }
    }
}
