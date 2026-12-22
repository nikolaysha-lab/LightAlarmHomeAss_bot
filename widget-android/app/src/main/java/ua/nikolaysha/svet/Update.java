package ua.nikolaysha.svet;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Обновление прямо из приложения: «Доступна новая версия · Установить» — скачать APK и поставить поверх */
final class Update {
    private Update() {}

    static final String APK = "https://github.com/nikolaysha-lab/LightAlarmHomeAss_bot/releases/latest/download/svet-doma.apk";

    static SharedPreferences p(Context c) { return c.getSharedPreferences("update", 0); }

    static long current(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode(); }
        catch (Exception e) { return 0; }
    }

    /** Номер последней сборки, если она новее установленной, иначе 0 */
    static long available(Context c) {
        long a = p(c).getLong("apk", 0);
        return a > current(c) ? a : 0;
    }

    /** Бот прислал номер последней сборки (вместе с данными виджета) — один раз на версию показать уведомление */
    static void seen(Context c, long apk) {
        if (apk <= 0) return;
        SharedPreferences s = p(c);
        s.edit().putLong("apk", apk).apply();
        if (apk <= current(c) || s.getLong("told", 0) == apk) return;
        s.edit().putLong("told", apk).apply();
        Push.channels(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        Intent i = new Intent(c, SettingsActivity.class).putExtra("install", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent open = PendingIntent.getActivity(c, 30, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(4, new Notification.Builder(c, "update")
                .setSmallIcon(R.drawable.ic_notif)
                .setColor(0xFF4AA3FF)
                .setContentTitle("📲 Доступна новая версия · 1." + apk)
                .setContentText("Нажми — скачаю и установлю поверх, виджеты останутся")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }

    /** Скачать и установить. Первый раз Android попросит разрешить установку из «Свет дома» — потом не спросит. */
    static void install(Activity a, Runnable onState) {
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(a, "Разреши «Светлячок» устанавливать обновления и вернись назад", Toast.LENGTH_LONG).show();
            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName())));
            p(a).edit().putBoolean("resume", true).apply(); // после возврата продолжим сами
            return;
        }
        SharedPreferences s = p(a);
        s.edit().putString("state", "Скачиваю…").putBoolean("busy", true).apply();
        onState.run();
        Context c = a.getApplicationContext();
        new Thread(() -> {
            String st;
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(APK).openConnection(); // GitHub отвечает переадресацией — она проходит сама
                h.setConnectTimeout(20000); h.setReadTimeout(60000);
                if (h.getResponseCode() != 200) throw new Exception("GitHub ответил " + h.getResponseCode());
                PackageInstaller pi = c.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(c.getPackageName());
                int id = pi.createSession(sp);
                try (PackageInstaller.Session ses = pi.openSession(id)) {
                    try (InputStream in = h.getInputStream(); OutputStream out = ses.openWrite("svet-doma.apk", 0, h.getContentLengthLong())) {
                        byte[] buf = new byte[64 * 1024];
                        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                        ses.fsync(out);
                    }
                    Intent r = new Intent(c, Result.class);
                    PendingIntent cb = PendingIntent.getBroadcast(c, 31, r, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    ses.commit(cb.getIntentSender());
                }
                h.disconnect();
                st = "Скачано — подтверди установку";
            } catch (Exception e) {
                st = "Не получилось: " + e.getMessage();
            }
            s.edit().putString("state", st).putBoolean("busy", false).apply();
            a.runOnUiThread(onState);
        }).start();
    }

    /** Ответ установщика Android: показать окно подтверждения или записать ошибку */
    public static class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (status != PackageInstaller.STATUS_SUCCESS) {
                String m = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                p(c).edit().putString("state", "Установка не прошла" + (m != null ? ": " + m : "")).apply();
            }
        }
    }
}
