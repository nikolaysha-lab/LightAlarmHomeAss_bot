package ua.nikolaysha.qr;

import android.content.Context;

import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;

/** Текущий код — на часы («Мой QR» для Galaxy Watch). Пустая строка — встроенный код. */
final class QrSync {
    private QrSync() {}

    static void push(Context c) {
        try {
            String t = Qr.text(c);
            PutDataMapRequest r = PutDataMapRequest.create("/qr");
            r.getDataMap().putString("text", t == null ? "" : t);
            Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
        } catch (Throwable ignored) {} // нет часов или Google-сервисов — телефону это не мешает
    }
}
