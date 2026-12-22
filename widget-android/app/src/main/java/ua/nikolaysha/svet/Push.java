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

    /** тип пуша → канал. Звук, вибрацию и важность каждого канала человек меняет в настройках Android */
    static final String[][] CHANNELS = {
            // id, название, описание, важность
            {"off", "🔴 Свет пропал", "Заряд батареи, на сколько хватит, когда включат по графику", "4"},
            {"on", "🟢 Свет дали", "Сколько не было света, следующее отключение", "3"},
            {"battery", "🟠 Батарея садится", "Когда света нет долго и заряд падает", "4"},
            {"schedule", "📅 График ДТЭК", "Появился график на завтра, график изменился", "3"},
            {"update", "📲 Новая версия приложения", "Нажми — скачается и установится поверх", "2"},
    };

    static SharedPreferences p(Context c) { return c.getSharedPreferences("push", 0); }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        for (String[] ch : CHANNELS) {
            NotificationChannel n = new NotificationChannel(ch[0], ch[1], Integer.parseInt(ch[3]));
            n.setDescription(ch[2]);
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

    static String g(Map<String, String> d, String k) { String v = d == null ? null : d.get(k); return v == null ? "" : v; }

    static void show(Context c, String type, String title, String body, Map<String, String> d) {
        channels(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        int color = "off".equals(type) ? 0xFFFF5A5F : "on".equals(type) ? 0xFF3ECF7A : "battery".equals(type) ? 0xFFFFB547 : 0xFF4AA3FF;
        PendingIntent open = SvetWidget.link(c, "schedule".equals(type) ? SvetWidget.OPEN_DTEK : SvetWidget.OPEN_APP, 20);
        Notification.Builder nb = new Notification.Builder(c, type)
                .setSmallIcon(R.drawable.ic_notif)
                .setColor(color)
                .setContentTitle(title)
                .setContentText(body.contains("\n") ? body.substring(0, body.indexOf('\n')) : body)
                .setContentIntent(open);
        String soc = g(d, "c_soc"), note = g(d, "c_note"), right = g(d, "c_right"), r1 = g(d, "c_r1");
        boolean card = ("off".equals(type) || "on".equals(type) || "battery".equals(type)) && !(soc.isEmpty() && right.isEmpty());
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
            big.setTextViewText(R.id.n_right, right);
            if (soc.isEmpty()) {
                big.setViewVisibility(R.id.n_battrow, android.view.View.GONE);
                big.setViewVisibility(R.id.n_bar, android.view.View.GONE);
            } else {
                big.setTextViewText(R.id.n_soc, soc + "%");
                big.setTextViewText(R.id.n_note, note);
                int pct = 0; try { pct = Integer.parseInt(soc); } catch (Exception ignored) {}
                big.setImageViewBitmap(R.id.n_bar, bar(pct, color));
            }
            big.setTextViewText(R.id.n_r1, r1);
            big.setViewVisibility(R.id.n_r1, r1.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
            nb.setStyle(new Notification.DecoratedCustomViewStyle()).setCustomContentView(small).setCustomBigContentView(big);
            // часы (Galaxy Watch) карточку не показывают — им короткий текст без шкал и значков
            StringBuilder w = new StringBuilder();
            if (!soc.isEmpty()) w.append(soc).append('%');
            for (String part : new String[]{note, right, r1}) if (!part.isEmpty()) w.append(w.length() > 0 ? "\n" : "").append(part);
            nb.setContentTitle(h).setContentText(w.toString().replace("\n", " · "));
            nb.extend(new Notification.WearableExtender()); // явно отдаём уведомление на часы
        } else {
            nb.setStyle(new Notification.BigTextStyle().bigText(body));
        }
        Notification n = nb
                .setAutoCancel(true)
                .setCategory("schedule".equals(type) ? Notification.CATEGORY_EVENT : Notification.CATEGORY_STATUS)
                .build();
        // свет: одно уведомление на оба события (новое заменяет старое); батарея и график — свои
        int id = "off".equals(type) || "on".equals(type) ? 1 : "battery".equals(type) ? 2 : 3;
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
