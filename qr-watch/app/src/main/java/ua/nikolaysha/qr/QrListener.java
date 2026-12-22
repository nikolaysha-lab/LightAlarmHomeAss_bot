package ua.nikolaysha.qr;

import com.google.android.gms.wearable.DataEvent;
import com.google.android.gms.wearable.DataEventBuffer;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.WearableListenerService;

/** Телефон выбрал другой код — запоминаем */
public class QrListener extends WearableListenerService {
    @Override public void onDataChanged(DataEventBuffer events) {
        for (DataEvent e : events) {
            if (e.getType() != DataEvent.TYPE_CHANGED || !"/qr".equals(e.getDataItem().getUri().getPath())) continue;
            String t = DataMapItem.fromDataItem(e.getDataItem()).getDataMap().getString("text", "");
            getSharedPreferences("qr", 0).edit().putString("text", t).apply();
        }
    }
}
