package ua.nikolaysha.svet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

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

    static void show(Context c, String type, String title, String body) {
        channels(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        int color = "off".equals(type) ? 0xFFFF5A5F : "on".equals(type) ? 0xFF3ECF7A : "battery".equals(type) ? 0xFFFFB547 : 0xFF4AA3FF;
        PendingIntent open = SvetWidget.link(c, "schedule".equals(type) ? SvetWidget.OPEN_DTEK : SvetWidget.OPEN_APP, 20);
        Notification n = new Notification.Builder(c, type)
                .setSmallIcon(R.drawable.ic_notif)
                .setColor(color)
                .setContentTitle(title)
                .setContentText(body.contains("\n") ? body.substring(0, body.indexOf('\n')) : body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(open)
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
