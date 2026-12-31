package ua.nikolaysha.svet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.widget.RemoteViews;

import java.util.Map;

import com.google.firebase.messaging.FirebaseMessaging;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Пуши: каналы уведомлений (свой звук у каждого типа), показ уведомления, регистрация телефона в боте */
final class Push {
    private Push() {}

    static final String URL_REG = "https://power-watch.nikolaysha.workers.dev/push/register";

    /** тип пуша → канал. Звук, вибрацию и важность каждого канала человек меняет в настройках Android.
     *  Важность 4 — всплывает поверх экрана, 3 — тихо в шторку. Каналы v2: важность старых уже не поменять. */
    static final String[][] CHANNELS = {
            // id, название, описание, важность, цвет (полоса, подсветка краёв экрана)
            {"v2_off", "🔴 Свет пропал", "Всплывает. Заряд, на сколько хватит, когда включат", "4", "FF5A5F"},
            {"v2_on", "🟢 Свет дали", "Всплывает. Сколько не было света, следующее отключение", "4", "3ECF7A"},
            {"v2_critical", "‼️ Инвертор вот-вот отключится", "Всплывает. Заряд почти на нуле", "4", "FF3B30"},
            {"v2_battery", "🟠 Батарея садится", "Тихо в шторку. Заряд падает, света нет долго", "3", "FFB547"},
            {"v2_schedule", "📅 График ДТЭК", "Тихо в шторку. Новый график, изменения, экстренные", "3", "4AA3FF"},
            {"v2_full", "✅ Батарея заряжена", "Тихо в шторку. Со скольки и за сколько зарядилась", "3", "3ECF7A"},
            {"v2_link", "📡 Связь: плата и SmartESS", "Тихо в шторку. Пропала или вернулась связь", "3", "FFB547"},
            {"v2_alarm", "‼️ Тревоги батареи", "Всплывает. BMS отключила разряд или заряд, ошибки", "4", "FF3B30"},
            {"v2_health", "🩺 Здоровье батареи", "Тихо в шторку. Отчёт раз в месяц", "3", "B48CFF"},
            {"v2_quiet", "🌙 Ночью без звука", "Сюда ночью уходят тихие уведомления (23:00–07:00)", "2", "8FA3B5"},
            {"update", "📲 Новая версия приложения", "Нажми — скачается и установится поверх", "2", "4AA3FF"},
    };
    static final String[] OLD = {"off", "on", "battery", "schedule"};

    /** «Связь»: пропала и вернулась — отдельными уведомлениями (плата 50/51, SmartESS 52/53), чтобы видно было обе */
    static int linkId(Map<String, String> d) {
        return 50 + ("cloud".equals(g(d, "c_what")) ? 2 : 0) + ("ok".equals(g(d, "c_lvl")) ? 1 : 0);
    }

    /** Группа уведомления для переключателей «телефон / часы» в настройках */
    static String group(String type) {
        return "off".equals(type) || "on".equals(type) ? "light" : "battery".equals(type) || "critical".equals(type) ? "battery" : type == null ? "" : type;
    }
    /** Показывать на телефоне: всё по умолчанию, кроме «Связи» (её включают только себе) */
    static boolean onPhone(Context c, String type) {
        String g = group(type);
        return p(c).getBoolean("p_" + g, "link".equals(g) ? p(c).getBoolean("link", false) : true);
    }
    /** Отдавать на часы: всё по умолчанию, кроме здоровья батареи — его на часах нет */
    static boolean onWatch(Context c, String type) { return !"health".equals(group(type)) && p(c).getBoolean("w_" + group(type), true); }
    /** Ночью тихо: 23:00–07:00, кроме света и тревог */
    static boolean nightQuiet(Context c, String type) {
        if (!p(c).getBoolean("night", true)) return false;
        String g = group(type);
        if ("light".equals(g) || "alarm".equals(g) || "critical".equals(type)) return false;
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        return h >= 23 || h < 7;
    }

    static String[] row(String type) {
        String id = "update".equals(type) ? "update" : "v2_" + type;
        for (String[] r : CHANNELS) if (r[0].equals(id)) return r;
        return CHANNELS[4];
    }
    static int color(String type) { return 0xFF000000 | Integer.parseInt(row(type)[4], 16); }

    /** «Тихо до утра»: до 07:00 уведомления не показываем (кроме «инвертор вот-вот отключится»), виджет обновляется */
    static boolean quiet(Context c) { return System.currentTimeMillis() < p(c).getLong("quiet", 0); }
    static long nextMorning() {
        java.util.Calendar k = java.util.Calendar.getInstance();
        if (k.get(java.util.Calendar.HOUR_OF_DAY) >= 7) k.add(java.util.Calendar.DAY_OF_MONTH, 1);
        k.set(java.util.Calendar.HOUR_OF_DAY, 7); k.set(java.util.Calendar.MINUTE, 0); k.set(java.util.Calendar.SECOND, 0);
        return k.getTimeInMillis();
    }

    /** Кнопки под уведомлением */
    public static class Act extends android.content.BroadcastReceiver {
        @Override public void onReceive(Context c, android.content.Intent i) {
            if ("quiet".equals(i.getAction())) {
                p(c).edit().putLong("quiet", nextMorning()).apply();
                NotificationManager nm = c.getSystemService(NotificationManager.class);
                if (nm != null) nm.cancel(i.getIntExtra("id", 0));
            }
        }
    }

    static SharedPreferences p(Context c) { return c.getSharedPreferences("push", 0); }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        for (String old : OLD) nm.deleteNotificationChannel(old); // каналы первой версии
        nm.deleteNotificationChannel("v2_lift"); // режим «Лифт» переехал в отдельное приложение
        for (String[] ch : CHANNELS) {
            NotificationChannel n = new NotificationChannel(ch[0], ch[1], Integer.parseInt(ch[3]));
            n.setDescription(ch[2]);
            n.enableLights(true); n.setLightColor(0xFF000000 | Integer.parseInt(ch[4], 16)); // цвет подсветки краёв / индикатора
            nm.createNotificationChannel(n); // повторный вызов не сбрасывает то, что человек настроил сам
        }
    }

    static void show(Context c, String type, String title, String body) { show(c, type, title, body, null); }

    /** Шкала заряда картинкой — так цвет работает на любой версии Android */
    static Bitmap bar(int pct, int color) {
        int w = 600, h = 16;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x33888888);
        cv.drawRoundRect(new RectF(0, 0, w, h), h / 2f, h / 2f, p);
        p.setColor(color);
        float fw = Math.max(h, w * Math.max(0, Math.min(100, pct)) / 100f);
        if (pct > 0) cv.drawRoundRect(new RectF(0, 0, fw, h), h / 2f, h / 2f, p);
        return b;
    }

    /** Заголовок без значка и времени: «🔴 Свет пропал · 08:10» → «Свет пропал» */
    static String head(String title) {
        String t = title.replaceAll("^[^\\p{L}\\p{N}]+", "");
        int i = t.indexOf(" · "); if (i > 0 && t.substring(i + 3).matches("\\d{1,2}:\\d{2}.*")) t = t.substring(0, i);
        i = t.indexOf(" — "); if (i > 0) t = t.substring(0, i);
        return t.trim();
    }

    /** Две короткие строки для часов: «хватит до 02:05 · вкл. в 10:30» */
    static String watchText(String note, String r1, String right) {
        String a = note.replaceAll(" · .*$", "");
        String b = r1.replace("по графику включение в", "вкл. в").replace("следующее по графику", "след.")
                .replace("следующее отключение", "след.").replace(" – ", "–");
        if (a.isEmpty()) a = right;
        return a.isEmpty() ? b : b.isEmpty() ? a : a + " · " + b;
    }

    static final int MUTED = 0xFF8E8E93, BLUE = 0xFF4AA3FF, AMBER = 0xFFFFB547, GREEN = 0xFF3ECF7A;

    /** правая колонка карточки: отключения сегодня (данные те же, что у виджета) */
    static final class Sched { String title = "отключения сегодня", next = ""; CharSequence list = "", note = ""; }

    static String hm(int m) { m = ((m % 1440) + 1440) % 1440; return String.format(java.util.Locale.ROOT, "%02d:%02d", m / 60, m % 60); }
    static String clockDur(int min) { min = Math.max(0, min); return (min / 60) + ":" + String.format(java.util.Locale.ROOT, "%02d", min % 60); }

    static Sched sched(Context c, String type, String until) {
        Sched s = new Sched();
        try {
            org.json.JSONObject d = new org.json.JSONObject(c.getSharedPreferences("svet", 0).getString("data", "{}"));
            org.json.JSONArray rows = d.optJSONArray("rows"), tom = d.optJSONArray("tom");
            java.util.Calendar k = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Europe/Kyiv"));
            int now = k.get(java.util.Calendar.HOUR_OF_DAY) * 60 + k.get(java.util.Calendar.MINUTE);
            android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
            StringBuilder plan = new StringBuilder();
            org.json.JSONObject cur = null, nxt = null;
            if (rows != null) for (int i = 0; i < rows.length(); i++) {
                org.json.JSONObject r = rows.optJSONObject(i); if (r == null) continue;
                String st = r.optString("state"); int a = r.optInt("a"), e = r.isNull("e") ? now : r.optInt("e");
                String t = hm(a) + "–" + (e >= 1440 ? "24:00" : hm(e));
                if (!st.equals("done") && !st.equals("skipped")) plan.append(plan.length() > 0 ? ", " : "").append(t);
                if (st.equals("now") && cur == null) cur = r;
                if (st.equals("next") && nxt == null) nxt = r;
                int col = st.equals("now") ? BLUE : st.equals("next") ? 0 : MUTED;
                if (b.length() > 0) b.append("\n");
                int p0 = b.length(); b.append(t);
                if (col != 0) b.setSpan(new android.text.style.ForegroundColorSpan(col), p0, b.length(), 0);
            }
            if (!until.isEmpty()) { // авария по адресу: что обещает ДТЭК
                s.title = "ДТЭК обещает свет";
                android.text.SpannableStringBuilder u = new android.text.SpannableStringBuilder(until.equals("?") ? "время не сообщили" : "до ~" + until);
                u.setSpan(new android.text.style.ForegroundColorSpan(AMBER), 0, u.length(), 0);
                s.list = u;
                s.note = plan.length() > 0 ? "по графику: " + plan : "";
                return s;
            }
            if (b.length() == 0) {
                android.text.SpannableStringBuilder n = new android.text.SpannableStringBuilder("нет");
                n.setSpan(new android.text.style.ForegroundColorSpan(GREEN), 0, n.length(), 0);
                s.list = n;
                if (tom != null && tom.length() > 0) s.note = "завтра с " + hm(tom.optJSONObject(0).optInt("a"));
                return s;
            }
            s.list = b;
            if (cur != null && !cur.isNull("e")) s.note = "включат через " + clockDur(cur.optInt("e") - now);
            else if (nxt != null) { s.note = "через " + clockDur(nxt.optInt("a") - now); s.next = "отключат " + hm(nxt.optInt("a")); }
            else if (tom != null && tom.length() > 0) s.note = "завтра с " + hm(tom.optJSONObject(0).optInt("a"));
        } catch (Exception ignored) {}
        return s;
    }

    static String g(Map<String, String> d, String k) { String v = d == null ? null : d.get(k); return v == null ? "" : v; }

    static void show(Context c, String type, String title, String body, Map<String, String> d) {
        channels(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        int color = color(type);
        int id = "off".equals(type) || "on".equals(type) ? 1 : "battery".equals(type) || "critical".equals(type) || "full".equals(type) ? 2
                : "link".equals(type) ? linkId(d) : "alarm".equals(type) ? 6 : "health".equals(type) ? 7 : 3;
        boolean kv = "link".equals(type) || "alarm".equals(type) || "health".equals(type); // карточки «слева крупно, справа список»
        if (kv) color = "ok".equals(g(d, "c_lvl")) ? 0xFF3ECF7A : "warn".equals(g(d, "c_lvl")) ? 0xFFFFB547
                : "health".equals(type) ? 0xFF4AA3FF : 0xFFFF5A5F;
        if ("health".equals(type) && "ok".equals(g(d, "c_lvl"))) color = 0xFF4AA3FF;
        PendingIntent open = SvetWidget.link(c, "schedule".equals(type) ? SvetWidget.OPEN_DTEK : SvetWidget.OPEN_APP, 20);
        Notification.Builder nb = new Notification.Builder(c, nightQuiet(c, type) ? "v2_quiet" : row(type)[0])
                .setSmallIcon(R.drawable.ic_notif) // крупную картинку не ставим: Samsung и так рисует значок приложения слева
                .setColor(color)
                .setContentTitle(title)
                .setContentText(body.contains("\n") ? body.substring(0, body.indexOf('\n')) : body)
                .setContentIntent(open);
        String soc = g(d, "c_soc"), note = g(d, "c_note"), right = g(d, "c_right"), r1 = g(d, "c_r1");
        boolean power = "off".equals(type) || "on".equals(type) || "battery".equals(type) || "critical".equals(type) || "full".equals(type);
        boolean card = power && !(soc.isEmpty() && right.isEmpty());
        Notification.WearableExtender wear = new Notification.WearableExtender();
        if (power && !"full".equals(type)) { // кнопки: график, батарея, тихо до утра
            android.graphics.drawable.Icon ic = android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_notif);
            nb.addAction(new Notification.Action.Builder(ic, "График", SvetWidget.link(c, SvetWidget.OPEN_DTEK, 21)).build());
            nb.addAction(new Notification.Action.Builder(ic, "Батарея", SvetWidget.link(c, SvetWidget.OPEN_APP, 22)).build());
            android.content.Intent q = new android.content.Intent(c, Act.class).setAction("quiet").putExtra("id", id);
            Notification.Action quietA = new Notification.Action.Builder(ic, "Тихо до утра",
                    PendingIntent.getBroadcast(c, 23 + id, q, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build();
            nb.addAction(quietA);
            // на часах — только «Тихо до утра» (свои кнопки часов заменяют телефонные; совсем без кнопок Android не даёт)
            wear.addAction(quietA);
        }
        if (kv) {
            // карточка в стиле остальных: слева крупно (время без связи / заряд / здоровье), справа список
            String h = g(d, "c_head").isEmpty() ? head(title) : g(d, "c_head");
            if ("link".equals(type)) { // короткий заголовок в одну строку
                boolean back = "ok".equals(g(d, "c_lvl")), cloud = "cloud".equals(g(d, "c_what"));
                h = cloud ? (back ? "SmartESS на связи" : "Нет данных от SmartESS") : (back ? "Плата на связи" : "Плата не на связи");
            }
            String big1, unit, rt; String[][] rows;
            if ("link".equals(type)) {
                big1 = g(d, "c_dur"); unit = " " + g(d, "c_unit"); rt = "связь";
                rows = new String[][]{{"облако", g(d, "c_cl")}, {"плата", g(d, "c_bd")}, {"батарея", g(d, "c_bt")}};
            } else if ("alarm".equals(type)) {
                big1 = g(d, "c_soc"); unit = big1.isEmpty() ? "" : "%"; rt = "батарея";
                rows = new String[][]{{"банки", g(d, "c_cells")}, {"разница", g(d, "c_diff")}, {"темп.", g(d, "c_temp")}, {"ток", g(d, "c_cur")}};
            } else {
                big1 = g(d, "c_soc"); unit = big1.isEmpty() ? "" : "%"; rt = "за месяц";
                rows = new String[][]{{"циклов", g(d, "c_cyc")}, {"разница банок", g(d, "c_diff")}, {"ёмкость", g(d, "c_cap")}};
            }
            boolean ok = "ok".equals(g(d, "c_lvl"));
            RemoteViews big = new RemoteViews(c.getPackageName(), R.layout.notif_big);
            big.setTextColor(R.id.n_dot, color);
            big.setTextViewText(R.id.n_head, h);
            if (big1.isEmpty()) big.setViewVisibility(R.id.n_battrow, android.view.View.GONE);
            else { big.setTextViewText(R.id.n_soc, big1); big.setTextViewText(R.id.n_unit, unit); }
            if ("link".equals(type)) { // время мельче процента и с отступом сверху — цифры не срезаются о заголовок
                big.setTextViewTextSize(R.id.n_soc, android.util.TypedValue.COMPLEX_UNIT_SP, 38);
                big.setViewPadding(R.id.n_battrow, 0, (int) (6 * c.getResources().getDisplayMetrics().density), 0, 0);
                big.setTextViewTextSize(R.id.n_unit, android.util.TypedValue.COMPLEX_UNIT_SP, 15);
            }
            big.setViewVisibility(R.id.n_bar, android.view.View.GONE);
            big.setTextViewText(R.id.n_note, g(d, "c_note"));
            if ("alarm".equals(type) && !ok) big.setTextColor(R.id.n_note, color);
            big.setTextViewText(R.id.n_rtitle, rt);
            android.text.SpannableStringBuilder L = new android.text.SpannableStringBuilder();
            for (String[] r : rows) {
                if (r[1].isEmpty()) continue;
                if (L.length() > 0) L.append("\n");
                L.append(r[0]).append("  ");
                int st = L.length(); L.append(r[1]);
                int vc = "нет".equals(r[1]) ? 0xFFFF5A5F : "н/д".equals(r[1]) ? 0xFF9A9AA0
                        : "link".equals(type) ? 0xFF3ECF7A : "alarm".equals(type) && !ok && !"ток".equals(r[0]) ? 0xFFFFB547 : 0;
                if (vc != 0) L.setSpan(new android.text.style.ForegroundColorSpan(vc), st, L.length(), 0);
            }
            big.setTextViewText(R.id.n_list, L);
            big.setViewVisibility(R.id.n_rnote, android.view.View.GONE);
            RemoteViews small = new RemoteViews(c.getPackageName(), R.layout.notif_small);
            String tail = "link".equals(type) ? g(d, "c_dur") : big1.isEmpty() ? g(d, "c_note") : big1 + "%";
            small.setTextViewText(R.id.n_line, h + (tail.isEmpty() ? "" : " · " + tail));
            nb.setStyle(new Notification.DecoratedCustomViewStyle()).setCustomContentView(small).setCustomBigContentView(big);
            nb.setContentText("link".equals(type) ? g(d, "c_unit") + " " + g(d, "c_dur") + (g(d, "c_note").isEmpty() ? "" : " · " + g(d, "c_note"))
                    : (big1.isEmpty() ? "" : big1 + "% · ") + g(d, "c_note"));
        } else if (card) {
            // карточка в стиле виджета: слева статус, крупно заряд, подпись, полоса; справа отключения сегодня
            String h = head(title), noteS = note.replaceAll(" · .*$", "");
            String sub = "full".equals(type) ? (noteS + (right.isEmpty() ? "" : " " + right)).trim()
                    : "on".equals(type) ? right
                    : "battery".equals(type) ? noteS + (right.isEmpty() ? "" : (noteS.isEmpty() ? "" : " · ") + right)
                    : noteS.isEmpty() ? right : noteS;
            Sched sc = sched(c, type, g(d, "c_until"));
            RemoteViews big = new RemoteViews(c.getPackageName(), R.layout.notif_big);
            big.setTextColor(R.id.n_dot, color);
            big.setTextViewText(R.id.n_head, h);
            if (soc.isEmpty()) {
                big.setViewVisibility(R.id.n_battrow, android.view.View.GONE);
                big.setViewVisibility(R.id.n_bar, android.view.View.GONE);
            } else {
                big.setTextViewText(R.id.n_soc, soc);
                big.setTextViewText(R.id.n_unit, "%");
                int pct = 0; try { pct = Integer.parseInt(soc); } catch (Exception ignored) {}
                big.setImageViewBitmap(R.id.n_bar, bar(pct, color));
            }
            big.setTextViewText(R.id.n_note, sub);
            if ("critical".equals(type)) big.setTextColor(R.id.n_note, color);
            big.setViewVisibility(R.id.n_note, sub.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
            big.setTextViewText(R.id.n_rtitle, sc.title);
            big.setTextViewText(R.id.n_list, sc.list);
            big.setTextViewText(R.id.n_rnote, sc.note);
            big.setViewVisibility(R.id.n_rnote, sc.note.length() == 0 ? android.view.View.GONE : android.view.View.VISIBLE);
            // свёрнуто — одна строка: «Свет пропал · 85% · хватит до 02:05»
            StringBuilder line = new StringBuilder(h);
            if (!soc.isEmpty()) line.append(" · ").append(soc).append('%');
            String tail = "on".equals(type) && !sc.next.isEmpty() ? sc.next : !noteS.isEmpty() ? noteS : right;
            if (!tail.isEmpty()) line.append(" · ").append(tail);
            RemoteViews small = new RemoteViews(c.getPackageName(), R.layout.notif_small);
            small.setTextViewText(R.id.n_line, line);
            nb.setStyle(new Notification.DecoratedCustomViewStyle()).setCustomContentView(small).setCustomBigContentView(big);
            // часы (Galaxy Watch) карточку не показывают: заголовок с цветной точкой и короткие строки
            String dot = "on".equals(type) || "full".equals(type) ? "🟢 " : "battery".equals(type) ? "🟠 " : "🔴 ";
            nb.setContentTitle(dot + h).setContentText(watchText(note, r1, right));
        } else if ("schedule".equals(type)) {
            // карточка графика в стиле виджета: слева сколько без света крупно, справа отключения и «было»
            String h = head(title), sub = "", was = "";
            StringBuilder shortL = new StringBuilder();
            android.text.SpannableStringBuilder list = new android.text.SpannableStringBuilder();
            for (String ln : body.split("\n")) {
                String t = ln.trim(); if (t.isEmpty()) continue;
                boolean slot = !Character.isLetterOrDigit(t.codePointAt(0)) && t.matches(".*\\d{1,2}:\\d{2}.*");
                if (slot) {
                    String tm = t.replaceAll("^[^\\p{L}\\p{N}]+", "").replaceAll(" · .*$", "").replace(" – ", "–").trim();
                    if (list.length() > 0) list.append("\n");
                    list.append(tm);
                    shortL.append(shortL.length() > 0 ? ", " : "").append(tm);
                } else if (t.startsWith("было")) was = t.replace("было:", "было").replace(" – ", "–");
                else if (sub.isEmpty()) sub = t;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("без света ([\\d,.]+) ?ч").matcher(sub);
            boolean hours = m.find();
            RemoteViews small = new RemoteViews(c.getPackageName(), R.layout.notif_small);
            small.setTextViewText(R.id.n_line, h + (shortL.length() > 0 ? " · " + shortL : sub.isEmpty() ? "" : " · " + sub));
            if (list.length() == 0 && !hours && !sub.contains("свет весь день")) {
                nb.setStyle(new Notification.BigTextStyle().bigText(body)); // экстренные и прочие сообщения ДТЭК — просто текст
            } else {
                RemoteViews big = new RemoteViews(c.getPackageName(), R.layout.notif_sched);
                big.setTextColor(R.id.s_dot, color);
                big.setTextViewText(R.id.s_head, h);
                String day = h.contains("завтра") ? "завтра" : h.contains("сегодня") ? "сегодня" : "";
                big.setTextViewText(R.id.s_big, hours ? m.group(1) : "0");
                big.setTextViewText(R.id.s_unit, "ч");
                big.setTextViewText(R.id.s_sub, hours ? ("без света " + day).trim() : "свет весь день");
                big.setTextViewText(R.id.s_rtitle, sub.replaceAll(" · .*$", "").toLowerCase(java.util.Locale.ROOT));
                if (list.length() == 0) list.append("отключений нет");
                big.setTextViewText(R.id.s_list, list);
                big.setTextViewText(R.id.s_was, was);
                big.setViewVisibility(R.id.s_was, was.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
                nb.setStyle(new Notification.DecoratedCustomViewStyle()).setCustomContentView(small).setCustomBigContentView(big);
            }
            nb.setContentTitle("📅 " + h).setContentText(shortL.length() > 0 ? shortL.toString() : sub);
        } else {
            nb.setStyle(new Notification.BigTextStyle().bigText(body));
        }
        nb.extend(wear); // отдаём уведомление на часы
        // событие — на часы со своим «Светлячком» (дубли штатно отключены в приложении на часах)
        if (!"update".equals(type) && onWatch(c, type)) {
            String h2 = head(title);
            java.util.Map<String, String> w = new java.util.HashMap<>();
            w.put("type", type); w.put("title", "link".equals(type) || "alarm".equals(type) ? title : ("on".equals(type) || "full".equals(type) ? "🟢 " : "battery".equals(type) ? "🟠 " : "schedule".equals(type) ? "📅 " : "🔴 ") + h2);
            w.put("w_head", h2); w.put("c_soc", soc);
            String nS = note.replaceAll(" · .*$", "");
            w.put("w_batt", soc.isEmpty() ? "" : soc + "%" + (nS.isEmpty() ? "" : " · " + nS)); // «85% · хватит до 02:05»
            w.put("w_until", g(d, "c_until")); // авария по адресу: до скольки обещает ДТЭК ("?" — не сообщили)
            w.put("w_note", card ? note.replaceAll(" · .*$", "") : (body.contains("\n") ? body.substring(0, body.indexOf('\n')) : body));
            w.put("w_next", watchText("", r1, ""));
            w.put("w_was", right);
            w.put("w_lines", card ? "" : body); // график: «Завтра · без света 5 ч» и строки отключений
            w.put("w_text", card ? watchText(note, r1, right) : body);
            if ("alarm".equals(type)) { // тревога батареи на часах: заряд крупно, причина строкой
                w.put("w_head", g(d, "c_head")); w.put("w_lvl", g(d, "c_lvl"));
                w.put("w_note", g(d, "c_note")); w.put("w_next", g(d, "c_cells").isEmpty() ? "" : "банки " + g(d, "c_cells"));
                w.put("w_text", g(d, "c_note"));
            }
            if ("link".equals(type)) { // круг «Связь» на часах
                w.put("w_head", g(d, "c_head")); w.put("w_what", g(d, "c_what")); w.put("w_lvl", g(d, "c_lvl"));
                w.put("w_dur", g(d, "c_dur")); w.put("w_note", g(d, "c_wn"));
                w.put("w_text", g(d, "c_unit") + " " + g(d, "c_dur") + " · " + g(d, "c_wn"));
            }
            Watch.send(c, new org.json.JSONObject(w).toString());
        }
        Notification n = nb
                .setAutoCancel(true)
                .setCategory("schedule".equals(type) ? Notification.CATEGORY_EVENT : Notification.CATEGORY_STATUS)
                .build();
        // свет: одно уведомление на оба события (новое заменяет старое); батарея и график — свои
        nm.notify(id, n);
    }

    /** Взять текущий токен Firebase и отправить в бот (при открытии приложения — на случай, если прошлый раз не вышло) */
    static void ensure(Context c) {
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(t -> {
                if (t.isSuccessful() && t.getResult() != null) {
                    String tok = t.getResult();
                    new Thread(() -> register(c, tok)).start();
                } else {
                    p(c).edit().putString("err", "Firebase: " + (t.getException() != null ? t.getException().getMessage() : "нет токена")).apply();
                }
            });
        } catch (Throwable x) { p(c).edit().putString("err", x.toString()).apply(); }
    }

    static synchronized void register(Context c, String token) {
        SharedPreferences s = p(c);
        try {
            JSONObject j = new JSONObject();
            j.put("token", token);
            String old = s.getString("token", null);
            if (old != null && !old.equals(token)) j.put("old", old);
            j.put("name", Build.MANUFACTURER + " " + Build.MODEL);
            HttpURLConnection h = (HttpURLConnection) new URL(URL_REG).openConnection();
            h.setConnectTimeout(15000); h.setReadTimeout(15000);
            h.setRequestMethod("POST"); h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = h.getOutputStream()) { o.write(j.toString().getBytes(StandardCharsets.UTF_8)); }
            int code = h.getResponseCode();
            h.disconnect();
            if (code != 200) throw new Exception("бот ответил " + code);
            s.edit().putString("token", token).putLong("reg", System.currentTimeMillis()).putString("err", "").apply();
        } catch (Exception e) {
            s.edit().putString("err", "регистрация: " + e.getMessage()).apply();
        }
    }
}
