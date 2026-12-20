package ua.nikolaysha.svet;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Виджет с рабочим QR: читаемый на рабочем столе; нажатие — QR на весь экран на полной яркости */
public class QrWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { renderAll(c); }

    /** Перерисовать все QR-виджеты (вызывается и при открытии приложения — на случай, если система не прислала обновление) */
    static void renderAll(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, QrWidget.class));
            if (ids == null || ids.length == 0) return;
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.qr_widget);
            Intent i = new Intent(c, QrActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            v.setOnClickPendingIntent(R.id.qr, PendingIntent.getActivity(c, 10, i, PendingIntent.FLAG_IMMUTABLE));
            m.updateAppWidget(ids, v);
        } catch (Throwable x) { c.getSharedPreferences("svet", 0).edit().putString("qrErr", x.toString()).apply(); }
    }
}
