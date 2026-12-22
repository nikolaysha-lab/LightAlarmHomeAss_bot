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
        // часы недавно подтвердили получение — точно есть, спрашивать не нужно
        if (System.currentTimeMillis() - Push.p(c).getLong("watchAck", 0) < 30L * 86400_000) return true;
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return Push.p(c).getBoolean("watchApp", false);
        try {
            CapabilityInfo ci = Tasks.await(Wearable.getCapabilityClient(c.getApplicationContext())
                    .getCapability("svet_watch", CapabilityClient.FILTER_ALL), 3, TimeUnit.SECONDS);
            boolean has = !ci.getNodes().isEmpty();
            Push.p(c).edit().putBoolean("watchApp", has).apply();
            return has;
        } catch (Exception e) { return Push.p(c).getBoolean("watchApp", false); }
    }

    /** Для кнопки «Проверить часы»: какие часы подключены и видно ли на них «Светлячок» */
    static String diag(Context c) {
        StringBuilder sb = new StringBuilder();
        try {
            java.util.List<Node> nodes = Tasks.await(Wearable.getNodeClient(c).getConnectedNodes(), 10, TimeUnit.SECONDS);
            sb.append("Подключено часов: ").append(nodes.size());
            for (Node n : nodes) sb.append("\n · ").append(n.getDisplayName());
            CapabilityInfo ci = Tasks.await(Wearable.getCapabilityClient(c)
                    .getCapability("svet_watch", CapabilityClient.FILTER_ALL), 10, TimeUnit.SECONDS);
            sb.append("\n«Светлячок» на часах: ").append(ci.getNodes().isEmpty() ? "не виден" : "есть");
            Push.p(c).edit().putBoolean("watchApp", !ci.getNodes().isEmpty()).apply();
            long ack = Push.p(c).getLong("watchAck", 0);
            sb.append("\nЧасы подтвердили получение: ").append(ack == 0 ? "ещё ни разу" : new java.text.SimpleDateFormat("d.MM HH:mm:ss").format(new java.util.Date(ack)));
        } catch (Exception e) { sb.append("\nОшибка: ").append(e.getMessage()); }
        String last = Push.p(c).getString("watchLast", ""), err = Push.p(c).getString("watchErr", "");
        if (!last.isEmpty()) sb.append("\nПоследнее: ").append(last);
        if (!err.isEmpty()) sb.append("\nОшибка отправки: ").append(err);
        return sb.toString();
    }

    /** Обновить запомненный ответ (при открытии приложения) */
    static void refresh(Context c) { Context app = c.getApplicationContext(); new Thread(() -> hasApp(app)).start(); }

    static void send(Context c, String json) {
        Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                // шлём на все подключённые часы: где «Светлячка» нет, сообщение просто никто не примет
                java.util.List<Node> nodes = Tasks.await(Wearable.getNodeClient(app).getConnectedNodes(), 10, TimeUnit.SECONDS);
                byte[] data = json.getBytes(StandardCharsets.UTF_8);
                int ok = 0;
                for (Node n : nodes) { Tasks.await(Wearable.getMessageClient(app).sendMessage(n.getId(), "/svet", data), 10, TimeUnit.SECONDS); ok++; }
                Push.p(app).edit().putString("watchLast", "отправлено на часы: " + ok + " · " + new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date())).putString("watchErr", "").apply();
            } catch (Exception e) {
                Push.p(app).edit().putString("watchErr", String.valueOf(e.getMessage())).apply();
            }
        }).start();
    }
}
