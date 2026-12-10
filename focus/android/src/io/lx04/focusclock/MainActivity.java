package io.lx04.focusclock;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 纯离线翻页时钟与番茄钟专注屏 v1.1 (Apple StandBy 极简美学，去冗余底栏与提示语)。
 */
public final class MainActivity extends Activity {
    private static final int PAGE_CLOCK = 0;
    private static final int PAGE_POMODORO = 1;
    private static final float BASE_W = 800f;
    private static final float BASE_H = 480f;
    private static final String PREFS_NAME = "lx04_focus_prefs";

    private FocusCanvasView canvasView;
    private final FocusTimer timer = new FocusTimer();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService audioExecutor = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat dayKeyFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);

    private int currentPage = PAGE_CLOCK;
    private boolean use24Hour = true;
    private boolean nightWarmMode = false;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            String today = dayKeyFmt.format(new Date());
            boolean completedNow = timer.tick(System.currentTimeMillis(), today);
            if (completedNow) {
                saveTodayStats();
                playGentleChime();
            }
            if (canvasView != null) {
                boolean animating = canvasView.stepAnimations();
                canvasView.invalidate();
                long delayMs;
                if (animating) {
                    delayMs = 35L;
                } else if (currentPage == PAGE_POMODORO && timer.getState() == FocusTimer.STATE_RUNNING) {
                    delayMs = 250L;
                } else {
                    delayMs = 500L;
                }
                handler.postDelayed(this, delayMs);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveMode();
        loadPrefs();

        canvasView = new FocusCanvasView(this);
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
        String mode = intent.getStringExtra("mode");
        if ("pomodoro".equals(mode)) {
            currentPage = PAGE_POMODORO;
        } else if ("clock".equals(mode)) {
            currentPage = PAGE_CLOCK;
        }
        if (canvasView != null) {
            canvasView.invalidate();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveMode();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(ticker);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        audioExecutor.shutdown();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    private void loadPrefs() {
        SharedPreferences sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        use24Hour = sp.getBoolean("use_24h", true);
        nightWarmMode = sp.getBoolean("night_warm", false);
        String today = dayKeyFmt.format(new Date());
        String savedDay = sp.getString("completed_day", today);
        int savedCount = savedDay.equals(today) ? sp.getInt("completed_count", 0) : 0;
        timer.seedTodayStats(today, savedCount);
    }

    private void savePrefsFlags() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean("use_24h", use24Hour)
                .putBoolean("night_warm", nightWarmMode)
                .apply();
    }

    private void saveTodayStats() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString("completed_day", timer.getCompletedDayKey())
                .putInt("completed_count", timer.getTodayCompletedCount())
                .apply();
    }

    private void playGentleChime() {
        audioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                ToneGenerator tg = null;
                try {
                    tg = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 68);
                    tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 320);
                    Thread.sleep(420L);
                    tg.startTone(ToneGenerator.TONE_PROP_ACK, 260);
                    Thread.sleep(320L);
                } catch (Exception ignored) {
                } finally {
                    if (tg != null) {
                        try {
                            tg.release();
                        } catch (Exception ignored) {
                        }
                    }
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

    private void showSettingsMenu() {
        String[] options = new String[]{
                use24Hour ? "12 小时制" : "24 小时制",
                nightWarmMode ? "关闭暖夜护眼" : "开启暖夜护眼",
                "亮度：低",
                "亮度：中",
                "亮度：高",
                "返回小爱桌面"
        };
        new AlertDialog.Builder(this)
                .setTitle("时钟与专注")
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            use24Hour = !use24Hour;
                            savePrefsFlags();
                            canvasView.invalidate();
                        } else if (which == 1) {
                            nightWarmMode = !nightWarmMode;
                            savePrefsFlags();
                            canvasView.invalidate();
                        } else if (which == 2) {
                            applyBrightness(0.12f);
                        } else if (which == 3) {
                            applyBrightness(0.55f);
                        } else if (which == 4) {
                            applyBrightness(0.95f);
                        } else if (which == 5) {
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

    private final class FocusCanvasView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcFgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF tempRect = new RectF();
        private final Path iconPath = new Path();
        private final Matrix sweepMatrix = new Matrix();

        private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface tfMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Typeface tfLight = Typeface.create("sans-serif-light", Typeface.NORMAL);

        private final RectF segOuterRect = new RectF(556f, 12f, 758f, 46f);
        private final RectF tabClockRect = new RectF(559f, 15f, 657f, 43f);
        private final RectF tabPomoRect = new RectF(657f, 15f, 755f, 43f);
        private final RectF tabClockHit = new RectF(548f, 4f, 657f, 58f);
        private final RectF tabPomoHit = new RectF(657f, 4f, 764f, 58f);

        private final RectF[] presetRects = new RectF[]{
                new RectF(374f, 72f, 558f, 140f),
                new RectF(572f, 72f, 756f, 140f),
                new RectF(374f, 154f, 558f, 222f),
                new RectF(572f, 154f, 756f, 222f)
        };
        private final String[] presetMins = new String[]{"25", "45", "5", "15"};

        private final RectF btnPrimary = new RectF(374f, 354f, 666f, 428f);
        private final RectF btnReset = new RectF(682f, 354f, 756f, 428f);

        private final LinearGradient bgGrad;
        private final RadialGradient clockAura;
        private final RadialGradient focusAura;
        private final RadialGradient breakAura;
        private final LinearGradient cardTopShader;
        private final LinearGradient cardBotShader;
        private final SweepGradient focusSweep;
        private final SweepGradient breakSweep;

        private final String[] weekCn = new String[]{"", "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};
        private final Calendar cal = Calendar.getInstance();
        private final SimpleDateFormat finishFmt = new SimpleDateFormat("HH:mm", Locale.CHINA);
        private final Date finishDateTmp = new Date();

        private int lastMinute = -1;
        private int lastSecond = -1;
        private float minFlipAnim = 0f;
        private float secFlipAnim = 0f;
        private float primaryPressAnim = 0f;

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

        FocusCanvasView(Activity activity) {
            super(activity);
            touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();

            bgGrad = new LinearGradient(0f, 0f, 0f, BASE_H, 0xFF06070B, 0xFF0B0E17, Shader.TileMode.CLAMP);
            clockAura = new RadialGradient(392f, 210f, 360f,
                    new int[]{0x221E40AF, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
            focusAura = new RadialGradient(192f, 252f, 260f,
                    new int[]{0x2EFF9F0A, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
            breakAura = new RadialGradient(192f, 252f, 260f,
                    new int[]{0x2C30D158, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
            cardTopShader = new LinearGradient(0f, 76f, 0f, 215f, 0xFF191E2B, 0xFF141822, Shader.TileMode.CLAMP);
            cardBotShader = new LinearGradient(0f, 215f, 0f, 354f, 0xFF141822, 0xFF0F121B, Shader.TileMode.CLAMP);

            focusSweep = new SweepGradient(192f, 252f,
                    new int[]{0xFFFFD60A, 0xFFFF9F0A, 0xFFFF5E3A, 0xFFFFD60A},
                    new float[]{0f, 0.45f, 0.88f, 1f});
            breakSweep = new SweepGradient(192f, 252f,
                    new int[]{0xFF64D2FF, 0xFF30D158, 0xFF28CD41, 0xFF64D2FF},
                    new float[]{0f, 0.45f, 0.88f, 1f});
            sweepMatrix.setRotate(-90f, 192f, 252f);
            focusSweep.setLocalMatrix(sweepMatrix);
            breakSweep.setLocalMatrix(sweepMatrix);

            arcBgPaint.setStyle(Paint.Style.STROKE);
            arcBgPaint.setStrokeWidth(15f);
            arcBgPaint.setStrokeCap(Paint.Cap.ROUND);
            arcBgPaint.setColor(0xFF1A1F2C);

            arcFgPaint.setStyle(Paint.Style.STROKE);
            arcFgPaint.setStrokeWidth(15f);
            arcFgPaint.setStrokeCap(Paint.Cap.ROUND);

            arcGlowPaint.setStyle(Paint.Style.STROKE);
            arcGlowPaint.setStrokeWidth(26f);
            arcGlowPaint.setStrokeCap(Paint.Cap.ROUND);

            tickPaint.setStyle(Paint.Style.STROKE);
            tickPaint.setStrokeCap(Paint.Cap.ROUND);

            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(1.1f);
        }

        boolean stepAnimations() {
            cal.setTimeInMillis(System.currentTimeMillis());
            int min = cal.get(Calendar.MINUTE);
            int sec = cal.get(Calendar.SECOND);
            if (lastMinute != -1 && min != lastMinute) minFlipAnim = 1f;
            if (lastSecond != -1 && sec != lastSecond) secFlipAnim = 1f;
            lastMinute = min;
            lastSecond = sec;

            if (minFlipAnim > 0.01f) minFlipAnim = Math.max(0f, minFlipAnim - 0.12f);
            else minFlipAnim = 0f;

            if (secFlipAnim > 0.01f) secFlipAnim = Math.max(0f, secFlipAnim - 0.18f);
            else secFlipAnim = 0f;

            if (primaryPressAnim > 0.01f) primaryPressAnim = Math.max(0f, primaryPressAnim - 0.16f);
            else primaryPressAnim = 0f;

            return minFlipAnim > 0f || secFlipAnim > 0f || primaryPressAnim > 0f;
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
                    float dx = sx - downX;
                    if (Math.abs(dx) > 75f) {
                        setPage(currentPage == PAGE_CLOCK ? PAGE_POMODORO : PAGE_CLOCK);
                        return true;
                    }
                    if (tabClockHit.contains(sx, sy)) {
                        setPage(PAGE_CLOCK);
                        return true;
                    }
                    if (tabPomoHit.contains(sx, sy)) {
                        setPage(PAGE_POMODORO);
                        return true;
                    }
                    if (currentPage == PAGE_POMODORO) {
                        handlePomodoroTap(sx, sy);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPressTask);
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        private void handlePomodoroTap(float sx, float sy) {
            String today = dayKeyFmt.format(new Date());
            for (int i = 0; i < presetRects.length; i++) {
                if (presetRects[i].contains(sx, sy)) {
                    timer.selectPreset(i, today);
                    invalidate();
                    return;
                }
            }
            if (btnPrimary.contains(sx, sy)) {
                primaryPressAnim = 1f;
                timer.toggleStartPause(System.currentTimeMillis(), today);
                invalidate();
                handler.removeCallbacks(ticker);
                handler.post(ticker);
            } else if (btnReset.contains(sx, sy)) {
                timer.reset();
                invalidate();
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
            paint.setAlpha(255);
            paint.setShader(bgGrad);
            canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);

            if (currentPage == PAGE_CLOCK) {
                paint.setShader(clockAura);
                canvas.drawCircle(392f, 210f, 360f, paint);
            } else {
                boolean running = timer.getState() == FocusTimer.STATE_RUNNING;
                float breathe = running ? (0.82f + 0.18f * (float) Math.sin(System.currentTimeMillis() / 900.0)) : 0.86f;
                paint.setAlpha((int) (255 * breathe));
                paint.setShader(timer.isBreakPreset() ? breakAura : focusAura);
                canvas.drawCircle(192f, 252f, 260f, paint);
            }
            paint.setShader(null);
            paint.setAlpha(255);

            drawTopBar(canvas);
            if (currentPage == PAGE_CLOCK) {
                drawFlipClockPage(canvas);
            } else {
                drawPomodoroPage(canvas);
            }

            if (nightWarmMode) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x36FF8C00);
                canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);
            }

            canvas.restore();
        }

        private void drawTopBar(Canvas canvas) {
            if (currentPage == PAGE_POMODORO) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(timer.isBreakPreset() ? 0xFF30D158 : 0xFFFF9F0A);
                canvas.drawCircle(28f, 29f, 4f, paint);

                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(15f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFF9EA6B8);
                canvas.drawText("今日 " + timer.getTodayCompletedCount(), 40f, 34f, textPaint);
            }

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF141822);
            canvas.drawRoundRect(segOuterRect, 17f, 17f, paint);

            borderPaint.setStrokeWidth(1.0f);
            borderPaint.setColor(0x18FFFFFF);
            canvas.drawRoundRect(segOuterRect, 17f, 17f, borderPaint);

            RectF activeRect = (currentPage == PAGE_CLOCK) ? tabClockRect : tabPomoRect;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFF2F4F8);
            canvas.drawRoundRect(activeRect, 14f, 14f, paint);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(13.5f);
            textPaint.setTextAlign(Paint.Align.CENTER);

            textPaint.setColor(currentPage == PAGE_CLOCK ? 0xFF0B0E14 : 0xFF8E95A5);
            canvas.drawText("时钟", tabClockRect.centerX(), tabClockRect.centerY() + 4.8f, textPaint);

            textPaint.setColor(currentPage == PAGE_POMODORO ? 0xFF0B0E14 : 0xFF8E95A5);
            canvas.drawText("专注", tabPomoRect.centerX(), tabPomoRect.centerY() + 4.8f, textPaint);
        }

        private void drawFlipClockPage(Canvas canvas) {
            cal.setTimeInMillis(System.currentTimeMillis());
            int rawHour = cal.get(Calendar.HOUR_OF_DAY);
            int min = cal.get(Calendar.MINUTE);
            int sec = cal.get(Calendar.SECOND);

            String amPmBadge = null;
            int dispHour = rawHour;
            if (!use24Hour) {
                amPmBadge = rawHour >= 12 ? "PM" : "AM";
                dispHour = rawHour % 12;
                if (dispHour == 0) dispHour = 12;
            }
            String hourStr = String.format(Locale.US, "%02d", dispHour);
            String minStr = String.format(Locale.US, "%02d", min);
            String secStr = String.format(Locale.US, "%02d", sec);

            drawFlipCard(canvas, 46f, 76f, 342f, 354f, hourStr, 180f, 0f, amPmBadge);

            boolean colonVisible = (sec % 2) == 0;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(colonVisible ? 0xFFE5E9F0 : 0xFF333A48);
            canvas.drawCircle(358f, 182f, 5.5f, paint);
            canvas.drawCircle(358f, 248f, 5.5f, paint);

            drawFlipCard(canvas, 374f, 76f, 670f, 354f, minStr, 180f, minFlipAnim, null);
            drawFlipCard(canvas, 686f, 250f, 758f, 354f, secStr, 38f, secFlipAnim, null);

            int month = cal.get(Calendar.MONTH) + 1;
            int day = cal.get(Calendar.DAY_OF_MONTH);
            int dow = cal.get(Calendar.DAY_OF_WEEK);
            String dateLine = String.format(Locale.US, "%d月%d日 · %s", month, day, weekCn[dow]);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(17.5f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFF9EA6B8);
            canvas.drawText(dateLine, 392f, 408f, textPaint);
        }

        private void drawFlipCard(
                Canvas canvas,
                float l,
                float t,
                float r,
                float b,
                String value,
                float fontSize,
                float flipAnim,
                String topLeftBadge) {
            float cy = (t + b) * 0.5f;
            float radius = fontSize > 100f ? 26f : 14f;

            paint.setStyle(Paint.Style.FILL);
            if (fontSize > 100f) {
                tempRect.set(l, t, r, b);
                paint.setShader(cardBotShader);
                canvas.drawRoundRect(tempRect, radius, radius, paint);
                tempRect.set(l, t, r, cy - 1.2f);
                paint.setShader(cardTopShader);
                canvas.drawRoundRect(tempRect, radius, radius, paint);
                paint.setShader(null);
            } else {
                tempRect.set(l, t, r, b);
                paint.setColor(0xFF12151E);
                canvas.drawRoundRect(tempRect, radius, radius, paint);
                tempRect.set(l, t, r, cy - 1.2f);
                paint.setColor(0xFF181D29);
                canvas.drawRoundRect(tempRect, radius, radius, paint);
            }

            // 顶部细微玻璃反光
            paint.setColor(0x1EFFFFFF);
            canvas.drawRect(l + radius, t + 1f, r - radius, t + 2f, paint);

            borderPaint.setStrokeWidth(1.0f);
            borderPaint.setColor(0x18FFFFFF);
            tempRect.set(l, t, r, b);
            canvas.drawRoundRect(tempRect, radius, radius, borderPaint);

            canvas.save();
            float scaleY = 1f - 0.12f * (float) Math.sin(flipAnim * Math.PI);
            canvas.scale(1f, scaleY, (l + r) * 0.5f, cy);
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(fontSize);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFF5F7FA);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textBaseline = cy - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(value, (l + r) * 0.5f, textBaseline, textPaint);
            canvas.restore();

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF07090E);
            canvas.drawRect(l + 2f, cy - 1.2f, r - 2f, cy + 1.2f, paint);

            if (topLeftBadge != null) {
                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(16f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFFF9F0A);
                canvas.drawText(topLeftBadge, l + 18f, t + 30f, textPaint);
            }
        }

        private void drawPomodoroPage(Canvas canvas) {
            boolean isBreak = timer.isBreakPreset();
            int accent = isBreak ? 0xFF30D158 : 0xFFFF9F0A;
            int glow = isBreak ? 0x2630D158 : 0x26FF9F0A;

            float cx = 192f;
            float cy = 252f;
            float r = 136f;

            // 精密极简磨砂表盘背板
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF10141E);
            canvas.drawCircle(cx, cy, r + 28f, paint);
            borderPaint.setStrokeWidth(1.0f);
            borderPaint.setColor(0x14FFFFFF);
            canvas.drawCircle(cx, cy, r + 28f, borderPaint);

            // 60 枚超细刻度圈（Apple Watch 计时盘风格）
            float elapsedFrac = timer.getState() == FocusTimer.STATE_FINISHED ? 1f : (1f - timer.getProgressFraction());
            int litTicks = Math.round(60f * Math.max(0f, Math.min(1f, elapsedFrac)));
            float outerR = r + 19f;
            for (int t = 0; t < 60; t++) {
                boolean major = (t % 5) == 0;
                double rad = Math.toRadians(-90.0 + t * 6.0);
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);
                float innerR = outerR - (major ? 8f : 4.2f);
                tickPaint.setStrokeWidth(major ? 1.8f : 1.0f);
                if (t < litTicks && elapsedFrac > 0.005f) {
                    tickPaint.setColor(major ? accent : (isBreak ? 0xAA30D158 : 0xAAFF9F0A));
                } else {
                    tickPaint.setColor(major ? 0x38FFFFFF : 0x1AFFFFFF);
                }
                canvas.drawLine(cx + cos * innerR, cy + sin * innerR, cx + cos * outerR, cy + sin * outerR, tickPaint);
            }

            tempRect.set(cx - r, cy - r, cx + r, cy + r);
            canvas.drawArc(tempRect, -90f, 360f, false, arcBgPaint);

            float sweep = Math.max(3f, 360f * elapsedFrac);
            arcGlowPaint.setColor(glow);
            canvas.drawArc(tempRect, -90f, sweep, false, arcGlowPaint);

            arcFgPaint.setShader(isBreak ? breakSweep : focusSweep);
            canvas.drawArc(tempRect, -90f, sweep, false, arcFgPaint);
            arcFgPaint.setShader(null);

            // 弧尾纯白发光定位圆珠
            double endRad = Math.toRadians(-90.0 + sweep);
            float beadX = cx + (float) Math.cos(endRad) * r;
            float beadY = cy + (float) Math.sin(endRad) * r;
            paint.setColor(0xFFFFFFFF);
            canvas.drawCircle(beadX, beadY, 4.6f, paint);

            // 环内精致三段文字排版
            paint.setColor(accent);
            canvas.drawCircle(cx - 28f, cy - 42f, 3.6f, paint);
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(14.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(accent);
            canvas.drawText(buildStatusCaption(), cx - 18f, cy - 37f, textPaint);

            textPaint.setTypeface(tfLight);
            textPaint.setTextSize(62f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFFFFFFF);
            canvas.drawText(FocusTimer.formatMmSs(timer.getRemainingMs()), cx, cy + 20f, textPaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(13f);
            textPaint.setColor(0xFF8E95A5);
            String subHint;
            if (timer.getState() == FocusTimer.STATE_FINISHED) {
                subHint = "本轮专注达成";
            } else {
                finishDateTmp.setTime(System.currentTimeMillis() + timer.getRemainingMs());
                subHint = "预计 " + finishFmt.format(finishDateTmp) + " 完成";
            }
            canvas.drawText(subHint, cx, cy + 54f, textPaint);

            // 右侧 2x2 精工玻璃预设卡
            int selectedIdx = timer.getPresetIndex();
            for (int i = 0; i < presetRects.length; i++) {
                boolean active = (i == selectedIdx);
                boolean breakTab = (i >= 2);
                int tabAccent = breakTab ? 0xFF30D158 : 0xFFFF9F0A;
                RectF pr = presetRects[i];

                paint.setStyle(Paint.Style.FILL);
                paint.setColor(active ? (breakTab ? 0x2630D158 : 0x26FF9F0A) : 0xFF141822);
                canvas.drawRoundRect(pr, 20f, 20f, paint);

                // 顶部细微玻璃高光
                paint.setColor(0x1EFFFFFF);
                canvas.drawRect(pr.left + 20f, pr.top + 1f, pr.right - 20f, pr.top + 2f, paint);

                borderPaint.setStrokeWidth(active ? 1.5f : 1.0f);
                borderPaint.setColor(active ? tabAccent : 0x16FFFFFF);
                canvas.drawRoundRect(pr, 20f, 20f, borderPaint);

                paint.setColor(active ? tabAccent : 0xFF3E4658);
                canvas.drawCircle(pr.left + 16f, pr.top + 16f, 3.8f, paint);

                textPaint.setTypeface(tfLight);
                textPaint.setTextSize(28f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(active ? 0xFFFFFFFF : 0xFFCBD2E0);
                canvas.drawText(presetMins[i], pr.centerX() - 12f, pr.centerY() + 10f, textPaint);

                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(12.5f);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(active ? tabAccent : 0xFF7D8596);
                canvas.drawText("min", pr.centerX() + 10f, pr.centerY() + 8f, textPaint);
            }

            // 今日专注磨砂玻璃卡
            tempRect.set(374f, 236f, 756f, 336f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF141822);
            canvas.drawRoundRect(tempRect, 22f, 22f, paint);
            paint.setColor(0x1AFFFFFF);
            canvas.drawRect(tempRect.left + 22f, tempRect.top + 1f, tempRect.right - 22f, tempRect.top + 2f, paint);
            borderPaint.setStrokeWidth(1.0f);
            borderPaint.setColor(0x16FFFFFF);
            canvas.drawRoundRect(tempRect, 22f, 22f, borderPaint);

            int completed = timer.getTodayCompletedCount();
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(14.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFF9EA6B8);
            canvas.drawText("今日专注", 396f, 270f, textPaint);

            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFFF5F7FA);
            canvas.drawText(completed + " 轮 · " + (completed * 25) + " min", 734f, 270f, textPaint);

            int filled = Math.min(8, completed);
            float slotW = 34f;
            float slotGap = 8.5f;
            float slotX0 = 396f;
            paint.setStyle(Paint.Style.FILL);
            for (int d = 0; d < 8; d++) {
                float sl = slotX0 + d * (slotW + slotGap);
                tempRect.set(sl, 294f, sl + slotW, 306f);
                paint.setColor(d < filled ? 0xFFFF9F0A : 0xFF212636);
                canvas.drawRoundRect(tempRect, 6f, 6f, paint);
            }

            // 底部双控：左侧弹性渐变大胶囊 + 右侧纯圆磨砂矢量复位
            int state = timer.getState();
            String primaryText;
            if (state == FocusTimer.STATE_RUNNING) primaryText = "暂停";
            else if (state == FocusTimer.STATE_PAUSED) primaryText = "继续";
            else if (state == FocusTimer.STATE_FINISHED) primaryText = "再来";
            else primaryText = "开始专注";

            canvas.save();
            float pScale = 1f - 0.05f * primaryPressAnim;
            canvas.scale(pScale, pScale, btnPrimary.centerX(), btnPrimary.centerY());
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(state == FocusTimer.STATE_RUNNING ? 0xFFFF5E3A : accent);
            canvas.drawRoundRect(btnPrimary, 37f, 37f, paint);

            int btnInk = 0xFF06070B;
            float icx = btnPrimary.centerX() - 44f;
            float icy = btnPrimary.centerY();
            paint.setColor(btnInk);
            if (state == FocusTimer.STATE_RUNNING) {
                tempRect.set(icx - 6f, icy - 7.5f, icx - 1.5f, icy + 7.5f);
                canvas.drawRoundRect(tempRect, 1.5f, 1.5f, paint);
                tempRect.set(icx + 2f, icy - 7.5f, icx + 6.5f, icy + 7.5f);
                canvas.drawRoundRect(tempRect, 1.5f, 1.5f, paint);
            } else {
                iconPath.reset();
                iconPath.moveTo(icx - 5f, icy - 8.5f);
                iconPath.lineTo(icx + 8.5f, icy);
                iconPath.lineTo(icx - 5f, icy + 8.5f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);
            }

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(19.5f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(btnInk);
            canvas.drawText(primaryText, icx + 18f, btnPrimary.centerY() + 7f, textPaint);
            canvas.restore();

            // 右侧纯圆磨砂玻璃复位按钮（纯几何环形箭头矢量）
            float rx = btnReset.centerX();
            float ry = btnReset.centerY();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF141822);
            canvas.drawCircle(rx, ry, 36f, paint);
            borderPaint.setStrokeWidth(1.1f);
            borderPaint.setColor(0x1EFFFFFF);
            canvas.drawCircle(rx, ry, 36f, borderPaint);

            tickPaint.setStrokeWidth(2.6f);
            tickPaint.setColor(0xFFE5E9F0);
            tempRect.set(rx - 11f, ry - 11f, rx + 11f, ry + 11f);
            canvas.drawArc(tempRect, -45f, 275f, false, tickPaint);
            // 箭嘴
            iconPath.reset();
            iconPath.moveTo(rx + 6f, ry - 13f);
            iconPath.lineTo(rx + 12.5f, ry - 7.5f);
            iconPath.lineTo(rx + 5.5f, ry - 5f);
            iconPath.close();
            paint.setColor(0xFFE5E9F0);
            canvas.drawPath(iconPath, paint);
        }

        private String buildStatusCaption() {
            int st = timer.getState();
            if (st == FocusTimer.STATE_RUNNING) return timer.isBreakPreset() ? "休息中" : "专注中";
            if (st == FocusTimer.STATE_PAUSED) return "已暂停";
            if (st == FocusTimer.STATE_FINISHED) return "已完成";
            return "准备就绪";
        }
    }
}
