package ua.nikolaysha.svet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.widget.RemoteViews;

import java.util.Map;

import com.google.firebase.messaging.FirebaseMessaging;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Пуши: каналы уведомлений (свой звук у каждого типа), показ уведомления, регистрация телефона в боте */
final class Push {
    private Push() {}

    static final String URL_REG = "https://power-watch.nikolaysha.workers.dev/push/register";

    /** тип пуша → канал. Звук, вибрацию и важность каждого канала человек меняет в настройках Android.
     *  Важность 4 — всплывает поверх экрана, 3 — тихо в шторку. Каналы v2: важность старых уже не поменять. */
    static final String[][] CHANNELS = {
            // id, название, описание, важность, цвет (полоса, подсветка краёв экрана)
            {"v2_off", "🔴 Свет пропал", "Всплывает. Заряд, на сколько хватит, когда включат", "4", "FF5A5F"},
            {"v2_on", "🟢 Свет дали", "Всплывает. Сколько не было света, следующее отключение", "4", "3ECF7A"},
            {"v2_critical", "‼️ Инвертор вот-вот отключится", "Всплывает. Заряд почти на нуле", "4", "FF3B30"},
            {"v2_battery", "🟠 Батарея садится", "Тихо в шторку. Заряд падает, света нет долго", "3", "FFB547"},
            {"v2_schedule", "📅 График ДТЭК", "Тихо в шторку. Новый график, изменения, экстренные", "3", "4AA3FF"},
            {"update", "📲 Новая версия приложения", "Нажми — скачается и установится поверх", "2", "4AA3FF"},
    };
    static final String[] OLD = {"off", "on", "battery", "schedule"};

    static String[] row(String type) {
        String id = "update".equals(type) ? "update" : "v2_" + type;
        for (String[] r : CHANNELS) if (r[0].equals(id)) return r;
        return CHANNELS[4];
    }
    static int color(String type) { return 0xFF000000 | Integer.parseInt(row(type)[4], 16); }

    /** «Тихо до утра»: до 07:00 уведомления не показываем (кроме «инвертор вот-вот отключится»), виджет обновляется */
    static boolean quiet(Context c) { return System.currentTimeMillis() < p(c).getLong("quiet", 0); }
    static long nextMorning() {
        java.util.Calendar k = java.util.Calendar.getInstance();
        if (k.get(java.util.Calendar.HOUR_OF_DAY) >= 7) k.add(java.util.Calendar.DAY_OF_MONTH, 1);
        k.set(java.util.Calendar.HOUR_OF_DAY, 7); k.set(java.util.Calendar.MINUTE, 0); k.set(java.util.Calendar.SECOND, 0);
        return k.getTimeInMillis();
    }

    /** Кнопки под уведомлением */
    public static class Act extends android.content.BroadcastReceiver {
        @Override public void onReceive(Context c, android.content.Intent i) {
            if ("quiet".equals(i.getAction())) {
                p(c).edit().putLong("quiet", nextMorning()).apply();
                NotificationManager nm = c.getSystemService(NotificationManager.class);
                if (nm != null) nm.cancel(i.getIntExtra("id", 0));
            }
        }
    }

    static SharedPreferences p(Context c) { return c.getSharedPreferences("push", 0); }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        for (String old : OLD) nm.deleteNotificationChannel(old); // каналы первой версии
        for (String[] ch : CHANNELS) {
            NotificationChannel n = new NotificationChannel(ch[0], ch[1], Integer.parseInt(ch[3]));
            n.setDescription(ch[2]);
            n.enableLights(true); n.setLightColor(0xFF000000 | Integer.parseInt(ch[4], 16)); // цвет подсветки краёв / индикатора
            nm.createNotificationChannel(n); // повторный вызов не сбрасывает то, что человек настроил сам
        }
    }

    static void show(Context c, String type, String title, String body) { show(c, type, title, body, null); }

    /** Шкала заряда картинкой — так цвет работает на любой версии Android */
    static Bitmap bar(int pct, int color) {
        int w = 600, h = 16;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x33888888);
        cv.drawRoundRect(new RectF(0, 0, w, h), h / 2f, h / 2f, p);
        p.setColor(color);
        float fw = Math.max(h, w * Math.max(0, Math.min(100, pct)) / 100f);
        if (pct > 0) cv.drawRoundRect(new RectF(0, 0, fw, h), h / 2f, h / 2f, p);
        return b;
    }

    /** Заголовок без значка и времени: «🔴 Свет пропал · 08:10» → «Свет пропал» */
    static String head(String title) {
        String t = title.replaceAll("^[^\\p{L}\\p{N}]+", "");
        int i = t.indexOf(" · "); if (i > 0 && t.substring(i + 3).matches("\\d{1,2}:\\d{2}.*")) t = t.substring(0, i);
        i = t.indexOf(" — "); if (i > 0) t = t.substring(0, i);
        return t.trim();
    }

    /** Кольцо заряда как на плитке часов: тёмный круг, цветная дуга, крупный процент */
    static Bitmap ring(int pct, int color) {
        int s = 256;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF111111);
        cv.drawCircle(s / 2f, s / 2f, s / 2f, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(22); p.setStrokeCap(Paint.Cap.ROUND);
        RectF r = new RectF(20, 20, s - 20, s - 20);
        p.setColor(0xFF333333); cv.drawArc(r, 0, 360, false, p);
        p.setColor(color); if (pct > 0) cv.drawArc(r, -90, 360f * Math.min(100, pct) / 100f, false, p);
        // число и «%» центрируем вместе
        p.setStyle(Paint.Style.FILL); p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));
        String t = String.valueOf(pct);
        p.setTextSize(pct >= 100 ? 80 : 100);
        float tw = p.measureText(t);
        Paint.FontMetrics fm = p.getFontMetrics();
        float base = s / 2f - (fm.ascent + fm.descent) / 2f;
        Paint q = new Paint(p); q.setTextSize(40); q.setColor(0xFFBBBBBB);
        float x0 = s / 2f - (tw + 4 + q.measureText("%")) / 2f;
        p.setColor(0xFFFFFFFF);
        cv.drawText(t, x0, base, p);
        cv.drawText("%", x0 + tw + 4, base, q);
        return b;
    }

    /** Две короткие строки для часов: «хватит до 02:05 · вкл. в 10:30» */
    static String watchText(String note, String r1, String right) {
        String a = note.replaceAll(" · .*$", "");
        String b = r1.replace("по графику включение в", "вкл. в").replace("следующее по графику", "след.")
                .replace("следующее отключение", "след.").replace(" – ", "–");
        if (a.isEmpty()) a = right;
        return a.isEmpty() ? b : b.isEmpty() ? a : a + " · " + b;
    }

    static String g(Map<String, String> d, String k) { String v = d == null ? null : d.get(k); return v == null ? "" : v; }

    static void show(Context c, String type, String title, String body, Map<String, String> d) {
        channels(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        int color = color(type);
        int id = "off".equals(type) || "on".equals(type) ? 1 : "battery".equals(type) || "critical".equals(type) ? 2 : 3;
        PendingIntent open = SvetWidget.link(c, "schedule".equals(type) ? SvetWidget.OPEN_DTEK : SvetWidget.OPEN_APP, 20);
        Notification.Builder nb = new Notification.Builder(c, row(type)[0])
                .setSmallIcon(R.drawable.ic_notif)
                .setColor(color)
                .setContentTitle(title)
                .setContentText(body.contains("\n") ? body.substring(0, body.indexOf('\n')) : body)
                .setContentIntent(open);
        String soc = g(d, "c_soc"), note = g(d, "c_note"), right = g(d, "c_right"), r1 = g(d, "c_r1");
        boolean power = "off".equals(type) || "on".equals(type) || "battery".equals(type) || "critical".equals(type);
        boolean card = power && !(soc.isEmpty() && right.isEmpty());
        Notification.WearableExtender wear = new Notification.WearableExtender();
        if (power) { // кнопки: график, батарея, тихо до утра
            android.graphics.drawable.Icon ic = android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_notif);
            nb.addAction(new Notification.Action.Builder(ic, "График", SvetWidget.link(c, SvetWidget.OPEN_DTEK, 21)).build());
            nb.addAction(new Notification.Action.Builder(ic, "Батарея", SvetWidget.link(c, SvetWidget.OPEN_APP, 22)).build());
            android.content.Intent q = new android.content.Intent(c, Act.class).setAction("quiet").putExtra("id", id);
            Notification.Action quietA = new Notification.Action.Builder(ic, "Тихо до утра",
                    PendingIntent.getBroadcast(c, 23 + id, q, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build();
            nb.addAction(quietA);
            // на часах — только «Тихо до утра» (свои кнопки часов заменяют телефонные; совсем без кнопок Android не даёт)
            wear.addAction(quietA);
        }
        if (card) {
            // карточка как у виджета; свёрнуто — одна строка: «Свет пропал · 100% · хватит до 02:05»
            String h = head(title);
            StringBuilder line = new StringBuilder(h);
            if (!soc.isEmpty()) line.append(" · ").append(soc).append('%');
            if (!note.isEmpty()) line.append(" · ").append(note.replaceAll(" · .*$", ""));
            else if (!right.isEmpty()) line.append(" · ").append(right);
            RemoteViews small = new RemoteViews(c.getPackageName(), R.layout.notif_small);
            small.setTextViewText(R.id.n_line, line);
            RemoteViews big = new RemoteViews(c.getPackageName(), R.layout.notif_big);
            big.setInt(R.id.n_stripe, "setBackgroundColor", color);
            big.setTextViewText(R.id.n_head, h);
            big.setTextColor(R.id.n_head, color);
            big.setTextViewText(R.id.n_right, ""); // «свет был …» не влезало рядом с заголовком — теперь внизу
            if (soc.isEmpty()) {
                big.setViewVisibility(R.id.n_battrow, android.view.View.GONE);
                big.setViewVisibility(R.id.n_bar, android.view.View.GONE);
            } else {
                big.setTextViewText(R.id.n_soc, soc + "%");
                big.setTextViewText(R.id.n_note, note);
                int pct = 0; try { pct = Integer.parseInt(soc); } catch (Exception ignored) {}
                big.setImageViewBitmap(R.id.n_bar, bar(pct, color));
            }
            String bottom = right.isEmpty() ? r1 : r1.isEmpty() ? right : right + "\n" + r1; // «свет был 4 ч 20 мин» и строка графика
            big.setTextViewText(R.id.n_r1, bottom);
            big.setViewVisibility(R.id.n_r1, bottom.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
            nb.setStyle(new Notification.DecoratedCustomViewStyle()).setCustomContentView(small).setCustomBigContentView(big);
            // часы (Galaxy Watch) карточку не показывают: им кольцо заряда картинкой, заголовок с цветной точкой и две короткие строки
            String dot = "on".equals(type) ? "🟢 " : "battery".equals(type) ? "🟠 " : "🔴 ";
            nb.setContentTitle(dot + h).setContentText(watchText(note, r1, right));
            // кольцо справа убрано: на телефоне дублировало заряд из карточки
        } else if ("schedule".equals(type)) {
            // карточка графика в том же стиле: строки «🔴 08:00 – 10:30 · 2,5 ч» → крупный список, «было: …» — мелко
            String h = head(title), sub = "", was = "";
            StringBuilder list = new StringBuilder(), shortL = new StringBuilder();
            for (String ln : body.split("\n")) {
                String t = ln.trim(); if (t.isEmpty()) continue;
                boolean slot = !Character.isLetterOrDigit(t.codePointAt(0)) && t.matches(".*\\d{1,2}:\\d{2}.*");
                if (slot) {
                    String x = t.replaceAll("^[^\\p{L}\\p{N}]+", "").trim();
                    list.append(list.length() > 0 ? "\n" : "").append(x);
                    String tm = x.replaceAll(" · .*$", "").replace(" – ", "–");
                    shortL.append(shortL.length() > 0 ? ", " : "").append(tm);
                } else if (t.startsWith("было")) was = t;
                else sub = sub.isEmpty() ? t : sub + "\n" + t;
            }
            RemoteViews small = new RemoteViews(c.getPackageName(), R.layout.notif_small);
            small.setTextViewText(R.id.n_line, h + (shortL.length() > 0 ? " · " + shortL : sub.isEmpty() ? "" : " · " + sub.split("\n")[0]));
            RemoteViews big = new RemoteViews(c.getPackageName(), R.layout.notif_sched);
            big.setInt(R.id.s_stripe, "setBackgroundColor", color);
            big.setTextViewText(R.id.s_head, h);
            big.setTextColor(R.id.s_head, color);
            big.setTextViewText(R.id.s_sub, sub);
            big.setViewVisibility(R.id.s_sub, sub.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
            big.setTextViewText(R.id.s_list, list);
            big.setViewVisibility(R.id.s_list, list.length() == 0 ? android.view.View.GONE : android.view.View.VISIBLE);
            big.setTextViewText(R.id.s_was, was);
            big.setViewVisibility(R.id.s_was, was.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
            nb.setStyle(new Notification.DecoratedCustomViewStyle()).setCustomContentView(small).setCustomBigContentView(big);
            nb.setContentTitle("📅 " + h).setContentText(shortL.length() > 0 ? shortL.toString() : sub);
        } else {
            nb.setStyle(new Notification.BigTextStyle().bigText(body));
        }
        nb.extend(wear); // отдаём уведомление на часы
        // на часах стоит свой «Светлячок» — он покажет событие сам, телефонное туда не дублируем
        if (!"update".equals(type)) {
            if (Watch.hasApp(c)) nb.setLocalOnly(true);
            String h2 = head(title);
            java.util.Map<String, String> w = new java.util.HashMap<>();
            w.put("type", type); w.put("title", ("on".equals(type) ? "🟢 " : "battery".equals(type) ? "🟠 " : "schedule".equals(type) ? "📅 " : "🔴 ") + h2);
            w.put("w_head", h2); w.put("c_soc", soc);
            w.put("w_note", card ? note.replaceAll(" · .*$", "") : (body.contains("\n") ? body.substring(0, body.indexOf('\n')) : body));
            w.put("w_next", watchText("", r1, ""));
            w.put("w_was", right);
            w.put("w_lines", card ? "" : body); // график: «Завтра · без света 5 ч» и строки отключений
            w.put("w_text", card ? watchText(note, r1, right) : body);
            Watch.send(c, new org.json.JSONObject(w).toString());
        }
        Notification n = nb
                .setAutoCancel(true)
                .setCategory("schedule".equals(type) ? Notification.CATEGORY_EVENT : Notification.CATEGORY_STATUS)
                .build();
        // свет: одно уведомление на оба события (новое заменяет старое); батарея и график — свои
        nm.notify(id, n);
    }

    /** Взять текущий токен Firebase и отправить в бот (при открытии приложения — на случай, если прошлый раз не вышло) */
    static void ensure(Context c) {
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(t -> {
                if (t.isSuccessful() && t.getResult() != null) {
                    String tok = t.getResult();
                    new Thread(() -> register(c, tok)).start();
                } else {
                    p(c).edit().putString("err", "Firebase: " + (t.getException() != null ? t.getException().getMessage() : "нет токена")).apply();
                }
            });
        } catch (Throwable x) { p(c).edit().putString("err", x.toString()).apply(); }
    }

    static synchronized void register(Context c, String token) {
        SharedPreferences s = p(c);
        try {
            JSONObject j = new JSONObject();
            j.put("token", token);
            String old = s.getString("token", null);
            if (old != null && !old.equals(token)) j.put("old", old);
            j.put("name", Build.MANUFACTURER + " " + Build.MODEL);
            HttpURLConnection h = (HttpURLConnection) new URL(URL_REG).openConnection();
            h.setConnectTimeout(15000); h.setReadTimeout(15000);
            h.setRequestMethod("POST"); h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = h.getOutputStream()) { o.write(j.toString().getBytes(StandardCharsets.UTF_8)); }
            int code = h.getResponseCode();
            h.disconnect();
            if (code != 200) throw new Exception("бот ответил " + code);
            s.edit().putString("token", token).putLong("reg", System.currentTimeMillis()).putString("err", "").apply();
        } catch (Exception e) {
            s.edit().putString("err", "регистрация: " + e.getMessage()).apply();
        }
    }
}
