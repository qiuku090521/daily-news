package com.qiku.brief;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.webkit.ValueCallback;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 单页阅读器：
 *  - 联网时拉取最新页面，并把渲染好的 HTML 存到应用私有目录
 *  - 断网时自动用上次存档，顶部标注存档日期
 *  - 任何链接都留在本 WebView 内，不启动外部浏览器
 */
public class MainActivity extends Activity {

    private static final String HOME = "https://qiuku090521.github.io/daily-news/";
    private static final String HOST = "https://qiuku090521.github.io";
    private static final String CACHE_TIME = "last.time";
    private static final long STALE_MS = 15L * 60L * 1000L;

    private WebView web;
    private long lastLoad = 0L;
    private boolean showingCache = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#F7F7F8"));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setLongClickable(false);
        web.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                return true;
            }
        });

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request.getUrl() == null ? "" : request.getUrl().toString();
                if (u.startsWith("qiku://radio")) {
                    startActivity(new Intent(MainActivity.this, RadioActivity.class));
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                lastLoad = System.currentTimeMillis();
                if (!showingCache && url != null && url.startsWith(HOST)) {
                    final WebView target = view;
                    final String pageUrl = url;
                    if (!url.contains("weather")) {
                        injectRadioEntry(view);
                        view.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                saveSnapshot(target, pageUrl);
                            }
                        }, 500L);
                    } else {
                        saveSnapshot(view, url);
                    }
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    showSnapshot(request.getUrl() == null ? HOME : request.getUrl().toString(), "网络没连上");
                }
            }
        });

        setContentView(web);
        if (online()) {
            web.loadUrl(freshUrl());
        } else {
            showSnapshot(HOME, "当前没有网络");
        }
    }

    /** 在天气那一行下面插一条同样式的广播入口，点它进广播页。 */
    private void injectRadioEntry(WebView view) {
        String js = "(function(){"
                + "if(document.querySelector('a[href^=\"qiku://\"]'))return;"
                + "var a=document.createElement('a');"
                + "a.href='qiku://radio';"
                + "a.style.cssText='display:flex;align-items:center;justify-content:space-between;gap:10px;"
                + "background:linear-gradient(135deg,rgba(255,150,80,.16),rgba(255,150,80,.05));"
                + "border-radius:14px;padding:13px 15px;margin:8px 0 4px;text-decoration:none;color:inherit;';"
                + "a.innerHTML='<span style=\"font-size:14.5px;line-height:1.45\">广播 · 央广 7 个台直播</span>"
                + "<span style=\"font-size:12px;opacity:.5;white-space:nowrap\">收听  ›</span>';"
                + "var w=document.querySelector('.wxentry');"
                + "if(w&&w.parentNode){w.parentNode.insertBefore(a,w.nextSibling);}"
                + "else{var m=document.querySelector('main')||document.body;m.insertBefore(a,m.firstChild);}"
                + "})();";
        view.evaluateJavascript(js, null);
    }

    /** 每个页面各自一个存档名，天气页和简报页互不覆盖。 */
    private String keyOf(String url) {
        if (url == null || url.isEmpty()) return "home";
        int q = url.indexOf('?');
        if (q > 0) url = url.substring(0, q);
        int f = url.indexOf('#');
        if (f > 0) url = url.substring(0, f);
        return "p" + Integer.toHexString(url.hashCode());
    }

    /** 每次带一个时间戳，绕开网页与 WebView 的缓存，保证拿到最新一期。 */
    private String freshUrl() {
        return HOME + "?t=" + System.currentTimeMillis();
    }

    private boolean online() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    /** 页面加载完成后，把当前 DOM 存一份，供断网时使用。 */
    private void saveSnapshot(final WebView view, final String url) {
        view.evaluateJavascript("document.documentElement.outerHTML", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                try {
                    String html = new JSONTokener(value).nextValue().toString();
                    if (html == null || html.length() < 200) return;
                    String key = keyOf(url);
                    writeFile(key + ".html", html);
                    writeFile(key + ".time", String.valueOf(System.currentTimeMillis()));
                } catch (Exception ignored) {
                }
            }
        });
    }

    /** 断网：读取该页面上次的存档，并在顶部插入一条提示。 */
    private void showSnapshot(String url, String reason) {
        String key = keyOf(url);
        String html = readFile(key + ".html");
        String stamp = readableTime(readFile(key + ".time"));
        if (html == null || html.isEmpty()) {
            String homeKey = keyOf(HOME);
            if (!homeKey.equals(key)) {
                key = homeKey;
                html = readFile(key + ".html");
                stamp = readableTime(readFile(key + ".time"));
            }
        }
        if (html == null || html.isEmpty()) {
            web.loadDataWithBaseURL(HOME,
                    "<html><body style='font-family:sans-serif;padding:40px;color:#888'>"
                            + "<h3>暂时没有内容</h3><p>" + reason + "，也没有可用的历史存档。</p>"
                            + "<p>连上网后重新打开就会更新。</p></body></html>",
                    "text/html", "utf-8", null);
            return;
        }

        showingCache = true;
        String banner = "<div style=\"margin:0;padding:10px 16px;background:#FFE9C7;color:#7A5100;"
                + "font:13px/1.5 -apple-system,sans-serif;\">离线模式 · 显示 " + stamp + " 的存档，联网后会自动更新</div>";

        String injected = html.replaceFirst("(?i)<body[^>]*>", "$0" + banner);
        String base = key.equals(keyOf(HOME)) ? HOME : url;
        web.loadDataWithBaseURL(base, injected, "text/html", "utf-8", null);
        Toast.makeText(this, "已切换到离线存档", Toast.LENGTH_SHORT).show();
    }

    private String readableTime(String ms) {
        try {
            long t = Long.parseLong(ms);
            return new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(new Date(t));
        } catch (Exception e) {
            return "上次";
        }
    }

    private void writeFile(String name, String content) {
        try {
            FileOutputStream fos = openFileOutput(name, Context.MODE_PRIVATE);
            fos.write(content.getBytes("UTF-8"));
            fos.close();
        } catch (Exception ignored) {
        }
    }

    private String readFile(String name) {
        File f = new File(getFilesDir(), name);
        if (!f.exists()) return null;
        try {
            InputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web == null) return;
        if (showingCache && online()) {
            showingCache = false;
            web.loadUrl(freshUrl());
            return;
        }
        if (!showingCache && System.currentTimeMillis() - lastLoad > STALE_MS && online()) {
            web.loadUrl(freshUrl());
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (web != null && web.canGoBack()) {
                web.goBack();
            } else {
                moveTaskToBack(true);
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
