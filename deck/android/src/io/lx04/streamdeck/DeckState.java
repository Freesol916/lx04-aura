package io.lx04.streamdeck;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 线程安全的快捷控台状态与安全防误触状态机（纯 Java，支持桌面 JDK 单测）。
 */
public final class DeckState {
    public static final String EXPECTED_SOURCE = "lx04-streamdeck-bridge";
    public static final String EXPECTED_STREAM = "lx04-streamdeck-v1";
    public static final long STALE_THRESHOLD_MS = 10000L;
    public static final long LOCK_ARM_WINDOW_MS = 2500L;

    public static final List<String> ALLOWED_ACTIONS = Arrays.asList(
            "mute_toggle", "media_toggle", "vol_down", "vol_up",
            "screenshot", "show_desktop", "open_terminal", "lock_pc", "ping"
    );

    public interface Listener {
        void onDeckUpdated();
    }

    public static final class Snapshot {
        public final String source;
        public final String stream;
        public final long sequence;
        public final long sentMs;
        public final long receivedAtMs;
        public final String hostName;
        public final long lastAckedSeq;
        public final String lastActionId;
        public final String lastResultLabel;

        public Snapshot(
                String source,
                String stream,
                long sequence,
                long sentMs,
                long receivedAtMs,
                String hostName,
                long lastAckedSeq,
                String lastActionId,
                String lastResultLabel) {
            this.source = safeText(source, 48);
            this.stream = safeText(stream, 48);
            this.sequence = sequence;
            this.sentMs = sentMs;
            this.receivedAtMs = receivedAtMs;
            this.hostName = safeText(hostName, 24);
            this.lastAckedSeq = Math.max(0L, lastAckedSeq);
            this.lastActionId = safeText(lastActionId, 24);
            this.lastResultLabel = safeText(lastResultLabel, 40);
        }

        private static String safeText(String val, int maxLen) {
            if (val == null) {
                return "";
            }
            String trimmed = val.trim();
            return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
        }
    }

    private static final DeckState INSTANCE = new DeckState();

    private Snapshot latest = null;
    private long lastSequence = 0L;
    private long lastSentMs = 0L;
    private long actionSeq = 0L;
    private long lockArmedUntilMs = 0L;
    private final List<Listener> listeners = new ArrayList<Listener>();

    public DeckState() {
    }

    public static DeckState getInstance() {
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
        lastSequence = incoming.sequence;
        lastSentMs = incoming.sentMs;
        latest = incoming;
        for (int i = 0; i < listeners.size(); i++) {
            listeners.get(i).onDeckUpdated();
        }
        return true;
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

    /**
     * 处理危险操作“锁屏”的双击安全确认：首次点击进入 2.5s 武装状态返回 false，窗口内二次点击放行返回 true。
     */
    public synchronized boolean handleLockTap(long nowMs) {
        if (lockArmedUntilMs > nowMs) {
            lockArmedUntilMs = 0L;
            return true;
        }
        lockArmedUntilMs = nowMs + LOCK_ARM_WINDOW_MS;
        return false;
    }

    public synchronized boolean isLockArmed(long nowMs) {
        if (lockArmedUntilMs <= nowMs) {
            lockArmedUntilMs = 0L;
            return false;
        }
        return true;
    }

    public synchronized void clearLockArm() {
        lockArmedUntilMs = 0L;
    }

    public synchronized void seedActionSeq(long existingSeq) {
        if (existingSeq > actionSeq) {
            actionSeq = existingSeq;
        }
    }

    public synchronized long nextActionSeq() {
        actionSeq += 1L;
        return actionSeq;
    }

    public synchronized long getActionSeq() {
        return actionSeq;
    }

    public static String buildActionJson(String action, long seq, long tsMs) {
        if (!ALLOWED_ACTIONS.contains(action)) {
            throw new IllegalArgumentException("Unsupported deck action: " + action);
        }
        return "{\"action\":\"" + action + "\",\"seq\":" + seq + ",\"ts\":" + tsMs + "}";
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
