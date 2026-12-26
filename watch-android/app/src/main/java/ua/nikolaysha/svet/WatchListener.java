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

/** Событие от «Светлячка» с телефона: вибрация, круг на весь экран и тихая запись в списке уведомлений.
 *  Полноэкранные уведомления Wear OS не поддерживает — круг открываем сами; уведомление тихое, чтобы не всплывало поверх. */
public class WatchListener extends WearableListenerService {
    @Override public void onMessageReceived(MessageEvent e) {
        if (!"/svet".equals(e.getPath())) return;
        String json = new String(e.getData(), StandardCharsets.UTF_8);
        getSharedPreferences("w", 0).edit().putString("last", json).putLong("at", System.currentTimeMillis()).apply();
        try { show(this, new JSONObject(json)); } catch (Exception ignored) {}
        SvetTile.refresh(this); // плитка — сразу свежие данные
    }

    static int color(String type) {
        return "on".equals(type) || "full".equals(type) ? 0xFF3ECF7A : "battery".equals(type) ? 0xFFFFB547 : "schedule".equals(type) ? 0xFF4AA3FF : 0xFFFF5A5F;
    }

    /** цвет события; у «Связи» — по уровню: вернулась зелёный, пропал SmartESS (плата на связи) жёлтый, иначе красный */
    static int color(JSONObject d) {
        String type = d.optString("type");
        if ("alarm".equals(type)) return "ok".equals(d.optString("w_lvl")) ? 0xFF3ECF7A : 0xFFFF3B30;
        if (!"link".equals(type)) return color(type);
        String l = d.optString("w_lvl");
        return "ok".equals(l) ? 0xFF3ECF7A : "warn".equals(l) ? 0xFFFFB547 : 0xFFFF5A5F;
    }

    static void show(Context c, JSONObject d) {
        String type = d.optString("type");
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.deleteNotificationChannel("alerts"); // канал прошлых сборок: всплывал поверх круга
        nm.createNotificationChannel(new NotificationChannel("log", "Свет и батарея", NotificationManager.IMPORTANCE_LOW));
        Intent open = new Intent(c, AlertActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify("off".equals(type) || "on".equals(type) ? 1 : 2, new Notification.Builder(c, "log")
                .setSmallIcon(R.drawable.ic_notif)
                .setColor(color(d))
                .setContentTitle(d.optString("title"))
                .setContentText(d.optString("w_text"))
                .setContentIntent(pi) // нажатие в списке — снова круг
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .build());
        Vibrator v = c.getSystemService(Vibrator.class);
        if (v != null) {
            long[] p = "off".equals(type) || "critical".equals(type) || "alarm".equals(type) && !"ok".equals(d.optString("w_lvl")) ? new long[]{0, 400, 150, 400, 150, 400}
                    : "on".equals(type) ? new long[]{0, 120, 100, 120} : new long[]{0, 250};
            v.vibrate(VibrationEffect.createWaveform(p, -1));
        }
        try { c.startActivity(open); } catch (Exception ignored) {} // круг на весь экран
    }
}
