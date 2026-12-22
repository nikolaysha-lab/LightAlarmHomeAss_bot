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
            ResourceBuilders.Resources.Builder r = new ResourceBuilders.Resources.Builder().setVersion(RES);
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

        // ---- внешнее кольцо: сутки (0 ч сверху), отключения по графику, белая точка — сейчас ----
        LayoutElementBuilders.Arc.Builder day = new LayoutElementBuilders.Arc.Builder()
                .setAnchorAngle(DimensionBuilders.degrees(0)).setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START);
        float pos = 0;
        if (dk && du != null) { // жёлтый отрезок от «сейчас» до обещанного времени
            String[] x = du.split(":"); int e = Integer.parseInt(x[0]) * 60 + Integer.parseInt(x[1]); if (e <= nowMin) e += 1440;
            day.addContent(gap(Math.max(0.5f, nowMin / 4f), DAY_T)).addContent(flat(Math.min(359, (e - nowMin) / 4f), AMBER, DAY_T));
            pos = 1;
        }
        for (int i = 0; i < rows.length() && !dk; i++) {
            JSONObject r = rows.optJSONObject(i); if (r == null) continue;
            String st = r.optString("state");
            float s0 = Math.max(pos, r.optInt("a") / 4f), s1 = (r.isNull("e") ? nowMin : r.optInt("e")) / 4f;
            if (s1 - s0 < 0.5f) continue;
            if (s0 - pos >= 0.5f) day.addContent(gap(s0 - pos, DAY_T));
            day.addContent(flat(s1 - s0, st.equals("now") || st.equals("next") ? BLUE : DIM_BLUE, DAY_T));
            pos = s1;
        }
        if (pos == 0) day.addContent(gap(1, DAY_T));
        LayoutElementBuilders.Arc dot = new LayoutElementBuilders.Arc.Builder()
                .setAnchorAngle(DimensionBuilders.degrees(0)).setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START)
                .addContent(gap(Math.max(0.5f, nowMin / 4f - 1f), DAY_T)).addContent(new LayoutElementBuilders.ArcLine.Builder()
                        .setLength(DimensionBuilders.degrees(2)).setThickness(dp(DAY_T)).setColor(ColorBuilders.argb(WHITE))
                        .setStrokeCap(new LayoutElementBuilders.StrokeCapProp.Builder().setValue(LayoutElementBuilders.STROKE_CAP_BUTT).build())
                        .build()).build();
        // спокойный день (сегодня отключений нет): кольца суток нет вовсе, кольцо заряда тонкое по краю, всё крупнее
        boolean calm = !dk && rows.length() == 0 && !expanded;
        LayoutElementBuilders.Box.Builder ring = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER);
        if (!calm) { // кольцо суток чуть отступает от края — чтобы подписи часов не обрезались краем экрана
            LayoutElementBuilders.Box.Builder dayBox = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder().setPadding(pad(DAY_IN)).build())
                    .addContent(arc(360, GRAY, DAY_T)).addContent(day.build()).addContent(hourTicks()).addContent(dot);
            for (int h = 0; h < 24; h += 3) dayBox.addContent(new LayoutElementBuilders.Arc.Builder()
                    .setAnchorAngle(DimensionBuilders.degrees(h * 15)).setAnchorType(LayoutElementBuilders.ARC_ANCHOR_CENTER)
                    .addContent(blackCap(h > 9 ? 9 : 7, DAY_T + 2)).build());
            ring.addContent(dayBox.build());
            for (int h = 0; h < 24; h += 3) ring.addContent(hourLabel(String.valueOf(h), h * 15, h % 6 == 0));
        }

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
            mid.addContent(space(12)).addContent(text(head + (dur.isEmpty() ? "" : " · " + dur), 13, GREEN, true))
               .addContent(space(2)).addContent(text(soc + "%", 44, WHITE, true));
            String[] nx = nxt != null ? new String[]{"отключат", hm(nxt.optInt("a"))}
                    : tom != null && tom.length() > 0 ? new String[]{"завтра", hm(tom.optJSONObject(0).optInt("a"))} : null;
            if (nx != null) mid.addContent(new LayoutElementBuilders.Row.Builder()
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_BOTTOM)
                    .addContent(text(nx[0], 13, GREY, false)).addContent(hspace(6)).addContent(text(nx[1], 16, BLUE, true)).build());
            if (nx == null) mid.addContent(space(4));
            mid.addContent(space(8));
        } else {
            mid.addContent(space(11)).addContent(new LayoutElementBuilders.Row.Builder()
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .addContent(text(soc >= 0 ? soc + "%" : "–%", 37, soc < 0 ? DIM : low ? RED : WHITE, true))
                    .addContent(hspace(6))
                    .addContent(new LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
                            .addContent(text(head, 13, col, true)).addContent(text(dur, 17, WHITE, true)).build())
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
               .addContent(space(8));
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
                .setModifiers(new ModifiersBuilders.Modifiers.Builder().setPadding(pad(calm ? 6 : 12)).build())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(mid.build()).build());
        ring.addContent(in.build());
        // нажатие мимо плашки — открыть «Светлячок» на часах
        return build(ring.build(), new ModifiersBuilders.Clickable.Builder().setId("open")
                .setOnClick(new ActionBuilders.LaunchAction.Builder().setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                        .setPackageName(c.getPackageName()).setClassName(AlertActivity.class.getName()).build()).build()).build());
    }

    /** засечки каждый час на внешнем кольце (через 3 ч — толще); на 0/6/12/18 — подписи */
    static LayoutElementBuilders.Arc hourTicks() {
        LayoutElementBuilders.Arc.Builder a = new LayoutElementBuilders.Arc.Builder()
                .setAnchorAngle(DimensionBuilders.degrees(0)).setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START);
        float pos = 0;
        for (int h = 1; h < 24; h++) {
            if (h % 3 == 0) continue; // там подписи
            float w = 0.6f, c = h * 15f - w / 2;
            a.addContent(gap(c - pos, DAY_T)).addContent(blackCap(w, DAY_T));
            pos = c + w;
        }
        return a.build();
    }
    /** отрезок кольца суток с ровными концами: начало и конец точно по времени, без скруглений */
    static LayoutElementBuilders.ArcLine flat(float deg, int color, float thick) {
        return new LayoutElementBuilders.ArcLine.Builder().setLength(DimensionBuilders.degrees(deg)).setThickness(dp(thick))
                .setColor(ColorBuilders.argb(color))
                .setStrokeCap(new LayoutElementBuilders.StrokeCapProp.Builder().setValue(LayoutElementBuilders.STROKE_CAP_BUTT).build()).build();
    }
    static LayoutElementBuilders.ArcLine blackCap(float deg, float thick) {
        return new LayoutElementBuilders.ArcLine.Builder().setLength(DimensionBuilders.degrees(deg)).setThickness(dp(thick))
                .setColor(ColorBuilders.argb(0xFF000000))
                .setStrokeCap(new LayoutElementBuilders.StrokeCapProp.Builder().setValue(LayoutElementBuilders.STROKE_CAP_BUTT).build()).build();
    }
    /** подпись часа точно на внешнем кольце: позиция считается от размера экрана */
    static LayoutElementBuilders.Box hourLabel(String t, int deg, boolean main) {
        float cx = SW / 2f, cy = SH / 2f, rr = SW / 2f - (DAY_IN + DAY_T / 2) * K, a = (float) Math.toRadians(deg - 90);
        float bw = 18 * K, bh = 13 * K, x = cx + rr * (float) Math.cos(a) - bw / 2, y = cy + rr * (float) Math.sin(a) - bh / 2;
        LayoutElementBuilders.Box cell = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.dp(bw)).setHeight(DimensionBuilders.dp(bh))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(text(t, main ? 9 : 8, main ? 0xFFBDBDBD : 0xFF8A8A8A, true)).build();
        return new LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_TOP)
                .setModifiers(new ModifiersBuilders.Modifiers.Builder().setPadding(new ModifiersBuilders.Padding.Builder()
                        .setStart(DimensionBuilders.dp(Math.max(0, x))).setTop(DimensionBuilders.dp(Math.max(0, y))).build()).build())
                .addContent(cell).build();
    }

    static TileBuilders.Tile build(LayoutElementBuilders.LayoutElement content, ModifiersBuilders.Clickable click) {
        LayoutElementBuilders.Box root = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setModifiers(new ModifiersBuilders.Modifiers.Builder().setClickable(click).build())
                .addContent(content).build();
        return new TileBuilders.Tile.Builder().setResourcesVersion(RES)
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
        return col().setWidth(dp(68))
                .addContent(text(label, 13, GREY, false)).addContent(text(value, 16, color, true)).build();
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
