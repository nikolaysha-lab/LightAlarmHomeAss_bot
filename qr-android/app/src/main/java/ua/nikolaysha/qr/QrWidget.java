package ua.nikolaysha.qr;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Виджет с QR: свой код, перерисованный в мягком стиле, или встроенный; нажатие — на весь экран */
public class QrWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { renderAll(c); }

    static void renderAll(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, QrWidget.class));
            if (ids == null || ids.length == 0) return;
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.qr_widget);
            String t = Qr.text(c);
            if (t != null) {
                // 600 px хватает для чёткости и укладывается в лимит памяти виджета
                v.setImageViewBitmap(R.id.qrimg, Qr.soft(t, 600, c.getColor(R.color.qr_fg)));
            } else {
                v.setImageViewResource(R.id.qrimg, R.drawable.qr_mod);
            }
            Intent i = new Intent(c, QrActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            v.setOnClickPendingIntent(R.id.qr, PendingIntent.getActivity(c, 10, i, PendingIntent.FLAG_IMMUTABLE));
            m.updateAppWidget(ids, v);
        } catch (Throwable x) {
            c.getSharedPreferences("qr", 0).edit().putString("err", x.toString()).apply();
        }
    }
}
