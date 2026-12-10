package io.lx04.musicdeck;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 小爱音箱 LX04 本地 MediaPlayer 播放控制器：
 * - 负责异步解析 QQ 音乐流 URL 与同步歌词；
 * - 管理 AudioFocus（API 26 AudioFocusRequest）与 STREAM_MUSIC 本机音量；
 * - 仅在播放态持有 PARTIAL_WAKE_LOCK，暂停/停止/销毁即刻释放；
 * - VIP/无版权曲目友好提示并在自动连播时防死循环跳过（上限 5 首）。
 */
public final class LocalAudioController {
    public enum PlayState {
        IDLE,
        LOADING,
        PLAYING,
        PAUSED,
        ERROR
    }

    public interface Listener {
        void onPlaybackChanged();
    }

    private static final int MAX_AUTO_SKIP = 5;

    private final Context appContext;
    private final QQMusicClient qqClient;
    private final AudioManager audioManager;
    private final PowerManager.WakeLock wakeLock;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService resolverExecutor = Executors.newSingleThreadExecutor();
    private final AtomicLong playToken = new AtomicLong(0L);
    private final List<Listener> listeners = new ArrayList<Listener>();

    private MediaPlayer mediaPlayer = null;
    private AudioFocusRequest focusRequest = null;

    private final List<MusicModels.SongItem> queue = new ArrayList<MusicModels.SongItem>();
    private int currentIndex = -1;
    private volatile PlayState state = PlayState.IDLE;
    private volatile int durationMs = 0;
    private volatile int lastKnownPosMs = 0;
    private volatile String qualityLabel = "";
    private volatile String statusToast = "";
    private volatile long toastUntilMs = 0L;
    private volatile List<MusicModels.LyricLine> currentLyrics = Collections.emptyList();
    private int consecutiveSkipCount = 0;
    private volatile boolean released = false;

    private final AudioManager.OnAudioFocusChangeListener focusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int focusChange) {
                    if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                            || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        if (state == PlayState.PLAYING) {
                            pauseInternal();
                        }
                    }
                }
            };

    public LocalAudioController(Context context, QQMusicClient qqClient) {
        this.appContext = context.getApplicationContext();
        this.qqClient = qqClient;
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            this.wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lx04:musicdeck");
            this.wakeLock.setReferenceCounted(false);
        } else {
            this.wakeLock = null;
        }
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized void setQueue(List<MusicModels.SongItem> songs, boolean resetPosition) {
        queue.clear();
        if (songs != null) {
            queue.addAll(songs);
        }
        if (resetPosition) {
            currentIndex = queue.isEmpty() ? -1 : 0;
        } else if (currentIndex >= queue.size()) {
            currentIndex = queue.isEmpty() ? -1 : 0;
        }
        notifyChanged();
    }

    public synchronized List<MusicModels.SongItem> getQueueSnapshot() {
        return new ArrayList<MusicModels.SongItem>(queue);
    }

    public synchronized int getCurrentIndex() {
        return currentIndex;
    }

    public synchronized MusicModels.SongItem getCurrentSong() {
        if (currentIndex >= 0 && currentIndex < queue.size()) {
            return queue.get(currentIndex);
        }
        return null;
    }

    public PlayState getState() {
        return state;
    }

    public List<MusicModels.LyricLine> getCurrentLyrics() {
        return currentLyrics;
    }

    public String getQualityLabel() {
        return qualityLabel;
    }

    public String getActiveToast(long nowMs) {
        return nowMs < toastUntilMs ? statusToast : "";
    }

    public void showToast(String msg, long durationMsVal) {
        statusToast = msg == null ? "" : msg;
        toastUntilMs = System.currentTimeMillis() + Math.max(800L, durationMsVal);
        notifyChanged();
    }

    public int getDurationMs() {
        MediaPlayer mp = mediaPlayer;
        if (mp != null && (state == PlayState.PLAYING || state == PlayState.PAUSED)) {
            try {
                int d = mp.getDuration();
                if (d > 0) {
                    durationMs = d;
                    return d;
                }
            } catch (Exception ignored) {
            }
        }
        MusicModels.SongItem song = getCurrentSong();
        if (durationMs > 0) {
            return durationMs;
        }
        return song != null ? song.durationSec * 1000 : 0;
    }

    public int getCurrentPositionMs() {
        MediaPlayer mp = mediaPlayer;
        if (mp != null && (state == PlayState.PLAYING || state == PlayState.PAUSED)) {
            try {
                int p = mp.getCurrentPosition();
                if (p >= 0) {
                    lastKnownPosMs = p;
                    return p;
                }
            } catch (Exception ignored) {
            }
        }
        return lastKnownPosMs;
    }

    public int getVolume() {
        if (audioManager == null) {
            return 0;
        }
        return audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    public int getMaxVolume() {
        if (audioManager == null) {
            return 15;
        }
        return Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
    }

    public void adjustVolume(int delta) {
        if (audioManager == null) {
            return;
        }
        int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int next = Math.max(0, Math.min(max, cur + delta));
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
        showToast("本机音量 " + next + "/" + max, 1800L);
    }

    public void playIndex(int index, final boolean fromAutoNext) {
        if (released) {
            return;
        }
        final MusicModels.SongItem target;
        synchronized (this) {
            if (queue.isEmpty()) {
                return;
            }
            int safeIdx = ((index % queue.size()) + queue.size()) % queue.size();
            currentIndex = safeIdx;
            target = queue.get(safeIdx);
            if (!fromAutoNext) {
                consecutiveSkipCount = 0;
            }
        }

        final long token = playToken.incrementAndGet();
        stopPlayerOnMain();
        state = PlayState.LOADING;
        durationMs = target.durationSec * 1000;
        lastKnownPosMs = 0;
        qualityLabel = "";
        currentLyrics = Collections.emptyList();
        showToast("正在加载 · " + target.name, 3000L);

        resolverExecutor.execute(new Runnable() {
            @Override
            public void run() {
                if (released || token != playToken.get()) {
                    return;
                }
                final MusicModels.PlayUrlResult res = qqClient.resolvePlayUrl(target);
                final List<MusicModels.LyricLine> lyrics = res.playable
                        ? qqClient.fetchLyrics(target)
                        : Collections.<MusicModels.LyricLine>emptyList();

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (released || token != playToken.get()) {
                            return;
                        }
                        if (!res.playable || res.url.isEmpty()) {
                            onTrackUnavailable(res.restrictionMessage, fromAutoNext);
                            return;
                        }
                        currentLyrics = lyrics;
                        qualityLabel = res.qualityLabel;
                        startPreparedPlayback(token, res.url, target, fromAutoNext);
                    }
                });
            }
        });
    }

    public void togglePlayPause() {
        if (released) {
            return;
        }
        if (state == PlayState.PLAYING) {
            pauseInternal();
        } else if (state == PlayState.PAUSED && mediaPlayer != null) {
            try {
                requestAudioFocus();
                mediaPlayer.start();
                acquireWakeLock();
                state = PlayState.PLAYING;
                notifyChanged();
            } catch (Exception e) {
                playIndex(Math.max(0, currentIndex), false);
            }
        } else if (state == PlayState.IDLE || state == PlayState.ERROR) {
            if (!queue.isEmpty()) {
                playIndex(Math.max(0, currentIndex), false);
            }
        }
    }

    public void pauseIfPlaying() {
        if (state == PlayState.PLAYING) {
            pauseInternal();
        }
    }

    public void next(boolean fromAutoNext) {
        int size;
        int cur;
        synchronized (this) {
            size = queue.size();
            cur = currentIndex;
        }
        if (size == 0) {
            return;
        }
        playIndex((cur + 1) % size, fromAutoNext);
    }

    public void prev() {
        int size;
        int cur;
        synchronized (this) {
            size = queue.size();
            cur = currentIndex;
        }
        if (size == 0) {
            return;
        }
        playIndex((cur - 1 + size) % size, false);
    }

    public void seekToMs(int ms) {
        MediaPlayer mp = mediaPlayer;
        if (mp != null && (state == PlayState.PLAYING || state == PlayState.PAUSED)) {
            int dur = getDurationMs();
            int clamped = Math.max(0, dur > 0 ? Math.min(dur, ms) : ms);
            try {
                mp.seekTo(clamped);
                lastKnownPosMs = clamped;
                notifyChanged();
            } catch (Exception ignored) {
            }
        }
    }

    private void startPreparedPlayback(
            final long token,
            final String url,
            final MusicModels.SongItem target,
            final boolean fromAutoNext) {
        try {
            releasePlayerOnly();
            final MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());

            Map<String, String> headers = new HashMap<String, String>();
            headers.put("User-Agent", QQMusicClient.UA);
            headers.put("Referer", "https://y.qq.com/");
            mp.setDataSource(appContext, Uri.parse(url), headers);

            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer player) {
                    if (released || token != playToken.get()) {
                        safeReleasePlayer(player);
                        return;
                    }
                    consecutiveSkipCount = 0;
                    int dur = player.getDuration();
                    if (dur > 0) {
                        durationMs = dur;
                    }
                    requestAudioFocus();
                    player.start();
                    acquireWakeLock();
                    state = PlayState.PLAYING;
                    statusToast = "";
                    toastUntilMs = 0L;
                    // 如本机扬声器为 0 提示用户点音量+
                    if (getVolume() == 0) {
                        showToast("音量当前为 0，请点击右侧 🔊+ 调大", 3600L);
                    } else {
                        notifyChanged();
                    }
                }
            });

            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer player) {
                    if (released || token != playToken.get()) {
                        return;
                    }
                    next(true);
                }
            });

            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer player, int what, int extra) {
                    if (released || token != playToken.get()) {
                        return true;
                    }
                    releasePlayerOnly();
                    onTrackUnavailable("音频流播放出错 (" + what + "/" + extra + ")", fromAutoNext);
                    return true;
                }
            });

            mediaPlayer = mp;
            mp.prepareAsync();
        } catch (Exception e) {
            releasePlayerOnly();
            onTrackUnavailable("无法初始化音频解码: " + target.name, fromAutoNext);
        }
    }

    private void onTrackUnavailable(String reason, boolean fromAutoNext) {
        releaseWakeLock();
        String tip = (reason == null || reason.isEmpty()) ? "当前歌曲暂不可播" : reason;
        if (fromAutoNext && consecutiveSkipCount < MAX_AUTO_SKIP && queue.size() > 1) {
            consecutiveSkipCount++;
            showToast(tip + "，自动跳过", 2200L);
            next(true);
            return;
        }
        state = PlayState.ERROR;
        showToast(tip, 3600L);
    }

    private void pauseInternal() {
        MediaPlayer mp = mediaPlayer;
        if (mp != null) {
            try {
                if (mp.isPlaying()) {
                    lastKnownPosMs = mp.getCurrentPosition();
                    mp.pause();
                }
            } catch (Exception ignored) {
            }
        }
        releaseWakeLock();
        state = PlayState.PAUSED;
        notifyChanged();
    }

    private void stopPlayerOnMain() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releasePlayerOnly();
            releaseWakeLock();
        } else {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    releasePlayerOnly();
                    releaseWakeLock();
                }
            });
        }
    }

    private void releasePlayerOnly() {
        MediaPlayer mp = mediaPlayer;
        mediaPlayer = null;
        safeReleasePlayer(mp);
    }

    private static void safeReleasePlayer(MediaPlayer mp) {
        if (mp != null) {
            try {
                mp.reset();
            } catch (Exception ignored) {
            }
            try {
                mp.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void requestAudioFocus() {
        if (audioManager == null) {
            return;
        }
        if (focusRequest == null) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setOnAudioFocusChangeListener(focusListener)
                    .build();
        }
        audioManager.requestAudioFocus(focusRequest);
    }

    private void abandonAudioFocus() {
        if (audioManager != null && focusRequest != null) {
            try {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } catch (Exception ignored) {
            }
        }
    }

    private void acquireWakeLock() {
        if (wakeLock != null && !wakeLock.isHeld()) {
            try {
                wakeLock.acquire(30 * 60 * 1000L);
            } catch (Exception ignored) {
            }
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void notifyChanged() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < listeners.size(); i++) {
                    listeners.get(i).onPlaybackChanged();
                }
            }
        });
    }

    public void release() {
        released = true;
        playToken.incrementAndGet();
        releasePlayerOnly();
        releaseWakeLock();
        abandonAudioFocus();
        resolverExecutor.shutdownNow();
        listeners.clear();
    }
}
