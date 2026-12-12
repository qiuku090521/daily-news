package com.qiku.brief;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 广播页：央广几个台的直播流 + 定时关闭。
 * 播放本身在 RadioService 里，锁屏或退出本页都不影响。
 */
public class RadioActivity extends Activity {

    private static final String[][] STATIONS = {
            {"中国之声", "新闻 · 评论 · 全天候", "https://ngcdn001.cnr.cn/live/zgzs/index.m3u8"},
            {"经济之声", "财经 · 商业 · 市场", "https://ngcdn001.cnr.cn/live/jjzs/index.m3u8"},
            {"音乐之声", "流行音乐 · 榜单", "https://ngcdn001.cnr.cn/live/yyzs/index.m3u8"},
            {"文艺之声", "故事 · 文学 · 曲艺", "https://ngcdn001.cnr.cn/live/wyzs/index.m3u8"},
            {"中华之声", "对台广播 · 综合", "https://ngcdn001.cnr.cn/live/zhzs/index.m3u8"},
            {"神州之声", "方言 · 文艺 · 综合", "https://ngcdn001.cnr.cn/live/szzs/index.m3u8"},
            {"中国乡村之声", "三农 · 乡土", "https://ngcdn001.cnr.cn/live/xczs/index.m3u8"},
    };

    private static final int[] TIMERS = {0, 15, 30, 60, 90};

    private boolean dark;
    private int cBg, cCard, cText, cSub, cAccent, cChipBg;

    private RadioService service;
    private boolean bound = false;

    private TextView nowLabel;
    private TextView nowName;
    private TextView nowStatus;
    private TextView playBtn;
    private final List<TextView> rows = new ArrayList<>();
    private final List<TextView> chips = new ArrayList<>();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshLoop = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 1000L);
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((RadioService.LocalBinder) binder).get();
            bound = true;
            service.setListener(new RadioService.Listener() {
                @Override
                public void onRadioState(int state, String station, String error) {
                    refresh();
                }
            });
            refresh();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            bound = false;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            cBg = Color.parseColor("#111214");
            cCard = Color.parseColor("#1C1C1E");
            cText = Color.parseColor("#E6E8EB");
            cSub = Color.parseColor("#8E8E93");
            cAccent = Color.parseColor("#0A84FF");
            cChipBg = Color.parseColor("#2C2C2E");
        } else {
            cBg = Color.parseColor("#F5F5F7");
            cCard = Color.WHITE;
            cText = Color.parseColor("#1C1C1E");
            cSub = Color.parseColor("#8E8E93");
            cAccent = Color.parseColor("#0A84FF");
            cChipBg = Color.parseColor("#ECECEE");
        }

        Window w = getWindow();
        w.setStatusBarColor(cBg);
        w.setNavigationBarColor(cBg);
        View dv = w.getDecorView();
        int f = dv.getSystemUiVisibility();
        if (dark) {
            f &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            f &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (android.os.Build.VERSION.SDK_INT >= 26) f |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        dv.setSystemUiVisibility(f);

        setContentView(buildUi());
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cBg);

        root.addView(buildHeader());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        body.setPadding(p, dp(4), p, dp(28));

        body.addView(buildNowCard());
        body.addView(sectionTitle("频道"));
        for (int i = 0; i < STATIONS.length; i++) {
            body.addView(buildStationRow(i));
        }
        body.addView(sectionTitle("定时关闭"));
        body.addView(buildTimerCard());
        body.addView(footNote());

        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private View buildHeader() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(10), dp(16), dp(10));

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(30);
        back.setTextColor(cText);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(4), 0, dp(10), dp(4));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(back);

        TextView title = new TextView(this);
        title.setText("广播");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(cText);
        bar.addView(title);
        return bar;
    }

    private View sectionTitle(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(12);
        v.setTextColor(cSub);
        v.setLetterSpacing(0.08f);
        v.setPadding(dp(4), dp(18), dp(4), dp(8));
        return v;
    }

    private View buildNowCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(round(cCard, 16));
        card.setPadding(dp(16), dp(14), dp(14), dp(14));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        nowLabel = new TextView(this);
        nowLabel.setText("还没开始");
        nowLabel.setTextSize(11);
        nowLabel.setTextColor(cSub);
        left.addView(nowLabel);

        nowName = new TextView(this);
        nowName.setText("选一个台");
        nowName.setTextSize(20);
        nowName.setTypeface(Typeface.DEFAULT_BOLD);
        nowName.setTextColor(cText);
        nowName.setPadding(0, dp(3), 0, dp(2));
        left.addView(nowName);

        nowStatus = new TextView(this);
        nowStatus.setText("点下面的频道开始收听");
        nowStatus.setTextSize(12);
        nowStatus.setTextColor(cSub);
        left.addView(nowStatus);

        card.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        playBtn = new TextView(this);
        playBtn.setText("▶");
        playBtn.setTextSize(19);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setTextColor(Color.WHITE);
        playBtn.setBackground(round(cAccent, 26));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(52), dp(52));
        blp.leftMargin = dp(8);
        card.addView(playBtn, blp);

        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggle();
            }
        });
        return card;
    }

    private View buildStationRow(final int index) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(round(cCard, 14));
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView name = new TextView(this);
        name.setText(STATIONS[index][0]);
        name.setTextSize(16);
        name.setTextColor(cText);
        col.addView(name);

        TextView desc = new TextView(this);
        desc.setText(STATIONS[index][1]);
        desc.setTextSize(11.5f);
        desc.setTextColor(cSub);
        desc.setPadding(0, dp(2), 0, 0);
        col.addView(desc);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView mark = new TextView(this);
        mark.setText("播放");
        mark.setTextSize(12.5f);
        mark.setTextColor(cAccent);
        mark.setGravity(Gravity.CENTER);
        mark.setPadding(dp(10), dp(6), dp(10), dp(6));
        mark.setBackground(round(dark ? Color.parseColor("#0A2A4A") : Color.parseColor("#E8F1FF"), 14));
        rows.add(mark);
        row.addView(mark);

        View.OnClickListener click = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (service == null) return;
                String cur = service.getCurrentName();
                boolean same = STATIONS[index][0].equals(cur);
                if (same && service.getState() == RadioService.S_PLAYING) {
                    service.stopAll();
                } else {
                    beginPlay(STATIONS[index][0], STATIONS[index][2]);
                }
            }
        };
        row.setOnClickListener(click);
        mark.setOnClickListener(click);
        return row;
    }

    private View buildTimerCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(cCard, 14));
        card.setPadding(dp(14), dp(14), dp(14), dp(14));

        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);

        for (int i = 0; i < TIMERS.length; i++) {
            final int minutes = TIMERS[i];
            TextView chip = new TextView(this);
            chip.setText(minutes == 0 ? "关" : minutes + " 分");
            chip.setTextSize(13);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(6), dp(8), dp(6), dp(8));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) clp.leftMargin = dp(6);
            chip.setLayoutParams(clp);
            chips.add(chip);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (service == null) return;
                    service.setTimer(minutes);
                }
            });
            line.addView(chip);
        }
        card.addView(line);

        TextView tip = new TextView(this);
        tip.setText("到时间自动停，不用管它。锁屏也能继续播。");
        tip.setTextSize(11.5f);
        tip.setTextColor(cSub);
        tip.setPadding(0, dp(10), 0, 0);
        card.addView(tip);
        return card;
    }

    private View footNote() {
        TextView v = new TextView(this);
        v.setText("音频来自央广官方直播流，只花流量、不花钱。");
        v.setTextSize(11);
        v.setTextColor(cSub);
        v.setPadding(dp(6), dp(16), dp(6), 0);
        return v;
    }

    private void toggle() {
        if (service == null) return;
        if (service.getState() == RadioService.S_PLAYING) {
            service.stopAll();
            return;
        }
        String cur = service.getCurrentName();
        for (int i = 0; i < STATIONS.length; i++) {
            if (STATIONS[i][0].equals(cur)) {
                beginPlay(cur, STATIONS[i][2]);
                return;
            }
        }
        beginPlay(STATIONS[0][0], STATIONS[0][2]);
    }

    /** 先让服务以 startService 方式活着，这样锁屏解绑 Activity 后它不会被顺手销毁。 */
    private void beginPlay(String stationName, String stationUrl) {
        try {
            startService(new Intent(this, RadioService.class));
        } catch (Exception ignored) {
        }
        if (service != null) service.play(stationName, stationUrl);
    }

    private void refresh() {
        int st = service == null ? RadioService.S_IDLE : service.getState();
        String cur = service == null ? "" : service.getCurrentName();

        if (cur.isEmpty()) {
            nowLabel.setText("还没开始");
            nowName.setText("选一个台");
            nowStatus.setText("点下面的频道开始收听");
            playBtn.setText("▶");
        } else {
            nowLabel.setText(st == RadioService.S_PLAYING ? "正在播放" : "已选中");
            nowName.setText(cur);
            if (st == RadioService.S_LOADING) {
                nowStatus.setText("正在连接…");
                playBtn.setText("■");
            } else if (st == RadioService.S_ERROR) {
                nowStatus.setText("连不上，检查网络或换个台");
                playBtn.setText("▶");
            } else if (st == RadioService.S_PLAYING) {
                long remain = service == null ? 0L : service.getRemainMs();
                if (remain > 0L) {
                    long s = remain / 1000L;
                    String t = s >= 60 ? (s / 60 + 1) + " 分钟后关闭" : (s + 1) + " 秒后关闭";
                    nowStatus.setText("直播中 · " + t);
                } else {
                    nowStatus.setText("直播中 · 没有定时");
                }
                playBtn.setText("■");
            } else {
                nowStatus.setText("已停止");
                playBtn.setText("▶");
            }
        }

        for (int i = 0; i < rows.size(); i++) {
            TextView mark = rows.get(i);
            boolean playing = STATIONS[i][0].equals(cur) && st != RadioService.S_IDLE;
            mark.setText(playing ? "播放中" : "播放");
            mark.setTextColor(playing ? Color.WHITE : cAccent);
            mark.setBackground(round(playing ? cAccent : (dark ? Color.parseColor("#0A2A4A") : Color.parseColor("#E8F1FF")), 14));
        }

        long timerLeft = service == null ? 0L : service.getRemainMs();
        int active = 0;
        if (timerLeft > 0L) {
            for (int i = 1; i < TIMERS.length; i++) {
                if (timerLeft <= TIMERS[i] * 60_000L) {
                    active = i;
                    break;
                }
            }
            if (active == 0) active = TIMERS.length - 1;
        }
        for (int i = 0; i < chips.size(); i++) {
            TextView chip = chips.get(i);
            boolean on = (i == active);
            chip.setTextColor(on ? Color.WHITE : cText);
            chip.setBackground(round(on ? cAccent : cChipBg, 14));
            if (on && i == 0) {
                chip.setTextColor(cText);
                chip.setBackground(round(cChipBg, 14));
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindService(new Intent(this, RadioService.class), conn, Context.BIND_AUTO_CREATE);
        handler.post(refreshLoop);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(refreshLoop);
        if (bound) {
            try {
                if (service != null) service.setListener(null);
                unbindService(conn);
            } catch (Exception ignored) {
            }
            bound = false;
            service = null;
        }
        super.onStop();
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}