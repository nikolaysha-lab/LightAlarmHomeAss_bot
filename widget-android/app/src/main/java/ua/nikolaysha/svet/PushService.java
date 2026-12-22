package ua.nikolaysha.svet;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

/** Пуш от бота: сразу обновить виджет и показать уведомление в шторке */
public class PushService extends FirebaseMessagingService {
    @Override public void onNewToken(String token) { Push.register(this, token); }

    @Override public void onMessageReceived(RemoteMessage m) {
        Map<String, String> d = m.getData();
        String type = d.get("type");
        if (type == null) return;
        // работает в фоновом потоке Firebase — можно сходить в сеть; секунды, а не 15 минут
        SvetWidget.fetchSafe(this);
        SvetWidget.renderAll(this);
        Push.p(this).edit().putLong("last", System.currentTimeMillis()).putString("lastType", type).apply();
        if ("refresh".equals(type)) return;
        if (Push.lift(this)) { // телефон ребёнка: только про лифт (свет пропал / дали / скоро отключат)
            if ("off".equals(type) || "on".equals(type) || "soon".equals(type)) Push.showLift(this, type);
            return;
        }
        if ("soon".equals(type)) return; // «скоро отключат» — только для режима «Лифт»
        if (Push.quiet(this) && !"critical".equals(type)) return; // «Тихо до утра» — только виджет
        String title = d.get("title"), body = d.get("body");
        Push.show(this, type, title == null ? "Светлячок" : title, body == null ? "" : body, d);
    }
}
