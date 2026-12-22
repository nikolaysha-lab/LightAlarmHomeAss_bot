package ua.nikolaysha.svet;

import android.content.Context;

import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.ColorBuilders;
import androidx.wear.protolayout.DimensionBuilders;
import androidx.wear.protolayout.LayoutElementBuilders;
import androidx.wear.protolayout.ModifiersBuilders;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.protolayout.TimelineBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;

import com.google.common.util.concurrent.ListenableFuture;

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

/** Плитка «Светлячка»: свайп от циферблата — заряд кольцом (засечки 50/20/10 %), свет есть/нет, на сколько хватит, когда включат.
 *  Данные — те же, что у виджета на телефоне (/widget); обновляется раз в 10 минут и сразу при каждом событии с телефона. */
public class SvetTile extends TileService {
    static final String RES = "2";
    /** масштаб под экран: всё рассчитано на Galaxy Watch6 44 мм; меньшие часы — пропорционально меньше */
    static float K = 1f;
    static final float DAY_T = 3.5f; // толщина колец (суток и заряда)
    static final int DAY_IN = 4;      // отступ кольца суток от края экрана
    static float SW = 227, SH = 227; // размер экрана, dp
    static final float BASE_DP = 221f; // подобрано по фото с Watch6 44 мм: так плитка совпадает с макетом
    static DimensionBuilders.DpProp dp(float v) { return DimensionBuilders.dp(v * K); }
    static final String URL_DATA = "https://power-watch.nikolaysha.workers.dev/widget";
    static final int GREEN = 0xFF3ECF7A, RED = 0xFFFF5A5F, AMBER = 0xFFFFB547, BLUE = 0xFF4AA3FF, GRAY = 0xFF2A2A2A;

    static void refresh(Context c) {
        try { TileService.getUpdater(c).requestUpdate(SvetTile.class); } catch (Exception ignored) {}
    }

    @Override protected ListenableFuture<TileBuilders.Tile> onTileRequest(RequestBuilders.TileRequest req) {
        return CallbackToFutureAdapter.getFuture(done -> {
            new Thread(() -> {
                JSONObject d = load(this);
                String last = req.getCurrentState().getLastClickableId();
                int w = req.getDeviceConfiguration().getScreenWidthDp();
                if (w > 0) { SW = w; SH = req.getDeviceConfiguration().getScreenHeightDp() > 0 ? req.getDeviceConfiguration().getScreenHeightDp() : w; }
                K = w > 0 ? Math.max(0.75f, Math.min(1.25f, w / BASE_DP)) : 1f;
                try { done.set(tile(this, d, "sched".equals(last))); } catch (Exception e) { done.setException(e); }
            }).start();
            return "svet-tile";
        });
    }

    @Override protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(RequestBuilders.ResourcesRequest req) {
        return CallbackToFutureAdapter.getFuture(done -> {
            ResourceBuilders.Resources.Builder r = new ResourceBuilders.Resources.Builder().setVersion(req.getVersion());
            if (DAY_PNG != null) r.addIdToImageMapping("day", new ResourceBuilders.ImageResource.Builder()
                    .setInlineResource(new ResourceBuilders.InlineImageResource.Builder().setData(DAY_PNG)
                            .setWidthPx(DAY_W).setHeightPx(DAY_H).setFormat(ResourceBuilders.IMAGE_FORMAT_UNDEFINED).build()).build());
            int[] ids = {R.drawable.ic_cloud, R.drawable.ic_chip, R.drawable.ic_batt};
            String[] names = {"cloud", "chip", "batt"};
            for (int i = 0; i < 3; i++) r.addIdToImageMapping(names[i], new ResourceBuilders.ImageResource.Builder()
                    .setAndroidResourceByResId(new ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(ids[i]).build()).build());
            done.set(r.build());
            return "svet-res";
        });
    }

    /** свежие данные у бота; нет связи — последние сохранённые */
    static JSONObject load(Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences("w", 0);
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(URL_DATA).openConnection();
            h.setConnectTimeout(8000); h.setReadTimeout(8000);
            try {
                if (h.getResponseCode() == 200) {
                    InputStream in = h.getInputStream(); ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[4096]; int n;
                    while ((n = in.read(b)) > 0) o.write(b, 0, n);
                    String s = o.toString("UTF-8");
                    JSONObject j = new JSONObject(s);
                    if (j.has("rows")) { sp.edit().putString("tile", s).apply(); return j; }
                }
            } finally { h.disconnect(); }
        } catch (Exception ignored) {}
        try { return new JSONObject(sp.getString("tile", "{}")); } catch (Exception e) { return new JSONObject(); }
    }

    static String hm(int min) { min = ((min % 1440) + 1440) % 1440; return String.format(Locale.ROOT, "%02d:%02d", min / 60, min % 60); }
    static String clock(long sec) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.ROOT); f.setTimeZone(TimeZone.getTimeZone("Europe/Kyiv"));
        return f.format(new Date(sec * 1000));
    }
    static String dur(long sec) { sec = Math.max(0, sec); return (sec / 3600) + ":" + String.format(Locale.ROOT, "%02d", sec % 3600 / 60); }

    static final int WHITE = 0xFFFFFFFF, GREY = 0xFF888888, DIM = 0xFF666666, DIM_BLUE = 0xFF24415E, PLAQUE = 0xFF16212C, LINE = 0xFF333333;

    static String hh(int m) { m = ((m % 1440) + 1440) % 1440; return m % 60 == 0 ? String.format(Locale.ROOT, "%02d", m / 60) : hm(m); }
    static String since(long sec) { sec = Math.max(0, sec); long dd = sec / 86400; return (dd > 0 ? dd + " д " : "") + dur(sec % 86400); }
    static String hhmm(String s) { java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d{1,2}:\\d{2}").matcher(s == null ? "" : s); return m.find() ? m.group() : null; }

    static TileBuilders.Tile tile(Context c, JSONObject d, boolean expanded) {
        long now = System.currentTimeMillis() / 1000;
        java.util.Calendar k = java.util.Calendar.getInstance(TimeZone.getTimeZone("Europe/Kyiv"));
        int nowMin = k.get(java.util.Calendar.HOUR_OF_DAY) * 60 + k.get(java.util.Calendar.MINUTE);
        boolean known = d.has("on") && !d.isNull("on"), on = d.optBoolean("on"), charging = d.optBoolean("charging");
        int soc = !d.has("soc") || d.isNull("soc") ? -1 : d.optInt("soc");
        boolean low = soc >= 0 && soc <= 20, full = known && on && soc >= 97 && !charging;
        int col = !known ? GREY : low ? RED : on ? GREEN : RED;
        JSONArray rows = d.optJSONArray("rows"), tom = d.optJSONArray("tom");
        if (rows == null) rows = new JSONArray();
        JSONObject cur = null, nxt = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.optJSONObject(i); if (r == null) continue;
            if (cur == null && r.optString("state").equals("now")) cur = r;
            if (nxt == null && r.optString("state").equals("next")) nxt = r;
        }
        JSONObject dtek = d.optJSONObject("dtek");
        // аварийные или экстренные от ДТЭК: график не действует — вместо него «до ~01:30» или «время не сообщили»
        boolean dk = known && !on && dtek != null;
        String du = dk ? hhmm(dtek.optString("until", null)) : null;

        // ---- внешнее кольцо суток рисуем картинкой: подписи часов встают точно на любом экране ----
        java.util.List<int[]> segs = new java.util.ArrayList<>(); // {начало, конец, цвет} в минутах
        if (dk && du != null) { String[] x = du.split(":"); int e = Integer.parseInt(x[0]) * 60 + Integer.parseInt(x[1]); if (e <= nowMin) e += 1440; segs.add(new int[]{nowMin, e, AMBER}); }
        for (int i = 0; i < rows.length() && !dk; i++) {
            JSONObject r = rows.optJSONObject(i); if (r == null) continue;
            String st = r.optString("state");
            segs.add(new int[]{r.optInt("a"), r.isNull("e") ? nowMin : r.optInt("e"), st.equals("now") || st.equals("next") ? BLUE : DIM_BLUE});
        }
        // спокойный день (сегодня отключений нет): кольца суток нет вовсе, всё крупнее
        boolean calm = !dk && rows.length() == 0 && !expanded;
        LayoutElementBuilders.Box.Builder ring = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER);
        if (!calm) {
            dayImage(c, segs, nowMin);
            ring.addContent(new LayoutElementBuilders.Image.Builder().setResourceId("day")
                    .setWidth(DimensionBuilders.dp(SW)).setHeight(DimensionBuilders.dp(SH)).build());
        } else VER = RES;

        if (expanded) { // ---- развёрнутый график: только сутки и список ----
            LayoutElementBuilders.Column.Builder list = col();
            int total = 0; for (int i = 0; i < rows.length(); i++) { JSONObject r = rows.optJSONObject(i); if (r != null && !r.isNull("e")) total += r.optInt("e") - r.optInt("a"); }
            list.addContent(text(rows.length() == 0 ? "Сегодня" : "Сегодня · " + Math.round(total / 60f) + " ч", 13, BLUE, true)).addContent(space(4));
            if (rows.length() == 0) list.addContent(text("без отключений", 15, GREEN, true));
            for (int i = 0; i < rows.length() && i < 4; i++) {
                JSONObject r = rows.optJSONObject(i); String st = r.optString("state");
                String t = hm(r.optInt("a")) + "–" + (r.isNull("e") ? "…" : hm(r.optInt("e"))) + (st.equals("now") ? " · сейчас" : "");
                list.addContent(text(t, st.equals("now") ? 14 : 15, st.equals("done") || st.equals("skipped") ? DIM : WHITE, st.equals("now")));
            }
            if (tom != null && tom.length() > 0) {
                int tt = 0; for (int i = 0; i < tom.length(); i++) tt += tom.optJSONObject(i).optInt("e") - tom.optJSONObject(i).optInt("a");
                list.addContent(space(5)).addContent(divider(130)).addContent(space(5))
                    .addContent(text("Завтра · " + Math.round(tt / 60f) + " ч", 13, BLUE, true));
                for (int i = 0; i < tom.length() && i < 3; i++)
                    list.addContent(text(hm(tom.optJSONObject(i).optInt("a")) + "–" + hm(tom.optJSONObject(i).optInt("e")), 14, WHITE, false));
            }
            ring.addContent(inner(list.build()));
            return build(ring.build(), clickLoad("back"));
        }

        // ---- внутреннее кольцо: заряд, засечки на 10/20/50 % ----
        LayoutElementBuilders.Box.Builder in = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setModifiers(new ModifiersBuilders.Modifiers.Builder().setPadding(pad(calm ? 1 : 11)).build())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER);
        float th = DAY_T;
        in.addContent(arc(360, GRAY, th));
        if (soc > 0) in.addContent(arc(3.6f * Math.min(100, soc), col, th));
        if (!full) in.addContent(new LayoutElementBuilders.Arc.Builder()
                .setAnchorAngle(DimensionBuilders.degrees(0)).setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START)
                .addContent(gap(35, th)).addContent(line(2, 0xFF000000, th))
                .addContent(gap(34, th)).addContent(line(2, 0xFF000000, th))
                .addContent(gap(106, th)).addContent(line(2, 0xFF000000, th)).build());
        if (calm) K *= 1.1f; // содержимому места больше — всё на 10 % крупнее

        // ---- плашка: подпись над ней и отключения сегодня; тап — развернуть график ----
        String pl = "сегодня"; int plc = GREY;
        if (dk) { pl = "авария".equals(dtek.optString("kind")) ? "аварийные" : "экстренные"; plc = AMBER; }
        else if (known && !on && cur == null) { pl = "вне графика"; plc = RED; }
        LayoutElementBuilders.Row.Builder slots = new LayoutElementBuilders.Row.Builder();
        java.util.List<JSONObject> up = new java.util.ArrayList<>(), past = new java.util.ArrayList<>();
        for (int i = 0; i < rows.length(); i++) { JSONObject r = rows.optJSONObject(i); if (r == null) continue;
            String st = r.optString("state"); (st.equals("now") || st.equals("next") ? up : past).add(r); }
        java.util.List<JSONObject> pick = new java.util.ArrayList<>(up.subList(0, Math.min(3, up.size())));
        boolean longOne = false; for (JSONObject r : pick) if (r.optInt("a") % 60 != 0 || (!r.isNull("e") && r.optInt("e") % 60 != 0)) longOne = true;
        int room = (longOne ? 2 : 3) - pick.size();
        for (int i = past.size() - 1; i >= 0 && room > 0; i--, room--) pick.add(0, past.get(i));
        while (pick.size() > (longOne ? 2 : 3)) pick.remove(pick.size() - 1);
        int shown = 0;
        if (dk) { slots.addContent(text(du != null ? "до ~" + du : "время не сообщили", 12, du != null ? AMBER : WHITE, true)); shown = 1; pick.clear(); }
        for (JSONObject r : pick) {
            String st = r.optString("state"); boolean done = !(st.equals("now") || st.equals("next"));
            int a0 = r.optInt("a"), e0 = r.isNull("e") ? nowMin : r.optInt("e");
            String t = done || (a0 % 60 == 0 && e0 % 60 == 0)
                    ? String.format(Locale.ROOT, "%02d–%02d", Math.round(a0 / 60f) % 24, Math.round(e0 / 60f) == 24 ? 24 : Math.round(e0 / 60f) % 24)
                    : hm(a0) + "–" + (e0 >= 1440 ? "24:00" : hm(e0));
            if (shown++ > 0) slots.addContent(hspace(9));
            slots.addContent(text(t, 12, st.equals("now") ? BLUE : st.equals("next") ? WHITE : DIM, true));
        }
        if (shown == 0) slots.addContent(text("без отключений", 12, GREEN, true));
        LayoutElementBuilders.Box plaque = new LayoutElementBuilders.Box.Builder()
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setBackground(new ModifiersBuilders.Background.Builder().setColor(ColorBuilders.argb(PLAQUE))
                                .setCorner(new ModifiersBuilders.Corner.Builder().setRadius(dp(12)).build()).build())
                        .setPadding(new ModifiersBuilders.Padding.Builder().setStart(dp(11)).setEnd(dp(11))
                                .setTop(dp(3)).setBottom(dp(4)).build())
                        .setClickable(clickLoad("sched")).build())
                .addContent(slots.build()).build();

        LayoutElementBuilders.Column.Builder mid = col()
                .addContent(text(pl, 12, plc, false)).addContent(space(2)).addContent(plaque);

        String head = !known ? "● свет ?" : on ? "● свет есть" : "● нет света";
        String dur = known && !d.isNull("since") ? since(now - d.optLong("since")) : "";
        if (full) { // заряжена — лаконично: статус, крупно 100 %, ближайшее отключение
            mid.addContent(space(16)).addContent(text(head + (dur.isEmpty() ? "" : " · " + dur), 14, GREEN, true))
               .addContent(space(2)).addContent(text(soc + "%", 50, WHITE, true));
            String[] nx = nxt != null ? new String[]{"отключат", hm(nxt.optInt("a"))}
                    : tom != null && tom.length() > 0 ? new String[]{"завтра", hm(tom.optJSONObject(0).optInt("a"))} : null;
            if (nx != null) mid.addContent(new LayoutElementBuilders.Row.Builder()
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_BOTTOM)
                    .addContent(text(nx[0], 13.5f, GREY, false)).addContent(hspace(6)).addContent(text(nx[1], 18, BLUE, true)).build());
            if (nx == null) mid.addContent(space(4));
            mid.addContent(space(13));
        } else {
            mid.addContent(space(15)).addContent(new LayoutElementBuilders.Row.Builder()
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .addContent(text(soc >= 0 ? soc + "%" : "–%", 41, soc < 0 ? DIM : low ? RED : WHITE, true))
                    .addContent(hspace(6))
                    .addContent(new LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
                            .addContent(text(head, 14, col, true)).addContent(text(dur, 19, WHITE, true)).build())
                    .build());
            // левая колонка — батарея, правая — свет
            String l1, v1; int c1 = WHITE;
            if (soc < 0) { l1 = "батарея"; v1 = "н/д"; c1 = DIM; }
            else if (!known || !on) { l1 = "хватит"; v1 = d.isNull("until") || !d.has("until") ? "—" : clock(d.optLong("until")); if (low) c1 = RED; }
            else if (charging && d.has("until") && !d.isNull("until")) { l1 = "зарядится"; v1 = clock(d.optLong("until")); }
            else { l1 = "батарея"; v1 = "в покое"; c1 = GREY; }
            String l2, v2; int c2 = BLUE;
            if (known && !on) {
                l2 = "включат";
                if (dk && du != null) { v2 = "~" + du; c2 = AMBER; }
                else if (dk) { v2 = "?"; c2 = RED; }
                else if (cur != null) v2 = hm(cur.optInt("e"));
                else { v2 = "?"; c2 = RED; }
            } else if (nxt != null) { l2 = "отключат"; v2 = hm(nxt.optInt("a")); }
            else if (tom != null && tom.length() > 0) { l2 = "завтра"; v2 = hm(tom.optJSONObject(0).optInt("a")); }
            else { l2 = "отключат"; v2 = "—"; c2 = DIM; }
            mid.addContent(space(5)).addContent(divider(136)).addContent(space(4))
               .addContent(new LayoutElementBuilders.Row.Builder()
                    .addContent(cell(l1, v1, c1)).addContent(hspace(8)).addContent(cell(l2, v2, c2)).build())
               .addContent(space(13));
        }
        // связь: облако SmartESS, плата у батареи, плата ↔ BMS
        JSONObject ln = d.optJSONObject("link");
        LayoutElementBuilders.Row.Builder icons = new LayoutElementBuilders.Row.Builder();
        String[][] L = {{"cloud", "cloud"}, {"board", "chip"}, {"bms", "batt"}};
        for (int i = 0; i < 3; i++) {
            if (i > 0) icons.addContent(hspace(12));
            boolean ok = ln == null || ln.optBoolean(L[i][0], true);
            icons.addContent(new LayoutElementBuilders.Image.Builder().setResourceId(L[i][1])
                    .setWidth(dp(14)).setHeight(dp(14))
                    .setColorFilter(new LayoutElementBuilders.ColorFilter.Builder().setTint(ColorBuilders.argb(ok ? GREEN : RED)).build()).build());
        }
        mid.addContent(icons.build());

        in.addContent(new LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setModifiers(new ModifiersBuilders.Modifiers.Builder().setPadding(pad(calm ? 5 : 9)).build())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(mid.build()).build());
        ring.addContent(in.build());
        // нажатие мимо плашки — открыть «Светлячок» на часах
        return build(ring.build(), new ModifiersBuilders.Clickable.Builder().setId("open")
                .setOnClick(new ActionBuilders.LaunchAction.Builder().setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                        .setPackageName(c.getPackageName()).setClassName(AlertActivity.class.getName()).build()).build()).build());
    }

    static String VER = RES;           // версия ресурсов: меняется вместе с картинкой кольца
    static byte[] DAY_PNG; static int DAY_W, DAY_H;

    /** кольцо суток: серое кольцо, отключения, засечка каждый час, подписи 0, 3 … 21 в разрывах, белая чёрточка «сейчас» */
    static void dayImage(Context c, java.util.List<int[]> segs, int nowMin) {
        float dn = c.getResources().getDisplayMetrics().density;
        int w = Math.round(SW * dn), h = Math.round(SH * dn);
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas cv = new android.graphics.Canvas(bm);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        float u = dn * K, th = DAY_T * u, cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f - (DAY_IN + DAY_T / 2) * u;
        android.graphics.RectF o = new android.graphics.RectF(cx - r, cy - r, cx + r, cy + r);
        p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(th); p.setStrokeCap(android.graphics.Paint.Cap.BUTT);
        p.setColor(GRAY); cv.drawArc(o, 0, 360, false, p);
        for (int[] x : segs) if (x[1] > x[0]) { p.setColor(x[2]); cv.drawArc(o, -90 + x[0] / 4f, (x[1] - x[0]) / 4f, false, p); }
        for (int hh = 0; hh < 24; hh++) {
            double a = Math.toRadians(-90 + 15 * hh); float c1 = (float) Math.cos(a), s1 = (float) Math.sin(a);
            if (hh % 3 != 0) {
                p.setStyle(android.graphics.Paint.Style.STROKE); p.setColor(0xFF000000); p.setStrokeWidth(1.1f * u);
                cv.drawLine(cx + (r - th) * c1, cy + (r - th) * s1, cx + (r + th) * c1, cy + (r + th) * s1, p);
            } else {
                p.setStyle(android.graphics.Paint.Style.FILL); p.setColor(0xFF000000);
                cv.drawCircle(cx + r * c1, cy + r * s1, (hh > 9 ? 6.2f : 5.2f) * u, p);
                p.setColor(hh % 6 == 0 ? 0xFFBDBDBD : 0xFF8A8A8A); p.setTextSize(8.5f * u); p.setTextAlign(android.graphics.Paint.Align.CENTER);
                p.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));
                android.graphics.Paint.FontMetrics fm = p.getFontMetrics();
                cv.drawText(String.valueOf(hh), cx + r * c1, cy + r * s1 - (fm.ascent + fm.descent) / 2, p);
            }
        }
        double a = Math.toRadians(-90 + nowMin / 4.0); float c1 = (float) Math.cos(a), s1 = (float) Math.sin(a);
        p.setStyle(android.graphics.Paint.Style.STROKE); p.setColor(WHITE); p.setStrokeWidth(2.6f * u);
        cv.drawLine(cx + (r - th) * c1, cy + (r - th) * s1, cx + (r + th) * c1, cy + (r + th) * s1, p);
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        bm.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bo);
        DAY_PNG = bo.toByteArray(); DAY_W = w; DAY_H = h;
        VER = RES + "-" + Integer.toHexString(java.util.Arrays.hashCode(DAY_PNG));
    }

    static TileBuilders.Tile build(LayoutElementBuilders.LayoutElement content, ModifiersBuilders.Clickable click) {
        LayoutElementBuilders.Box root = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setModifiers(new ModifiersBuilders.Modifiers.Builder().setClickable(click).build())
                .addContent(content).build();
        return new TileBuilders.Tile.Builder().setResourcesVersion(VER)
                .setFreshnessIntervalMillis(10 * 60 * 1000)
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root)).build();
    }
    static LayoutElementBuilders.Box inner(LayoutElementBuilders.LayoutElement e) {
        return new LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setModifiers(new ModifiersBuilders.Modifiers.Builder().setPadding(pad(20)).build())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER).addContent(e).build();
    }
    static ModifiersBuilders.Clickable clickLoad(String id) {
        return new ModifiersBuilders.Clickable.Builder().setId(id).setOnClick(new ActionBuilders.LoadAction.Builder().build()).build();
    }
    static ModifiersBuilders.Padding pad(int dp) { return new ModifiersBuilders.Padding.Builder().setAll(dp(dp)).build(); }
    static LayoutElementBuilders.Column.Builder col() {
        return new LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER);
    }
    static LayoutElementBuilders.Column cell(String label, String value, int color) {
        return col().setWidth(dp(74))
                .addContent(text(label, 13.5f, GREY, false)).addContent(text(value, 18, color, true)).build();
    }
    static LayoutElementBuilders.Box divider(int dp) {
        return new LayoutElementBuilders.Box.Builder().setWidth(dp(dp)).setHeight(dp(1))
                .setModifiers(new ModifiersBuilders.Modifiers.Builder().setBackground(new ModifiersBuilders.Background.Builder()
                        .setColor(ColorBuilders.argb(LINE)).build()).build()).build();
    }
    static LayoutElementBuilders.Spacer hspace(int dp) { return new LayoutElementBuilders.Spacer.Builder().setWidth(dp(dp)).build(); }

    static LayoutElementBuilders.Arc arc(float deg, int color) { return arc(deg, color, 8); }
    static LayoutElementBuilders.Arc arc(float deg, int color, float dp) {
        return new LayoutElementBuilders.Arc.Builder()
                .setAnchorAngle(DimensionBuilders.degrees(0)).setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START)
                .addContent(line(deg, color, dp)).build();
    }
    static LayoutElementBuilders.ArcLine line(float deg, int color, float dp) {
        return new LayoutElementBuilders.ArcLine.Builder()
                .setLength(DimensionBuilders.degrees(deg)).setThickness(dp(dp))
                .setColor(ColorBuilders.argb(color)).build();
    }
    static LayoutElementBuilders.ArcSpacer gap(float deg, float dp) {
        return new LayoutElementBuilders.ArcSpacer.Builder()
                .setLength(DimensionBuilders.degrees(deg)).setThickness(dp(dp)).build();
    }
    static LayoutElementBuilders.Spacer space(int dp) {
        return new LayoutElementBuilders.Spacer.Builder().setHeight(dp(dp)).build();
    }
    static LayoutElementBuilders.Text text(String t, float sp, int color, boolean bold) {
        return new LayoutElementBuilders.Text.Builder().setText(t).setMaxLines(1)
                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(sp * K)).setColor(ColorBuilders.argb(color))
                        .setWeight(bold ? LayoutElementBuilders.FONT_WEIGHT_BOLD : LayoutElementBuilders.FONT_WEIGHT_NORMAL).build())
                .build();
    }
}
