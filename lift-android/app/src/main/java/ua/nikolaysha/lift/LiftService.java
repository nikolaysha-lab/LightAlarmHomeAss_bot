package ua.nikolaysha.lift;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

/** Пуш от бота → уведомление про лифт (его же повторяют часы через Mi Fitness) */
public class LiftService extends FirebaseMessagingService {
    @Override public void onNewToken(String token) { Lift.register(this, token); }

    @Override public void onMessageReceived(RemoteMessage m) {
        String type = m.getData().get("type");
        if (Lift.known(type)) Lift.show(this, type);
    }
}
