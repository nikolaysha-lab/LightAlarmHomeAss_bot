package ua.nikolaysha.svet;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.appwidget.AppWidgetManager;
import android.os.Build;
import android.provider.Settings;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/** Настройки «Светлячка»: уведомления (телефон и часы), обновления кнопками, вид виджета, часы, проверка, диагностика */
public class SettingsActivity extends Activity {
    static final int[] COLORS = {0xFF0E1620, 0xFF1B2A41, 0xFF3A3F47, 0xFF2E4A3A, 0xFFE9EDF2, 0xFFFFFFFF};
    static final String[] NAMES = {"Тёмная", "Синяя", "Графит", "Зелёная", "Светлая", "Белая"};
    SharedPreferences u;
    int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    LinearLayout swatches;
    Button inkLight, inkDark;
    float dp;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        SvetWidget.crashLog(this);
        u = SvetWidget.ui(this);
        dp = getResources().getDisplayMetrics().density;
        Bundle e = getIntent().getExtras();
        if (e != null) widgetId = e.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        done(); // даже если просто закрыть экран — виджет останется

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(20), px(24), px(20), px(24));
        col.setBackgroundColor(0xFF0F2233);

        // ── шапка: версии и связь ──
        LinearLayout top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
        logo = new android.widget.ImageView(this);
        top.addView(logo, new LinearLayout.LayoutParams(px(52), px(52)));
        TextView tt = text("Світлячок", 26, true); tt.setPadding(px(12), 0, 0, 0);
        top.addView(tt);
        col.addView(top);
        verLine = text("", 13, false); col.addView(verLine);
        linkLine = text("", 15, false);
        linkLine.setPadding(px(14), px(12), px(14), px(12)); linkLine.setBackground(cardBg());
        LinearLayout.LayoutParams lp0 = new LinearLayout.LayoutParams(-1, -2); lp0.topMargin = px(10);
        col.addView(linkLine, lp0);

        // ── уведомления: что приходит на телефон и на часы ──
        LinearLayout hd = new LinearLayout(this); hd.setGravity(Gravity.BOTTOM);
        TextView hn = head("Уведомления"); hd.addView(hn, new LinearLayout.LayoutParams(0, -2, 1));
        TextView hp = text("ТЕЛЕФОН   ЧАСЫ", 11, false); hp.setPadding(0, 0, px(4), px(10)); hd.addView(hp);
        col.addView(hd);
        pushInfo = text("", 13, false);
        allow = new Button(this); allow.setText("Разрешить уведомления");
        allow.setOnClickListener(x -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
            else openAppNotifSettings();
        });
        col.addView(allow, new LinearLayout.LayoutParams(-1, -2));
        Push.channels(this);
        LinearLayout nc = card();
        String[][] T = { // группа, канал для звука, цвет, название, подпись
                {"light", "v2_off", "FF5A5F", "Свет пропал / дали", "всплывает со звуком"},
                {"battery", "v2_battery", "FFB547", "Батарея садится", "и «критично», без света"},
                {"full", "v2_full", "3ECF7A", "Батарея заряжена", "тихо в шторку"},
                {"schedule", "v2_schedule", "4AA3FF", "График ДТЭК", "новый, изменился, аварии"},
                {"alarm", "v2_alarm", "FF3B30", "Тревоги батареи", "ошибки BMS, отключён разряд"},
                {"link", "v2_link", "FFB547", "Связь: плата, SmartESS", "пропала / вернулась"},
                {"health", "v2_health", "B48CFF", "Здоровье батареи", "отчёт раз в месяц"}};
        for (String[] t : T) nc.addView(notifRow(t));
        col.addView(nc, new LinearLayout.LayoutParams(-1, -2));
        col.addView(text("Нажми на строку — звук и вибрация для этого типа.", 12, false));
        LinearLayout night = card();
        night.addView(switchRow("8FA3B5", "Ночью без звука", "23:00–07:00, кроме света и тревог", "night", true));
        LinearLayout.LayoutParams lpn = new LinearLayout.LayoutParams(-1, -2); lpn.topMargin = px(10);
        col.addView(night, lpn);
        col.addView(pushInfo);
        col.addView(text("Telegram-бот присылает то же самое — он запасной. Что слать в Telegram — в боте: «Открыть», «Оповещения».", 12, false));

        // ── обновления: только кнопками ──
        col.addView(head("Обновления"));
        col.addView(text("Сам решаешь, когда ставить — без уведомлений.", 12, false));
        LinearLayout uc = card();
        updPhone = new TextView[2]; updWatch = new TextView[2]; updBoard = new TextView[2];
        updBtn = new Button(this); watchBtn = new Button(this); boardBtn = new Button(this);
        uc.addView(updRow("3ECF7A", "Телефон", updPhone, updBtn, x -> Update.install(this, this::showUpdate)));
        uc.addView(updRow("4AA3FF", "Часы", updWatch, watchBtn, x -> downloadWatch()));
        uc.addView(updRow("FFB547", "Плата", updBoard, boardBtn, x -> updateBoard()));
        col.addView(uc, new LinearLayout.LayoutParams(-1, -2));
        col.addView(text("Часы: APK сохранится в «Загрузки» — поставь через WearLoad.", 12, false));

        col.addView(head("Виджет на экране"));
        col.addView(text("Подложка", 15, true));
        swatches = new LinearLayout(this);
        swatches.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < COLORS.length; i++) {
            final int k = i;
            TextView s = new TextView(this);
            s.setText(NAMES[i]); s.setTextSize(11); s.setGravity(Gravity.CENTER | Gravity.BOTTOM);
            s.setTextColor(Color.luminance(COLORS[i]) > 0.5f ? 0xFF141A22 : Color.WHITE);
            s.setPadding(0, 0, 0, px(6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(56), 1);
            lp.setMargins(px(3), 0, px(3), 0);
            s.setOnClickListener(x -> {
                u.edit().putInt("bg", COLORS[k]).apply();
                if (u.getInt("alpha", 0) == 0) { u.edit().putInt("alpha", 60).apply(); alphaBar.setProgress(60); }
                // светлая подложка — сразу тёмный текст
                setDark(Color.luminance(COLORS[k]) > 0.5f);
                paint(); apply();
            });
            swatches.addView(s, lp);
        }
        col.addView(swatches);

        alphaLabel = text("", 15, false);
        col.addView(alphaLabel);
        alphaBar = new SeekBar(this);
        alphaBar.setMax(100);
        alphaBar.setProgress(u.getInt("alpha", 0));
        alphaBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) { u.edit().putInt("alpha", p).apply(); paint(); apply(); } }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        col.addView(alphaBar);

        col.addView(head("Текст"));
        LinearLayout ink = new LinearLayout(this);
        inkLight = new Button(this); inkLight.setText("Светлый");
        inkDark = new Button(this); inkDark.setText("Тёмный");
        inkLight.setOnClickListener(x -> { setDark(false); paint(); apply(); });
        inkDark.setOnClickListener(x -> { setDark(true); paint(); apply(); });
        ink.addView(inkLight, new LinearLayout.LayoutParams(0, -2, 1));
        ink.addView(inkDark, new LinearLayout.LayoutParams(0, -2, 1));
        col.addView(ink);
        col.addView(text("Тёмный — для светлых обоев", 13, false));

        sizeLabel = text("", 15, false);
        sizeLabel.setPadding(0, px(18), 0, 0);
        col.addView(sizeLabel);
        SeekBar sizeBar = new SeekBar(this);
        sizeBar.setMax(90); // 70%…160%
        sizeBar.setProgress(u.getInt("scale", 100) - 70);
        sizeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) { u.edit().putInt("scale", p + 70).apply(); paint(); } }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { apply(); }
        });
        col.addView(sizeBar);

        Button reset = new Button(this); reset.setText("Как было (прозрачно, светлый текст, 100%)");
        reset.setOnClickListener(x -> { u.edit().clear().apply(); alphaBar.setProgress(0); sizeBar.setProgress(30); paint(); apply(); });
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2); rp.topMargin = px(24);
        col.addView(reset, rp);

        // ── часы ──
        col.addView(head("Часы"));
        TextView wInfo = text("Нажми «Проверить часы»", 13, false);
        col.addView(wInfo);
        Button wBtn = new Button(this); wBtn.setText("Проверить часы"); wBtn.setAllCaps(false);
        wBtn.setOnClickListener(x -> { wInfo.setText("Проверяю…"); new Thread(() -> { String r = Watch.diag(this); runOnUiThread(() -> wInfo.setText(r)); }).start(); });
        col.addView(wBtn, new LinearLayout.LayoutParams(-1, -2));

        // ── проверка: примеры уведомлений ──
        col.addView(head("Проверка"));
        Button t1 = new Button(this); t1.setText("Показать «Свет пропал»"); t1.setAllCaps(false);
        t1.setOnClickListener(x -> {
            java.util.Map<String, String> d = new java.util.HashMap<>();
            d.put("c_soc", "85"); d.put("c_note", "хватит до 02:05 · 16 ч"); d.put("c_right", "свет был 4 ч 20 мин");
            d.put("c_r1", "по графику включение в 18:00 (это пример)");
            Push.show(this, "off", "🔴 Свет пропал · пример", "🔋 85% · хватит ~16 ч\n📅 по графику включение в 18:00", d);
        });
        col.addView(t1, new LinearLayout.LayoutParams(-1, -2));
        Button t2 = new Button(this); t2.setText("Показать «Тревога батареи»"); t2.setAllCaps(false);
        t2.setOnClickListener(x -> {
            java.util.Map<String, String> d = new java.util.HashMap<>();
            d.put("c_soc", "62"); d.put("c_lvl", "bad"); d.put("c_head", "BMS отключила разряд · пример");
            d.put("c_note", "инвертор не берёт энергию из батареи"); d.put("c_cells", "3,12–3,41 В"); d.put("c_diff", "0,29 В");
            d.put("c_temp", "47 °C"); d.put("c_cur", "0 А");
            Push.show(this, "alarm", "‼️ BMS отключила разряд · пример", "это пример", d);
        });
        col.addView(t2, new LinearLayout.LayoutParams(-1, -2));
        Button t3 = new Button(this); t3.setText("Показать «Связь пропала»"); t3.setAllCaps(false);
        t3.setOnClickListener(x -> {
            java.util.Map<String, String> d = new java.util.HashMap<>();
            d.put("c_what", "board"); d.put("c_lvl", "bad"); d.put("c_head", "Плата у батареи не на связи"); d.put("c_dur", "0:15");
            d.put("c_unit", "нет данных"); d.put("c_note", "последние данные в 13:05 (пример)"); d.put("c_cl", "есть"); d.put("c_bd", "нет");
            d.put("c_bt", "н/д"); d.put("c_wn", "данные были в 13:05");
            Push.show(this, "link", "⚠️ Плата у батареи не на связи · пример", "пример", d);
        });
        col.addView(t3, new LinearLayout.LayoutParams(-1, -2));

        // ── что где ──
        col.addView(head("Что где"));
        col.addView(text("Главный экран — батарея, график, история (как в боте)\nВиджет — быстро глянуть свет и заряд\nУведомления — свет, батарея, график, связь\nЧасы — плитка и всплывающий круг\nTelegram — то же самое, запасной канал\nОбновления — только кнопками здесь", 13, false));

        // ── диагностика виджета ──
        col.addView(head("Диагностика"));
        diag = text("", 12, false);
        col.addView(diag);
        Button now = new Button(this); now.setText("Обновить данные сейчас"); now.setAllCaps(false);
        now.setOnClickListener(x -> { diag.setText("обновляю…"); new Thread(() -> { SvetWidget.fetchSafe(this); SvetWidget.renderAll(this); runOnUiThread(() -> { showDiag(); showUpdate(); }); }).start(); });
        col.addView(now, new LinearLayout.LayoutParams(-1, -2));
        Button ok = new Button(this); ok.setText("Готово");
        ok.setOnClickListener(x -> { apply(); finish(); });
        LinearLayout.LayoutParams okp = new LinearLayout.LayoutParams(-1, -2); okp.topMargin = px(18);
        col.addView(ok, okp);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF0F2233);
        sv.addView(col);
        setContentView(sv);
        paint();
        showDiag();
        // открыли приложение — сразу оживляем виджет: ставим фоновое обновление, качаем данные и перерисовываем
        new Thread(() -> { SvetWidget.fetchSafe(this); SvetWidget.renderAll(this); runOnUiThread(() -> { showDiag(); showUpdate(); }); }).start();
        Push.ensure(this); // телефон сообщает боту, куда слать пуши
        Update.p(this).edit().remove("state").putBoolean("busy", false).apply();
        if (getIntent().getBooleanExtra("install", false) && Update.available(this) > 0) Update.install(this, this::showUpdate);
        // первый запуск на Android 13+: сразу спросить про уведомления
        if (Build.VERSION.SDK_INT >= 33 && !notifAllowed() && !Push.p(this).getBoolean("asked", false)) {
            Push.p(this).edit().putBoolean("asked", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
    }

    TextView diag, pushInfo, verLine, linkLine;
    android.widget.ImageView logo;
    TextView[] updPhone, updWatch, updBoard;
    Button allow, updBtn, watchBtn, boardBtn;

    GradientDrawable cardBg() { GradientDrawable g = new GradientDrawable(); g.setColor(0xFF17304A); g.setCornerRadius(px(16)); return g; }
    LinearLayout card() {
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(px(14), px(6), px(10), px(6)); l.setBackground(cardBg()); return l;
    }
    TextView dot(String hex) { TextView d = new TextView(this); d.setText("●"); d.setTextSize(14); d.setTextColor(0xFF000000 | Integer.parseInt(hex, 16)); d.setPadding(0, 0, px(12), 0); return d; }
    LinearLayout titled(String hex, String name, String sub) {
        LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(0, px(8), 0, px(8));
        r.addView(dot(hex));
        LinearLayout t = new LinearLayout(this); t.setOrientation(LinearLayout.VERTICAL);
        TextView n = text(name, 15, true); n.setPadding(0, 0, 0, 0); t.addView(n);
        TextView sb = text(sub, 12, false); sb.setTextColor(0xFF8FA3B5); sb.setPadding(0, 0, 0, 0); t.addView(sb);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        return r;
    }
    android.widget.Switch sw(String key, boolean def) {
        android.widget.Switch s = new android.widget.Switch(this);
        s.setChecked(Push.p(this).getBoolean(key, def));
        s.setOnCheckedChangeListener((v, on) -> Push.p(this).edit().putBoolean(key, on).apply());
        s.setPadding(px(6), 0, px(6), 0);
        return s;
    }
    /** строка типа уведомления: две «галки» — телефон и часы; нажатие на строку — звук этого канала */
    LinearLayout notifRow(String[] t) {
        LinearLayout r = titled(t[2], t[3], t[4]);
        r.addView(sw("p_" + t[0], "link".equals(t[0]) ? Push.p(this).getBoolean("link", false) : true));
        if ("health".equals(t[0])) { TextView no = text("—", 14, false); no.setGravity(Gravity.CENTER); r.addView(no, new LinearLayout.LayoutParams(px(58), -2)); }
        else r.addView(sw("w_" + t[0], true));
        r.setOnClickListener(x -> startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()).putExtra(Settings.EXTRA_CHANNEL_ID, t[1])));
        return r;
    }
    LinearLayout switchRow(String hex, String name, String sub, String key, boolean def) {
        LinearLayout r = titled(hex, name, sub); r.addView(sw(key, def)); return r;
    }
    LinearLayout updRow(String hex, String name, TextView[] out, Button b, View.OnClickListener l) {
        LinearLayout r = titled(hex, name, "");
        LinearLayout t = (LinearLayout) r.getChildAt(1);
        out[0] = (TextView) t.getChildAt(0); out[1] = (TextView) t.getChildAt(1);
        b.setAllCaps(false); b.setOnClickListener(l);
        r.addView(b, new LinearLayout.LayoutParams(-2, -2));
        return r;
    }

    /** «Скачать» для часов: APK часов в «Загрузки» — дальше ставишь через WearLoad */
    void downloadWatch() {
        long n = data().optLong("wapk", 0);
        if (n == 0) { android.widget.Toast.makeText(this, "Не знаю номер последней сборки — нажми «Обновить данные сейчас»", android.widget.Toast.LENGTH_LONG).show(); return; }
        android.app.DownloadManager dm = getSystemService(android.app.DownloadManager.class);
        android.app.DownloadManager.Request rq = new android.app.DownloadManager.Request(android.net.Uri.parse(
                "https://github.com/nikolaysha-lab/LightAlarmHomeAss_bot/releases/download/watch-v" + n + "/svet-watch.apk"))
                .setTitle("Світлячок для часов w1." + n).setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, "svet-watch-w1." + n + ".apk");
        dm.enqueue(rq);
        Push.p(this).edit().putLong("wgot", n).apply();
        android.widget.Toast.makeText(this, "Скачиваю в «Загрузки»: svet-watch-w1." + n + ".apk", android.widget.Toast.LENGTH_LONG).show();
        showUpdate();
    }

    /** «Обновить» для платы: бот передаст плате новую прошивку, она обновится за 1–2 минуты */
    void updateBoard() {
        boardBtn.setEnabled(false); updBoard[1].setText("отправляю…");
        new Thread(() -> {
            String res;
            try {
                java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL("https://" + AppActivity.HOST + "/app/fw").openConnection();
                h.setRequestMethod("POST"); h.setRequestProperty("X-Dev", AppActivity.key(this)); h.setDoOutput(true);
                h.setConnectTimeout(15000); h.setReadTimeout(15000);
                h.getOutputStream().close();
                int code = h.getResponseCode(); h.disconnect();
                res = code == 200 ? "плата обновится за 1–2 минуты" : code == 403 ? "телефон не привязан к боту — открой главный экран и привяжи" : "не получилось (" + code + ")";
            } catch (Exception e) { res = "нет связи: " + e.getMessage(); }
            final String r = res;
            runOnUiThread(() -> { updBoard[1].setText(r); boardBtn.setEnabled(true); });
        }).start();
    }

    org.json.JSONObject data() {
        try { return new org.json.JSONObject(getSharedPreferences("svet", 0).getString("data", "{}")); } catch (Exception e) { return new org.json.JSONObject(); }
    }

    @Override protected void onResume() {
        super.onResume();
        showPush();
        showUpdate();
        // вернулись из «разрешить установку» — продолжаем обновление сами
        if (Update.p(this).getBoolean("resume", false) && getPackageManager().canRequestPackageInstalls()) {
            Update.p(this).edit().putBoolean("resume", false).apply();
            Update.install(this, this::showUpdate);
        }
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra("install", false) && Update.available(this) > 0) Update.install(this, this::showUpdate);
    }

    void showUpdate() {
        if (updPhone == null) return;
        org.json.JSONObject d = data();
        long cur = Update.current(this), last = Update.p(this).getLong("apk", 0), wl = d.optLong("wapk", 0);
        org.json.JSONObject fw = d.optJSONObject("fw"), lk = d.optJSONObject("link");
        String fc = fw == null || fw.isNull("cur") ? null : fw.optString("cur"), fl = fw == null || fw.isNull("last") ? null : fw.optString("last");
        verLine.setText("версия 1." + cur + (wl > 0 ? " · часы w1." + wl : "") + (fc != null ? " · плата №" + fc : ""));
        // связь: три точки, как на плитке часов
        android.text.SpannableStringBuilder L = new android.text.SpannableStringBuilder();
        String[][] pts = {{"облако", "cloud"}, {"плата", "board"}, {"батарея", "bms"}};
        for (String[] q : pts) {
            boolean on = lk != null && lk.optBoolean(q[1], false);
            int st = L.length(); L.append("● ");
            L.setSpan(new android.text.style.ForegroundColorSpan(lk == null ? 0xFF8FA3B5 : on ? 0xFF3ECF7A : 0xFFFF5A5F), st, st + 1, 0);
            L.append(q[0]).append("      ");
        }
        linkLine.setText(L);
        // знак в шапке: дом горит — свет есть; погас — батарея; красный светлячок — мало заряда; серый — нет связи
        boolean anyLink = lk != null && (lk.optBoolean("cloud") || lk.optBoolean("board") || lk.optBoolean("bms"));
        String ls = lk != null && !anyLink ? "nolink" : d.optBoolean("on", true) ? "on" : d.optInt("soc", 100) < 20 ? "low" : "off";
        logo.setImageBitmap(Logo.bitmap(ls, px(52), true));
        SharedPreferences s = Update.p(this);
        String st = s.getString("state", "");
        updPhone[1].setText(last > cur ? "1." + cur + " · есть 1." + last + (st.isEmpty() ? "" : "\n" + st) : "1." + cur + " · последняя");
        updBtn.setText("Обновить"); updBtn.setVisibility(last > cur ? View.VISIBLE : View.GONE);
        updBtn.setEnabled(!s.getBoolean("busy", false));
        long got = Push.p(this).getLong("wgot", 0);
        updWatch[1].setText(wl == 0 ? "нет данных" : got >= wl ? "w1." + wl + " · скачана в «Загрузки»" : "последняя w1." + wl);
        watchBtn.setText("Скачать"); watchBtn.setVisibility(wl > 0 ? View.VISIBLE : View.GONE);
        boolean can = fc != null && fl != null && !fc.equals(fl) && (fw == null || !fw.optBoolean("req"));
        if (!"отправляю…".contentEquals(updBoard[1].getText()) && !String.valueOf(updBoard[1].getText()).startsWith("плата обновится"))
            updBoard[1].setText(fc == null ? "нет данных от платы" : fw != null && fw.optBoolean("req") ? "№" + fc + " · обновляется…" : can ? "№" + fc + " · есть №" + fl : "прошивка №" + fc + " · последняя");
        boardBtn.setText("Обновить"); boardBtn.setVisibility(can ? View.VISIBLE : View.GONE);
    }
    @Override public void onRequestPermissionsResult(int r, String[] p, int[] g) { showPush(); }

    boolean notifAllowed() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    void openAppNotifSettings() {
        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }

    void showPush() {
        if (pushInfo == null) return;
        SharedPreferences s = Push.p(this);
        boolean ok = notifAllowed();
        long reg = s.getLong("reg", 0), last = s.getLong("last", 0);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMM HH:mm", new java.util.Locale("ru"));
        String err = s.getString("err", "");
        pushInfo.setText("Уведомления: " + (ok ? "разрешены" : "выключены — нажми кнопку ниже")
                + "\nТелефон в боте: " + (reg == 0 ? "ещё не зарегистрирован" : "да, с " + f.format(new java.util.Date(reg)))
                + "\nПоследний пуш: " + (last == 0 ? "ещё не было" : f.format(new java.util.Date(last)))
                + (Push.quiet(this) ? "\nТихо до утра: включено (до 07:00)" : "")
                + (err.isEmpty() ? "" : "\nОшибка: " + err));
        allow.setVisibility(ok ? View.GONE : View.VISIBLE);
        if (!ok && Build.VERSION.SDK_INT >= 33 && Push.p(this).getBoolean("asked", false)
                && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
            allow.setOnClickListener(x -> openAppNotifSettings()); // система больше не спрашивает — только через настройки
    }

    void showDiag() {
        SharedPreferences d = getSharedPreferences("svet", 0);
        long got = d.getLong("got", 0), tr = d.getLong("try", 0);
        String err = d.getString("err", "");
        android.app.job.JobScheduler js = getSystemService(android.app.job.JobScheduler.class);
        boolean job = js != null && js.getPendingJob(1) != null;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMM HH:mm", new java.util.Locale("ru"));
        diag.setText("Последнее обновление: " + (got == 0 ? "ещё не было" : f.format(new java.util.Date(got)))
                + "\nПоследняя попытка: " + (tr == 0 ? "ещё не было" : f.format(new java.util.Date(tr)) + (err.isEmpty() ? " — успешно" : " — ошибка: " + err))
                + "\nФоновое обновление раз в 15 мин: " + (job ? "включено" : "не запланировано")
                + "\nВиджетов на экране: " + d.getInt("widgets", -1) + ", перерисован: " + (d.getLong("drawn", 0) == 0 ? "ещё нет" : f.format(new java.util.Date(d.getLong("drawn", 0))))
                + (d.getString("renderErr", "").isEmpty() ? "" : "\nОшибка рисования: " + d.getString("renderErr", ""))
                + (d.getString("jobErr", "").isEmpty() ? "" : "\nОшибка фоновой задачи: " + d.getString("jobErr", ""))
                + (d.getString("crash", "").isEmpty() ? "" : "\n\nПоследний сбой: " + d.getString("crash", "")));
    }

    TextView alphaLabel, sizeLabel;
    SeekBar alphaBar;

    int px(int v) { return Math.round(v * dp); }

    TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(bold ? Color.WHITE : 0xCCFFFFFF);
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setPadding(0, px(4), 0, px(4));
        return t;
    }

    TextView head(String s) { TextView t = text(s, 17, true); t.setPadding(0, px(22), 0, px(8)); return t; }

    void setDark(boolean d) { u.edit().putBoolean("dark", d).apply(); }

    /** Обновить вид самого экрана настроек: выбранная подложка, кнопки текста, подписи */
    void paint() {
        int sel = u.getInt("bg", COLORS[0]), a = u.getInt("alpha", 0);
        for (int i = 0; i < swatches.getChildCount(); i++) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(COLORS[i]); g.setCornerRadius(px(12));
            if (COLORS[i] == sel && a > 0) g.setStroke(px(3), 0xFF3ECF7A); else g.setStroke(px(1), 0x33FFFFFF);
            swatches.getChildAt(i).setBackground(g);
        }
        alphaLabel.setText(a == 0 ? "Подложка: нет (полностью прозрачно)" : "Непрозрачность подложки: " + a + "%");
        alphaLabel.setPadding(0, px(14), 0, 0);
        boolean d = u.getBoolean("dark", false);
        inkLight.setAlpha(d ? 0.5f : 1f); inkDark.setAlpha(d ? 1f : 0.5f);
        sizeLabel.setText("Размер текста: " + u.getInt("scale", 100) + "%");
    }

    void apply() { SvetWidget.renderAll(this); }

    void done() {
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return;
        setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId));
    }
}
