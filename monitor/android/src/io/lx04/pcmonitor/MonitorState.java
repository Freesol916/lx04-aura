package io.lx04.pcmonitor;

import java.util.ArrayList;
import java.util.List;

/**
 * 线程安全的 PC 硬件监控状态仓储，负责序列表达验证与历史曲线环形缓存。
 */
public final class MonitorState {
    public static final String EXPECTED_SOURCE = "lx04-pcmonitor-bridge";
    public static final String EXPECTED_STREAM = "lx04-pcmonitor-v1";
    public static final long STALE_THRESHOLD_MS = 10000L;
    public static final int HISTORY_CAPACITY = 40;

    public interface Listener {
        void onMonitorUpdated();
    }

    public static final class Sample {
        public final String source;
        public final String stream;
        public final long sequence;
        public final long sentMs;
        public final long receivedAtMs;
        public final String hostName;
        public final String cpuName;
        public final float cpuPct;
        public final float ramUsedGb;
        public final float ramTotalGb;
        public final float ramPct;
        public final boolean gpuAvailable;
        public final String gpuName;
        public final float gpuPct;
        public final float gpuTempC;
        public final float gpuVramUsedGb;
        public final float gpuVramTotalGb;
        public final float gpuPowerW;
        public final float netRxKbps;
        public final float netTxKbps;
        public final int batteryPct;
        public final boolean acOnline;
        public final float lx04TempC;

        public Sample(
                String source,
                String stream,
                long sequence,
                long sentMs,
                long receivedAtMs,
                String hostName,
                String cpuName,
                float cpuPct,
                float ramUsedGb,
                float ramTotalGb,
                float ramPct,
                boolean gpuAvailable,
                String gpuName,
                float gpuPct,
                float gpuTempC,
                float gpuVramUsedGb,
                float gpuVramTotalGb,
                float gpuPowerW,
                float netRxKbps,
                float netTxKbps,
                int batteryPct,
                boolean acOnline,
                float lx04TempC) {
            this.source = safeText(source, 48);
            this.stream = safeText(stream, 48);
            this.sequence = sequence;
            this.sentMs = sentMs;
            this.receivedAtMs = receivedAtMs;
            this.hostName = safeText(hostName, 24);
            this.cpuName = safeText(cpuName, 28);
            this.cpuPct = clampPct(cpuPct);
            this.ramUsedGb = Math.max(0f, ramUsedGb);
            this.ramTotalGb = Math.max(0f, ramTotalGb);
            this.ramPct = clampPct(ramPct);
            this.gpuAvailable = gpuAvailable;
            this.gpuName = safeText(gpuName, 24);
            this.gpuPct = clampPct(gpuPct);
            this.gpuTempC = Math.max(0f, gpuTempC);
            this.gpuVramUsedGb = Math.max(0f, gpuVramUsedGb);
            this.gpuVramTotalGb = Math.max(0f, gpuVramTotalGb);
            this.gpuPowerW = Math.max(0f, gpuPowerW);
            this.netRxKbps = Math.max(0f, netRxKbps);
            this.netTxKbps = Math.max(0f, netTxKbps);
            this.batteryPct = batteryPct < 0 ? -1 : Math.min(100, batteryPct);
            this.acOnline = acOnline;
            this.lx04TempC = Math.max(0f, lx04TempC);
        }

        private static String safeText(String val, int maxLen) {
            if (val == null) {
                return "";
            }
            String trimmed = val.trim();
            return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
        }

        private static float clampPct(float val) {
            if (Float.isNaN(val) || Float.isInfinite(val)) {
                return 0f;
            }
            return Math.max(0f, Math.min(100f, val));
        }
    }

    private static final MonitorState INSTANCE = new MonitorState();

    private final float[] cpuHistory = new float[HISTORY_CAPACITY];
    private final float[] gpuHistory = new float[HISTORY_CAPACITY];
    private int historySize = 0;
    private long lastSequence = 0L;
    private long lastSentMs = 0L;
    private Sample latest = null;
    private final List<Listener> listeners = new ArrayList<Listener>();

    public MonitorState() {
    }

    public static MonitorState getInstance() {
        return INSTANCE;
    }

    public synchronized boolean accept(Sample sample) {
        if (sample == null) {
            return false;
        }
        if (!EXPECTED_SOURCE.equals(sample.source) || !EXPECTED_STREAM.equals(sample.stream)) {
            return false;
        }
        if (sample.sequence <= 0L) {
            return false;
        }
        if (latest != null && sample.sequence <= lastSequence) {
            // 允许桥接重启后以 seq=1 且更新时间戳重新接管
            boolean isFreshRestart = sample.sequence == 1L && sample.sentMs > lastSentMs + 1500L;
            if (!isFreshRestart) {
                return false;
            }
            historySize = 0;
        }
        lastSequence = sample.sequence;
        lastSentMs = sample.sentMs;
        latest = sample;
        appendHistory(sample.cpuPct, sample.gpuPct);
        notifyListenersLocked();
        return true;
    }

    private void appendHistory(float cpu, float gpu) {
        if (historySize < HISTORY_CAPACITY) {
            cpuHistory[historySize] = cpu;
            gpuHistory[historySize] = gpu;
            historySize++;
        } else {
            System.arraycopy(cpuHistory, 1, cpuHistory, 0, HISTORY_CAPACITY - 1);
            System.arraycopy(gpuHistory, 1, gpuHistory, 0, HISTORY_CAPACITY - 1);
            cpuHistory[HISTORY_CAPACITY - 1] = cpu;
            gpuHistory[HISTORY_CAPACITY - 1] = gpu;
        }
    }

    public synchronized Sample getLatest() {
        return latest;
    }

    public synchronized int copyHistory(float[] outCpu, float[] outGpu) {
        int count = Math.min(historySize, Math.min(outCpu.length, outGpu.length));
        System.arraycopy(cpuHistory, 0, outCpu, 0, count);
        System.arraycopy(gpuHistory, 0, outGpu, 0, count);
        return count;
    }

    public synchronized boolean isStale(long nowMs) {
        if (latest == null) {
            return true;
        }
        return nowMs - latest.receivedAtMs > STALE_THRESHOLD_MS;
    }

    public synchronized void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public synchronized void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void notifyListenersLocked() {
        for (int i = 0; i < listeners.size(); i++) {
            listeners.get(i).onMonitorUpdated();
        }
    }
}
