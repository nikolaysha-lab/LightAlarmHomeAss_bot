package ua.nikolaysha.lift;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import com.google.firebase.messaging.FirebaseMessaging;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Уведомления про лифт и регистрация телефона в боте */
final class Lift {
    private Lift() {}

    static final String URL_REG = "https://power-watch.nikolaysha.workers.dev/push/register";
    static final String CH = "lift";
    static final int ID = 1; // одно уведомление: новое заменяет старое (на часах не копятся)

    static SharedPreferences p(Context c) { return c.getSharedPreferences("lift", 0); }

    static boolean known(String type) { return "soon".equals(type) || "off".equals(type) || "on".equals(type); }
    static String title(String type) {
        return "soon".equals(type) ? "⚡ Через 10 минут уйдёт свет" : "off".equals(type) ? "🔴 Свет пропал" : "✅ Свет вернулся";
    }
    static String text(String type) {
        return "soon".equals(type) ? "Лифт — под запретом. Только лестница."
                : "off".equals(type) ? "Лифт мёртв. Идём пешком." : "Лифт оживёт через пару минут. Подожди.";
    }

    static void channel(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CH) != null) return;
        NotificationChannel ch = new NotificationChannel(CH, "🛗 Лифт", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("Через 10 минут уйдёт свет, свет пропал, свет вернулся");
        ch.enableVibration(true);
        ch.setVibrationPattern(new long[]{0, 400, 150, 400, 150, 700}); // три толчка — не спутать с сообщениями
        ch.enableLights(true); ch.setLightColor(0xFFFFD84A);
        nm.createNotificationChannel(ch);
    }

    static void show(Context c, String type) {
        channel(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        p(c).edit().putString("last", type).putLong("at", System.currentTimeMillis()).apply();
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent open = PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int px = (int) (64 * c.getResources().getDisplayMetrics().density);
        Notification.Builder b = new Notification.Builder(c, CH).setSmallIcon(R.drawable.ic_notif)
                .setLargeIcon(Hero.bitmap(type, px)).setColor(Hero.accent(type))
                .setContentTitle(title(type)).setContentText(text(type))   // главное — в заголовке: часы показывают его первым
                .setStyle(new Notification.BigTextStyle().bigText(text(type)))
                .setCategory(Notification.CATEGORY_ALARM).setAutoCancel(true).setContentIntent(open)
                .setShowWhen(true).setWhen(System.currentTimeMillis());
        // «скоро» теряет смысл через 15 минут, «вернулся» — через час; «пропал» висит, пока не дадут свет
        if ("soon".equals(type)) b.setTimeoutAfter(15 * 60_000L);
        else if ("on".equals(type)) b.setTimeoutAfter(60 * 60_000L);
        nm.notify(ID, b.build());
    }

    /** взять токен Firebase и сообщить боту (при открытии приложения — на случай, если прошлый раз не вышло) */
    static void ensure(Context c) {
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(t -> {
                if (t.isSuccessful() && t.getResult() != null) new Thread(() -> register(c, t.getResult())).start();
                else p(c).edit().putString("err", "Firebase: " + (t.getException() != null ? t.getException().getMessage() : "нет токена")).apply();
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
            j.put("name", "Лифт · " + Build.MODEL);
            j.put("lift", true); // бот шлёт сюда только свет пропал / дали / скоро отключат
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
            s.edit().putString("err", "связь с ботом: " + e.getMessage()).apply();
        }
    }
}
