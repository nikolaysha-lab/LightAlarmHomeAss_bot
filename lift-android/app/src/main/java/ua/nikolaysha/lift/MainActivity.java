package ua.nikolaysha.lift;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Главный экран: живой герой и что сейчас с лифтом (данные бота, раз в минуту).
 *  Панель проверки уведомлений спрятана: зажать правый верхний угол на 2 секунды. */
public class MainActivity extends Activity {
    static final String URL_DATA = "https://power-watch.nikolaysha.workers.dev/widget";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Hero hero;
    private TextView head, sub, label, value, small, status;
    private LinearLayout panel;
    private boolean running;

    private final Runnable tick = new Runnable() {
        @Override public void run() { if (!running) return; load(); ui.postDelayed(this, 60_000); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF121318); getWindow().setNavigationBarColor(0xFF121318);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != 0)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        Lift.channel(this);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL); col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(22), dp(44), dp(22), dp(22));
        hero = new Hero(this);
        col.addView(hero, new LinearLayout.LayoutParams(dp(230), dp(230)));
        head = text(28, 0xFFFFFFFF, true); head.setPadding(0, dp(16), 0, dp(4)); col.addView(head);
        sub = text(18, 0xFFE8E8EA, false); col.addView(sub);
        label = text(15, 0xFF9A9AA0, false); label.setPadding(0, dp(34), 0, 0); col.addView(label);
        value = text(46, 0xFFFFFFFF, false); value.setTypeface(android.graphics.Typeface.create("sans-serif-light", 0)); col.addView(value);
        small = text(15, 0xFF9A9AA0, false); col.addView(small);
        status = text(13, 0xFF6E6E75, false); status.setPadding(0, dp(40), 0, 0); col.addView(status);
        ScrollView sv = new ScrollView(this); sv.setFillViewport(true); sv.addView(col);

        FrameLayout root = new FrameLayout(this); root.setBackgroundColor(0xFF121318);
        root.addView(sv);
        panel = panel();
        root.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        // потайной угол: невидимый квадрат справа сверху, держать 2 секунды
        View corner = new View(this);
        Runnable open = () -> panel.setVisibility(View.VISIBLE);
        corner.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) ui.postDelayed(open, 2000);
            else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) ui.removeCallbacks(open);
            return true;
        });
        root.addView(corner, new FrameLayout.LayoutParams(dp(80), dp(80), Gravity.TOP | Gravity.END));
        setContentView(root);
        Lift.ensure(this);
    }

    private LinearLayout panel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL); p.setGravity(Gravity.CENTER_HORIZONTAL);
        p.setBackgroundColor(0xF2121318); p.setPadding(dp(22), dp(60), dp(22), dp(22));
        p.setClickable(true); p.setVisibility(View.GONE);
        TextView h = text(22, 0xFFFFFFFF, true); h.setText("Проверка уведомлений"); p.addView(h);
        TextView d = text(14, 0xFF9A9AA0, false); d.setText("Придёт на телефон и на часы"); d.setPadding(0, dp(6), 0, dp(18)); p.addView(d);
        for (String type : new String[]{"soon", "off", "on"}) p.addView(button(Lift.title(type), Hero.accent(type), v -> Lift.show(this, type)), lp());
        TextView w = text(13, 0xFF9A9AA0, false); w.setPadding(0, dp(24), 0, dp(24));
        w.setText("Нет на часах — в Mi Fitness включи уведомления «Светлячок · Лифт» и проверь, что телефон не в «Не беспокоить».");
        p.addView(w);
        p.addView(button("Закрыть", 0xFF2A2B31, v -> p.setVisibility(View.GONE)), lp());
        return p;
    }

    @Override protected void onResume() {
        super.onResume();
        show(Lift.p(this).getString("data", null), Lift.p(this).getLong("ok", 0), false); // сразу — последнее, что знали
        running = true; ui.removeCallbacks(tick); ui.post(tick);
    }
    @Override protected void onPause() { running = false; ui.removeCallbacks(tick); super.onPause(); }
    @Override public void onBackPressed() { if (panel.getVisibility() == View.VISIBLE) panel.setVisibility(View.GONE); else super.onBackPressed(); }

    private void load() {
        new Thread(() -> {
            String s = null;
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(URL_DATA).openConnection();
                h.setConnectTimeout(10000); h.setReadTimeout(10000);
                if (h.getResponseCode() == 200) try (InputStream in = h.getInputStream()) {
                    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[8192];
                    for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
                    s = o.toString(StandardCharsets.UTF_8.name());
                    new JSONObject(s);
                }
                h.disconnect();
            } catch (Exception e) { s = null; }
            final String got = s;
            if (got != null) Lift.p(this).edit().putString("data", got).putLong("ok", System.currentTimeMillis()).apply();
            ui.post(() -> { if (!isFinishing()) show(got != null ? got : Lift.p(this).getString("data", null), Lift.p(this).getLong("ok", 0), got != null); });
        }).start();
    }

    /** Нарисовать экран по данным бота. live — бот ответил только что */
    private void show(String json, long okAt, boolean live) {
        String st = "idle", h = "Жду данные", s = "Связываюсь с ботом…", l = "", v = "", sm = "";
        try {
            JSONObject d = new JSONObject(json);
            long now = System.currentTimeMillis() / 1000;
            JSONArray rows = d.optJSONArray("rows");
            JSONObject cur = null, next = null;
            for (int i = 0; rows != null && i < rows.length(); i++) {
                JSONObject r = rows.getJSONObject(i);
                if ("now".equals(r.optString("state")) && cur == null) cur = r;
                if ("next".equals(r.optString("state")) && next == null) next = r;
            }
            Object on = d.opt("on");
            if (Boolean.FALSE.equals(on)) {
                st = "off"; h = "Света нет"; s = "Лифт не работает";
                l = "включат";
                if (cur != null && !cur.isNull("e")) v = hm(cur.optInt("e"));
                else { v = "?"; sm = "вне графика"; }
                long since = d.optLong("since", 0);
                if (since > 0) sm = (sm.isEmpty() ? "" : sm + " · ") + "нет света " + dur(now - since);
            } else if (Boolean.TRUE.equals(on)) {
                long in = next != null ? next.optLong("in", -1) : -1;
                if (in >= 0 && in <= 600) {
                    st = "soon"; long m = Math.max(1, (in + 59) / 60);
                    h = "Через " + m + " мин уйдёт свет"; s = "Лифт — под запретом";
                    l = "отключат"; v = hm(next.optInt("a"));
                    if (!next.isNull("e")) sm = "по графику до " + hm(next.optInt("e"));
                } else {
                    st = "on"; h = "Свет есть"; s = "Лифт работает";
                    if (next != null) { l = "отключат"; v = hm(next.optInt("a")); sm = "через " + dur(in); }
                    else if (d.optJSONObject("tomorrow") != null) { l = "отключат"; v = hm(d.optJSONObject("tomorrow").optInt("a")); sm = "завтра"; }
                    else sm = "сегодня отключений нет";
                }
            }
        } catch (Exception ignored) {}
        hero.set(st);
        head.setText(h); head.setTextColor("idle".equals(st) ? 0xFFFFFFFF : Hero.accent(st));
        sub.setText(s); label.setText(l); value.setText(v); small.setText(sm);
        label.setVisibility(l.isEmpty() ? View.GONE : View.VISIBLE); value.setVisibility(v.isEmpty() ? View.GONE : View.VISIBLE);

        // строка связи: зелёная точка — бот ответил, красная — нет (и когда отвечал последний раз)
        String err = Lift.p(this).getString("err", "");
        boolean ok = live || (okAt > 0 && System.currentTimeMillis() - okAt < 3 * 60_000);
        String t = okAt > 0 ? " · " + clock(okAt) : "";
        boolean regFail = !err.isEmpty() && Lift.p(this).getLong("reg", 0) == 0;
        SpannableString sp = new SpannableString(regFail ? "● " + err : ok ? "● бот на связи" + t : "● нет связи" + t);
        sp.setSpan(new ForegroundColorSpan(ok && !regFail ? 0xFF3ECF7A : 0xFFFF5A5F), 0, 1, 0);
        status.setText(sp);
    }

    private static String hm(int min) { min = ((min % 1440) + 1440) % 1440; return String.format(Locale.US, "%d:%02d", min / 60, min % 60); }
    private static String dur(long sec) { long m = Math.max(0, sec) / 60; return String.format(Locale.US, "%d:%02d", m / 60, m % 60); }
    private static String clock(long ms) { java.util.Calendar k = java.util.Calendar.getInstance(); k.setTimeInMillis(ms);
        return String.format(Locale.US, "%d:%02d", k.get(java.util.Calendar.HOUR_OF_DAY), k.get(java.util.Calendar.MINUTE)); }

    private Button button(String s, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s); b.setAllCaps(false); b.setTextColor(0xFFFFFFFF); b.setTextSize(15);
        GradientDrawable g = new GradientDrawable(); g.setColor(0xFF202126); g.setCornerRadius(dp(16)); g.setStroke(dp(1), color);
        b.setBackground(g); b.setOnClickListener(l);
        return b;
    }
    private LinearLayout.LayoutParams lp() { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(52)); p.topMargin = dp(8); return p; }
    private TextView text(float sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setTextSize(sp); v.setTextColor(color); v.setGravity(Gravity.CENTER);
        if (bold) v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return v;
    }
    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
