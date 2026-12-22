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
    static final String URL_DATA = "https://power-watch.nikolaysha.workers.dev/widget";
    static final int GREEN = 0xFF3ECF7A, RED = 0xFFFF5A5F, AMBER = 0xFFFFB547, GRAY = 0xFF2A2A2A;

    static void refresh(Context c) {
        try { TileService.getUpdater(c).requestUpdate(SvetTile.class); } catch (Exception ignored) {}
    }

    @Override protected ListenableFuture<TileBuilders.Tile> onTileRequest(RequestBuilders.TileRequest req) {
        return CallbackToFutureAdapter.getFuture(done -> {
            new Thread(() -> {
                JSONObject d = load(this);
                try { done.set(tile(this, d)); } catch (Exception e) { done.setException(e); }
            }).start();
            return "svet-tile";
        });
    }

    @Override protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(RequestBuilders.ResourcesRequest req) {
        return CallbackToFutureAdapter.getFuture(done -> {
            done.set(new ResourceBuilders.Resources.Builder().setVersion("1").build());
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

    static TileBuilders.Tile tile(Context c, JSONObject d) {
        long now = System.currentTimeMillis() / 1000;
        boolean known = d.has("on") && !d.isNull("on"), on = d.optBoolean("on"), charging = d.optBoolean("charging");
        int soc = d.isNull("soc") || !d.has("soc") ? -1 : d.optInt("soc");
        String head = !known ? "Свет: ?" : on ? "Свет есть" : "Нет света" + (d.isNull("since") ? "" : " · " + dur(now - d.optLong("since")));
        int col = !known ? 0xFF888888 : !on ? (soc >= 0 && soc <= 10 ? RED : soc >= 0 && soc <= 20 ? AMBER : RED) : GREEN;
        String note = soc < 0 ? "нет данных батареи"
                : on && soc >= 97 && !charging ? "заряжена"
                : !d.isNull("until") && d.has("until") ? (charging ? "полная к " : "хватит до ") + clock(d.optLong("until")) : "";
        String next = "";
        JSONArray rows = d.optJSONArray("rows");
        if (rows != null) for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.optJSONObject(i); if (r == null) continue;
            String st = r.optString("state");
            if (!on && st.equals("now")) { next = "включат в " + hm(r.optInt("e")); break; }
            if (on && st.equals("next")) { next = "отключение в " + hm(r.optInt("a")); break; }
        }
        if (next.isEmpty() && d.optBoolean("offSchedule")) next = "вне графика";
        JSONArray tom = d.optJSONArray("tom");
        if (next.isEmpty() && tom != null && tom.length() > 0) next = "завтра с " + hm(tom.optJSONObject(0).optInt("a"));

        // кольцо: серая подложка, заряд цветом, засечки на 10/20/50 % (начало кольца — сверху)
        LayoutElementBuilders.Box.Builder ring = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .addContent(arc(360, GRAY))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER);
        if (soc > 0) ring.addContent(arc(3.6f * Math.min(100, soc), col));
        ring.addContent(new LayoutElementBuilders.Arc.Builder()
                .setAnchorAngle(DimensionBuilders.degrees(0)).setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START)
                .addContent(gap(35)).addContent(line(2, 0xFF000000))
                .addContent(gap(34)).addContent(line(2, 0xFF000000))
                .addContent(gap(106)).addContent(line(2, 0xFF000000))
                .build());

        LayoutElementBuilders.Column.Builder mid = new LayoutElementBuilders.Column.Builder()
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .addContent(text("● " + head, 14, col, true))
                .addContent(space(2))
                .addContent(text(soc >= 0 ? soc + "%" : "–", 44, 0xFFFFFFFF, true));
        if (!note.isEmpty()) mid.addContent(text(note, 13, 0xFFBBBBBB, false));
        if (!next.isEmpty()) mid.addContent(space(2)).addContent(text(next, 14, 0xFFFFFFFF, false));
        ring.addContent(mid.build());

        // нажатие — открыть «Светлячок» на часах (последнее событие)
        LayoutElementBuilders.Box root = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setModifiers(new ModifiersBuilders.Modifiers.Builder().setClickable(new ModifiersBuilders.Clickable.Builder()
                        .setId("open").setOnClick(new ActionBuilders.LaunchAction.Builder()
                                .setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                                        .setPackageName(c.getPackageName()).setClassName(AlertActivity.class.getName()).build())
                                .build()).build()).build())
                .addContent(ring.build())
                .build();

        return new TileBuilders.Tile.Builder()
                .setResourcesVersion("1")
                .setFreshnessIntervalMillis(10 * 60 * 1000)
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
                .build();
    }

    static LayoutElementBuilders.Arc arc(float deg, int color) {
        return new LayoutElementBuilders.Arc.Builder()
                .setAnchorAngle(DimensionBuilders.degrees(0)).setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START)
                .addContent(line(deg, color)).build();
    }
    static LayoutElementBuilders.ArcLine line(float deg, int color) {
        return new LayoutElementBuilders.ArcLine.Builder()
                .setLength(DimensionBuilders.degrees(deg)).setThickness(DimensionBuilders.dp(8))
                .setColor(ColorBuilders.argb(color)).build();
    }
    static LayoutElementBuilders.ArcSpacer gap(float deg) {
        return new LayoutElementBuilders.ArcSpacer.Builder()
                .setLength(DimensionBuilders.degrees(deg)).setThickness(DimensionBuilders.dp(8)).build();
    }
    static LayoutElementBuilders.Spacer space(int dp) {
        return new LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(dp)).build();
    }
    static LayoutElementBuilders.Text text(String t, float sp, int color, boolean bold) {
        return new LayoutElementBuilders.Text.Builder().setText(t).setMaxLines(1)
                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(sp)).setColor(ColorBuilders.argb(color))
                        .setWeight(bold ? LayoutElementBuilders.FONT_WEIGHT_BOLD : LayoutElementBuilders.FONT_WEIGHT_NORMAL).build())
                .build();
    }
}
