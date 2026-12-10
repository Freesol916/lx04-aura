package io.lx04.musicdeck;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 线程安全的音乐媒体状态仓储与进度插值器，纯 Java 实现便于本地单测。
 */
public final class MusicState {
    public static final String EXPECTED_SOURCE = "lx04-musicdeck-bridge";
    public static final String EXPECTED_STREAM = "lx04-musicdeck-v1";
    public static final long STALE_THRESHOLD_MS = 10000L;
    public static final List<String> ALLOWED_ACTIONS = Arrays.asList(
            "prev", "toggle", "next", "vol_down", "vol_up"
    );

    public interface Listener {
        void onMusicUpdated();
    }

    public static final class Snapshot {
        public final String source;
        public final String stream;
        public final long sequence;
        public final long sentMs;
        public final long receivedAtMs;
        public final String status;
        public final String title;
        public final String artist;
        public final String album;
        public final String appName;
        public final float positionSec;
        public final float durationSec;
        public final int accentColorArgb;
        public final int secondaryColorArgb;
        public final String coverSha256;
        public final byte[] coverJpeg;
        public final List<MusicModels.LyricLine> lyrics;

        public Snapshot(
                String source,
                String stream,
                long sequence,
                long sentMs,
                long receivedAtMs,
                String status,
                String title,
                String artist,
                String album,
                String appName,
                float positionSec,
                float durationSec,
                int accentColorArgb,
                int secondaryColorArgb,
                String coverSha256,
                byte[] coverJpeg,
                List<MusicModels.LyricLine> lyrics) {
            this.source = safeText(source, 48);
            this.stream = safeText(stream, 48);
            this.sequence = sequence;
            this.sentMs = sentMs;
            this.receivedAtMs = receivedAtMs;
            this.status = normStatus(status);
            this.title = safeText(title, 80);
            this.artist = safeText(artist, 60);
            this.album = safeText(album, 60);
            this.appName = safeText(appName, 24);
            this.durationSec = Math.max(0f, durationSec);
            float clampedPos = Math.max(0f, positionSec);
            if (this.durationSec > 0f && clampedPos > this.durationSec) {
                clampedPos = this.durationSec;
            }
            this.positionSec = clampedPos;
            this.accentColorArgb = accentColorArgb;
            this.secondaryColorArgb = secondaryColorArgb;
            this.coverSha256 = safeText(coverSha256, 32);
            this.coverJpeg = coverJpeg;
            this.lyrics = lyrics == null ? new ArrayList<MusicModels.LyricLine>() : lyrics;
        }

        private static String normStatus(String raw) {
            if ("Playing".equals(raw)) {
                return "Playing";
            }
            if ("Paused".equals(raw)) {
                return "Paused";
            }
            return "Idle";
        }

        private static String safeText(String val, int maxLen) {
            if (val == null) {
                return "";
            }
            String trimmed = val.trim();
            return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
        }
    }

    private static final MusicState INSTANCE = new MusicState();

    private Snapshot latest = null;
    private long lastSequence = 0L;
    private long lastSentMs = 0L;
    private byte[] cachedCoverJpeg = null;
    private String cachedCoverSha = "";
    private List<MusicModels.LyricLine> cachedLyrics = new ArrayList<MusicModels.LyricLine>();
    private String cachedLyricTrackKey = "";
    private long actionSeq = 0L;
    /** 已展示过的进度（秒）与对应时刻，用于平滑走时，避免快照抖动让歌词来回蹭 */
    private float shownPosSec = -1f;
    private long shownAtMs = 0L;
    private final List<Listener> listeners = new ArrayList<Listener>();

    public MusicState() {
    }

    public static MusicState getInstance() {
        return INSTANCE;
    }

    public synchronized boolean accept(Snapshot incoming) {
        if (incoming == null) {
            return false;
        }
        if (!EXPECTED_SOURCE.equals(incoming.source) || !EXPECTED_STREAM.equals(incoming.stream)) {
            return false;
        }
        if (incoming.sequence <= 0L) {
            return false;
        }
        if (latest != null && incoming.sequence <= lastSequence) {
            boolean freshRestart = incoming.sequence == 1L && incoming.sentMs > lastSentMs + 1500L;
            if (!freshRestart) {
                return false;
            }
        }

        byte[] effectiveCover = incoming.coverJpeg;
        if (effectiveCover != null && effectiveCover.length > 0) {
            cachedCoverJpeg = effectiveCover;
            cachedCoverSha = incoming.coverSha256;
        } else if (incoming.coverSha256 != null && !incoming.coverSha256.isEmpty()
                && incoming.coverSha256.equals(cachedCoverSha)) {
            effectiveCover = cachedCoverJpeg;
        } else if ("Idle".equals(incoming.status) || incoming.coverSha256.isEmpty()) {
            cachedCoverJpeg = null;
            cachedCoverSha = "";
            effectiveCover = null;
        }

        lastSequence = incoming.sequence;
        lastSentMs = incoming.sentMs;
        String trackKey = incoming.title + "|" + incoming.artist;
        List<MusicModels.LyricLine> effectiveLyrics = incoming.lyrics;
        if (effectiveLyrics != null && !effectiveLyrics.isEmpty()) {
            cachedLyrics = effectiveLyrics;
            cachedLyricTrackKey = trackKey;
        } else if (!trackKey.equals(cachedLyricTrackKey)) {
            cachedLyrics = new ArrayList<MusicModels.LyricLine>();
            cachedLyricTrackKey = trackKey;
            effectiveLyrics = cachedLyrics;
        } else {
            // 桥接只在切歌时带歌词，同曲后续包沿用缓存，避免歌词闪烁消失
            effectiveLyrics = cachedLyrics;
        }
        // 切歌 / 播放状态切换时重置单向钳制，避免新曲从旧进度开始
        if (latest == null
                || !incoming.title.equals(latest.title)
                || !incoming.status.equals(latest.status)) {
            shownPosSec = -1f;
        }
        latest = new Snapshot(
                incoming.source,
                incoming.stream,
                incoming.sequence,
                incoming.sentMs,
                incoming.receivedAtMs,
                incoming.status,
                incoming.title,
                incoming.artist,
                incoming.album,
                incoming.appName,
                incoming.positionSec,
                incoming.durationSec,
                incoming.accentColorArgb,
                incoming.secondaryColorArgb,
                incoming.coverSha256,
                effectiveCover,
                effectiveLyrics
        );
        for (int i = 0; i < listeners.size(); i++) {
            listeners.get(i).onMusicUpdated();
        }
        return true;
    }

    public synchronized boolean isNeedCover() {
        return latest != null
                && !latest.coverSha256.isEmpty()
                && (latest.coverJpeg == null || latest.coverJpeg.length == 0);
    }

    public synchronized Snapshot getLatest() {
        return latest;
    }

    public synchronized boolean isStale(long nowMs) {
        if (latest == null) {
            return true;
        }
        return nowMs - latest.receivedAtMs > STALE_THRESHOLD_MS;
    }

    public synchronized float computeDisplayPositionSec(long nowMs) {
        if (latest == null) {
            return 0f;
        }
        if (!"Playing".equals(latest.status)) {
            shownPosSec = latest.positionSec;
            shownAtMs = nowMs;
            return latest.positionSec;
        }
        float elapsed = Math.max(0f, (nowMs - latest.receivedAtMs) / 1000f);
        // 断线超过阈值时冻结插值避免盲目走满
        if (elapsed > 10f) {
            elapsed = 10f;
        }
        float samplePos = latest.positionSec + elapsed;

        if (shownPosSec < 0f) {
            shownPosSec = samplePos;
            shownAtMs = nowMs;
            return clampDuration(samplePos, latest.durationSec);
        }

        // 自己按单调时钟走，采样只做缓慢纠偏：进度永远连续前进，不会因网络延迟倒退或卡顿
        float running = shownPosSec + Math.max(0f, (nowMs - shownAtMs) / 1000f);
        float drift = samplePos - running;
        if (drift > 2.0f || drift < -2.0f) {
            // 用户拖动进度 / 切歌：直接跟手
            shownPosSec = samplePos;
            shownAtMs = nowMs;
            return clampDuration(samplePos, latest.durationSec);
        }
        shownPosSec = running + drift * 0.15f;
        shownAtMs = nowMs;
        return clampDuration(shownPosSec, latest.durationSec);
    }

    private static float clampDuration(float pos, float durationSec) {
        if (durationSec > 0f && pos > durationSec) {
            return durationSec;
        }
        return pos < 0f ? 0f : pos;
    }

    public synchronized void seedActionSeq(long initialSeq) {
        if (initialSeq > actionSeq) {
            actionSeq = initialSeq;
        }
    }

    public synchronized long nextActionSeq() {
        actionSeq += 1L;
        return actionSeq;
    }

    public static String buildActionJson(String action, long seq, long tsMs) {
        if (!ALLOWED_ACTIONS.contains(action)) {
            throw new IllegalArgumentException("Unsupported action: " + action);
        }
        return "{\"action\":\"" + action + "\",\"seq\":" + seq + ",\"ts\":" + tsMs + "}";
    }

    public static int parseHexColorOrDefault(String hex, int fallbackArgb) {
        if (hex == null || hex.length() != 7 || hex.charAt(0) != '#') {
            return fallbackArgb;
        }
        try {
            int rgb = Integer.parseInt(hex.substring(1), 16);
            return 0xFF000000 | rgb;
        } catch (NumberFormatException e) {
            return fallbackArgb;
        }
    }

    public synchronized void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public synchronized void removeListener(Listener listener) {
        listeners.remove(listener);
    }
}
