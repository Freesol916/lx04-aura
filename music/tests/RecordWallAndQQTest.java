import io.lx04.musicdeck.MusicModels;
import io.lx04.musicdeck.RecordWallLayout;
import java.util.List;

public final class RecordWallAndQQTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void verifyExactBlockCover(RecordWallLayout.BlockSlot[] slots, int expectedExpandedSlot, String tag) {
        assertEquals(RecordWallLayout.SLOTS_PER_BLOCK, slots.length, "12 slots in " + tag);
        boolean[][] grid = new boolean[RecordWallLayout.BLOCK_ROWS][RecordWallLayout.BLOCK_COLS];
        int covered = 0;
        for (int i = 0; i < slots.length; i++) {
            RecordWallLayout.BlockSlot s = slots[i];
            assertTrue(s.x >= 0 && s.y >= 0 && s.cols > 0 && s.rows > 0, "positive dims in " + tag);
            assertTrue(s.x + s.cols <= RecordWallLayout.BLOCK_COLS, "x bound in " + tag);
            assertTrue(s.y + s.rows <= RecordWallLayout.BLOCK_ROWS, "y bound in " + tag);
            if (i == expectedExpandedSlot) {
                assertEquals(6, s.cols, "expanded cols=6 in " + tag);
                assertEquals(6, s.rows, "expanded rows=6 in " + tag);
            }
            for (int r = s.y; r < s.y + s.rows; r++) {
                for (int c = s.x; c < s.x + s.cols; c++) {
                    assertTrue(!grid[r][c], "no overlap in " + tag + " at " + c + "," + r);
                    grid[r][c] = true;
                    covered++;
                }
            }
        }
        assertEquals(96, covered, "full 96 cells covered in " + tag);
    }

    public static void main(String[] args) {
        // 1. 校验 4 套静止模板 × 4 向镜像 = 16 组均精确满铺 96 格
        for (int t = 0; t < RecordWallLayout.TEMPLATES.length; t++) {
            for (int ref = 0; ref < 4; ref++) {
                verifyExactBlockCover(RecordWallLayout.getOrientedSlots(t, ref, -1), -1, "base_t" + t + "_r" + ref);
            }
        }

        // 2. 校验全部 4 套模板 × 12 展开槽 × 4 向镜像 = 192 组 6x6 齿轮让位矩阵均 100% 严丝合缝铺满 96 格
        for (int t = 0; t < RecordWallLayout.TEMPLATES.length; t++) {
            for (int exp = 0; exp < RecordWallLayout.SLOTS_PER_BLOCK; exp++) {
                for (int ref = 0; ref < 4; ref++) {
                    verifyExactBlockCover(
                            RecordWallLayout.getOrientedSlots(t, ref, exp),
                            exp,
                            "reflow_t" + t + "_exp" + exp + "_r" + ref
                    );
                }
            }
        }

        // 3. 校验 InfiniteGeometry 二维无限周期网格（支持正负象限、6x6 展开命中、最近实例查找）
        RecordWallLayout.InfiniteGeometry geom = RecordWallLayout.createInfiniteGeometry(30, 48f, 6f);
        assertTrue(geom.blocksPerRow >= 2 && geom.blockRows >= 1, "infinite geometry dimensions valid");
        for (int r = -3; r <= 3; r++) {
            for (int c = -3; c <= 3; c++) {
                for (int si = 0; si < 12; si++) {
                    int idx = geom.resolveSongIndex(c, r, si);
                    assertTrue(idx >= 0 && idx < 30, "songIdx in range at (" + c + "," + r + "):" + idx);
                }
            }
        }

        // 二维负象限块坐标命中测试（块 (-1, -1) 左上角附近）
        float[] rectBuf = new float[4];
        RecordWallLayout.BlockSlot[] negSlots = geom.getBlockSlotsAt(-1, -1, 3);
        geom.computeSlotWorldRect(-1, -1, negSlots[3], rectBuf);
        assertTrue(rectBuf[0] < 0f && rectBuf[1] < 0f, "negative quadrant world coords negative");
        assertTrue(Math.abs((rectBuf[2] - rectBuf[0]) - (6 * 48f - 6f)) < 0.01f, "expanded negative block slot width 6x");

        RecordWallLayout.HitInstance negHit = geom.hitTestInfinite(
                (rectBuf[0] + rectBuf[2]) * 0.5f,
                (rectBuf[1] + rectBuf[3]) * 0.5f,
                -1, -1, 3
        );
        assertTrue(negHit != null, "negative quadrant hit not null");
        assertEquals(-1, negHit.absBlockCol, "hit blockCol=-1");
        assertEquals(-1, negHit.absBlockRow, "hit blockRow=-1");
        assertEquals(3, negHit.slotIndex, "hit slotIndex=3");

        // 最近实例查找：远离原点 (-geom.cellWidth, geom.cellHeight) 应返回对应象限内最近的实例
        float targetX = -geom.cellWidth + 100f;
        float targetY = geom.cellHeight + 100f;
        RecordWallLayout.HitInstance nearest = geom.locateNearestInstance(5, targetX, targetY);
        assertTrue(nearest != null && nearest.songIndex == 5, "nearest returns songIndex=5");
        assertTrue(Math.hypot(nearest.centerX() - targetX, nearest.centerY() - targetY) < Math.hypot(geom.cellWidth, geom.cellHeight),
                "nearest instance close to target point");

        // 4. 兼容旧 layout build 测试
        RecordWallLayout.LayoutResult layout = RecordWallLayout.build(30, 5, 48f, 6f, 16f, 48f);
        assertEquals(30, layout.tiles.size(), "30 tiles generated");
        RecordWallLayout.WallTile expTile = layout.tiles.get(5);
        assertTrue(expTile.expanded, "tile 5 marked expanded");

        // 5. 校验 easeOutFolia 与 Monet 周期平滑漂移噪声连续有界
        assertEquals(0f, RecordWallLayout.easeOutFolia(-0.2f), "easeOut <= 0");
        assertEquals(1f, RecordWallLayout.easeOutFolia(1.2f), "easeOut >= 1");
        assertTrue(RecordWallLayout.easeOutFolia(0.5f) > 0.9f, "easeOutFolia fast settle");
        float n0 = RecordWallLayout.monetDriftNoise(0f, 12.9898f);
        float nLoop = RecordWallLayout.monetDriftNoise(120f, 12.9898f);
        assertTrue(Math.abs(n0 - nLoop) < 1e-4f, "monetDriftNoise loops seamlessly at 120s");

        // 6. 校验 hash33 / getGtk / LRC / Sweep
        assertEquals(3299, MusicModels.hash33("ab"), "hash33 'ab'");
        assertEquals(177670, MusicModels.getGtk("a"), "getGtk 'a'");
        String lrc = "[ti:Test]\n[00:01.00]QQ音乐享有本翻译作品的著作权\n[00:10.00]First &#39;line&#39;\n[00:20.00]Love &amp; Peace\n";
        List<MusicModels.LyricLine> lines = MusicModels.parseLrc(lrc);
        assertEquals(2, lines.size(), "copyright noise line filtered out");
        float pMid = MusicModels.computeLineSweepProgress(lines, 0, 14400L, 60000L);
        assertTrue(pMid > 0.45f && pMid < 0.55f, "sweep progress ~0.5 at mid-span");

        System.out.println("RecordWallAndQQTest PASSED (192 reflow matrices + Infinite2D verified)");
    }
}
