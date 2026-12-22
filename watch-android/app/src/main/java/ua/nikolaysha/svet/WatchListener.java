package ua.nikolaysha.svet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.VibrationEffect;
import android.os.Vibrator;

import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.WearableListenerService;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/** Пуш, пересланный «Светлячком» с телефона: вибрация, всплывающий экран в стиле плитки и уведомление */
public class WatchListener extends WearableListenerService {
    @Override public void onMessageReceived(MessageEvent e) {
        if (!e.getPath().startsWith("/svet")) return;
        String json = new String(e.getData(), StandardCharsets.UTF_8);
        getSharedPreferences("w", 0).edit().putString("last", json).putLong("at", System.currentTimeMillis()).apply();
        try { show(this, new JSONObject(json)); } catch (Exception ignored) {}
    }

    static int color(String type) {
        return "on".equals(type) ? 0xFF3ECF7A : "battery".equals(type) ? 0xFFFFB547 : "schedule".equals(type) ? 0xFF4AA3FF : 0xFFFF5A5F;
    }

    static void show(Context c, JSONObject d) {
        String type = d.optString("type");
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel("alerts", "Свет и батарея", NotificationManager.IMPORTANCE_HIGH);
        ch.enableVibration(false); // вибрируем сами — у каждого события свой ритм
        nm.createNotificationChannel(ch);
        NotificationChannel quiet = new NotificationChannel("log", "Свет и батарея (в списке)", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(quiet);
        boolean screenOn = c.getSystemService(android.os.PowerManager.class).isInteractive();
        Intent open = new Intent(c, AlertActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String title = d.optString("title"), text = d.optString("w_text");
        // экран выключен — уведомление само откроет круг на весь экран;
        // включён — круг открываем сами, а уведомление кладём в список тихо (без плашки поверх круга)
        Notification.Builder nb = new Notification.Builder(c, screenOn ? "log" : "alerts")
                .setSmallIcon(R.drawable.ic_notif)
                .setColor(color(type))
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS);
        if (!screenOn) nb.setFullScreenIntent(pi, true);
        Notification n = nb.build();
        nm.notify("off".equals(type) || "on".equals(type) ? 1 : 2, n);
        Vibrator v = c.getSystemService(Vibrator.class);
        if (v != null) {
            long[] p = "off".equals(type) || "critical".equals(type) ? new long[]{0, 400, 150, 400, 150, 400}
                    : "on".equals(type) ? new long[]{0, 120, 100, 120} : new long[]{0, 250};
            v.vibrate(VibrationEffect.createWaveform(p, -1));
        }
        // экран включён — открываем сразу (полноэкранное уведомление при включённом экране показывает только плашку)
        if (screenOn) {
            AlertActivity.shownAt = 0;
            try { c.startActivity(open); } catch (Exception ignored) {}
            final int id = "off".equals(type) || "on".equals(type) ? 1 : 2;
            final Notification loud = new Notification.Builder(c, "alerts").setSmallIcon(R.drawable.ic_notif).setColor(color(type))
                    .setContentTitle(title).setContentText(text).setContentIntent(pi).setAutoCancel(true).build();
            // часы не дали открыть круг — тогда хотя бы обычная плашка, чтобы событие не потерялось
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                if (System.currentTimeMillis() - AlertActivity.shownAt > 5000) nm.notify(id, loud);
            }, 1500);
        }
    }
}
