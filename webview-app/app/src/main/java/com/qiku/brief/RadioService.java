package com.qiku.brief;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.audio.AudioAttributes;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource;

/**
 * 后台广播播放服务。
 * 用 ExoPlayer 播 HLS 直播流；锁屏、切后台都不中断；定时到点自动停。
 *
 * 两个针对老机器的加固：
 *  1. 不接管音频焦点，避免别的播放器占着焦点时我们一直静音等通知；
 *  2. 起播 15 秒还没出声就重建一次，报错也自动重连两次。
 */
public class RadioService extends Service {

    public static final int S_IDLE = 0;
    public static final int S_LOADING = 1;
    public static final int S_PLAYING = 2;
    public static final int S_ERROR = 3;

    public static final String ACTION_STOP = "com.qiku.brief.RADIO_STOP";
    private static final String CHANNEL = "radio";
    private static final int NOTIF_ID = 71;
    private static final int MAX_RETRY = 2;

    public interface Listener {
        void onRadioState(int state, String name, String error);
    }

    private final IBinder binder = new LocalBinder();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private ExoPlayer player;
    private String name = "";
    private String url = "";
    private int state = S_IDLE;
    private String error = "";
    private Listener listener;
    private boolean foreground = false;
    private int retryCount = 0;
    private long timerEnd = 0L;

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (state == S_LOADING && retryCount < MAX_RETRY && !url.isEmpty()) {
                retryCount++;
                startPlayback();
            }
        }
    };

    private final Runnable retryTask = new Runnable() {
        @Override
        public void run() {
            if (retryCount <= MAX_RETRY && !url.isEmpty()) {
                startPlayback();
            }
        }
    };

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
        return START_NOT_STICKY;
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (timerEnd > 0L && System.currentTimeMillis() >= timerEnd) {
                timerEnd = 0L;
                stopAll();
            } else if (timerEnd > 0L) {
                updateNotification();
                if (listener != null) listener.onRadioState(state, name, error);
            }
            handler.postDelayed(this, 1000L);
        }
    };

    public void setListener(Listener l) {
        listener = l;
        if (l != null) l.onRadioState(state, name, error);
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

    /** 开始播放一个台。 */
    public void play(String stationName, String stationUrl) {
        name = stationName;
        url = stationUrl;
        retryCount = 0;
        error = "";
        startPlayback();
    }

    private void startPlayback() {
        releasePlayer();
        if (url.isEmpty()) {
            state = S_IDLE;
            notifyState();
            return;
        }

        state = S_LOADING;
        notifyState();
        startForegroundSafe();
        updateNotification();

        handler.removeCallbacks(watchdog);
        handler.removeCallbacks(retryTask);
        handler.postDelayed(watchdog, 15000L);

        try {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build();

            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                    .setUserAgent("Mozilla/5.0 (Linux; Android 10; MI 4LTE)")
                    .setAllowCrossProtocolRedirects(true)
                    .setConnectTimeoutMs(15000)
                    .setReadTimeoutMs(15000);

            HlsMediaSource source = new HlsMediaSource.Factory(http)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(MediaItem.fromUri(url));

            player = new ExoPlayer.Builder(this).build();
            // 第二个参数 false：不接管音频焦点，避免被别的播放器卡住一直不出声
            player.setAudioAttributes(attrs, false);
            player.setWakeMode(C.WAKE_MODE_NETWORK);
            player.addListener(new Player.Listener() {
                @Override
                public void onPlaybackStateChanged(int playbackState) {
                    if (playbackState == Player.STATE_BUFFERING) {
                        state = S_LOADING;
                    } else if (playbackState == Player.STATE_READY) {
                        state = S_PLAYING;
                        retryCount = 0;
                        handler.removeCallbacks(watchdog);
                    } else if (playbackState == Player.STATE_ENDED) {
                        state = S_IDLE;
                    }
                    notifyState();
                    updateNotification();
                }

                @Override
                public void onPlayerError(PlaybackException e) {
                    handler.removeCallbacks(watchdog);
                    if (retryCount < MAX_RETRY) {
                        retryCount++;
                        state = S_LOADING;
                        notifyState();
                        handler.postDelayed(retryTask, 2000L);
                    } else {
                        fail("连不上这个台，换个台试试");
                    }
                }
            });
            player.setMediaSource(source);
            player.setPlayWhenReady(true);
            player.prepare();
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
        handler.removeCallbacks(watchdog);
        handler.removeCallbacks(retryTask);
        releasePlayer();
        timerEnd = 0L;
        retryCount = 0;
        state = S_IDLE;
        stopForegroundSafe();
        notifyState();
        updateNotification();
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.stop();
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
        if (foreground) return;
        try {
            startForeground(NOTIF_ID, buildNotification());
            foreground = true;
        } catch (Exception ignored) {
        }
    }

    private void stopForegroundSafe() {
        if (!foreground) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(Service.STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {
        }
        foreground = false;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Exception ignored) {
        }
    }

    private void updateNotification() {
        if (!foreground) return;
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