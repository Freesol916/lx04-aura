package io.lx04.codexpet;

/**
 * 纯 Java 实现的半身立绘 6×10 网格形变动画计算器（不依赖 android.* 包）。
 * 通过整体摇摆、胸腔起伏呼吸、颈部以上微点头及两侧发丝飘动，模拟轻量 Live2D 效果。
 */
final class MuseMotion {
    static final int COLS = 6;
    static final int ROWS = 10;

    private MuseMotion() {
    }

    /**
     * 计算 (cols+1)*(rows+1) 个网格顶点的屏幕坐标。
     *
     * @param out       输出顶点数组，长度至少为 (cols + 1) * (rows + 1) * 2
     * @param cols      水平网格列数
     * @param rows      垂直网格行数
     * @param left      立绘包围框左边界（px）
     * @param top       立绘包围框上边界（px）
     * @param w         立绘宽度（px）
     * @param h         立绘高度（px）
     * @param t         已缩放的时间（秒）
     * @param swayPx    顶部最大左右摇摆像素幅度
     * @param breath    呼吸纵向伸缩系数
     * @param nodDeg    头部微点摆动角度（度）
     * @param neckYN    颈部枢轴归一化 Y 坐标 (0..1)
     * @param flutterPx 发丝边缘横向飘动像素幅度
     */
    static void computeVerts(
            float[] out,
            int cols,
            int rows,
            float left,
            float top,
            float w,
            float h,
            float t,
            float swayPx,
            float breath,
            float nodDeg,
            float neckYN,
            float flutterPx
    ) {
        int needed = (cols + 1) * (rows + 1) * 2;
        if (out == null || out.length < needed) {
            throw new IllegalArgumentException("顶点输出数组长度不足，需要 " + needed);
        }

        float bottom = top + h;
        float pivX = left + 0.5f * w;
        float pivY = top + neckYN * h;
        double bs = breath * Math.sin(t * 2.1);
        double swayOffset = Math.sin(t * 1.25) * swayPx;
        double nodBaseRad = Math.toRadians(nodDeg * Math.sin(t * 0.9));
        float edge0 = neckYN + 0.06f;
        float edge1 = neckYN - 0.04f;
        float edgeSpan = edge1 - edge0;

        int idx = 0;
        for (int r = 0; r <= rows; r++) {
            float v = r / (float) rows;
            float lever = (float) Math.pow(1.0 - v, 1.35);
            double chestDiff = (v - (neckYN + 0.12)) / 0.10;
            double chest = Math.exp(-(chestDiff * chestDiff));

            float s = (v - edge0) / edgeSpan;
            if (s < 0f) s = 0f;
            else if (s > 1f) s = 1f;
            float nodWgt = s * s * (3f - 2f * s);
            double nodAng = nodBaseRad * nodWgt;
            double cosA = Math.cos(nodAng);
            double sinA = Math.sin(nodAng);

            double flutterVert = Math.sin(Math.PI * v);
            float baseY = top + v * h;
            float breathY = bottom - (bottom - baseY) * (float) (1.0 + bs);

            for (int c = 0; c <= cols; c++) {
                float u = c / (float) cols;
                float x = left + u * w;
                float y = breathY;

                x += (float) (swayOffset * lever);
                x += (u - 0.5f) * w * 0.8f * (float) (bs * chest);

                if (nodWgt > 0f && nodAng != 0.0) {
                    float rx = x - pivX;
                    float ry = y - pivY;
                    x = pivX + (float) (rx * cosA - ry * sinA);
                    y = pivY + (float) (rx * sinA + ry * cosA);
                }

                float edge = (Math.abs(u - 0.5f) - 0.22f) / 0.28f;
                if (edge < 0f) edge = 0f;
                else if (edge > 1f) edge = 1f;
                if (edge > 0f && flutterPx != 0f) {
                    double wave = Math.sin(t * 2.7 + v * 5.0 + (u < 0.5f ? 0.0 : 1.7));
                    x += (float) (wave * flutterPx * edge * flutterVert);
                }

                out[idx++] = x;
                out[idx++] = y;
            }
        }
    }

    /**
     * 返回指定 AI 状态对应的动作参数：
     * {swayFrac(×h), breath, nodDeg, flutterFrac(×w), timeScale}。
     */
    static float[] stateParams(String state) {
        if ("thinking".equals(state)) {
            return new float[]{0.006f, 0.008f, 3.5f, 0.006f, 0.8f};
        }
        if ("working".equals(state) || "organizing".equals(state)) {
            return new float[]{0.010f, 0.014f, 1.0f, 0.016f, 1.8f};
        }
        if ("waiting".equals(state)) {
            return new float[]{0.020f, 0.010f, 2.5f, 0.012f, 1.3f};
        }
        if ("completed".equals(state)) {
            return new float[]{0.014f, 0.016f, 2.0f, 0.020f, 1.5f};
        }
        if ("error".equals(state)) {
            return new float[]{0.004f, 0.006f, 0.5f, 0.004f, 1.0f};
        }
        if ("offline".equals(state) || "paused".equals(state)) {
            return new float[]{0.004f, 0.006f, 0.6f, 0.004f, 0.4f};
        }
        return new float[]{0.012f, 0.010f, 1.2f, 0.010f, 1.0f};
    }
}
