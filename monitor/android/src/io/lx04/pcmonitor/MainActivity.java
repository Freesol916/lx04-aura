package io.lx04.pcmonitor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * LX04 800x480 原生 Canvas PC 硬件监控副屏 v1.1。
 * 统一极简玻璃视觉：曜石底纹、22px 磨砂玻璃卡片、去双语/教程冗余文字与缓存渐变 Shader。
 */
public final class MainActivity extends Activity implements MonitorState.Listener {
    private static final int PAGE_DASHBOARD = 0;
    private static final int PAGE_BARS = 1;
    private static final float BASE_W = 800f;
    private static final float BASE_H = 480f;

    private MonitorCanvasView canvasView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int currentPage = PAGE_DASHBOARD;

    private final Runnable uiTicker = new Runnable() {
        @Override
        public void run() {
            if (canvasView != null) {
                boolean animating = canvasView.stepAnimation();
                canvasView.invalidate();
                handler.postDelayed(this, animating ? 36L : 1000L);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveMode();
        canvasView = new MonitorCanvasView(this);
        setContentView(canvasView);
        handleIntentExtras(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntentExtras(intent);
    }

    private void handleIntentExtras(Intent intent) {
        if (intent == null) {
            return;
        }
        String page = intent.getStringExtra("page");
        if ("bars".equals(page)) {
            currentPage = PAGE_BARS;
        } else if ("dashboard".equals(page)) {
            currentPage = PAGE_DASHBOARD;
        }
        if (canvasView != null) {
            canvasView.invalidate();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveMode();
        MonitorState.getInstance().addListener(this);
        handler.removeCallbacks(uiTicker);
        handler.post(uiTicker);
    }

    @Override
    protected void onPause() {
        MonitorState.getInstance().removeListener(this);
        handler.removeCallbacks(uiTicker);
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    @Override
    public void onMonitorUpdated() {
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (canvasView != null) {
                    canvasView.invalidate();
                    handler.removeCallbacks(uiTicker);
                    handler.post(uiTicker);
                }
            }
        });
    }

    private void applyImmersiveMode() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }

    private void setPage(int page) {
        if (currentPage != page) {
            currentPage = page;
            if (canvasView != null) {
                canvasView.invalidate();
            }
        }
    }

    private void showControlDialog() {
        String[] items = new String[]{
                currentPage == PAGE_DASHBOARD ? "切换为：大字总览" : "切换为：仪表盘",
                "亮度：低",
                "亮度：中",
                "亮度：高",
                "返回小爱桌面"
        };
        new AlertDialog.Builder(this)
                .setTitle("硬件监控")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            setPage(currentPage == PAGE_DASHBOARD ? PAGE_BARS : PAGE_DASHBOARD);
                        } else if (which == 1) {
                            applyBrightness(0.18f);
                        } else if (which == 2) {
                            applyBrightness(0.55f);
                        } else if (which == 3) {
                            applyBrightness(0.95f);
                        } else if (which == 4) {
                            Intent home = new Intent(Intent.ACTION_MAIN);
                            home.addCategory(Intent.CATEGORY_HOME);
                            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(home);
                        }
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void applyBrightness(float level) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = level;
        getWindow().setAttributes(lp);
    }

    private final class MonitorCanvasView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcFgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface tfMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Typeface tfLight = Typeface.create("sans-serif-light", Typeface.NORMAL);

        private final RectF segOuterRect = new RectF(556f, 12f, 758f, 46f);
        private final RectF tabDashRect = new RectF(559f, 15f, 657f, 43f);
        private final RectF tabBarsRect = new RectF(657f, 15f, 755f, 43f);
        private final RectF tabDashHit = new RectF(552f, 4f, 657f, 58f);
        private final RectF tabBarsHit = new RectF(657f, 4f, 762f, 58f);
        private final RectF tempRect = new RectF();
        private final Path cpuPath = new Path();
        private final Path cpuFillPath = new Path();
        private final Path gpuPath = new Path();
        private final Path gpuFillPath = new Path();

        private final float[] cpuHistBuf = new float[MonitorState.HISTORY_CAPACITY];
        private final float[] gpuHistBuf = new float[MonitorState.HISTORY_CAPACITY];
        private final SimpleDateFormat clockFmt = new SimpleDateFormat("HH:mm", Locale.US);

        private final LinearGradient bgShader = new LinearGradient(0f, 0f, 0f, BASE_H, 0xFF07090E, 0xFF0C1018, Shader.TileMode.CLAMP);
        private final SweepGradient cpuGaugeShader = new SweepGradient(142f, 144f,
                new int[]{0xFF0A84FF, 0xFF5AC8FA, 0xFF0A84FF}, new float[]{0f, 0.7f, 1f});
        private final SweepGradient gpuCoolShader = new SweepGradient(406f, 144f,
                new int[]{0xFFBF5AF2, 0xFFFF375F, 0xFFBF5AF2}, new float[]{0f, 0.7f, 1f});
        private final SweepGradient gpuHotShader = new SweepGradient(406f, 144f,
                new int[]{0xFFFF9F0A, 0xFFFF453A, 0xFFFF9F0A}, new float[]{0f, 0.7f, 1f});
        private final LinearGradient cpuAreaShader = new LinearGradient(0f, 304f, 0f, 416f, 0x3338BDF8, 0x00000000, Shader.TileMode.CLAMP);
        private final LinearGradient gpuAreaShader = new LinearGradient(0f, 304f, 0f, 416f, 0x2DFF375F, 0x00000000, Shader.TileMode.CLAMP);

        private float animCpu = 0f;
        private float animGpu = 0f;
        private float animRam = 0f;

        private float downX = 0f;
        private float downY = 0f;
        private boolean longPressTriggered = false;
        private final int touchSlop;
        private final Runnable longPressTask = new Runnable() {
            @Override
            public void run() {
                longPressTriggered = true;
                showControlDialog();
            }
        };

        MonitorCanvasView(Activity activity) {
            super(activity);
            touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();

            cardPaint.setStyle(Paint.Style.FILL);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(1.1f);

            arcBgPaint.setStyle(Paint.Style.STROKE);
            arcBgPaint.setStrokeWidth(14f);
            arcBgPaint.setStrokeCap(Paint.Cap.ROUND);
            arcBgPaint.setColor(0xFF1F2534);

            arcFgPaint.setStyle(Paint.Style.STROKE);
            arcFgPaint.setStrokeWidth(14f);
            arcFgPaint.setStrokeCap(Paint.Cap.ROUND);

            arcGlowPaint.setStyle(Paint.Style.STROKE);
            arcGlowPaint.setStrokeWidth(22f);
            arcGlowPaint.setStrokeCap(Paint.Cap.ROUND);

            gridPaint.setStyle(Paint.Style.STROKE);
            gridPaint.setStrokeWidth(1f);
            gridPaint.setColor(0x22FFFFFF);
            gridPaint.setPathEffect(new DashPathEffect(new float[]{4f, 6f}, 0f));

            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(2.6f);
            linePaint.setStrokeJoin(Paint.Join.ROUND);
            linePaint.setStrokeCap(Paint.Cap.ROUND);

            fillPaint.setStyle(Paint.Style.FILL);
        }

        boolean stepAnimation() {
            MonitorState.Sample sample = MonitorState.getInstance().getLatest();
            if (sample == null) {
                return false;
            }
            float dCpu = sample.cpuPct - animCpu;
            float dGpu = sample.gpuPct - animGpu;
            float dRam = sample.ramPct - animRam;
            animCpu += dCpu * 0.28f;
            animGpu += dGpu * 0.28f;
            animRam += dRam * 0.28f;
            if (Math.abs(dCpu) < 0.25f) animCpu = sample.cpuPct;
            if (Math.abs(dGpu) < 0.25f) animGpu = sample.gpuPct;
            if (Math.abs(dRam) < 0.25f) animRam = sample.ramPct;
            return Math.abs(sample.cpuPct - animCpu) >= 0.25f
                    || Math.abs(sample.gpuPct - animGpu) >= 0.25f
                    || Math.abs(sample.ramPct - animRam) >= 0.25f;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float sx = event.getX() * (BASE_W / Math.max(1, getWidth()));
            float sy = event.getY() * (BASE_H / Math.max(1, getHeight()));

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = sx;
                    downY = sy;
                    longPressTriggered = false;
                    handler.removeCallbacks(longPressTask);
                    handler.postDelayed(longPressTask, 550L);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.hypot(sx - downX, sy - downY) > touchSlop) {
                        handler.removeCallbacks(longPressTask);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    handler.removeCallbacks(longPressTask);
                    if (longPressTriggered) {
                        return true;
                    }
                    float dx = sx - downX;
                    if (Math.abs(dx) > 75f) {
                        setPage(currentPage == PAGE_DASHBOARD ? PAGE_BARS : PAGE_DASHBOARD);
                        return true;
                    }
                    if (tabDashHit.contains(sx, sy)) {
                        setPage(PAGE_DASHBOARD);
                    } else if (tabBarsHit.contains(sx, sy)) {
                        setPage(PAGE_BARS);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPressTask);
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            canvas.save();
            canvas.scale(w / BASE_W, h / BASE_H);

            bgPaint.setShader(bgShader);
            canvas.drawRect(0f, 0f, BASE_W, BASE_H, bgPaint);
            bgPaint.setShader(null);

            long nowMs = System.currentTimeMillis();
            MonitorState.Sample sample = MonitorState.getInstance().getLatest();
            boolean stale = MonitorState.getInstance().isStale(nowMs);

            drawTopBar(canvas, sample, stale, nowMs);

            if (currentPage == PAGE_DASHBOARD) {
                drawDashboard(canvas, sample);
            } else {
                drawBarsOverview(canvas, sample);
            }

            canvas.restore();
        }

        private void drawGlassCard(Canvas canvas, float l, float t, float r, float b) {
            tempRect.set(l, t, r, b);
            cardPaint.setAlpha(255);
            cardPaint.setColor(0xFF141822);
            canvas.drawRoundRect(tempRect, 22f, 22f, cardPaint);

            cardPaint.setColor(0x18FFFFFF);
            canvas.drawRect(l + 24f, t + 1f, r - 24f, t + 2f, cardPaint);

            borderPaint.setColor(0x16FFFFFF);
            canvas.drawRoundRect(tempRect, 22f, 22f, borderPaint);
            cardPaint.setAlpha(255);
        }

        private void drawTopBar(Canvas canvas, MonitorState.Sample sample, boolean stale, long nowMs) {
            int dotColor = sample == null ? 0xFF565E70 : (stale ? 0xFFFF9F0A : 0xFF30D158);
            textPaint.setStyle(Paint.Style.FILL);
            textPaint.setColor(dotColor);
            canvas.drawCircle(26f, 29f, 4.5f, textPaint);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(17.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF5F7FA);
            String title;
            if (sample == null) {
                title = "离线";
            } else if (stale) {
                title = sample.hostName + " · 离线";
            } else {
                title = sample.hostName + " · " + sample.gpuName;
            }
            canvas.drawText(title, 40f, 35f, textPaint);

            textPaint.setTypeface(tfLight);
            textPaint.setTextSize(19f);
            textPaint.setColor(0xFF8E95A5);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(clockFmt.format(new Date(nowMs)), 536f, 36f, textPaint);

            drawSegmentedTabs(canvas);
        }

        private void drawSegmentedTabs(Canvas canvas) {
            cardPaint.setColor(0xFF141822);
            canvas.drawRoundRect(segOuterRect, 17f, 17f, cardPaint);
            borderPaint.setColor(0x18FFFFFF);
            canvas.drawRoundRect(segOuterRect, 17f, 17f, borderPaint);

            RectF activeRect = (currentPage == PAGE_DASHBOARD) ? tabDashRect : tabBarsRect;
            cardPaint.setColor(0xFFF2F4F8);
            canvas.drawRoundRect(activeRect, 14f, 14f, cardPaint);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(13.5f);
            textPaint.setTextAlign(Paint.Align.CENTER);

            textPaint.setColor(currentPage == PAGE_DASHBOARD ? 0xFF0B0E14 : 0xFF8E95A5);
            canvas.drawText("仪表", tabDashRect.centerX(), tabDashRect.centerY() + 4.8f, textPaint);

            textPaint.setColor(currentPage == PAGE_BARS ? 0xFF0B0E14 : 0xFF8E95A5);
            canvas.drawText("总览", tabBarsRect.centerX(), tabBarsRect.centerY() + 4.8f, textPaint);
        }

        private void drawDashboard(Canvas canvas, MonitorState.Sample sample) {
            drawGlassCard(canvas, 16f, 58f, 268f, 252f);
            drawGauge(
                    canvas, 142f, 144f, 58f, animCpu, "CPU",
                    sample == null ? "--" : sample.cpuName,
                    cpuGaugeShader, 0xFF5AC8FA, 0x220A84FF
            );

            drawGlassCard(canvas, 280f, 58f, 532f, 252f);
            boolean hotGpu = sample != null && sample.gpuTempC >= 75f;
            String gpuSub;
            if (sample == null) {
                gpuSub = "--";
            } else if (!sample.gpuAvailable) {
                gpuSub = "休眠";
            } else {
                gpuSub = String.format(Locale.US, "%.0f° · %.0fW · %.1f/%.0fG",
                        sample.gpuTempC, sample.gpuPowerW, sample.gpuVramUsedGb, sample.gpuVramTotalGb);
            }
            drawGauge(
                    canvas, 406f, 144f, 58f, animGpu, "GPU", gpuSub,
                    hotGpu ? gpuHotShader : gpuCoolShader,
                    hotGpu ? 0xFFFF9F0A : 0xFFFF375F,
                    hotGpu ? 0x24FF453A : 0x22FF375F
            );

            drawHistoryChart(canvas, sample);
            drawSideCards(canvas, sample);
        }

        private void drawGauge(
                Canvas canvas,
                float cx,
                float cy,
                float r,
                float pct,
                String label,
                String subLabel,
                SweepGradient fgShader,
                int labelColor,
                int glowColor) {
            tempRect.set(cx - r, cy - r, cx + r, cy + r);
            canvas.drawArc(tempRect, 145f, 250f, false, arcBgPaint);

            float sweep = Math.max(2f, 250f * (Math.max(0f, Math.min(100f, pct)) / 100f));
            arcGlowPaint.setColor(glowColor);
            canvas.drawArc(tempRect, 145f, sweep, false, arcGlowPaint);

            arcFgPaint.setShader(fgShader);
            canvas.drawArc(tempRect, 145f, sweep, false, arcFgPaint);
            arcFgPaint.setShader(null);

            textPaint.setTypeface(tfLight);
            textPaint.setTextSize(38f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFF5F7FA);
            canvas.drawText(Math.round(pct) + "%", cx, cy + 8f, textPaint);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(12.5f);
            textPaint.setColor(labelColor);
            canvas.drawText(label, cx, cy + 28f, textPaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(12.5f);
            textPaint.setColor(0xFF8E95A5);
            canvas.drawText(subLabel, cx, cy + 92f, textPaint);
        }

        private void drawHistoryChart(Canvas canvas, MonitorState.Sample sample) {
            drawGlassCard(canvas, 16f, 264f, 532f, 434f);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(14f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF2F4F8);
            canvas.drawText("负载趋势", 32f, 288f, textPaint);

            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setTextSize(12.5f);
            textPaint.setColor(0xFF5AC8FA);
            canvas.drawText(String.format(Locale.US, "CPU %.0f%%", sample == null ? 0f : sample.cpuPct), 430f, 288f, textPaint);
            textPaint.setColor(0xFFFF375F);
            canvas.drawText(String.format(Locale.US, "GPU %.0f%%", sample == null ? 0f : sample.gpuPct), 514f, 288f, textPaint);

            float gx0 = 44f;
            float gx1 = 514f;
            float gy0 = 304f;
            float gy1 = 416f;

            canvas.drawLine(gx0, gy0, gx1, gy0, gridPaint);
            canvas.drawLine(gx0, (gy0 + gy1) * 0.5f, gx1, (gy0 + gy1) * 0.5f, gridPaint);
            canvas.drawLine(gx0, gy1, gx1, gy1, gridPaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(10f);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFF565E70);
            canvas.drawText("100", gx0 - 5f, gy0 + 4f, textPaint);
            canvas.drawText("50", gx0 - 5f, (gy0 + gy1) * 0.5f + 4f, textPaint);
            canvas.drawText("0", gx0 - 5f, gy1 + 4f, textPaint);

            int count = MonitorState.getInstance().copyHistory(cpuHistBuf, gpuHistBuf);
            if (count < 2) {
                return;
            }

            drawCurve(canvas, cpuHistBuf, count, gx0, gy0, gx1, gy1, 0xFF5AC8FA, cpuAreaShader, cpuPath, cpuFillPath);
            drawCurve(canvas, gpuHistBuf, count, gx0, gy0, gx1, gy1, 0xFFFF375F, gpuAreaShader, gpuPath, gpuFillPath);
        }

        private void drawCurve(
                Canvas canvas,
                float[] data,
                int count,
                float x0,
                float y0,
                float x1,
                float y1,
                int strokeColor,
                LinearGradient areaShader,
                Path linePath,
                Path areaPath) {
            linePath.reset();
            areaPath.reset();
            float stepX = (x1 - x0) / Math.max(1, MonitorState.HISTORY_CAPACITY - 1);
            float startOffset = x1 - (count - 1) * stepX;

            float lastX = startOffset;
            float lastY = y1;
            for (int i = 0; i < count; i++) {
                float px = startOffset + i * stepX;
                float py = y1 - (data[i] / 100f) * (y1 - y0);
                if (i == 0) {
                    linePath.moveTo(px, py);
                    areaPath.moveTo(px, y1);
                    areaPath.lineTo(px, py);
                } else {
                    linePath.lineTo(px, py);
                    areaPath.lineTo(px, py);
                }
                lastX = px;
                lastY = py;
            }
            areaPath.lineTo(lastX, y1);
            areaPath.close();

            fillPaint.setShader(areaShader);
            canvas.drawPath(areaPath, fillPaint);
            fillPaint.setShader(null);

            linePaint.setColor(strokeColor);
            canvas.drawPath(linePath, linePaint);

            textPaint.setStyle(Paint.Style.FILL);
            textPaint.setColor(strokeColor);
            canvas.drawCircle(lastX, lastY, 4f, textPaint);
        }

        private void drawSideCards(Canvas canvas, MonitorState.Sample sample) {
            float l = 544f;
            float r = 760f;

            // 1. 内存
            drawGlassCard(canvas, l, 58f, r, 143f);
            drawMiniCardHeader(canvas, l, 79f, "内存", sample == null ? "--%" : Math.round(animRam) + "%", 0xFF5AC8FA);
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(16f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF5F7FA);
            String ramText = sample == null ? "-- / -- GB" : String.format(Locale.US, "%.1f / %.1f GB", sample.ramUsedGb, sample.ramTotalGb);
            canvas.drawText(ramText, l + 16f, 107f, textPaint);
            drawMiniProgressBar(canvas, l + 16f, 121f, r - 16f, 127f, animRam / 100f, 0xFF5AC8FA);

            // 2. 网络
            drawGlassCard(canvas, l, 155f, r, 240f);
            drawMiniCardHeader(canvas, l, 176f, "网络", "", 0xFF5AC8FA);
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(15.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFF5AC8FA);
            canvas.drawText("↓ " + formatSpeed(sample == null ? 0f : sample.netRxKbps), l + 16f, 202f, textPaint);
            textPaint.setColor(0xFFFF375F);
            canvas.drawText("↑ " + formatSpeed(sample == null ? 0f : sample.netTxKbps), l + 16f, 224f, textPaint);

            // 3. 供电
            drawGlassCard(canvas, l, 252f, r, 337f);
            String batBadge = sample == null ? "" : (sample.acOnline ? "AC" : "BAT");
            int batColor = sample != null && sample.acOnline ? 0xFF30D158 : 0xFFFF9F0A;
            drawMiniCardHeader(canvas, l, 273f, "电池", batBadge, batColor);
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(16f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF5F7FA);
            String pwrText;
            float batRatio = 1f;
            if (sample == null) {
                pwrText = "--";
            } else if (sample.batteryPct < 0) {
                pwrText = "市电供电";
            } else {
                batRatio = sample.batteryPct / 100f;
                pwrText = String.format(Locale.US, "%d%%", sample.batteryPct);
            }
            canvas.drawText(pwrText, l + 16f, 301f, textPaint);
            drawMiniProgressBar(canvas, l + 16f, 315f, r - 16f, 321f, batRatio, batColor);

            // 4. 音箱温度
            drawGlassCard(canvas, l, 349f, r, 434f);
            int lxColor = sample != null && sample.lx04TempC >= 75f ? 0xFFFF9F0A : 0xFF8E95A5;
            drawMiniCardHeader(canvas, l, 370f, "音箱", "", lxColor);
            textPaint.setTypeface(tfLight);
            textPaint.setTextSize(26f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(sample != null && sample.lx04TempC >= 75f ? 0xFFFF9F0A : 0xFFF5F7FA);
            String lxTemp = (sample == null || sample.lx04TempC <= 0f)
                    ? "--°"
                    : String.format(Locale.US, "%.1f°", sample.lx04TempC);
            canvas.drawText(lxTemp, l + 16f, 412f, textPaint);
        }

        private void drawMiniCardHeader(Canvas canvas, float left, float y, String title, String badge, int badgeColor) {
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(12.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFF8E95A5);
            canvas.drawText(title, left + 16f, y, textPaint);

            if (!badge.isEmpty()) {
                textPaint.setTextAlign(Paint.Align.RIGHT);
                textPaint.setColor(badgeColor);
                canvas.drawText(badge, 760f - 16f, y, textPaint);
            }
        }

        private void drawMiniProgressBar(Canvas canvas, float l, float t, float r, float b, float ratio, int color) {
            tempRect.set(l, t, r, b);
            cardPaint.setColor(0xFF1E2434);
            canvas.drawRoundRect(tempRect, 3f, 3f, cardPaint);

            float clamped = Math.max(0f, Math.min(1f, ratio));
            if (clamped > 0.01f) {
                tempRect.set(l, t, l + (r - l) * clamped, b);
                cardPaint.setColor(color);
                canvas.drawRoundRect(tempRect, 3f, 3f, cardPaint);
            }
        }

        private void drawBarsOverview(Canvas canvas, MonitorState.Sample sample) {
            float l = 16f;
            float r = 760f;
            float rowH = 66f;
            float gap = 10f;
            float top = 60f;

            float cpuVal = sample == null ? 0f : animCpu;
            float gpuVal = sample == null ? 0f : animGpu;
            float ramVal = sample == null ? 0f : animRam;
            float vramVal = (sample == null || sample.gpuVramTotalGb <= 0f)
                    ? 0f
                    : Math.min(100f, (sample.gpuVramUsedGb * 100f) / sample.gpuVramTotalGb);

            drawBigBarRow(canvas, l, top, r, rowH, "CPU",
                    sample == null ? "--" : sample.cpuName, cpuVal, 0xFF5AC8FA);

            drawBigBarRow(canvas, l, top + (rowH + gap), r, rowH, "GPU",
                    sample == null ? "--" : String.format(Locale.US, "%s · %.0f° · %.0fW", sample.gpuName, sample.gpuTempC, sample.gpuPowerW),
                    gpuVal, 0xFFFF375F);

            drawBigBarRow(canvas, l, top + 2 * (rowH + gap), r, rowH, "内存",
                    sample == null ? "-- / -- GB" : String.format(Locale.US, "%.1f / %.1f GB", sample.ramUsedGb, sample.ramTotalGb),
                    ramVal, 0xFF0A84FF);

            drawBigBarRow(canvas, l, top + 3 * (rowH + gap), r, rowH, "显存",
                    sample == null ? "-- / -- GB" : String.format(Locale.US, "%.2f / %.1f GB", sample.gpuVramUsedGb, sample.gpuVramTotalGb),
                    vramVal, 0xFFBF5AF2);

            float row5Top = top + 4 * (rowH + gap);
            drawGlassCard(canvas, l, row5Top, r, row5Top + rowH);
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(18f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFF5AC8FA);
            canvas.drawText("↓ " + formatSpeed(sample == null ? 0f : sample.netRxKbps), 34f, row5Top + 40f, textPaint);

            textPaint.setColor(0xFFFF375F);
            canvas.drawText("↑ " + formatSpeed(sample == null ? 0f : sample.netTxKbps), 220f, row5Top + 40f, textPaint);

            textPaint.setColor(0xFF30D158);
            String bat = (sample == null || sample.batteryPct < 0) ? "电池 --" : ("电池 " + sample.batteryPct + "%");
            canvas.drawText(bat, 420f, row5Top + 40f, textPaint);

            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFFFFD60A);
            String lx = (sample == null || sample.lx04TempC <= 0f)
                    ? "音箱 --°"
                    : String.format(Locale.US, "音箱 %.1f°", sample.lx04TempC);
            canvas.drawText(lx, r - 20f, row5Top + 40f, textPaint);
        }

        private void drawBigBarRow(
                Canvas canvas,
                float l,
                float t,
                float r,
                float h,
                String title,
                String sub,
                float pct,
                int barColor) {
            drawGlassCard(canvas, l, t, r, t + h);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(19f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF5F7FA);
            canvas.drawText(title, l + 20f, t + 29f, textPaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(12.5f);
            textPaint.setColor(0xFF8E95A5);
            canvas.drawText(sub, l + 20f, t + 50f, textPaint);

            float barL = 270f;
            float barR = 626f;
            float barT = t + 24f;
            float barB = t + 42f;
            tempRect.set(barL, barT, barR, barB);
            cardPaint.setColor(0xFF1E2434);
            canvas.drawRoundRect(tempRect, 9f, 9f, cardPaint);

            float fillW = (barR - barL) * Math.max(0f, Math.min(1f, pct / 100f));
            if (fillW > 2f) {
                tempRect.set(barL, barT, barL + fillW, barB);
                cardPaint.setColor(barColor);
                canvas.drawRoundRect(tempRect, 9f, 9f, cardPaint);
            }

            textPaint.setTypeface(tfLight);
            textPaint.setTextSize(32f);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFFFFFFFF);
            canvas.drawText(Math.round(pct) + "%", r - 20f, t + 44f, textPaint);
        }

        private String formatSpeed(float kbps) {
            if (kbps >= 1024f) {
                return String.format(Locale.US, "%.1f MB/s", kbps / 1024f);
            }
            return String.format(Locale.US, "%.0f KB/s", kbps);
        }
    }
}
