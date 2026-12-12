package com.qiku.brief;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 后台广播播放服务。
 * 前台服务常驻，锁屏、切后台都不会被系统回收。
 * 定时关闭到点后自动停止并退出前台状态。
 */
public class RadioService extends Service {

    public static final int S_IDLE = 0;
    public static final int S_LOADING = 1;
    public static final int S_PLAYING = 2;
    public static final int S_ERROR = 3;

    public static final String ACTION_STOP = "com.qiku.brief.RADIO_STOP";
    private static final String CHANNEL = "radio";
    private static final int NOTIF_ID = 71;

    public interface Listener {
        void onRadioState(int state, String name, String error);
    }

    private final IBinder binder = new LocalBinder();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private MediaPlayer player;
    private String name = "";
    private String url = "";
    private int state = S_IDLE;
    private String error = "";
    private Listener listener;

    /** 定时关闭：0 表示没开 */
    private long timerEnd = 0L;

    public class LocalBinder extends Binder {
        public RadioService get() {
            return RadioService.this;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        handler.post(ticker);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopAll();
        }
        return START_STICKY;
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (timerEnd > 0L && System.currentTimeMillis() >= timerEnd) {
                timerEnd = 0L;
                stopAll();
                notifyState();
            } else if (timerEnd > 0L && state == S_PLAYING) {
                updateNotification();
                if (listener != null) notifyState();
            }
            handler.postDelayed(this, 1000L);
        }
    };

    public void setListener(Listener l) {
        listener = l;
        if (l != null) notifyState();
    }

    private void notifyState() {
        if (listener != null) listener.onRadioState(state, name, error);
    }

    public int getState() {
        return state;
    }

    public String getCurrentName() {
        return name;
    }

    public long getTimerEnd() {
        return timerEnd;
    }

    public long getRemainMs() {
        if (timerEnd <= 0L) return 0L;
        long r = timerEnd - System.currentTimeMillis();
        return r > 0L ? r : 0L;
    }

    public void setTimer(int minutes) {
        if (minutes <= 0) {
            timerEnd = 0L;
        } else {
            timerEnd = System.currentTimeMillis() + minutes * 60_000L;
        }
        updateNotification();
        notifyState();
    }

    /** 开始播放一个台。会先释放旧播放器。 */
    public void play(String stationName, String stationUrl) {
        releasePlayer();
        name = stationName;
        url = stationUrl;
        error = "";
        state = S_LOADING;
        notifyState();
        updateNotification();
        startForegroundSafe();

        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setDataSource(stationUrl);
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    try {
                        mp.start();
                        state = S_PLAYING;
                        notifyState();
                        updateNotification();
                    } catch (Exception e) {
                        fail("播放启动失败");
                    }
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    fail("直播流连不上，检查一下网络");
                    return true;
                }
            });
            player.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                @Override
                public boolean onInfo(MediaPlayer mp, int what, int extra) {
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START && state == S_PLAYING) {
                        state = S_LOADING;
                        notifyState();
                    } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                        state = S_PLAYING;
                        notifyState();
                    }
                    return false;
                }
            });
            player.prepareAsync();
        } catch (Exception e) {
            fail("播放器初始化失败");
        }
    }

    private void fail(String msg) {
        error = msg;
        state = S_ERROR;
        releasePlayer();
        notifyState();
        updateNotification();
    }

    /** 停止播放并取消定时，退出前台服务。 */
    public void stopAll() {
        releasePlayer();
        timerEnd = 0L;
        state = S_IDLE;
        notifyState();
        stopForegroundSafe();
        updateNotification();
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.reset();
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
        if (state == S_PLAYING || state == S_LOADING) state = S_IDLE;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "广播", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void startForegroundSafe() {
        try {
            startForeground(NOTIF_ID, buildNotification());
        } catch (Exception ignored) {
        }
    }

    private void stopForegroundSafe() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(Service.STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Exception ignored) {
        }
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) {
        }
    }

    private Notification buildNotification() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }

        String title = name.isEmpty() ? "广播" : name;
        String text;
        if (state == S_PLAYING) {
            text = "正在播放";
            long remain = getRemainMs();
            if (remain > 0L) text += " · " + (remain / 60000L + 1) + " 分钟后关闭";
        } else if (state == S_LOADING) {
            text = "正在连接…";
        } else if (state == S_ERROR) {
            text = error;
        } else {
            text = "已停止";
        }

        Intent open = new Intent(this, RadioActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT);

        Intent stop = new Intent(this, RadioService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent ps = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_UPDATE_CURRENT);

        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(state == S_PLAYING || state == S_LOADING)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", ps);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
        }
        return b.build();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        releasePlayer();
        super.onDestroy();
    }
}