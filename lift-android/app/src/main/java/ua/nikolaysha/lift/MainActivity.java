package ua.nikolaysha.lift;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Один экран: живой герой, последнее событие, проверка уведомлений и подсказка про часы */
public class MainActivity extends Activity {
    private Hero hero;
    private TextView head, sub, status;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF121318); getWindow().setNavigationBarColor(0xFF121318);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != 0)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        Lift.channel(this);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL); col.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = dp(22); col.setPadding(pad, dp(36), pad, pad);

        hero = new Hero(this);
        col.addView(hero, new LinearLayout.LayoutParams(dp(230), dp(230)));
        head = text(26, 0xFFFFFFFF, true); head.setPadding(0, dp(14), 0, dp(6)); col.addView(head);
        sub = text(17, 0xFFE8E8EA, false); col.addView(sub);

        TextView t = text(14, 0xFF9A9AA0, false); t.setText("Проверить, как приходит:"); t.setPadding(0, dp(30), 0, dp(8)); col.addView(t);
        for (String type : new String[]{"soon", "off", "on"}) {
            Button btn = new Button(this);
            btn.setText(Lift.title(type)); btn.setAllCaps(false); btn.setTextColor(0xFFFFFFFF); btn.setTextSize(15);
            GradientDrawable g = new GradientDrawable(); g.setColor(0xFF202126); g.setCornerRadius(dp(16)); g.setStroke(dp(1), Hero.accent(type));
            btn.setBackground(g);
            btn.setOnClickListener(v -> Lift.show(this, type));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52)); lp.topMargin = dp(8);
            col.addView(btn, lp);
        }
        TextView w = text(13, 0xFF9A9AA0, false); w.setGravity(Gravity.START); w.setPadding(0, dp(26), 0, 0);
        w.setText("На часах: в Mi Fitness, в настройках уведомлений, включи «Светлячок · Лифт». "
                + "Если уведомление не пришло на часы — проверь, что телефон не в режиме «Не беспокоить».");
        col.addView(w);
        status = text(12, 0xFF6E6E75, false); status.setPadding(0, dp(18), 0, 0); col.addView(status);

        ScrollView sv = new ScrollView(this); sv.setBackgroundColor(0xFF121318); sv.addView(col);
        setContentView(sv);
        Lift.ensure(this);
    }

    @Override protected void onResume() {
        super.onResume();
        String last = Lift.p(this).getString("last", null);
        long at = Lift.p(this).getLong("at", 0);
        boolean fresh = last != null && System.currentTimeMillis() - at < ("off".equals(last) ? 24 : 1) * 3600_000L;
        String s = fresh ? last : "idle";
        hero.set(s);
        head.setTextColor(fresh ? Hero.accent(s) : 0xFFFFFFFF);
        head.setText(fresh ? Lift.title(s) : "Всё спокойно");
        sub.setText(fresh ? Lift.text(s) : "Если свет соберутся выключить — предупрежу за 10 минут.");
        String err = Lift.p(this).getString("err", "");
        boolean ok = err.isEmpty() && Lift.p(this).getLong("reg", 0) > 0;
        android.text.SpannableString st = new android.text.SpannableString(!err.isEmpty() ? "⚠️ " + err : ok ? "● на связи с ботом" : "подключаюсь к боту…");
        if (ok) st.setSpan(new android.text.style.ForegroundColorSpan(0xFF3ECF7A), 0, 1, 0); // зелёная точка — связь есть
        status.setText(st);
    }

    private TextView text(float sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setTextSize(sp); v.setTextColor(color); v.setGravity(Gravity.CENTER);
        if (bold) v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return v;
    }
    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
