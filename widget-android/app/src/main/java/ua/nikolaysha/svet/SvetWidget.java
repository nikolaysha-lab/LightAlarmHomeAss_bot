package ua.nikolaysha.svet;

import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.content.SharedPreferences;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Виджет «Свет дома»: данные берёт у бота (GET /widget), рисует прозрачным поверх обоев. */
public class SvetWidget extends AppWidgetProvider {
    static final String URL_DATA = "https://power-watch.nikolaysha.workers.dev/widget";
    static final String OPEN_APP = "tg://resolve?domain=LightAlarmHomeAssist_bot&startapp";
    static final String OPEN_DTEK = "tg://resolve?domain=LightAlarmHomeAssist_bot&startapp=dtek";
    static final String ACTION_REFRESH = "ua.nikolaysha.svet.REFRESH";
    static final int RED = 0xFFFF5A5F, GREEN = 0xFF3ECF7A, DIM = 0xB3FFFFFF;
    static final int[] ROW = {R.id.row0, R.id.row1, R.id.row2, R.id.row3, R.id.row4, R.id.row5};
    static final int[] ROW_T = {R.id.row0t, R.id.row1t, R.id.row2t, R.id.row3t, R.id.row4t, R.id.row5t};
    static final int[] ROW_S = {R.id.row0s, R.id.row1s, R.id.row2s, R.id.row3s, R.id.row4s, R.id.row5s};

    /** Система будит виджет раз в 30 мин (страховка, если фоновая задача слетела): качаем, только если данные старше 10 мин */
    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        schedule(c);
        long got = c.getSharedPreferences("svet", 0).getLong("got", 0);
        if (System.currentTimeMillis() - got < 10 * 60 * 1000L) renderAll(c); else refreshAsync(c, goAsync());
    }
    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle o) { renderAll(c); }
    @Override public void onDisabled(Context c) { c.getSystemService(JobScheduler.class).cancel(1); }

    @Override public void onReceive(Context c, Intent i) {
        crashLog(c);
        super.onReceive(c, i);
        String a = i.getAction();
        if (ACTION_REFRESH.equals(a)) refreshAsync(c, goAsync());
        else if (Intent.ACTION_BOOT_COMPLETED.equals(a)) { schedule(c); refreshAsync(c, goAsync()); }
    }

    /** Обновление раз в 15 минут (чаще Android не даёт) — только когда есть сеть */
    static void schedule(Context c) {
        try {
            JobScheduler js = c.getSystemService(JobScheduler.class);
            if (js == null || js.getPendingJob(1) != null) return;
            js.schedule(new JobInfo.Builder(1, new ComponentName(c, UpdateJob.class))
                    .setPeriodic(15 * 60 * 1000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build());
        } catch (Throwable x) { c.getSharedPreferences("svet", 0).edit().putString("jobErr", x.toString()).apply(); }
    }

    /** Любой сбой приложения записываем (видно в настройках, раздел «Обновление»), чтобы понять причину */
    static void crashLog(Context c) {
        Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        if (prev instanceof CrashLog) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashLog(c.getApplicationContext(), prev));
    }
    static class CrashLog implements Thread.UncaughtExceptionHandler {
        final Context c; final Thread.UncaughtExceptionHandler prev;
        CrashLog(Context c, Thread.UncaughtExceptionHandler prev) { this.c = c; this.prev = prev; }
        @Override public void uncaughtException(Thread t, Throwable e) {
            java.io.StringWriter w = new java.io.StringWriter(); e.printStackTrace(new java.io.PrintWriter(w));
            String s = w.toString();
            c.getSharedPreferences("svet", 0).edit().putString("crash", new SimpleDateFormat("d.MM HH:mm", Locale.US).format(new Date()) + " " + s.substring(0, Math.min(700, s.length()))).commit();
            if (prev != null) prev.uncaughtException(t, e);
        }
    }

    /** Скачать и перерисовать в отдельном потоке; pr держит процесс живым, пока не закончим */
    static void refreshAsync(Context c, PendingResult pr) {
        new Thread(() -> { fetchSafe(c); renderAll(c); if (pr != null) pr.finish(); }).start();
    }

    /** То же, что fetch, но без исключений; время и причину неудачи запоминаем — их видно в настройках */
    static boolean fetchSafe(Context c) {
        android.content.SharedPreferences.Editor e = c.getSharedPreferences("svet", 0).edit().putLong("try", System.currentTimeMillis());
        try { boolean ok = fetch(c); e.putString("err", ok ? "" : "бот ответил не так").apply(); return ok; }
        catch (Exception x) { e.putString("err", x.getClass().getSimpleName() + (x.getMessage() == null ? "" : ": " + x.getMessage())).apply(); return false; }
    }

    /** Скачать данные у бота и сохранить; при ошибке остаются прежние */
    static boolean fetch(Context c) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(URL_DATA).openConnection();
        h.setConnectTimeout(10000); h.setReadTimeout(10000);
        try {
            if (h.getResponseCode() != 200) return false;
            InputStream in = h.getInputStream(); ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[4096]; int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            String s = o.toString("UTF-8");
            JSONObject j = new JSONObject(s);
            if (!j.has("rows")) return false;
            c.getSharedPreferences("svet", 0).edit().putString("data", s).putLong("got", System.currentTimeMillis()).apply();
            Update.seen(c, j.optLong("apk", 0)); // вышла новая версия — предложить обновиться
            return true;
        } finally { h.disconnect(); }
    }

    static void renderAll(Context c) {
        schedule(c); // если задачу сбросили (например, «Остановить» в настройках) — поставим заново
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, SvetWidget.class));
        String err = "";
        for (int id : ids) {
            try {
                android.os.Bundle o = m.getAppWidgetOptions(id);
                int hDp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 180), wDp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320);
                m.updateAppWidget(id, build(c, hDp, wDp));
            } catch (Throwable x) { err = x.getClass().getSimpleName() + ": " + x.getMessage(); }
        }
        // для раздела «Обновление» в настройках: сколько виджетов и удалось ли их нарисовать
        c.getSharedPreferences("svet", 0).edit().putInt("widgets", ids.length).putString("renderErr", err).putLong("drawn", System.currentTimeMillis()).apply();
    }

    static PendingIntent link(Context c, String url, int code) {
        // экраны теперь внутри «Светлячка»; Telegram-ссылки остаются для всего прочего
        Intent i = OPEN_APP.equals(url) || OPEN_DTEK.equals(url)
                ? new Intent(c, AppActivity.class).putExtra("go", OPEN_DTEK.equals(url) ? "dtek" : "").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                : new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static String hm(int m) { return m >= 1440 ? "24:00" : String.format(Locale.US, "%02d:%02d", m / 60, m % 60); }
    static String span(JSONObject r) { return hm(r.optInt("a")) + "–" + (r.isNull("e") ? "…" : hm(r.optInt("e"))); }
    static String clock(long sec) { SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.US); f.setTimeZone(TimeZone.getTimeZone("Europe/Kyiv")); return f.format(new Date(sec * 1000)); }
    static String dur(long s) { long m = Math.max(0, Math.round(s / 60.0)); return m < 60 ? m + " мин" : (m / 60) + ":" + String.format(Locale.US, "%02d", m % 60); }
    static String lasted(long s) { long m = Math.max(0, s / 60); return m < 60 ? m + " мин" : m < 2880 ? (m / 60) + " ч" : (m / 1440) + " дн"; }

    static Bitmap bar(int pct, int color, int track) {
        int w = 600, h = 18; Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setColor(track); cv.drawRoundRect(new RectF(0, 0, w, h), h / 2f, h / 2f, p);
        p.setColor(color); cv.drawRoundRect(new RectF(0, 0, Math.max(h, w * Math.max(0, Math.min(100, pct)) / 100f), h), h / 2f, h / 2f, p);
        return b;
    }

    /** Настройки вида (экран «Настройки виджета»): тёмный текст, цвет и непрозрачность подложки, размер текста */
    static SharedPreferences ui(Context c) { return c.getSharedPreferences("ui", 0); }

    static void size(RemoteViews v, int id, float sp) { v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, sp); }

    static RemoteViews build(Context c, int hDp, int wDp) {
        SharedPreferences u = ui(c);
        boolean dark = u.getBoolean("dark", false);
        int alpha = u.getInt("alpha", 0), bgc = u.getInt("bg", 0xFF0E1620);
        float sc = u.getInt("scale", 100) / 100f;
        RemoteViews v = new RemoteViews(c.getPackageName(), dark ? R.layout.widget_dark : R.layout.widget);
        if (alpha > 0) {
            v.setViewVisibility(R.id.bg, View.VISIBLE);
            v.setInt(R.id.bg, "setColorFilter", bgc | 0xFF000000);
            v.setInt(R.id.bg, "setImageAlpha", Math.round(alpha * 2.55f));
        }
        size(v, R.id.status, 20 * sc); size(v, R.id.sub, 20 * sc); size(v, R.id.title, 18 * sc);
        size(v, R.id.foot, 17 * sc); size(v, R.id.empty, 26 * sc);
        // время отключения: крупно, но так, чтобы «15:30–22:30» влезло по ширине плашки
        float plateW = (wDp - 24) * 1.15f / 2.15f - 32, rowSp = Math.max(14, Math.min(26 * sc, plateW / 5.9f));
        for (int i = 0; i < ROW.length; i++) { size(v, ROW_T[i], rowSp); size(v, ROW_S[i], 16 * sc); }
        v.setOnClickPendingIntent(R.id.left, link(c, OPEN_APP, 1));
        v.setOnClickPendingIntent(R.id.plate, link(c, OPEN_DTEK, 2));
        v.setOnClickPendingIntent(R.id.refresh, PendingIntent.getBroadcast(c, 3, new Intent(c, SvetWidget.class).setAction(ACTION_REFRESH), PendingIntent.FLAG_IMMUTABLE));
        String s = c.getSharedPreferences("svet", 0).getString("data", null);
        if (s == null) { v.setTextViewText(R.id.sub, "нет связи с ботом"); return v; }
        try { fill(v, new JSONObject(s), hDp, c.getSharedPreferences("svet", 0).getLong("got", 0), dark, sc, rowSp); } catch (Exception e) { v.setTextViewText(R.id.sub, "ошибка данных"); }
        return v;
    }

    static void fill(RemoteViews v, JSONObject d, int hDp, long got, boolean dark, float sc, float rowSp) throws Exception {
        int ink = dark ? 0xFF141A22 : 0xFFFFFFFF, dim = dark ? 0x8C141A22 : DIM, soft = dark ? 0xCC141A22 : 0xD9FFFFFF;
        long now = System.currentTimeMillis() / 1000, dnow = d.optLong("now", now);
        boolean known = !d.isNull("on"), on = d.optBoolean("on"), charging = d.optBoolean("charging");
        boolean late = now - dnow > 2700;
        // статус: точка + «Нет света · 3:50»
        String st = !known ? "Свет: ?" : (on ? "Свет есть" : "Нет света" + (d.isNull("since") ? "" : " " + lasted(now - d.optLong("since")))); // важно только, сколько света нет
        SpannableString ss = new SpannableString("●  " + st);
        if (known) ss.setSpan(new ForegroundColorSpan(on ? GREEN : RED), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        v.setTextViewText(R.id.status, ss);
        // заряд
        int soc = d.isNull("soc") ? -1 : d.optInt("soc");
        SpannableString ps = new SpannableString(soc < 0 ? "–" : soc + " %");
        if (soc >= 0) ps.setSpan(new RelativeSizeSpan(0.42f), ps.length() - 2, ps.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        v.setTextViewText(R.id.pct, ps);
        boolean green = charging || (on && soc >= 99);
        v.setImageViewBitmap(R.id.bar, bar(Math.max(soc, 0), green ? GREEN : RED, dark ? 0x26000000 : 0x4DFFFFFF));
        String sub = late ? "данные от " + clock(dnow)
                : !d.isNull("until") ? (charging ? "полная к " : "хватит до ") + clock(d.optLong("until"))
                : soc >= 99 ? "батарея заряжена" : on ? "заряжается" : "считаю время…";
        v.setTextViewText(R.id.sub, sub);

        // плашка: отключения сегодня
        JSONArray rows = d.optJSONArray("rows");
        int n = rows == null ? 0 : rows.length();
        JSONObject cur = null;
        int first = n;
        for (int i = 0; i < n; i++) { String k = rows.getJSONObject(i).optString("state"); if (first == n && !k.equals("done") && !k.equals("skipped")) first = i; if (k.equals("now")) cur = rows.getJSONObject(i); }
        String foot = "";
        if (d.optBoolean("offSchedule")) foot = "отключение вне графика";
        else if (cur != null && known && !on) foot = !d.isNull("forecast") ? "к " + hm(cur.optInt("e")) + " заряд ~" + d.optInt("forecast") + "%" : "включат в " + hm(cur.optInt("e"));
        // график на завтра — все окна коротко (появляется вечером, как только ДТЭК опубликует)
        String tom = "";
        JSONArray ta = d.optJSONArray("tom");
        int lim = foot.isEmpty() ? 3 : 2; // подпись максимум в 2 строки
        if (ta != null) for (int i = 0; i < ta.length() && i < lim; i++) tom += (i > 0 ? ", " : "") + span(ta.getJSONObject(i)) + (i == lim - 1 && ta.length() > lim ? "…" : "");
        if (tom.isEmpty() && !d.isNull("tomorrow")) tom = span(d.getJSONObject("tomorrow"));
        if (!tom.isEmpty()) foot = foot.isEmpty() ? "завтра " + tom : foot + "\nзавтра " + tom;
        if (foot.isEmpty() && n == 0 && !d.isNull("last")) { SimpleDateFormat f = new SimpleDateFormat("d MMM", new Locale("ru")); f.setTimeZone(TimeZone.getTimeZone("Europe/Kyiv")); foot = "последнее " + f.format(new Date(d.optLong("last") * 1000)); }
        if (foot.isEmpty() && got > 0) foot = "обновлено " + clock(got / 1000); // видно, если телефон не даёт обновляться
        // сколько строк влезает по высоте виджета (поля 24 + плашка 20 + заголовок 28 + подпись)
        int rowH = Math.round(rowSp * 1.2f + 16 * sc * 1.3f + 8), footH = Math.round(17 * sc * 1.35f * (foot.contains("\n") ? 2 : 1) + 4);
        int avail = hDp - 24 - 20 - Math.max(32, Math.round(18 * sc * 1.4f)) - 4, cap = Math.max(1, Math.min(ROW.length, avail / rowH));
        if (!foot.isEmpty() && Math.min(n, cap) * rowH > avail - footH) cap = Math.max(1, (avail - footH) / rowH);
        int start = n > cap ? Math.max(0, Math.min(cap >= 2 ? first - 1 : first, n - cap)) : 0;
        for (int i = 0; i < ROW.length; i++) {
            int k = start + i;
            if (k >= n || i >= cap) { v.setViewVisibility(ROW[i], View.GONE); continue; }
            JSONObject r = rows.getJSONObject(k); String state = r.optString("state");
            v.setViewVisibility(ROW[i], View.VISIBLE);
            SpannableString t = new SpannableString(span(r) + (state.equals("done") ? "  ✓" : "")); // прошедшее — галочка рядом со временем
            boolean past = state.equals("done") || state.equals("skipped");
            if (state.equals("skipped")) t.setSpan(new StrikethroughSpan(), 0, t.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            v.setTextViewText(ROW_T[i], t);
            v.setTextColor(ROW_T[i], past ? dim : ink);
            v.setTextViewText(ROW_S[i], state.equals("now") ? "сейчас" : state.equals("next") ? "через " + dur(r.optLong("in") - (now - dnow)) : "");
            v.setTextColor(ROW_S[i], past ? dim : soft);
            v.setViewVisibility(ROW_S[i], past ? View.GONE : View.VISIBLE);
            v.setInt(ROW[i], "setBackgroundResource", state.equals("now") ? (dark ? R.drawable.now_bg_dark : R.drawable.now_bg) : R.drawable.none_bg);
        }
        boolean empty = n == 0;
        v.setTextViewText(R.id.title, empty ? "График ДТЭК" : "Отключения сегодня");
        v.setViewVisibility(R.id.empty, empty ? View.VISIBLE : View.GONE);
        if (empty) v.setTextViewText(R.id.empty, "Отключений нет");
        v.setViewVisibility(R.id.foot, foot.isEmpty() ? View.GONE : View.VISIBLE);
        v.setTextViewText(R.id.foot, foot);
    }
}
