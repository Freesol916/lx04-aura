import io.lx04.musicdeck.MusicState;

public final class MusicStateTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }

    public static void main(String[] args) {
        MusicState state = new MusicState();

        // 1. 封面缓存沿用 + 序列防重放验证
        byte[] dummyJpeg = new byte[]{1, 2, 3, 4, 5};
        MusicState.Snapshot s1 = new MusicState.Snapshot(
                MusicState.EXPECTED_SOURCE, MusicState.EXPECTED_STREAM,
                1L, 1000L, 10000L,
                "Playing", "晴天", "周杰伦", "叶惠美", "网易云音乐",
                12.0f, 260.0f, 0xFF22D3EE, "abc123", dummyJpeg
        );
        assertTrue(state.accept(s1), "s1 accepted");
        assertTrue(!state.isNeedCover(), "s1 has cover");

        // 同序号禁止重放
        assertTrue(!state.accept(s1), "replay s1 rejected");

        // 第二包未传字节但同 sha256，应自动沿用缓存封面
        MusicState.Snapshot s2 = new MusicState.Snapshot(
                MusicState.EXPECTED_SOURCE, MusicState.EXPECTED_STREAM,
                2L, 2200L, 11200L,
                "Playing", "晴天", "周杰伦", "叶惠美", "网易云音乐",
                13.2f, 260.0f, 0xFF22D3EE, "abc123", null
        );
        assertTrue(state.accept(s2), "s2 accepted");
        assertTrue(state.getLatest().coverJpeg != null && state.getLatest().coverJpeg.length == 5, "cover reused by sha");
        assertTrue(!state.isNeedCover(), "no re-fetch needed");

        // 切歌新 sha 无字节 -> 标记 need_cover
        MusicState.Snapshot s3 = new MusicState.Snapshot(
                MusicState.EXPECTED_SOURCE, MusicState.EXPECTED_STREAM,
                3L, 3400L, 12400L,
                "Playing", "七里香", "周杰伦", "七里香", "网易云音乐",
                2.0f, 299.0f, 0xFFF472B6, "def456", null
        );
        assertTrue(state.accept(s3), "s3 accepted");
        assertTrue(state.isNeedCover(), "missing cover flagged need_cover");

        // 进度插值 4.5s -> 6.5s
        float interp = state.computeDisplayPositionSec(16900L);
        assertTrue(Math.abs(interp - 6.5f) < 0.05f, "position interpolated cleanly");

        // 反向控制序列递增与 JSON 格式校验
        state.seedActionSeq(5L);
        long nextSeq = state.nextActionSeq();
        assertTrue(nextSeq == 6L, "action seq incremented");
        String json = MusicState.buildActionJson("toggle", nextSeq, 123456L);
        assertTrue(json.equals("{\"action\":\"toggle\",\"seq\":6,\"ts\":123456}"), "action json matches schema");

        System.out.println("MusicStateTest PASSED");
    }
}
