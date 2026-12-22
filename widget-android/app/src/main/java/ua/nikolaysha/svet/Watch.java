package ua.nikolaysha.svet;

import android.content.Context;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.CapabilityClient;
import com.google.android.gms.wearable.CapabilityInfo;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Пересылка события на часы, где стоит «Светлячок» (метка svet_watch). Работает в фоне, ошибки не мешают телефону. */
final class Watch {
    private Watch() {}

    /** Стоит ли «Светлячок» на часах. В фоне спрашиваем часы (до 3 с), на главном потоке — по последнему ответу. */
    static boolean hasApp(Context c) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return Push.p(c).getBoolean("watchApp", false);
        try {
            CapabilityInfo ci = Tasks.await(Wearable.getCapabilityClient(c.getApplicationContext())
                    .getCapability("svet_watch", CapabilityClient.FILTER_REACHABLE), 3, TimeUnit.SECONDS);
            boolean has = !ci.getNodes().isEmpty();
            Push.p(c).edit().putBoolean("watchApp", has).apply();
            return has;
        } catch (Exception e) { return Push.p(c).getBoolean("watchApp", false); }
    }

    /** Обновить запомненный ответ (при открытии приложения) */
    static void refresh(Context c) { Context app = c.getApplicationContext(); new Thread(() -> hasApp(app)).start(); }

    static void send(Context c, String json) {
        Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                CapabilityInfo ci = Tasks.await(Wearable.getCapabilityClient(app)
                        .getCapability("svet_watch", CapabilityClient.FILTER_REACHABLE), 10, TimeUnit.SECONDS);
                Set<Node> nodes = ci.getNodes();
                Push.p(app).edit().putBoolean("watchApp", !nodes.isEmpty()).apply(); // запомнить: следующие уведомления на часы не дублировать
                byte[] data = json.getBytes(StandardCharsets.UTF_8);
                for (Node n : nodes) Tasks.await(Wearable.getMessageClient(app).sendMessage(n.getId(), "/svet", data), 10, TimeUnit.SECONDS);
            } catch (Exception e) {
                Push.p(app).edit().putString("watchErr", String.valueOf(e.getMessage())).apply();
            }
        }).start();
    }
}
