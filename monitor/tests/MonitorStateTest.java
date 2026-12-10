import io.lx04.pcmonitor.MonitorState;

public final class MonitorStateTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }

    private static MonitorState.Sample makeSample(String source, String stream, long seq, long sentMs, long recvMs, float cpu) {
        return new MonitorState.Sample(
                source, stream, seq, sentMs, recvMs,
                "PC", "Ryzen 9", cpu,
                8.0f, 16.0f, 50.0f,
                true, "RTX 4060", 30.0f, 55.0f, 2.0f, 8.0f, 25.0f,
                120.0f, 20.0f, 85, true, 56.5f
        );
    }

    public static void main(String[] args) {
        MonitorState state = new MonitorState();

        // 1. 拒绝未授权来源或错误流名
        assertTrue(!state.accept(makeSample("bad-src", MonitorState.EXPECTED_STREAM, 1, 1000, 1000, 10f)), "bad source rejected");
        assertTrue(!state.accept(makeSample(MonitorState.EXPECTED_SOURCE, "bad-stream", 1, 1000, 1000, 10f)), "bad stream rejected");

        // 2. 接受递增序号并记录历史
        assertTrue(state.accept(makeSample(MonitorState.EXPECTED_SOURCE, MonitorState.EXPECTED_STREAM, 1, 2000, 2000, 12f)), "seq 1 accepted");
        assertTrue(state.accept(makeSample(MonitorState.EXPECTED_SOURCE, MonitorState.EXPECTED_STREAM, 2, 3500, 3500, 24f)), "seq 2 accepted");

        // 3. 拒绝重放或倒退序号
        assertTrue(!state.accept(makeSample(MonitorState.EXPECTED_SOURCE, MonitorState.EXPECTED_STREAM, 2, 3500, 3600, 99f)), "replay seq 2 rejected");
        assertTrue(!state.accept(makeSample(MonitorState.EXPECTED_SOURCE, MonitorState.EXPECTED_STREAM, 1, 3500, 3600, 99f)), "stale seq 1 rejected");

        // 4. 桥接重启后 seq=1 且时间戳显著领先 (>1.5s) 允许恢复
        assertTrue(state.accept(makeSample(MonitorState.EXPECTED_SOURCE, MonitorState.EXPECTED_STREAM, 1, 6000, 6000, 40f)), "restart seq 1 accepted");

        float[] cpuBuf = new float[MonitorState.HISTORY_CAPACITY];
        float[] gpuBuf = new float[MonitorState.HISTORY_CAPACITY];
        int count = state.copyHistory(cpuBuf, gpuBuf);
        assertTrue(count == 1 && cpuBuf[0] == 40f, "history reset cleanly on restart");

        // 5. 过期判定 (>10s)
        assertTrue(!state.isStale(15000L), "not stale under 10s");
        assertTrue(state.isStale(17000L), "stale over 10s");

        System.out.println("MonitorStateTest PASSED");
    }
}
