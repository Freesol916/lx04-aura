package io.lx04.musicdeck;

import java.util.ArrayList;
import java.util.List;

/**
 * 完整移植自 Folia `blockTemplates.ts`、`blockReflows.ts`、`layout.ts` 与 `monetBackgroundDrift.ts` 的核心几何与动效引擎：
 * 1. 4 套无缝 12x8 Bento 模板 + 4 向镜像变换（二维相邻块模板永不重复）；
 * 2. 48 组精确覆盖 6x6 齿轮展开让位矩阵（BLOCK_REFLOWS）；
 * 3. `InfiniteGeometry`：支持上下左右无限二维平铺、O(1) 负象限命中测试与最近实例定位；
 * 4. Folia [0.22, 1, 0.36, 1] 缓出曲线与 Monet 双八度周期平滑漂移噪声。
 */
public final class RecordWallLayout {
    public static final int BLOCK_COLS = 12;
    public static final int BLOCK_ROWS = 8;
    public static final int SLOTS_PER_BLOCK = 12;
    public static final int EXPANDED_SPAN = 6;

    private static final double FIELD_ASPECT = 2.2;
    private static final int DRIFT_LATTICE_POINTS = 76;
    private static final float DRIFT_LOOP_SECONDS = 120f;

    /** 单块网格槽位定义 {x, y, cols, rows} */
    public static final class BlockSlot {
        public final int x;
        public final int y;
        public final int cols;
        public final int rows;

        public BlockSlot(int x, int y, int cols, int rows) {
            this.x = x;
            this.y = y;
            this.cols = cols;
            this.rows = rows;
        }
    }

    /** 无限二维网格命中的具体实例 */
    public static final class HitInstance {
        public final int absBlockCol;
        public final int absBlockRow;
        public final int slotIndex;
        public final int songIndex;
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;

        public HitInstance(
                int absBlockCol,
                int absBlockRow,
                int slotIndex,
                int songIndex,
                float left,
                float top,
                float right,
                float bottom) {
            this.absBlockCol = absBlockCol;
            this.absBlockRow = absBlockRow;
            this.slotIndex = slotIndex;
            this.songIndex = songIndex;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public float centerX() {
            return (left + right) * 0.5f;
        }

        public float centerY() {
            return (top + bottom) * 0.5f;
        }
    }

    /** 移植自 Folia `layout.ts` 的无限二维周期唱片墙几何描述 */
    public static final class InfiniteGeometry {
        public final int totalEntries;
        public final int blocksPerRow;
        public final int blockRows;
        public final int cellSlots;
        public final float cellPx;
        public final float gapPx;
        public final float blockWidth;
        public final float blockHeight;
        public final float cellWidth;
        public final float cellHeight;

        private InfiniteGeometry(
                int totalEntries,
                int blocksPerRow,
                int blockRows,
                float cellPx,
                float gapPx) {
            this.totalEntries = totalEntries;
            this.blocksPerRow = blocksPerRow;
            this.blockRows = blockRows;
            this.cellSlots = blocksPerRow * blockRows * SLOTS_PER_BLOCK;
            this.cellPx = cellPx;
            this.gapPx = gapPx;
            this.blockWidth = BLOCK_COLS * cellPx;
            this.blockHeight = BLOCK_ROWS * cellPx;
            this.cellWidth = blocksPerRow * blockWidth;
            this.cellHeight = blockRows * blockHeight;
        }

        public int resolveSongIndex(int absBlockCol, int absBlockRow, int slotIndex) {
            if (totalEntries <= 0) {
                return 0;
            }
            int localCol = floorMod(absBlockCol, blocksPerRow);
            int localRow = floorMod(absBlockRow, blockRows);
            int cellSlot = (localRow * blocksPerRow + localCol) * SLOTS_PER_BLOCK + slotIndex;
            return floorMod(cellSlot, totalEntries);
        }

        /** 按无限坐标所在周期块选取二维模板（支持负坐标与 6x6 展开） */
        public BlockSlot[] getBlockSlotsAt(int absBlockCol, int absBlockRow, int expandedSlot) {
            int localCol = floorMod(absBlockCol, blocksPerRow);
            int localRow = floorMod(absBlockRow, blockRows);
            return RecordWallLayout.getBlockSlots(localCol, localRow, expandedSlot);
        }

        /** 零分配计算单个槽位在无限二维世界中的 [left, top, right, bottom] */
        public void computeSlotWorldRect(int absBlockCol, int absBlockRow, BlockSlot slot, float[] outRect4) {
            float halfGap = gapPx * 0.5f;
            float blockL = absBlockCol * blockWidth;
            float blockT = absBlockRow * blockHeight;
            outRect4[0] = blockL + slot.x * cellPx + halfGap;
            outRect4[1] = blockT + slot.y * cellPx + halfGap;
            outRect4[2] = blockL + (slot.x + slot.cols) * cellPx - halfGap;
            outRect4[3] = blockT + (slot.y + slot.rows) * cellPx - halfGap;
        }

        /** O(1) 精确命中测试，支持正负象限及展开块 */
        public HitInstance hitTestInfinite(
                float worldX,
                float worldY,
                int expBlockCol,
                int expBlockRow,
                int expSlot) {
            if (totalEntries <= 0 || blockWidth <= 0f || blockHeight <= 0f) {
                return null;
            }
            int absCol = (int) Math.floor(worldX / blockWidth);
            int absRow = (int) Math.floor(worldY / blockHeight);
            int activeExp = (absCol == expBlockCol && absRow == expBlockRow) ? expSlot : -1;
            BlockSlot[] slots = getBlockSlotsAt(absCol, absRow, activeExp);
            float[] buf = new float[4];
            for (int i = 0; i < slots.length; i++) {
                computeSlotWorldRect(absCol, absRow, slots[i], buf);
                if (worldX >= buf[0] && worldX <= buf[2] && worldY >= buf[1] && worldY <= buf[3]) {
                    int songIdx = resolveSongIndex(absCol, absRow, i);
                    return new HitInstance(absCol, absRow, i, songIdx, buf[0], buf[1], buf[2], buf[3]);
                }
            }
            return null;
        }

        /** 查找距离给定世界中心点 (worldCenterX, worldCenterY) 最近的曲目实例 */
        public HitInstance locateNearestInstance(int targetSongIndex, float worldCenterX, float worldCenterY) {
            if (totalEntries <= 0 || targetSongIndex < 0 || targetSongIndex >= totalEntries) {
                return null;
            }
            HitInstance best = null;
            double bestDistSq = Double.POSITIVE_INFINITY;
            float[] buf = new float[4];

            for (int cellSlot = targetSongIndex; cellSlot < cellSlots; cellSlot += totalEntries) {
                int blockInCell = cellSlot / SLOTS_PER_BLOCK;
                int localCol = blockInCell % blocksPerRow;
                int localRow = blockInCell / blocksPerRow;
                int slotIdx = cellSlot % SLOTS_PER_BLOCK;

                BlockSlot baseSlot = RecordWallLayout.getBlockSlots(localCol, localRow, -1)[slotIdx];
                computeSlotWorldRect(localCol, localRow, baseSlot, buf);
                float baseCx = (buf[0] + buf[2]) * 0.5f;
                float baseCy = (buf[1] + buf[3]) * 0.5f;

                int repeatX = Math.round((worldCenterX - baseCx) / cellWidth);
                int repeatY = Math.round((worldCenterY - baseCy) / cellHeight);
                int candCol = repeatX * blocksPerRow + localCol;
                int candRow = repeatY * blockRows + localRow;

                computeSlotWorldRect(candCol, candRow, baseSlot, buf);
                float cx = (buf[0] + buf[2]) * 0.5f;
                float cy = (buf[1] + buf[3]) * 0.5f;
                double dx = cx - worldCenterX;
                double dy = cy - worldCenterY;
                double distSq = dx * dx + dy * dy;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = new HitInstance(candCol, candRow, slotIdx, targetSongIndex, buf[0], buf[1], buf[2], buf[3]);
                }
            }
            return best;
        }
    }

    public static InfiniteGeometry createInfiniteGeometry(int totalEntries, float cellPx, float gapPx) {
        int safeEntries = Math.max(0, totalEntries);
        int blocks = Math.max(1, (safeEntries + SLOTS_PER_BLOCK - 1) / SLOTS_PER_BLOCK);
        int blocksPerRow = blocks <= 1
                ? 1
                : Math.max(1, (int) Math.round(Math.sqrt(FIELD_ASPECT * blocks * BLOCK_ROWS / (double) BLOCK_COLS)));
        int blockRows = (blocks + blocksPerRow - 1) / blocksPerRow;
        return new InfiniteGeometry(safeEntries, blocksPerRow, blockRows, cellPx, gapPx);
    }

    /** 渲染到画布上的单张唱片卡片 */
    public static final class WallTile {
        public final int songIndex;
        public final int col;
        public final int row;
        public final int colSpan;
        public final int rowSpan;
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;
        public final boolean hero;
        public final boolean expanded;

        public WallTile(
                int songIndex,
                int col,
                int row,
                int colSpan,
                int rowSpan,
                float left,
                float top,
                float right,
                float bottom,
                boolean expanded) {
            this.songIndex = songIndex;
            this.col = col;
            this.row = row;
            this.colSpan = colSpan;
            this.rowSpan = rowSpan;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.expanded = expanded;
            this.hero = expanded || (colSpan >= 3 && rowSpan >= 3);
        }

        public float width() {
            return right - left;
        }

        public float height() {
            return bottom - top;
        }
    }

    /** 完整拼贴结果 */
    public static final class LayoutResult {
        public final List<WallTile> tiles;
        public final float totalContentWidth;
        public final float totalContentHeight;

        public LayoutResult(List<WallTile> tiles, float totalContentWidth, float totalContentHeight) {
            this.tiles = tiles;
            this.totalContentWidth = totalContentWidth;
            this.totalContentHeight = totalContentHeight;
        }
    }

    /** 严格对齐 Folia blockTemplates.ts 的 4 套无缝 12x8 模板（每套均满铺 96 格） */
    public static final BlockSlot[][] TEMPLATES = new BlockSlot[][]{
            // 变体 0
            new BlockSlot[]{
                    s(0, 0, 3, 2), s(3, 0, 6, 4), s(9, 0, 3, 2), s(0, 2, 3, 2),
                    s(9, 2, 3, 4), s(0, 4, 4, 4), s(4, 4, 2, 2), s(6, 4, 3, 2),
                    s(4, 6, 2, 2), s(6, 6, 2, 2), s(8, 6, 2, 2), s(10, 6, 2, 2),
            },
            // 变体 1
            new BlockSlot[]{
                    s(0, 0, 2, 3), s(2, 0, 2, 3), s(4, 0, 2, 3), s(6, 0, 6, 4),
                    s(0, 3, 6, 2), s(6, 4, 2, 4), s(8, 4, 2, 4), s(10, 4, 2, 2),
                    s(0, 5, 2, 3), s(2, 5, 2, 3), s(4, 5, 2, 3), s(10, 6, 2, 2),
            },
            // 变体 2
            new BlockSlot[]{
                    s(0, 0, 6, 4), s(6, 0, 6, 3), s(6, 3, 4, 3), s(10, 3, 2, 2),
                    s(0, 4, 4, 2), s(4, 4, 2, 2), s(10, 5, 2, 3), s(0, 6, 2, 2),
                    s(2, 6, 2, 2), s(4, 6, 2, 2), s(6, 6, 2, 2), s(8, 6, 2, 2),
            },
            // 变体 3
            new BlockSlot[]{
                    s(0, 0, 2, 2), s(2, 0, 2, 2), s(4, 0, 4, 3), s(8, 0, 2, 4),
                    s(10, 0, 2, 4), s(0, 2, 2, 3), s(2, 2, 2, 2), s(4, 3, 4, 3),
                    s(2, 4, 2, 2), s(8, 4, 4, 4), s(0, 5, 2, 3), s(2, 6, 6, 2),
            }
    };

    /**
     * 1:1 移植自 Folia `blockReflows.ts` 的 48 组 6x6 齿轮展开让位矩阵。
     * 维度：[templateIdx (0..3)][expandedSlot (0..11)][slotIdx (0..11) * 4 + (x,y,cols,rows)]
     */
    private static final byte[][][] REFLOW_PACKED = new byte[][][]{
            // ==================== 变体 0 的 12 组让位表 ====================
            new byte[][]{
                    {0,0,6,6, 6,0,4,4, 10,0,2,2, 2,6,2,2, 10,2,2,4, 0,6,2,2, 4,6,2,2, 6,4,2,2, 6,6,2,2, 8,6,2,2, 8,4,2,2, 10,6,2,2},
                    {0,0,3,2, 3,0,6,6, 9,0,3,2, 0,2,3,2, 9,2,3,2, 0,4,3,2, 3,6,3,2, 6,6,2,2, 0,6,3,2, 8,6,2,2, 10,6,2,2, 9,4,3,2},
                    {0,0,3,2, 3,0,3,4, 6,0,6,6, 0,2,3,2, 10,6,2,2, 0,4,2,4, 4,4,2,2, 6,6,2,2, 4,6,2,2, 8,6,2,2, 2,6,2,2, 2,4,2,2},
                    {2,0,2,2, 4,0,6,2, 8,2,2,2, 0,2,6,6, 10,0,2,6, 0,0,2,2, 6,2,2,2, 6,4,2,2, 6,6,2,2, 8,6,2,2, 8,4,2,2, 10,6,2,2},
                    {0,0,3,2, 3,0,4,2, 10,0,2,2, 0,2,2,3, 6,2,6,6, 0,5,2,3, 2,4,2,2, 4,4,2,2, 4,6,2,2, 2,6,2,2, 7,0,3,2, 2,2,4,2},
                    {0,0,3,2, 5,0,4,2, 9,0,3,2, 3,0,2,2, 8,2,4,2, 0,2,6,6, 6,2,2,2, 6,4,2,2, 6,6,2,2, 8,4,2,4, 10,6,2,2, 10,4,2,2},
                    {0,0,4,2, 4,0,3,2, 9,0,3,2, 0,2,2,3, 10,2,2,2, 0,5,2,3, 4,2,6,6, 10,4,2,2, 2,6,2,2, 10,6,2,2, 7,0,2,2, 2,2,2,4},
                    {0,0,4,2, 4,0,4,2, 8,0,2,2, 0,2,2,3, 10,0,2,2, 0,5,2,3, 4,4,2,2, 6,2,6,6, 4,6,2,2, 2,6,2,2, 2,4,2,2, 2,2,4,2},
                    {0,0,4,2, 4,0,3,2, 9,0,3,2, 0,2,2,3, 10,2,2,2, 0,5,2,3, 2,2,2,4, 10,4,2,2, 4,2,6,6, 2,6,2,2, 10,6,2,2, 7,0,2,2},
                    {0,0,4,2, 4,0,4,2, 8,0,2,2, 0,2,2,3, 10,0,2,2, 0,5,2,3, 2,4,2,2, 4,4,2,2, 4,6,2,2, 6,2,6,6, 2,6,2,2, 2,2,4,2},
                    {0,0,4,2, 4,0,4,2, 8,0,2,2, 0,2,2,3, 10,0,2,2, 0,5,2,3, 2,4,2,2, 4,4,2,2, 4,6,2,2, 2,6,2,2, 6,2,6,6, 2,2,4,2},
                    {0,0,4,2, 4,0,4,2, 8,0,2,2, 0,2,2,3, 10,0,2,2, 0,5,2,3, 2,4,2,2, 4,4,2,2, 4,6,2,2, 2,6,2,2, 2,2,4,2, 6,2,6,6},
            },
            // ==================== 变体 1 的 12 组让位表 ====================
            new byte[][]{
                    {0,0,6,6, 6,0,2,2, 6,2,2,2, 8,0,4,4, 2,6,2,2, 6,4,2,4, 8,4,2,2, 10,4,2,2, 0,6,2,2, 4,6,2,2, 8,6,2,2, 10,6,2,2},
                    {0,0,2,3, 2,0,6,6, 8,2,4,2, 8,0,4,2, 0,3,2,2, 6,6,2,2, 8,4,2,4, 10,4,2,2, 0,5,2,3, 2,6,2,2, 4,6,2,2, 10,6,2,2},
                    {0,0,2,3, 2,0,2,3, 4,0,6,6, 10,0,2,4, 0,3,4,2, 6,6,2,2, 8,6,2,2, 10,4,2,2, 0,5,2,3, 2,5,2,3, 4,6,2,2, 10,6,2,2},
                    {0,0,2,3, 2,0,2,3, 4,0,2,4, 6,0,6,6, 0,3,4,2, 6,6,2,2, 8,6,2,2, 10,6,2,2, 0,5,2,3, 2,5,2,3, 4,6,2,2, 4,4,2,2},
                    {0,0,2,2, 2,0,2,2, 4,0,4,2, 8,0,4,4, 0,2,6,6, 6,4,2,2, 8,4,2,2, 10,4,2,2, 6,6,2,2, 6,2,2,2, 8,6,2,2, 10,6,2,2},
                    {0,0,2,4, 2,0,2,3, 4,0,4,2, 8,0,2,2, 2,3,2,2, 6,2,6,6, 4,4,2,2, 10,0,2,2, 0,4,2,4, 2,5,2,3, 4,6,2,2, 4,2,2,2},
                    {0,0,2,4, 2,0,2,3, 4,0,4,2, 8,0,2,2, 2,3,2,2, 4,4,2,2, 6,2,6,6, 10,0,2,2, 0,4,2,4, 2,5,2,3, 4,6,2,2, 4,2,2,2},
                    {0,0,2,4, 2,0,2,3, 4,0,4,2, 8,0,2,2, 2,3,2,2, 4,4,2,2, 4,6,2,2, 6,2,6,6, 0,4,2,4, 2,5,2,3, 4,2,2,2, 10,0,2,2},
                    {0,0,2,2, 4,0,2,2, 6,0,2,3, 8,0,4,4, 2,0,2,2, 6,6,2,2, 8,4,2,2, 10,4,2,2, 0,2,6,6, 6,3,2,3, 8,6,2,2, 10,6,2,2},
                    {0,0,2,2, 2,0,2,2, 4,0,4,2, 8,0,4,4, 0,2,2,2, 8,4,2,2, 8,6,2,2, 10,4,2,2, 0,6,2,2, 2,2,6,6, 0,4,2,2, 10,6,2,2},
                    {0,0,2,3, 2,0,2,4, 4,0,4,2, 8,0,4,2, 0,3,2,3, 2,4,2,2, 10,4,2,2, 10,2,2,2, 0,6,2,2, 2,6,2,2, 4,2,6,6, 10,6,2,2},
                    {0,0,2,4, 2,0,2,3, 4,0,4,2, 8,0,2,2, 2,3,2,2, 4,4,2,2, 4,6,2,2, 10,0,2,2, 0,4,2,4, 2,5,2,3, 4,2,2,2, 6,2,6,6},
            },
            // ==================== 变体 2 的 12 组让位表 ====================
            new byte[][]{
                    {0,0,6,6, 6,0,6,2, 8,2,2,4, 10,2,2,3, 0,6,2,2, 6,4,2,2, 10,5,2,3, 2,6,2,2, 4,6,2,2, 6,6,2,2, 8,6,2,2, 6,2,2,2},
                    {0,0,4,4, 6,0,6,6, 6,6,2,2, 8,6,2,2, 0,4,2,2, 4,4,2,2, 10,6,2,2, 0,6,2,2, 2,6,2,2, 4,6,2,2, 2,4,2,2, 4,0,2,4},
                    {0,0,4,4, 8,0,2,2, 6,2,6,6, 6,0,2,2, 0,4,2,2, 4,4,2,2, 10,0,2,2, 0,6,2,2, 2,6,2,2, 4,6,2,2, 2,4,2,2, 4,0,2,4},
                    {0,0,4,4, 8,0,2,2, 4,4,2,2, 6,2,6,6, 0,4,2,2, 4,2,2,2, 10,0,2,2, 0,6,2,2, 2,6,2,2, 4,6,2,2, 2,4,2,2, 4,0,4,2},
                    {2,0,4,2, 6,0,6,2, 6,4,2,2, 10,4,2,2, 0,2,6,6, 6,2,2,2, 10,6,2,2, 0,0,2,2, 6,6,2,2, 8,6,2,2, 8,4,2,2, 8,2,4,2},
                    {0,0,4,4, 8,0,2,2, 10,4,2,2, 10,2,2,2, 0,4,2,2, 4,2,6,6, 10,6,2,2, 0,6,2,2, 2,6,2,2, 2,4,2,2, 4,0,4,2, 10,0,2,2},
                    {0,0,4,4, 8,0,2,2, 4,4,2,2, 10,0,2,2, 0,4,2,2, 4,2,2,2, 6,2,6,6, 0,6,2,2, 2,6,2,2, 4,6,2,2, 2,4,2,2, 4,0,4,2},
                    {0,0,4,2, 6,0,6,2, 6,4,2,2, 10,2,2,3, 4,0,2,2, 6,2,2,2, 10,5,2,3, 0,2,6,6, 6,6,2,2, 8,6,2,2, 8,4,2,2, 8,2,2,2},
                    {0,0,6,2, 6,0,6,2, 8,4,2,2, 10,2,2,2, 0,4,2,2, 0,2,2,2, 10,6,2,2, 0,6,2,2, 2,2,6,6, 8,6,2,2, 8,2,2,2, 10,4,2,2},
                    {0,0,4,4, 8,0,2,2, 10,4,2,2, 10,2,2,2, 0,4,2,2, 2,4,2,2, 10,6,2,2, 0,6,2,2, 2,6,2,2, 4,2,6,6, 4,0,4,2, 10,0,2,2},
                    {0,0,4,4, 8,0,2,2, 4,4,2,2, 6,0,2,2, 0,4,2,2, 2,4,2,2, 10,0,2,2, 0,6,2,2, 2,6,2,2, 4,6,2,2, 6,2,6,6, 4,0,2,4},
                    {0,0,4,4, 8,0,2,2, 4,4,2,2, 4,0,4,2, 0,4,2,2, 4,2,2,2, 10,0,2,2, 0,6,2,2, 2,6,2,2, 4,6,2,2, 2,4,2,2, 6,2,6,6},
            },
            // ==================== 变体 3 的 12 组让位表 ====================
            new byte[][]{
                    {0,0,6,6, 6,2,2,2, 6,0,2,2, 8,0,2,6, 10,0,2,2, 0,6,2,2, 6,6,2,2, 6,4,2,2, 8,6,2,2, 10,2,2,6, 2,6,2,2, 4,6,2,2},
                    {0,0,2,2, 2,0,6,6, 8,0,2,3, 8,3,2,3, 10,0,2,4, 0,2,2,2, 6,6,2,2, 4,6,2,2, 8,6,2,2, 10,4,2,4, 0,4,2,4, 2,6,2,2},
                    {0,0,2,2, 2,0,2,3, 4,0,6,6, 10,0,2,2, 10,2,2,3, 0,2,2,2, 2,3,2,2, 4,6,6,2, 0,4,2,2, 10,5,2,3, 0,6,2,2, 2,5,2,3},
                    {0,0,2,2, 2,0,2,2, 4,0,2,4, 6,0,6,6, 7,6,2,2, 0,2,2,4, 2,2,2,2, 4,4,2,2, 2,4,2,4, 9,6,3,2, 0,6,2,2, 4,6,3,2},
                    {0,0,2,2, 2,0,2,2, 4,0,2,4, 7,6,2,2, 6,0,6,6, 0,2,2,4, 2,2,2,2, 4,4,2,2, 2,4,2,4, 9,6,3,2, 0,6,2,2, 4,6,3,2},
                    {3,0,2,2, 6,2,2,2, 5,0,2,2, 8,2,2,3, 9,0,3,2, 0,2,6,6, 7,0,2,2, 6,4,2,2, 8,5,2,3, 10,2,2,6, 0,0,3,2, 6,6,2,2},
                    {0,0,2,2, 2,0,2,2, 4,0,6,2, 8,2,2,2, 10,0,2,3, 0,2,2,3, 2,2,6,6, 8,4,2,2, 10,3,2,2, 10,5,2,3, 0,5,2,3, 8,6,2,2},
                    {0,0,2,3, 2,0,2,2, 4,0,3,2, 7,0,3,2, 10,0,2,6, 0,3,2,2, 2,2,2,2, 4,2,6,6, 2,4,2,2, 10,6,2,2, 0,5,2,3, 2,6,2,2},
                    {0,0,2,2, 2,0,2,2, 4,0,6,2, 8,2,2,2, 10,0,2,3, 0,2,2,3, 10,3,2,2, 8,4,2,2, 2,2,6,6, 10,5,2,3, 0,5,2,3, 8,6,2,2},
                    {0,0,2,2, 2,0,3,2, 5,0,3,2, 8,0,2,2, 10,0,2,2, 0,2,2,3, 2,2,2,2, 4,2,2,6, 2,4,2,2, 6,2,6,6, 0,5,2,3, 2,6,2,2},
                    {2,0,3,2, 6,2,2,2, 5,0,3,2, 8,0,4,3, 10,3,2,2, 0,0,2,2, 8,3,2,3, 6,4,2,2, 8,6,2,2, 10,5,2,3, 0,2,6,6, 6,6,2,2},
                    {0,0,2,2, 2,0,4,2, 6,0,2,2, 8,0,2,4, 10,0,2,3, 0,2,2,2, 0,4,2,2, 8,4,2,2, 10,3,2,3, 8,6,4,2, 0,6,2,2, 2,2,6,6},
            }
    };

    private RecordWallLayout() {
    }

    private static BlockSlot s(int x, int y, int cols, int rows) {
        return new BlockSlot(x, y, cols, rows);
    }

    public static int floorMod(int a, int b) {
        int r = a % b;
        return r < 0 ? r + b : r;
    }

    /** 对齐 Folia mixBlockCoords */
    private static int mixBlockCoords(int blockColumn, int blockRow) {
        int value = (blockColumn * 0x9e3779b1) ^ (blockRow * 0x85ebca6b);
        value = (value ^ (value >>> 15)) * 0x2c1b3c6d;
        value ^= (value >>> 12);
        return value;
    }

    /** 获取给定模板与反射方向下的静止/展开槽位 */
    public static BlockSlot[] getOrientedSlots(int templateIdx, int reflection, int expandedSlot) {
        int t = floorMod(templateIdx, TEMPLATES.length);
        int ref = floorMod(reflection, 4);
        boolean mirrorX = (ref == 1 || ref == 3);
        boolean mirrorY = (ref == 2 || ref == 3);

        BlockSlot[] out = new BlockSlot[SLOTS_PER_BLOCK];
        if (expandedSlot >= 0 && expandedSlot < SLOTS_PER_BLOCK) {
            byte[] packed = REFLOW_PACKED[t][expandedSlot];
            for (int i = 0; i < SLOTS_PER_BLOCK; i++) {
                int bx = packed[i * 4];
                int by = packed[i * 4 + 1];
                int bc = packed[i * 4 + 2];
                int br = packed[i * 4 + 3];
                int nx = mirrorX ? (BLOCK_COLS - bx - bc) : bx;
                int ny = mirrorY ? (BLOCK_ROWS - by - br) : by;
                out[i] = new BlockSlot(nx, ny, bc, br);
            }
        } else {
            BlockSlot[] base = TEMPLATES[t];
            for (int i = 0; i < SLOTS_PER_BLOCK; i++) {
                BlockSlot slot = base[i];
                int nx = mirrorX ? (BLOCK_COLS - slot.x - slot.cols) : slot.x;
                int ny = mirrorY ? (BLOCK_ROWS - slot.y - slot.rows) : slot.y;
                out[i] = new BlockSlot(nx, ny, slot.cols, slot.rows);
            }
        }
        return out;
    }

    /** 对齐 Folia blockTemplates.ts getBlockOrientation: (col + row * 2) % 4 保证上下左右相邻块永不撞模板 */
    public static BlockSlot[] getBlockSlots(int blockColumn, int blockRow, int expandedSlot) {
        int templateIdx = floorMod(blockColumn + blockRow * 2, TEMPLATES.length);
        int reflection = floorMod(mixBlockCoords(blockColumn, blockRow), 4);
        return getOrientedSlots(templateIdx, reflection, expandedSlot);
    }

    public static BlockSlot[] getBlockSlots(int blockColumn, int expandedSlot) {
        return getBlockSlots(blockColumn, 0, expandedSlot);
    }

    public static BlockSlot[] getBlockSlots(int blockColumn) {
        return getBlockSlots(blockColumn, 0, -1);
    }

    public static LayoutResult build(int songCount, float cellPx, float gapPx, float originX, float originY) {
        return build(songCount, -1, cellPx, gapPx, originX, originY);
    }

    public static LayoutResult build(
            int songCount,
            int expandedSongIndex,
            float cellPx,
            float gapPx,
            float originX,
            float originY) {
        List<WallTile> tiles = new ArrayList<WallTile>(Math.max(0, songCount));
        if (songCount <= 0 || cellPx <= 0f) {
            return new LayoutResult(tiles, 0f, 0f);
        }

        int expandedBlock = (expandedSongIndex >= 0 && expandedSongIndex < songCount)
                ? (expandedSongIndex / SLOTS_PER_BLOCK) : -1;
        int expandedSlotInBlock = (expandedBlock >= 0)
                ? (expandedSongIndex % SLOTS_PER_BLOCK) : -1;

        float halfGap = gapPx * 0.5f;
        float maxRight = originX;
        int totalBlocks = (songCount + SLOTS_PER_BLOCK - 1) / SLOTS_PER_BLOCK;

        for (int b = 0; b < totalBlocks; b++) {
            int expSlot = (b == expandedBlock) ? expandedSlotInBlock : -1;
            BlockSlot[] block = getBlockSlots(b, 0, expSlot);
            int startIdx = b * SLOTS_PER_BLOCK;
            int endIdx = Math.min(songCount, startIdx + SLOTS_PER_BLOCK);
            for (int i = startIdx; i < endIdx; i++) {
                int slotIdx = i - startIdx;
                BlockSlot slot = block[slotIdx];
                int absCol = b * BLOCK_COLS + slot.x;
                int absRow = slot.y;

                float left = originX + absCol * cellPx + halfGap;
                float top = originY + absRow * cellPx + halfGap;
                float right = originX + (absCol + slot.cols) * cellPx - halfGap;
                float bottom = originY + (absRow + slot.rows) * cellPx - halfGap;

                boolean isExp = (i == expandedSongIndex);
                WallTile tile = new WallTile(i, absCol, absRow, slot.cols, slot.rows, left, top, right, bottom, isExp);
                tiles.add(tile);
                if (right + halfGap > maxRight) {
                    maxRight = right + halfGap;
                }
            }
        }

        float totalW = Math.max(0f, maxRight - originX);
        float totalH = BLOCK_ROWS * cellPx;
        return new LayoutResult(tiles, totalW, totalH);
    }

    public static int hitTest(List<WallTile> tiles, float contentX, float contentY) {
        if (tiles == null || tiles.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < tiles.size(); i++) {
            WallTile t = tiles.get(i);
            if (contentX >= t.left && contentX <= t.right && contentY >= t.top && contentY <= t.bottom) {
                return t.songIndex;
            }
        }
        return -1;
    }

    public static float computeCenterScrollX(WallTile tile, float viewportWidth, float totalContentWidth, float originX) {
        if (tile == null || totalContentWidth <= viewportWidth) {
            return 0f;
        }
        float tileCenterRelative = ((tile.left + tile.right) * 0.5f) - originX;
        float desired = tileCenterRelative - viewportWidth * 0.5f;
        float maxScroll = Math.max(0f, totalContentWidth - viewportWidth);
        if (desired < 0f) {
            return 0f;
        }
        return Math.min(maxScroll, desired);
    }

    /** 拟合 Folia `LatticePoster.tsx` 的 [0.22, 1, 0.36, 1] 五次缓出曲线 */
    public static float easeOutFolia(float t) {
        if (t <= 0f) {
            return 0f;
        }
        if (t >= 1f) {
            return 1f;
        }
        float inv = 1f - t;
        return 1f - (inv * inv * inv * inv);
    }

    /** 移植自 Folia `monetBackgroundDrift.ts` 的双八度无缝周期平滑噪声，返回值位于 [-1, 1] */
    public static float monetDriftNoise(float timeSec, float seed) {
        float phase = (timeSec / DRIFT_LOOP_SECONDS) * DRIFT_LATTICE_POINTS;
        float base = periodicNoise(phase, DRIFT_LATTICE_POINTS, seed);
        float detail = periodicNoise(phase * 2f, DRIFT_LATTICE_POINTS * 2, seed + 17.31f);
        float v = (base * 0.68f + detail * 0.32f) * 2f - 1f;
        return Math.max(-1f, Math.min(1f, v));
    }

    private static float periodicNoise(float t, int points, float seed) {
        int cell = (int) Math.floor(t);
        float frac = t - cell;
        float smooth = frac * frac * (3f - 2f * frac);
        float from = latticeHash(floorMod(cell, points), seed);
        float to = latticeHash(floorMod(cell + 1, points), seed);
        return from + (to - from) * smooth;
    }

    private static float latticeHash(int lattice, float seed) {
        double v = Math.sin(lattice * 127.1 + seed * 311.7) * 43758.5453;
        return (float) (v - Math.floor(v));
    }
}
