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
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                lastLoad = System.currentTimeMillis();
                if (!showingCache && url != null && url.startsWith(HOST)) {
                    saveSnapshot(view, url);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    showSnapshot(request.getUrl() == null ? HOME : request.getUrl().toString(), "网络没连上");
                }
            }
        });

        FrameLayout holder = new FrameLayout(this);
        holder.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.addView(buildRadioEntry());
        setContentView(holder);
        if (online()) {
            web.loadUrl(freshUrl());
        } else {
            showSnapshot(HOME, "当前没有网络");
        }
    }

    /** 右下角一个小圆钮，点开进广播页。不用的时候它不挡字。 */
    private View buildRadioEntry() {
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;

        TextView b = new TextView(this);
        b.setText("FM");
        b.setTextSize(12.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.parseColor("#0A84FF"));
        b.setGravity(Gravity.CENTER);

        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(dark ? Color.parseColor("#EE2C2C2E") : Color.parseColor("#F2FFFFFF"));
        g.setStroke(dp(1), dark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#1A0A84FF"));
        b.setBackground(g);
        b.setElevation(dp(4));
        b.setAlpha(0.94f);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(44), dp(44));
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.setMargins(0, 0, dp(14), dp(26));
        b.setLayoutParams(lp);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, RadioActivity.class));
            }
        });
        return b;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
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
