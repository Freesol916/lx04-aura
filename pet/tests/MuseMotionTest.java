package io.lx04.codexpet;

public final class MuseMotionTest {
    static void check(boolean value, String description) {
        if (!value) {
            throw new AssertionError(description);
        }
    }

    static void checkNear(float actual, float expected, float eps, String description) {
        if (Math.abs(actual - expected) > eps) {
            throw new AssertionError(description + " (actual=" + actual + ", expected=" + expected + ")");
        }
    }

    public static void main(String[] args) {
        int cols = MuseMotion.COLS;
        int rows = MuseMotion.ROWS;
        float[] verts = new float[(cols + 1) * (rows + 1) * 2];

        float left = 40f, top = 20f, w = 200f, h = 240f, neckYN = 0.28f;

        // 1. 振幅全为 0 时，顶点必须严格对齐规则网格
        MuseMotion.computeVerts(verts, cols, rows, left, top, w, h, 3.7f, 0f, 0f, 0f, neckYN, 0f);
        for (int r = 0; r <= rows; r++) {
            for (int c = 0; c <= cols; c++) {
                int idx = (r * (cols + 1) + c) * 2;
                float ex = left + (c / (float) cols) * w;
                float ey = top + (r / (float) rows) * h;
                checkNear(verts[idx], ex, 1e-3f, "零振幅下 X 坐标应为规则网格");
                checkNear(verts[idx + 1], ey, 1e-3f, "零振幅下 Y 坐标应为规则网格");
            }
        }

        // 2. 非零振幅且任意时间 t 下，底行顶点锚定不动
        float[] times = new float[]{0.2f, 1.1f, 2.75f, 4.9f, 9.3f};
        for (float t : times) {
            MuseMotion.computeVerts(verts, cols, rows, left, top, w, h, t, 8f, 0.02f, 4.0f, neckYN, 6f);
            for (int c = 0; c <= cols; c++) {
                int idx = (rows * (cols + 1) + c) * 2;
                float ex = left + (c / (float) cols) * w;
                float ey = top + h;
                checkNear(verts[idx], ex, 0.05f, "底行 X 在 t=" + t + " 应保持不动");
                checkNear(verts[idx + 1], ey, 0.05f, "底行 Y 在 t=" + t + " 应保持不动");
            }
        }

        // 3. 输出数组长度不足必须抛出 IllegalArgumentException
        boolean threw = false;
        try {
            MuseMotion.computeVerts(new float[verts.length - 1], cols, rows, left, top, w, h, 0f, 0f, 0f, 0f, neckYN, 0f);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "顶点数组太小时应抛出 IllegalArgumentException");

        // 4. 状态参数校验：thinking 点头幅度高于 idle，offline 时间倍率 < 1
        float[] idleP = MuseMotion.stateParams("idle");
        float[] thinkP = MuseMotion.stateParams("thinking");
        float[] offlineP = MuseMotion.stateParams("offline");
        check(thinkP[2] > idleP[2], "thinking 的点头角度应大于 idle");
        check(offlineP[4] < 1.0f, "offline 的时间倍速应小于 1");

        // 5. 顶部中心点位移上界校验（受摇摆幅度与点头绕颈旋转控制）
        float swayPx = 6f, nodDeg = 3.5f;
        float topCenterBaseX = left + 0.5f * w;
        float topCenterBaseY = top;
        double nodRad = Math.toRadians(nodDeg);
        float maxNodX = (float) (neckYN * h * Math.sin(nodRad)) + 2f;
        float maxNodY = (float) (neckYN * h * (1.0 - Math.cos(nodRad))) + h * 0.02f + 2f;
        int topCenterIdx = (cols / 2) * 2;
        for (float t : times) {
            MuseMotion.computeVerts(verts, cols, rows, left, top, w, h, t, swayPx, 0.015f, nodDeg, neckYN, 5f);
            float dx = Math.abs(verts[topCenterIdx] - topCenterBaseX);
            float dy = Math.abs(verts[topCenterIdx + 1] - topCenterBaseY);
            check(dx <= swayPx + maxNodX, "顶部中心点水平位移超界: dx=" + dx);
            check(dy <= maxNodY, "顶部中心点垂直位移超界: dy=" + dy);
        }

        System.out.println("MuseMotion: 5 behavior checks passed.");
    }
}
