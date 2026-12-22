package ua.nikolaysha.svet;

import android.content.Context;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.CapabilityClient;
import com.google.android.gms.wearable.CapabilityInfo;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Пересылка события на часы, где стоит «Светлячок».
 *  Дубли штатно убирает само приложение на часах (notificationBridgeMode = NO_BRIDGING):
 *  на такие часы телефонные уведомления не пересылаются, на остальные — как обычно. */
final class Watch {
    private Watch() {}

    /** Шлём на все подключённые часы; где «Светлячка» нет, сообщение просто никто не примет. В фоне, телефону не мешает. */
    static void send(Context c, String json) {
        Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                List<Node> nodes = Tasks.await(Wearable.getNodeClient(app).getConnectedNodes(), 10, TimeUnit.SECONDS);
                byte[] data = json.getBytes(StandardCharsets.UTF_8);
                for (Node n : nodes) Tasks.await(Wearable.getMessageClient(app).sendMessage(n.getId(), "/svet", data), 10, TimeUnit.SECONDS);
                Push.p(app).edit().putString("watchLast", "отправлено на часы: " + nodes.size() + " · "
                        + new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date())).putString("watchErr", "").apply();
            } catch (Exception e) {
                Push.p(app).edit().putString("watchErr", String.valueOf(e.getMessage())).apply();
            }
        }).start();
    }

    /** Для кнопки «Проверить часы»: какие часы подключены, виден ли на них «Светлячок», последняя отправка */
    static String diag(Context c) {
        StringBuilder sb = new StringBuilder();
        try {
            List<Node> nodes = Tasks.await(Wearable.getNodeClient(c).getConnectedNodes(), 10, TimeUnit.SECONDS);
            sb.append("Подключено часов: ").append(nodes.size());
            for (Node n : nodes) sb.append("\n · ").append(n.getDisplayName());
            CapabilityInfo ci = Tasks.await(Wearable.getCapabilityClient(c)
                    .getCapability("svet_watch", CapabilityClient.FILTER_ALL), 10, TimeUnit.SECONDS);
            sb.append("\n«Светлячок» на часах: ").append(ci.getNodes().isEmpty() ? "не виден" : "есть");
        } catch (Exception e) { sb.append("\nОшибка: ").append(e.getMessage()); }
        String last = Push.p(c).getString("watchLast", ""), err = Push.p(c).getString("watchErr", "");
        if (!last.isEmpty()) sb.append("\nПоследнее: ").append(last);
        if (!err.isEmpty()) sb.append("\nОшибка отправки: ").append(err);
        return sb.toString();
    }
}
