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
        // ответ телефону: «Светлячок» на часах есть — телефонное уведомление сюда больше не слать
        try { com.google.android.gms.wearable.Wearable.getMessageClient(this).sendMessage(e.getSourceNodeId(), "/svet_ack", new byte[0]); } catch (Exception ignored) {}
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
        nm.createNotificationChannel(new NotificationChannel("log", "Свет и батарея (в списке)", NotificationManager.IMPORTANCE_LOW));
        boolean screenOn = c.getSystemService(android.os.PowerManager.class).isInteractive();

        Intent open = new Intent(c, AlertActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String title = d.optString("title"), text = d.optString("w_text");
        // экран выключен — уведомление само открывает круг на весь экран;
        // включён — круг открываем сразу, а уведомление тихо кладём в список (иначе плашка поверх круга)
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
        // как в первой версии, где круг открывался: и полноэкранное уведомление, и прямой запуск
        try { c.startActivity(open); } catch (Exception ignored) {}
    }
}
