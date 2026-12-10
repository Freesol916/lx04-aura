import io.lx04.streamdeck.DeckState;

public final class DeckStateTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }

    public static void main(String[] args) {
        DeckState state = new DeckState();

        // 1. 序列校验与防重放
        DeckState.Snapshot s1 = new DeckState.Snapshot(
                DeckState.EXPECTED_SOURCE, DeckState.EXPECTED_STREAM,
                1L, 1000L, 5000L, "MyPC", 0L, "", "ok"
        );
        assertTrue(state.accept(s1), "s1 accepted");
        assertTrue(!state.accept(s1), "s1 replay rejected");
        assertTrue(!state.isStale(12000L), "fresh within 10s");
        assertTrue(state.isStale(16000L), "stale past 10s");

        // 2. 锁屏 2.5s 双击安全确认状态机
        assertTrue(!state.handleLockTap(10000L), "first lock tap only arms");
        assertTrue(state.isLockArmed(11000L), "still armed at +1s");
        assertTrue(!state.isLockArmed(13000L), "arm window expires after 2.5s");
        assertTrue(!state.handleLockTap(14000L), "after expiry requires fresh first tap");
        assertTrue(state.handleLockTap(15000L), "second tap inside window executes");
        assertTrue(!state.isLockArmed(15100L), "cleared right after confirm");

        // 3. 动作 JSON 白名单与递增序号
        state.seedActionSeq(9L);
        long nextSeq = state.nextActionSeq();
        assertTrue(nextSeq == 10L, "action seq incremented");
        String json = DeckState.buildActionJson("screenshot", nextSeq, 987654L);
        assertTrue(json.equals("{\"action\":\"screenshot\",\"seq\":10,\"ts\":987654}"), "action json schema");

        boolean rejected = false;
        try {
            DeckState.buildActionJson("bad_shell", 11L, 999L);
        } catch (IllegalArgumentException e) {
            rejected = true;
        }
        assertTrue(rejected, "non-whitelist action throws");

        System.out.println("DeckStateTest PASSED");
    }
}
