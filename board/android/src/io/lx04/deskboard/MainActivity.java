package io.lx04.deskboard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * LX04 800x480 原生 Canvas 天气与待办立牌 v1.1 (Apple Weather + Reminders 极简风格)。
 */
public final class MainActivity extends Activity implements BoardState.Listener {
    private static final float BASE_W = 800f;
    private static final float BASE_H = 480f;

    private BoardCanvasView boardView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private File actionFile;
    private File actionTmpFile;

    private final Runnable clockTicker = new Runnable() {
        @Override
        public void run() {
            if (boardView != null) {
                boardView.invalidate();
            }
            handler.postDelayed(this, 15000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveMode();
        BoardReceiver.restoreFromCache(this);

        File filesDir = getExternalFilesDir(null);
        if (filesDir != null) {
            filesDir.mkdirs();
            actionFile = new File(filesDir, "action.json");
            actionTmpFile = new File(filesDir, "action.json.tmp");
            seedActionSeq();
        }

        boardView = new BoardCanvasView(this);
        setContentView(boardView);
    }

    private void seedActionSeq() {
        if (actionFile == null || !actionFile.exists()) {
            return;
        }
        try {
            byte[] buf = new byte[(int) Math.min(512, actionFile.length())];
            FileInputStream fis = new FileInputStream(actionFile);
            int n = fis.read(buf);
            fis.close();
            if (n > 0) {
                JSONObject obj = new JSONObject(new String(buf, 0, n, StandardCharsets.UTF_8));
                BoardState.getInstance().seedActionSeq(obj.optLong("seq", 0L));
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveMode();
        BoardState.getInstance().addListener(this);
        handler.removeCallbacks(clockTicker);
        handler.post(clockTicker);
    }

    @Override
    protected void onPause() {
        BoardState.getInstance().removeListener(this);
        handler.removeCallbacks(clockTicker);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdown();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    @Override
    public void onBoardUpdated() {
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (boardView != null) {
                    boardView.invalidate();
                }
            }
        });
    }

    private void onTodoTapped(BoardState.TodoItem item) {
        long now = System.currentTimeMillis();
        final BoardState.TodoItem updated = BoardState.getInstance().toggleTodoLocal(item.id, now);
        if (updated == null) {
            return;
        }
        BoardReceiver.updateTodoInCache(this, updated.id, updated.done);
        if (actionFile == null) {
            return;
        }
        final long seq = BoardState.getInstance().nextActionSeq();
        final String actionJson = BoardState.buildToggleActionJson(updated.id, updated.done, seq, now);
        ioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    FileOutputStream fos = new FileOutputStream(actionTmpFile, false);
                    fos.write(actionJson.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                    fos.close();
                    actionTmpFile.renameTo(actionFile);
                } catch (Exception ignored) {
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

    private void showSettingsMenu() {
        String[] options = new String[]{
                "亮度：低",
                "亮度：中",
                "亮度：高",
                "前往控制中心",
                "返回小爱桌面"
        };
        new AlertDialog.Builder(this)
                .setTitle("天气与待办")
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) applyBrightness(0.18f);
                        else if (which == 1) applyBrightness(0.55f);
                        else if (which == 2) applyBrightness(0.95f);
                        else if (which == 3) {
                            try {
                                Intent i = new Intent();
                                i.setComponent(new ComponentName("io.lx04.streamdeck", "io.lx04.streamdeck.MainActivity"));
                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(i);
                            } catch (Exception ignored) {
                            }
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

    private final class BoardCanvasView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF tempRect = new RectF();
        private final RectF[] todoRects = new RectF[BoardState.MAX_TODOS];
        private final Calendar cal = Calendar.getInstance();
        private final String[] weekCn = new String[]{"", "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};
        private final Path checkPath = new Path();

        private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface tfMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Typeface tfLight = Typeface.create("sans-serif-light", Typeface.NORMAL);

        private final LinearGradient bgGrad = new LinearGradient(0f, 0f, BASE_W, BASE_H, 0xFF07090E, 0xFF0C1018, Shader.TileMode.CLAMP);
        private final RadialGradient auraGrad = new RadialGradient(160f, 140f, 320f, 0x220A84FF, 0x00000000, Shader.TileMode.CLAMP);

        private float downX = 0f;
        private float downY = 0f;
        private boolean longPressed = false;
        private final int touchSlop;
        private final Runnable longPressTask = new Runnable() {
            @Override
            public void run() {
                longPressed = true;
                showSettingsMenu();
            }
        };

        BoardCanvasView(Activity activity) {
            super(activity);
            touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(1.1f);

            for (int i = 0; i < BoardState.MAX_TODOS; i++) {
                float top = 124f + i * 50f;
                todoRects[i] = new RectF(372f, top, 744f, top + 44f);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float sx = event.getX() * (BASE_W / Math.max(1, getWidth()));
            float sy = event.getY() * (BASE_H / Math.max(1, getHeight()));

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = sx;
                    downY = sy;
                    longPressed = false;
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
                    if (longPressed) {
                        return true;
                    }
                    BoardState.Snapshot snap = BoardState.getInstance().getLatest();
                    if (snap != null) {
                        List<BoardState.TodoItem> list = snap.todos;
                        for (int i = 0; i < Math.min(list.size(), todoRects.length); i++) {
                            if (todoRects[i].contains(sx, sy)) {
                                onTodoTapped(list.get(i));
                                return true;
                            }
                        }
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

            paint.setStyle(Paint.Style.FILL);
            paint.setShader(bgGrad);
            canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);
            paint.setShader(auraGrad);
            canvas.drawCircle(160f, 140f, 320f, paint);
            paint.setShader(null);

            long nowMs = System.currentTimeMillis();
            BoardState.Snapshot snap = BoardState.getInstance().getLatest();
            boolean stale = BoardState.getInstance().isStale(nowMs);

            drawTopBar(canvas, snap, stale, nowMs);
            drawWeatherColumn(canvas, snap);
            drawTodoColumn(canvas, snap);

            canvas.restore();
        }

        private void drawTopBar(Canvas canvas, BoardState.Snapshot snap, boolean stale, long nowMs) {
            cal.setTimeInMillis(nowMs);
            String dateStr = String.format(
                    Locale.US,
                    "%d月%d日 %s · %02d:%02d",
                    cal.get(Calendar.MONTH) + 1,
                    cal.get(Calendar.DAY_OF_MONTH),
                    weekCn[cal.get(Calendar.DAY_OF_WEEK)],
                    cal.get(Calendar.HOUR_OF_DAY),
                    cal.get(Calendar.MINUTE)
            );
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(17.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF5F7FA);
            canvas.drawText(dateStr, 22f, 35f, textPaint);

            int dotColor = (snap == null) ? 0xFF565E70 : (stale ? 0xFFFF9F0A : 0xFF30D158);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(dotColor);
            String rightLabel = (snap == null || snap.weather == null) ? "待接入" : snap.weather.city;

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(15f);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFF8E95A5);
            float textW = textPaint.measureText(rightLabel);
            canvas.drawCircle(756f - textW - 12f, 29f, 4.2f, paint);
            canvas.drawText(rightLabel, 756f, 34f, textPaint);
        }

        private void drawGlassCard(Canvas canvas, float l, float t, float r, float b) {
            tempRect.set(l, t, r, b);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF141822);
            canvas.drawRoundRect(tempRect, 24f, 24f, paint);

            paint.setColor(0x18FFFFFF);
            canvas.drawRect(l + 24f, t + 1f, r - 24f, t + 2f, paint);

            borderPaint.setStrokeWidth(1.0f);
            borderPaint.setColor(0x16FFFFFF);
            canvas.drawRoundRect(tempRect, 24f, 24f, borderPaint);
        }

        private void drawWeatherColumn(Canvas canvas, BoardState.Snapshot snap) {
            drawGlassCard(canvas, 16f, 58f, 344f, 434f);

            BoardState.WeatherData w = snap == null ? null : snap.weather;
            if (w == null) {
                textPaint.setTypeface(tfLight);
                textPaint.setTextSize(22f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFF8E95A5);
                canvas.drawText("--°", 180f, 240f, textPaint);
                return;
            }

            drawWeatherIcon(canvas, w.icon, 92f, 136f, 1.0f);

            textPaint.setTypeface(tfLight);
            textPaint.setTextSize(64f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFFFFFFF);
            canvas.drawText(Math.round(w.tempC) + "°", 168f, 148f, textPaint);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(18f);
            textPaint.setColor(0xFF5AC8FA);
            canvas.drawText(w.desc, 172f, 180f, textPaint);

            drawMetricMini(canvas, 30f, 214f, 126f, 284f, "体感", Math.round(w.apparentC) + "°", 0xFFFFD60A);
            drawMetricMini(canvas, 134f, 214f, 230f, 284f, "湿度", w.humidity + "%", 0xFF5AC8FA);
            drawMetricMini(canvas, 238f, 214f, 330f, 284f, "风速", Math.round(w.windKmh) + "km/h", 0xFF30D158);

            List<BoardState.DayForecast> fc = w.forecast;
            for (int i = 0; i < Math.min(3, fc.size()); i++) {
                BoardState.DayForecast d = fc.get(i);
                float fl = 30f + i * 102f;
                float fr = fl + 96f;
                tempRect.set(fl, 300f, fr, 418f);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFF1A202E);
                canvas.drawRoundRect(tempRect, 16f, 16f, paint);

                float fcx = (fl + fr) * 0.5f;
                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(13.5f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFF8E95A5);
                canvas.drawText(d.label, fcx, 323f, textPaint);

                drawWeatherIcon(canvas, d.icon, fcx, 355f, 0.46f);

                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(13.5f);
                textPaint.setColor(0xFFF5F7FA);
                canvas.drawText(d.tMax + "°/" + d.tMin + "°", fcx, 404f, textPaint);
            }
        }

        private void drawMetricMini(Canvas canvas, float l, float t, float r, float b, String label, String value, int valColor) {
            tempRect.set(l, t, r, b);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF1A202E);
            canvas.drawRoundRect(tempRect, 16f, 16f, paint);

            float cx = (l + r) * 0.5f;
            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(12f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFF8E95A5);
            canvas.drawText(label, cx, t + 24f, textPaint);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(16.5f);
            textPaint.setColor(valColor);
            canvas.drawText(value, cx, t + 52f, textPaint);
        }

        private void drawWeatherIcon(Canvas canvas, String iconKey, float cx, float cy, float scale) {
            canvas.save();
            canvas.translate(cx, cy);
            canvas.scale(scale, scale);

            if ("sun".equals(iconKey)) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x36FFD60A);
                canvas.drawCircle(0f, 0f, 36f, paint);
                paint.setColor(0xFFFFD60A);
                canvas.drawCircle(0f, 0f, 24f, paint);
            } else if ("partly_cloudy".equals(iconKey)) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFD60A);
                canvas.drawCircle(-12f, -10f, 17f, paint);
                drawCloudShape(canvas, 4f, 8f, 0xFFF2F4F8);
            } else if ("rain".equals(iconKey)) {
                drawCloudShape(canvas, 0f, -4f, 0xFFE2E8F0);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(4f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setColor(0xFF5AC8FA);
                canvas.drawLine(-16f, 20f, -22f, 34f, paint);
                canvas.drawLine(0f, 20f, -6f, 34f, paint);
                canvas.drawLine(16f, 20f, 10f, 34f, paint);
                paint.setStrokeCap(Paint.Cap.BUTT);
            } else if ("snow".equals(iconKey)) {
                drawCloudShape(canvas, 0f, -4f, 0xFFF2F4F8);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFBAE6FD);
                canvas.drawCircle(-14f, 26f, 4f, paint);
                canvas.drawCircle(0f, 30f, 4f, paint);
                canvas.drawCircle(14f, 26f, 4f, paint);
            } else if ("storm".equals(iconKey)) {
                drawCloudShape(canvas, 0f, -6f, 0xFF94A3B8);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFD60A);
                Path bolt = new Path();
                bolt.moveTo(2f, 10f);
                bolt.lineTo(-10f, 24f);
                bolt.lineTo(0f, 24f);
                bolt.lineTo(-6f, 38f);
                bolt.lineTo(12f, 20f);
                bolt.lineTo(2f, 20f);
                bolt.close();
                canvas.drawPath(bolt, paint);
            } else if ("fog".equals(iconKey)) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(5f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setColor(0xFF8E95A5);
                canvas.drawLine(-26f, -12f, 26f, -12f, paint);
                canvas.drawLine(-32f, 0f, 24f, 0f, paint);
                canvas.drawLine(-20f, 12f, 30f, 12f, paint);
                paint.setStrokeCap(Paint.Cap.BUTT);
            } else {
                drawCloudShape(canvas, 0f, 4f, 0xFFE2E8F0);
            }
            canvas.restore();
        }

        private void drawCloudShape(Canvas canvas, float ox, float oy, int color) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            canvas.drawCircle(ox - 12f, oy + 2f, 16f, paint);
            canvas.drawCircle(ox + 8f, oy - 4f, 19f, paint);
            tempRect.set(ox - 28f, oy, ox + 28f, oy + 18f);
            canvas.drawRoundRect(tempRect, 9f, 9f, paint);
        }

        private void drawTodoColumn(Canvas canvas, BoardState.Snapshot snap) {
            drawGlassCard(canvas, 356f, 58f, 760f, 434f);

            List<BoardState.TodoItem> list = snap == null ? null : snap.todos;
            int total = list == null ? 0 : list.size();
            int doneCount = 0;
            if (list != null) {
                for (int i = 0; i < total; i++) {
                    if (list.get(i).done) doneCount++;
                }
            }

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(19.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF5F7FA);
            canvas.drawText("待办", 376f, 90f, textPaint);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(15f);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(doneCount == total && total > 0 ? 0xFF30D158 : 0xFF5AC8FA);
            canvas.drawText(doneCount + " / " + total, 742f, 90f, textPaint);

            tempRect.set(376f, 104f, 742f, 108.5f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF1E2434);
            canvas.drawRoundRect(tempRect, 2.25f, 2.25f, paint);
            if (total > 0 && doneCount > 0) {
                float ratio = (float) doneCount / (float) total;
                tempRect.set(376f, 104f, 376f + (742f - 376f) * ratio, 108.5f);
                paint.setColor(0xFF30D158);
                canvas.drawRoundRect(tempRect, 2.25f, 2.25f, paint);
            }

            if (list == null || list.isEmpty()) {
                textPaint.setTypeface(tfLight);
                textPaint.setTextSize(18f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFF565E70);
                canvas.drawText("暂无待办", 558f, 260f, textPaint);
                return;
            }

            for (int i = 0; i < Math.min(list.size(), todoRects.length); i++) {
                BoardState.TodoItem item = list.get(i);
                RectF row = todoRects[i];
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(item.done ? 0xFF10141E : 0xFF1A202E);
                canvas.drawRoundRect(row, 14f, 14f, paint);

                // Apple Reminders 风格圆形勾选圈
                float checkCx = row.left + 22f;
                float checkCy = row.centerY();
                if (item.done) {
                    paint.setColor(0xFF30D158);
                    canvas.drawCircle(checkCx, checkCy, 10f, paint);

                    borderPaint.setColor(0xFFFFFFFF);
                    borderPaint.setStrokeCap(Paint.Cap.ROUND);
                    borderPaint.setStrokeWidth(2.4f);
                    checkPath.reset();
                    checkPath.moveTo(checkCx - 4.5f, checkCy + 0.5f);
                    checkPath.lineTo(checkCx - 1f, checkCy + 4f);
                    checkPath.lineTo(checkCx + 5f, checkCy - 3.5f);
                    canvas.drawPath(checkPath, borderPaint);
                    borderPaint.setStrokeCap(Paint.Cap.BUTT);
                    borderPaint.setStrokeWidth(1.0f);
                } else {
                    borderPaint.setStrokeWidth(1.6f);
                    borderPaint.setColor(0xFF5AC8FA);
                    canvas.drawCircle(checkCx, checkCy, 9.5f, borderPaint);
                    borderPaint.setStrokeWidth(1.0f);
                }

                // 低饱和半透明胶囊标签
                int tagBg = pickTagBg(item.tag, item.done);
                int tagFg = pickTagFg(item.tag, item.done);
                tempRect.set(row.right - 66f, row.centerY() - 11f, row.right - 10f, row.centerY() + 11f);
                paint.setColor(tagBg);
                canvas.drawRoundRect(tempRect, 11f, 11f, paint);
                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(11f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(tagFg);
                canvas.drawText(item.tag, tempRect.centerX(), tempRect.centerY() + 4f, textPaint);

                float textX = row.left + 44f;
                float maxTextW = (row.right - 74f) - textX;
                textPaint.setTypeface(item.done ? tfRegular : tfMedium);
                textPaint.setTextSize(15f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(item.done ? 0xFF565E70 : 0xFFF5F7FA);
                textPaint.setStrikeThruText(item.done);
                String ellipsized = TextUtils.ellipsize(item.text, textPaint, maxTextW, TextUtils.TruncateAt.END).toString();
                canvas.drawText(ellipsized, textX, row.centerY() + 5f, textPaint);
                textPaint.setStrikeThruText(false);
            }
        }

        private int pickTagBg(String tag, boolean done) {
            if (done) return 0xFF181D29;
            if ("项目".equals(tag)) return 0x2E0A84FF;
            if ("学习".equals(tag)) return 0x2EBF5AF2;
            if ("工作".equals(tag)) return 0x2E5AC8FA;
            if ("运动".equals(tag)) return 0x2E30D158;
            return 0x2EFF9F0A;
        }

        private int pickTagFg(String tag, boolean done) {
            if (done) return 0xFF565E70;
            if ("项目".equals(tag)) return 0xFF64D2FF;
            if ("学习".equals(tag)) return 0xFFDA8FFF;
            if ("工作".equals(tag)) return 0xFF5AC8FA;
            if ("运动".equals(tag)) return 0xFF30D158;
            return 0xFFFFD60A;
        }
    }
}
