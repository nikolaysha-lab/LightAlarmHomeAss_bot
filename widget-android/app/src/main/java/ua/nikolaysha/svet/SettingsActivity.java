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

/** Настройки вида виджета «Свет дома»: подложка (цвет и прозрачность), цвет текста, размер текста. Меняется сразу. */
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

        col.addView(text("Настройки виджета", 22, true));
        col.addView(text("Меняется сразу — можно выйти на рабочий стол и посмотреть", 14, false));

        // плашка «Доступна новая версия · Установить» — видна, только когда есть что ставить
        updBox = new LinearLayout(this);
        updBox.setOrientation(LinearLayout.VERTICAL);
        updBox.setPadding(px(14), px(12), px(14), px(12));
        GradientDrawable ub = new GradientDrawable(); ub.setColor(0xFF1D3B56); ub.setCornerRadius(px(14));
        updBox.setBackground(ub);
        updText = text("", 15, true);
        updBox.addView(updText);
        updBtn = new Button(this); updBtn.setText("Установить"); updBtn.setAllCaps(false);
        updBtn.setOnClickListener(x -> Update.install(this, this::showUpdate));
        updBox.addView(updBtn, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(-1, -2); up.topMargin = px(14);
        col.addView(updBox, up);

        col.addView(head("Подложка"));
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
        Button ok = new Button(this); ok.setText("Готово");
        ok.setOnClickListener(x -> { apply(); finish(); });
        col.addView(ok, new LinearLayout.LayoutParams(-1, -2));

        // проверка обновлений: видно, когда последний раз получилось и почему нет
        col.addView(head("Обновление"));
        diag = text("", 13, false);
        col.addView(diag);
        Button now = new Button(this); now.setText("Обновить сейчас");
        now.setOnClickListener(x -> { diag.setText("обновляю…"); new Thread(() -> { SvetWidget.fetchSafe(this); SvetWidget.renderAll(this); runOnUiThread(this::showDiag); }).start(); });
        col.addView(now, new LinearLayout.LayoutParams(-1, -2));

        // уведомления: разрешение, звук по типам, проверка; Telegram выключается в боте
        col.addView(head("Уведомления"));
        pushInfo = text("", 13, false);
        col.addView(pushInfo);
        allow = new Button(this); allow.setText("Разрешить уведомления");
        allow.setOnClickListener(x -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
            else openAppNotifSettings();
        });
        col.addView(allow, new LinearLayout.LayoutParams(-1, -2));
        col.addView(text("Звук и вибрация — отдельно для каждого типа:", 13, false));
        Push.channels(this);
        for (String[] ch : Push.CHANNELS) {
            Button cb = new Button(this); cb.setText(ch[1] + " — звук"); cb.setAllCaps(false);
            cb.setOnClickListener(x -> startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()).putExtra(Settings.EXTRA_CHANNEL_ID, ch[0])));
            col.addView(cb, new LinearLayout.LayoutParams(-1, -2));
        }
        Button test = new Button(this); test.setText("Проверить: показать пример"); test.setAllCaps(false);
        test.setOnClickListener(x -> {
            java.util.Map<String, String> d = new java.util.HashMap<>();
            d.put("c_soc", "85"); d.put("c_note", "хватит до 02:05 · 16 ч"); d.put("c_right", "свет был 4 ч 20 мин");
            d.put("c_r1", "по графику включение в 18:00 (это пример)");
            Push.show(this, "off", "🔴 Свет пропал · пример", "🔋 85% · хватит ~16 ч\n📅 по графику включение в 18:00", d);
        });
        col.addView(test, new LinearLayout.LayoutParams(-1, -2));
        col.addView(text("Чтобы о свете и графике не приходило дважды: в боте «Открыть» → «Оповещения» выключи «Свет пропал / появился» и «График ДТЭК». Бот останется запасным каналом.", 13, false));

        // режим «Лифт» — для телефона ребёнка (уведомления повторяют простые часы, например Redmi Watch)
        col.addView(head("Режим «Лифт»"));
        col.addView(text("Для телефона ребёнка: приходят только короткие предупреждения — за 10 минут до отключения по графику, «света нет — иди пешком» и «свет есть». Батарея и графики не приходят. Чтобы показывались на часах, включи уведомления «Светлячка» в Mi Fitness.", 13, false));
        android.widget.Switch lift = new android.widget.Switch(this);
        lift.setText("Режим «Лифт» на этом телефоне");
        lift.setChecked(Push.lift(this));
        lift.setOnCheckedChangeListener((v, on) -> Push.p(this).edit().putBoolean("lift", on).apply());
        col.addView(lift, new LinearLayout.LayoutParams(-1, -2));
        Button lt = new Button(this); lt.setText("Проверить: «Через 10 мин отключат»"); lt.setAllCaps(false);
        lt.setOnClickListener(x -> Push.showLift(this, "soon"));
        col.addView(lt, new LinearLayout.LayoutParams(-1, -2));

        // часы: что подключено и видно ли там «Светлячок»
        col.addView(head("Часы"));
        TextView wInfo = text("Нажми «Проверить часы»", 13, false);
        col.addView(wInfo);
        Button wBtn = new Button(this); wBtn.setText("Проверить часы"); wBtn.setAllCaps(false);
        wBtn.setOnClickListener(x -> { wInfo.setText("Проверяю…"); new Thread(() -> { String r = Watch.diag(this); runOnUiThread(() -> wInfo.setText(r)); }).start(); });
        col.addView(wBtn, new LinearLayout.LayoutParams(-1, -2));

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

    TextView diag, pushInfo, updText;
    Button allow, updBtn;
    LinearLayout updBox;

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
        if (updBox == null) return;
        long a = Update.available(this);
        SharedPreferences s = Update.p(this);
        updBox.setVisibility(a > 0 ? View.VISIBLE : View.GONE);
        if (a == 0) return;
        String st = s.getString("state", "");
        updText.setText("📲 Доступна новая версия 1." + a + "  (у тебя 1." + Update.current(this) + ")" + (st.isEmpty() ? "" : "\n" + st));
        updBtn.setEnabled(!s.getBoolean("busy", false));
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
