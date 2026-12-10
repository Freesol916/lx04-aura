import io.lx04.focusclock.FocusTimer;

public final class FocusTimerTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }

    public static void main(String[] args) {
        FocusTimer timer = new FocusTimer();
        timer.seedTodayStats("2026-11-24", 3);
        assertTrue(timer.getTodayCompletedCount() == 3, "initial seeded count");

        // 切换到 25 分钟专注并在跨日启动时触发自动归零
        timer.selectPreset(FocusTimer.PRESET_FOCUS_25, "2026-11-25");
        assertTrue(timer.getTodayCompletedCount() == 0, "cross-day reset count to 0");
        assertTrue(timer.getRemainingMs() == 25L * 60L * 1000L, "25m preset duration");

        // 启动、走一半、暂停与重置
        long t0 = 100000L;
        timer.toggleStartPause(t0, "2026-11-25");
        assertTrue(timer.getState() == FocusTimer.STATE_RUNNING, "running after start");
        assertTrue(!timer.tick(t0 + 60000L, "2026-11-25"), "not finished at 1m");
        assertTrue(FocusTimer.formatMmSs(timer.getRemainingMs()).equals("24:00"), "24:00 after 1 minute");

        // 走完剩余 24 分钟应触发完成计数 +1 与提示音标志
        boolean finished = timer.tick(t0 + 25L * 60L * 1000L, "2026-11-25");
        assertTrue(finished, "finished flag returned");
        assertTrue(timer.getState() == FocusTimer.STATE_FINISHED, "state finished");
        assertTrue(timer.getTodayCompletedCount() == 1, "completed count incremented");

        // 短休息结束后不应算作专注番茄数 +1
        timer.selectPreset(FocusTimer.PRESET_SHORT_BREAK, "2026-11-25");
        long b0 = 2000000L;
        timer.toggleStartPause(b0, "2026-11-25");
        assertTrue(timer.tick(b0 + 5L * 60L * 1000L, "2026-11-25"), "break finishes");
        assertTrue(timer.getTodayCompletedCount() == 1, "break does not increment focus count");

        System.out.println("FocusTimerTest PASSED");
    }
}
