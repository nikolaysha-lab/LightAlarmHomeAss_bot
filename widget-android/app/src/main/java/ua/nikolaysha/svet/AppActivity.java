package ua.nikolaysha.svet;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.security.SecureRandom;

/** Главный экран «Светлячка»: те же экраны, что мини-приложение в Telegram, но сразу, без Telegram.
 *  Страница живёт в воркере — правки появляются без обновления приложения. */
public class AppActivity extends Activity {
    static final String HOST = "power-watch.nikolaysha.workers.dev";
    WebView web;
    long pausedAt;

    /** Ключ этого телефона: создаётся один раз, привязывается к человеку через бота (/start dev_…) */
    static String key(android.content.Context c) {
        SharedPreferences p = c.getSharedPreferences("app", 0);
        String k = p.getString("dev", null);
        if (k == null) {
            byte[] b = new byte[24];
            new SecureRandom().nextBytes(b);
            k = Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP); // 32 знака
            p.edit().putString("dev", k).apply();
        }
        return k;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF0F2233);
        getWindow().setNavigationBarColor(0xFF0F2233);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0F2233); // как фон страницы — без белой вспышки при открытии
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "Svet");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false; // свои страницы — внутри
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {} // t.me и прочее — снаружи
                return true;
            }
        });
        setContentView(web);
        web.loadUrl(url(getIntent()));

        // как в настройках: зарегистрировать телефон для пушей и спросить про уведомления
        Push.ensure(this);
        Watch.refresh(this); // заранее узнать, стоит ли «Светлячок» на часах — чтобы не было дублей
        NotificationManager nm = getSystemService(NotificationManager.class);
        boolean allowed = nm != null && nm.areNotificationsEnabled();
        if (Build.VERSION.SDK_INT >= 33 && !allowed && !Push.p(this).getBoolean("asked", false)) {
            Push.p(this).edit().putBoolean("asked", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
        new Thread(() -> { SvetWidget.fetchSafe(this); SvetWidget.renderAll(this); }).start();
    }

    String url(Intent i) {
        String go = i == null ? null : i.getStringExtra("go");
        return "https://" + HOST + "/app?dev=" + key(this) + ("dtek".equals(go) ? "&go=dtek" : "");
    }

    @Override protected void onNewIntent(Intent i) { // нажали на виджет или кнопку в уведомлении, когда экран уже открыт
        super.onNewIntent(i);
        setIntent(i);
        web.loadUrl(url(i));
    }

    @Override protected void onPause() { super.onPause(); pausedAt = System.currentTimeMillis(); }

    @Override protected void onResume() {
        super.onResume();
        if (pausedAt > 0 && System.currentTimeMillis() - pausedAt > 60_000) web.reload(); // вернулись спустя время — свежие данные
    }

    @Override public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    /** Кнопка внизу страницы «Виджет, уведомления, обновления» открывает настройки приложения */
    class Bridge {
        @JavascriptInterface public void openSettings() {
            runOnUiThread(() -> startActivity(new Intent(AppActivity.this, SettingsActivity.class)));
        }
    }
}
