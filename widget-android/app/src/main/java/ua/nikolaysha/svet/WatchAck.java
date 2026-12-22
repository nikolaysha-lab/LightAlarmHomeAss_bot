package ua.nikolaysha.svet;

import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.WearableListenerService;

/** Часы получили событие — значит, там стоит «Светлячок»: телефонные уведомления на часы больше не дублируем */
public class WatchAck extends WearableListenerService {
    @Override public void onMessageReceived(MessageEvent e) {
        if (!"/svet_ack".equals(e.getPath())) return;
        Push.p(this).edit().putLong("watchAck", System.currentTimeMillis()).putBoolean("watchApp", true).apply();
    }
}
