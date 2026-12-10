package io.lx04.focusclock;

/**
 * 纯离线番茄钟计时状态机（不依赖 Android API，便于桌面 JDK 直接单测）。
 */
public final class FocusTimer {
    public static final int PRESET_FOCUS_25 = 0;
    public static final int PRESET_DEEP_45 = 1;
    public static final int PRESET_SHORT_BREAK = 2;
    public static final int PRESET_LONG_BREAK = 3;

    public static final int STATE_IDLE = 0;
    public static final int STATE_RUNNING = 1;
    public static final int STATE_PAUSED = 2;
    public static final int STATE_FINISHED = 3;

    private static final int[] PRESET_SECONDS = new int[]{
            25 * 60,
            45 * 60,
            5 * 60,
            15 * 60
    };

    private static final String[] PRESET_LABELS = new String[]{
            "25m 专注",
            "45m 深度",
            "5m 短休",
            "15m 长休"
    };

    private int presetIndex = PRESET_FOCUS_25;
    private int state = STATE_IDLE;
    private long totalDurationMs = PRESET_SECONDS[PRESET_FOCUS_25] * 1000L;
    private long remainingMs = totalDurationMs;
    private long lastTickMs = 0L;
    private int todayCompletedCount = 0;
    private String completedDayKey = "";

    public synchronized void seedTodayStats(String dayKey, int count) {
        this.completedDayKey = dayKey == null ? "" : dayKey;
        this.todayCompletedCount = Math.max(0, count);
    }

    private void syncDayLocked(String dayKey) {
        if (dayKey == null || dayKey.isEmpty()) {
            return;
        }
        if (!dayKey.equals(completedDayKey)) {
            completedDayKey = dayKey;
            todayCompletedCount = 0;
        }
    }

    public synchronized void selectPreset(int index, String dayKey) {
        syncDayLocked(dayKey);
        if (index < 0 || index >= PRESET_SECONDS.length) {
            return;
        }
        presetIndex = index;
        state = STATE_IDLE;
        totalDurationMs = PRESET_SECONDS[index] * 1000L;
        remainingMs = totalDurationMs;
        lastTickMs = 0L;
    }

    public synchronized void toggleStartPause(long nowMs, String dayKey) {
        syncDayLocked(dayKey);
        if (state == STATE_RUNNING) {
            advanceElapsedLocked(nowMs);
            if (state == STATE_RUNNING) {
                state = STATE_PAUSED;
            }
            return;
        }
        if (state == STATE_FINISHED) {
            remainingMs = totalDurationMs;
        }
        lastTickMs = nowMs;
        state = STATE_RUNNING;
    }

    public synchronized void reset() {
        state = STATE_IDLE;
        remainingMs = totalDurationMs;
        lastTickMs = 0L;
    }

    /**
     * 推进倒计时。当倒计时正好到达 0 时返回 true（通知上层触发提示音）。
     */
    public synchronized boolean tick(long nowMs, String dayKey) {
        syncDayLocked(dayKey);
        if (state != STATE_RUNNING) {
            return false;
        }
        return advanceElapsedLocked(nowMs);
    }

    private boolean advanceElapsedLocked(long nowMs) {
        if (lastTickMs <= 0L) {
            lastTickMs = nowMs;
            return false;
        }
        long dt = Math.max(0L, nowMs - lastTickMs);
        lastTickMs = nowMs;
        remainingMs = Math.max(0L, remainingMs - dt);
        if (remainingMs == 0L) {
            state = STATE_FINISHED;
            if (!isBreakPreset()) {
                todayCompletedCount += 1;
            }
            return true;
        }
        return false;
    }

    public synchronized boolean isBreakPreset() {
        return presetIndex == PRESET_SHORT_BREAK || presetIndex == PRESET_LONG_BREAK;
    }

    public synchronized int getPresetIndex() {
        return presetIndex;
    }

    public synchronized String getPresetLabel() {
        return PRESET_LABELS[presetIndex];
    }

    public synchronized int getState() {
        return state;
    }

    public synchronized long getRemainingMs() {
        return remainingMs;
    }

    public synchronized long getTotalDurationMs() {
        return totalDurationMs;
    }

    public synchronized float getProgressFraction() {
        if (totalDurationMs <= 0L) {
            return 0f;
        }
        float ratio = (float) (totalDurationMs - remainingMs) / (float) totalDurationMs;
        return Math.max(0f, Math.min(1f, ratio));
    }

    public synchronized int getTodayCompletedCount() {
        return todayCompletedCount;
    }

    public synchronized String getCompletedDayKey() {
        return completedDayKey;
    }

    public static String formatMmSs(long ms) {
        long totalSec = (Math.max(0L, ms) + 999L) / 1000L;
        long mins = totalSec / 60L;
        long secs = totalSec % 60L;
        return (mins < 10 ? "0" : "") + mins + ":" + (secs < 10 ? "0" : "") + secs;
    }
}
