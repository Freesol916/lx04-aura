package io.lx04.streamdeck;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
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
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * LX04 800x480 统一中控与 PC 控制中心 v2.0。
 * 采用 Apple Control Center / Google Material 3 极简视觉：
 * 曜石深空底纹、超椭圆磨砂玻璃磁贴、iOS 圆角矩形 App 图标、居中灵动状态胶囊与零冗余文字排版。
 */
public final class MainActivity extends Activity implements DeckState.Listener {
    private static final int PAGE_DOCK = 0;
    private static final int PAGE_MACROS = 1;
    private static final float BASE_W = 800f;
    private static final float BASE_H = 480f;
    private static final long RIPPLE_DURATION_MS = 340L;
    private static final float[] BRIGHTNESS_LEVELS = new float[]{0.20f, 0.58f, 0.95f};
    private static final String[] BRIGHTNESS_LABELS = new String[]{"亮度：低", "亮度：中", "亮度：高"};

    private DeckView deckView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private File actionFile;
    private File actionTmpFile;
    private int currentPage = PAGE_DOCK;
    private int brightnessIdx = 1;

    private String statusBannerOverride = "";
    private int statusBannerDotColor = 0xFF30D158;
    private long statusBannerUntilMs = 0L;
    private String lastTriggeredAction = "";
    private long lastTriggeredSeq = 0L;
    private long lastBannerAckedSeq = 0L;
    private long pressedUntilMs = 0L;
    private int pressedIndex = -1;
    private float rippleX = 0f;
    private float rippleY = 0f;
    private long rippleStartMs = -1L;

    private static final class DockTile {
        final String iconId;
        final String title;
        final String pkg;
        final String cls;
        final String extraKey;
        final String extraVal;
        final int gradStart;
        final int gradEnd;

        DockTile(String iconId, String title, String pkg, String cls,
                 String extraKey, String extraVal, int gradStart, int gradEnd) {
            this.iconId = iconId;
            this.title = title;
            this.pkg = pkg;
            this.cls = cls;
            this.extraKey = extraKey;
            this.extraVal = extraVal;
            this.gradStart = gradStart;
            this.gradEnd = gradEnd;
        }
    }

    private static final class MacroTile {
        final String id;
        final String title;
        final String feedback;
        final boolean isLock;

        MacroTile(String id, String title, String feedback, boolean isLock) {
            this.id = id;
            this.title = title;
            this.feedback = feedback;
            this.isLock = isLock;
        }
    }

    private final DockTile[] dockTiles = new DockTile[]{
            new DockTile("pet", "宠物", "io.lx04.codexpet", "io.lx04.codexpet.MainActivity", "page", "overview", 0xFFDCEBFF, 0xFFA7C7FF),
            new DockTile("quota", "额度", "io.lx04.codexpet", "io.lx04.codexpet.MainActivity", "page", "quota", 0xFF1F2636, 0xFF0E121B),
            new DockTile("monitor", "监控", "io.lx04.pcmonitor", "io.lx04.pcmonitor.MainActivity", "page", "dashboard", 0xFF0A84FF, 0xFF0052CC),
            new DockTile("music", "音乐", "io.lx04.musicdeck", "io.lx04.musicdeck.MainActivity", null, null, 0xFFFF4D6D, 0xFFE11D48),
            new DockTile("flip", "时钟", "io.lx04.focusclock", "io.lx04.focusclock.MainActivity", "mode", "clock", 0xFF2B3242, 0xFF141822),
            new DockTile("focus", "专注", "io.lx04.focusclock", "io.lx04.focusclock.MainActivity", "mode", "pomodoro", 0xFF34C759, 0xFF0E8A47),
            new DockTile("board", "日程", "io.lx04.deskboard", "io.lx04.deskboard.MainActivity", null, null, 0xFF38BDF8, 0xFF0284C7),
            new DockTile("wallpaper", "壁纸", "io.lx04.wallpaper", "io.lx04.wallpaper.MainActivity", null, null, 0xFFA855F7, 0xFF4F46E5)
    };

    private final MacroTile[] macroTiles = new MacroTile[]{
            new MacroTile("mute_toggle", "静音", "已切换静音", false),
            new MacroTile("media_toggle", "播放", "已播放/暂停", false),
            new MacroTile("vol_down", "音量 −", "音量已调低", false),
            new MacroTile("vol_up", "音量 +", "音量已调高", false),
            new MacroTile("screenshot", "截屏", "已触发截屏", false),
            new MacroTile("show_desktop", "桌面", "已显示桌面", false),
            new MacroTile("open_terminal", "终端", "已打开终端", false),
            new MacroTile("lock_pc", "锁屏", "已锁定电脑", true)
    };

    private final Runnable refreshTicker = new Runnable() {
        @Override
        public void run() {
            if (deckView != null) {
                deckView.invalidate();
            }
            long now = System.currentTimeMillis();
            boolean activeWindow = DeckState.getInstance().isLockArmed(now)
                    || now < pressedUntilMs
                    || now < statusBannerUntilMs
                    || (rippleStartMs >= 0L && (now - rippleStartMs) < RIPPLE_DURATION_MS);
            handler.postDelayed(this, activeWindow ? 40L : 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveMode();

        File filesDir = getExternalFilesDir(null);
        if (filesDir != null) {
            filesDir.mkdirs();
            actionFile = new File(filesDir, "action.json");
            actionTmpFile = new File(filesDir, "action.json.tmp");
            seedActionSeq();
        }

        deckView = new DeckView(this);
        setContentView(deckView);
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
        if ("macros".equals(page)) {
            currentPage = PAGE_MACROS;
        } else if ("dock".equals(page)) {
            currentPage = PAGE_DOCK;
        }
        if (deckView != null) {
            deckView.invalidate();
        }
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
                DeckState.getInstance().seedActionSeq(obj.optLong("seq", 0L));
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveMode();
        DeckState.getInstance().addListener(this);
        handler.removeCallbacks(refreshTicker);
        handler.post(refreshTicker);
    }

    @Override
    protected void onPause() {
        DeckState.getInstance().removeListener(this);
        handler.removeCallbacks(refreshTicker);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (deckView != null) {
            deckView.releaseResources();
        }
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
    public void onDeckUpdated() {
        handler.post(new Runnable() {
            @Override
            public void run() {
                DeckState.Snapshot snap = DeckState.getInstance().getLatest();
                if (snap != null && snap.lastAckedSeq >= lastTriggeredSeq && snap.lastAckedSeq > 0L
                        && !snap.lastResultLabel.isEmpty() && snap.lastAckedSeq != lastBannerAckedSeq) {
                    lastBannerAckedSeq = snap.lastAckedSeq;
                    showBanner(snap.lastResultLabel, 0xFF30D158, 1900L);
                    triggerTickLoop();
                } else if (deckView != null) {
                    deckView.invalidate();
                }
            }
        });
    }

    private void launchDockTile(DockTile tile) {
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(tile.pkg, tile.cls));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (tile.extraKey != null && tile.extraVal != null) {
                intent.putExtra(tile.extraKey, tile.extraVal);
            }
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            showBanner("未安装 " + tile.title, 0xFFFF9F0A, 2200L);
        } catch (Exception e) {
            showBanner("无法打开 " + tile.title, 0xFFFF9F0A, 2200L);
        }
    }

    private void triggerMacroTile(final MacroTile tile) {
        long now = System.currentTimeMillis();
        if (tile.isLock) {
            boolean confirmed = DeckState.getInstance().handleLockTap(now);
            if (!confirmed) {
                showBanner("再按确认锁屏", 0xFFFF453A, DeckState.LOCK_ARM_WINDOW_MS);
                triggerTickLoop();
                return;
            }
        } else {
            DeckState.getInstance().clearLockArm();
        }

        if (actionFile == null || !DeckState.ALLOWED_ACTIONS.contains(tile.id)) {
            return;
        }
        final long seq = DeckState.getInstance().nextActionSeq();
        final String payloadJson = DeckState.buildActionJson(tile.id, seq, now);
        lastTriggeredAction = tile.id;
        lastTriggeredSeq = seq;
        boolean stale = DeckState.getInstance().isStale(now);
        if (stale) {
            showBanner("电脑桥接未连接", 0xFFFF9F0A, 2200L);
        } else {
            showBanner(tile.feedback, 0xFF30D158, 1900L);
        }

        ioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    FileOutputStream fos = new FileOutputStream(actionTmpFile, false);
                    fos.write(payloadJson.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                    fos.close();
                    actionTmpFile.renameTo(actionFile);
                } catch (Exception ignored) {
                }
            }
        });
        triggerTickLoop();
    }

    private void showBanner(String msg, int dotColor, long durationMs) {
        statusBannerOverride = msg;
        statusBannerDotColor = dotColor;
        statusBannerUntilMs = System.currentTimeMillis() + durationMs;
        if (deckView != null) {
            deckView.invalidate();
        }
    }

    private void triggerTickLoop() {
        handler.removeCallbacks(refreshTicker);
        handler.post(refreshTicker);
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

    private void goHome() {
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(home);
    }

    private void cycleBrightness() {
        brightnessIdx = (brightnessIdx + 1) % BRIGHTNESS_LEVELS.length;
        applyBrightness(BRIGHTNESS_LEVELS[brightnessIdx]);
        showBanner(BRIGHTNESS_LABELS[brightnessIdx], 0xFFFFD60A, 1500L);
        triggerTickLoop();
    }

    private void showSettingsMenu() {
        String[] options = new String[]{
                currentPage == PAGE_DOCK ? "切换到：控制" : "切换到：应用",
                "亮度：低",
                "亮度：中",
                "亮度：高",
                "返回小爱桌面"
        };
        new AlertDialog.Builder(this)
                .setTitle("控制中心")
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            currentPage = currentPage == PAGE_DOCK ? PAGE_MACROS : PAGE_DOCK;
                            deckView.invalidate();
                        } else if (which == 1) {
                            brightnessIdx = 0;
                            applyBrightness(BRIGHTNESS_LEVELS[0]);
                        } else if (which == 2) {
                            brightnessIdx = 1;
                            applyBrightness(BRIGHTNESS_LEVELS[1]);
                        } else if (which == 3) {
                            brightnessIdx = 2;
                            applyBrightness(BRIGHTNESS_LEVELS[2]);
                        } else if (which == 4) {
                            goHome();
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

    private final class DeckView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF tempRect = new RectF();
        private final RectF iconBoxRect = new RectF();
        private final RectF arcRect = new RectF();
        private final Path iconPath = new Path();
        private final Matrix shaderMatrix = new Matrix();

        private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface tfMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Typeface tfLight = Typeface.create("sans-serif-light", Typeface.NORMAL);

        // 居中 Apple 式分段胶囊（276..480, y: 14..50）与放宽后的触摸热区
        private final RectF segOuterRect = new RectF(276f, 14f, 480f, 50f);
        private final RectF tabDockRect = new RectF(279f, 17f, 378f, 47f);
        private final RectF tabMacrosRect = new RectF(378f, 17f, 477f, 47f);
        private final RectF tabDockHit = new RectF(270f, 4f, 378f, 60f);
        private final RectF tabMacrosHit = new RectF(378f, 4f, 486f, 60f);

        // 右上角极简圆形快捷控制钮（严格位于 x <= 760 安全区）
        private final RectF btnBrightnessHit = new RectF(670f, 4f, 714f, 60f);
        private final RectF btnHomeHit = new RectF(718f, 4f, 762f, 60f);

        private final RectF[] tileRects = new RectF[8];
        private final Path[] tileClipPaths = new Path[8];
        private final Shader[] iconShaders = new Shader[8];
        private final Shader[] dockGlowShaders = new Shader[8];
        private final Shader[] macroGlowShaders = new Shader[8];
        private final SimpleDateFormat clockFmt = new SimpleDateFormat("HH:mm", Locale.US);

        private Bitmap petAvatarBitmap;
        private BitmapShader petAvatarShader;
        private LinearGradient bgGradient;
        private RadialGradient ambientGlow;
        private int cachedGlowPage = -1;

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

        DeckView(Activity activity) {
            super(activity);
            setLayerType(View.LAYER_TYPE_HARDWARE, null);
            touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(1.1f);

            bgGradient = new LinearGradient(0f, 0f, 0f, BASE_H, 0xFF07090E, 0xFF0C1018, Shader.TileMode.CLAMP);

            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inScaled = false;
                petAvatarBitmap = BitmapFactory.decodeResource(getResources(), R.drawable.tile_pet_avatar, opts);
                if (petAvatarBitmap != null) {
                    petAvatarShader = new BitmapShader(petAvatarBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                }
            } catch (Exception ignored) {
            }

            int[] dockGlowColors = new int[]{
                    0xFF60A5FA, 0xFF30D158, 0xFF0A84FF, 0xFFFF4D6D,
                    0xFFFFD60A, 0xFF34C759, 0xFF38BDF8, 0xFFA855F7
            };
            int[] macroGlowColors = new int[]{
                    0xFF38BDF8, 0xFFFF4D6D, 0xFF38BDF8, 0xFF38BDF8,
                    0xFF0A84FF, 0xFF0A84FF, 0xFF34C759, 0xFFFF453A
            };

            // 2 行 × 4 列极简玻璃卡片（x: 22..758, y: 72..432）
            float startX = 22f;
            float startY = 72f;
            float tileW = 172f;
            float tileH = 172f;
            float gapX = 16f;
            float gapY = 16f;
            float iconHalf = 37f;
            for (int row = 0; row < 2; row++) {
                for (int col = 0; col < 4; col++) {
                    int idx = row * 4 + col;
                    float l = startX + col * (tileW + gapX);
                    float t = startY + row * (tileH + gapY);
                    RectF r = new RectF(l, t, l + tileW, t + tileH);
                    tileRects[idx] = r;

                    Path clip = new Path();
                    clip.addRoundRect(r, 26f, 26f, Path.Direction.CW);
                    tileClipPaths[idx] = clip;

                    float icx = r.centerX();
                    float icy = r.top + 66f;
                    DockTile dt = dockTiles[idx];
                    iconShaders[idx] = new LinearGradient(
                            icx - iconHalf, icy - iconHalf,
                            icx + iconHalf, icy + iconHalf,
                            dt.gradStart, dt.gradEnd, Shader.TileMode.CLAMP
                    );

                    int dg = dockGlowColors[idx];
                    int dgStart = Color.argb(38, Color.red(dg), Color.green(dg), Color.blue(dg));
                    dockGlowShaders[idx] = new RadialGradient(
                            icx, icy, 84f,
                            new int[]{dgStart, Color.TRANSPARENT},
                            new float[]{0f, 1f}, Shader.TileMode.CLAMP
                    );

                    int mg = macroGlowColors[idx];
                    int mgStart = Color.argb(26, Color.red(mg), Color.green(mg), Color.blue(mg));
                    macroGlowShaders[idx] = new RadialGradient(
                            icx, icy, 84f,
                            new int[]{mgStart, Color.TRANSPARENT},
                            new float[]{0f, 1f}, Shader.TileMode.CLAMP
                    );
                }
            }
        }

        void releaseResources() {
            if (petAvatarBitmap != null && !petAvatarBitmap.isRecycled()) {
                petAvatarBitmap.recycle();
            }
            petAvatarBitmap = null;
            petAvatarShader = null;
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
                        currentPage = (currentPage == PAGE_DOCK) ? PAGE_MACROS : PAGE_DOCK;
                        invalidate();
                        return true;
                    }
                    if (btnBrightnessHit.contains(sx, sy)) {
                        cycleBrightness();
                        return true;
                    }
                    if (btnHomeHit.contains(sx, sy)) {
                        goHome();
                        return true;
                    }
                    if (tabDockHit.contains(sx, sy)) {
                        currentPage = PAGE_DOCK;
                        invalidate();
                        return true;
                    }
                    if (tabMacrosHit.contains(sx, sy)) {
                        currentPage = PAGE_MACROS;
                        invalidate();
                        return true;
                    }
                    for (int i = 0; i < tileRects.length; i++) {
                        if (tileRects[i].contains(sx, sy)) {
                            long now = System.currentTimeMillis();
                            pressedIndex = i;
                            pressedUntilMs = now + 200L;
                            rippleX = tileRects[i].centerX();
                            rippleY = tileRects[i].top + 66f;
                            rippleStartMs = now;
                            if (currentPage == PAGE_DOCK) {
                                launchDockTile(dockTiles[i]);
                            } else {
                                triggerMacroTile(macroTiles[i]);
                            }
                            triggerTickLoop();
                            invalidate();
                            return true;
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

            long nowMs = System.currentTimeMillis();
            DeckState.Snapshot snap = DeckState.getInstance().getLatest();
            boolean stale = DeckState.getInstance().isStale(nowMs);

            drawBackdrop(canvas);
            drawTopBar(canvas, snap, stale, nowMs);
            if (currentPage == PAGE_DOCK) {
                drawDockGrid(canvas, nowMs);
            } else {
                drawMacroGrid(canvas, snap, nowMs);
            }
            drawRippleOverlay(canvas, nowMs);
            drawPageIndicator(canvas);

            canvas.restore();
        }

        private void drawBackdrop(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(bgGradient);
            canvas.drawRect(0f, 0f, BASE_W, BASE_H, paint);
            paint.setShader(null);

            if (cachedGlowPage != currentPage || ambientGlow == null) {
                cachedGlowPage = currentPage;
                int glowColor = currentPage == PAGE_DOCK
                        ? Color.argb(30, 56, 189, 248)
                        : Color.argb(28, 129, 140, 248);
                ambientGlow = new RadialGradient(390f, 220f, 420f,
                        new int[]{glowColor, Color.TRANSPARENT},
                        new float[]{0f, 1f}, Shader.TileMode.CLAMP);
            }
            paint.setShader(ambientGlow);
            canvas.drawCircle(390f, 220f, 420f, paint);
            paint.setShader(null);
        }

        private void drawTopBar(Canvas canvas, DeckState.Snapshot snap, boolean stale, long nowMs) {
            // 1. 左上角纯净时钟 + 单一 4px 状态指示点
            String timeStr = clockFmt.format(new Date(nowMs));
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(23f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF5F7FA);
            canvas.drawText(timeStr, 24f, 40f, textPaint);

            float timeW = textPaint.measureText(timeStr);
            int dotColor = (currentPage == PAGE_DOCK)
                    ? (stale ? 0xFF565E70 : 0xFF30D158)
                    : ((snap == null || stale) ? 0xFFFF9F0A : 0xFF30D158);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(dotColor);
            canvas.drawCircle(24f + timeW + 12f, 32f, 4f, paint);

            // 2. 居中：双段分段胶囊，临时反馈时转为 Dynamic Island 灵动胶囊
            if (nowMs < statusBannerUntilMs && !statusBannerOverride.isEmpty()) {
                drawDynamicIslandBanner(canvas, statusBannerOverride, statusBannerDotColor);
            } else {
                drawSegmentedSwitcher(canvas);
            }

            // 3. 右上角两枚无文字 Control Center 圆形图标钮
            drawBrightnessButton(canvas);
            drawHomeButton(canvas);
        }

        private void drawSegmentedSwitcher(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF141822);
            canvas.drawRoundRect(segOuterRect, 18f, 18f, paint);

            borderPaint.setStrokeWidth(1.0f);
            borderPaint.setColor(0x18FFFFFF);
            canvas.drawRoundRect(segOuterRect, 18f, 18f, borderPaint);

            RectF activeRect = (currentPage == PAGE_DOCK) ? tabDockRect : tabMacrosRect;
            paint.setColor(0xFFF2F4F8);
            canvas.drawRoundRect(activeRect, 15f, 15f, paint);

            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(13.5f);
            textPaint.setTextAlign(Paint.Align.CENTER);

            textPaint.setColor(currentPage == PAGE_DOCK ? 0xFF0B0E14 : 0xFF8E95A5);
            canvas.drawText("应用", tabDockRect.centerX(), tabDockRect.centerY() + 4.8f, textPaint);

            textPaint.setColor(currentPage == PAGE_MACROS ? 0xFF0B0E14 : 0xFF8E95A5);
            canvas.drawText("控制", tabMacrosRect.centerX(), tabMacrosRect.centerY() + 4.8f, textPaint);
        }

        private void drawDynamicIslandBanner(Canvas canvas, String msg, int dotColor) {
            textPaint.setTypeface(tfMedium);
            textPaint.setTextSize(13.5f);
            float msgW = textPaint.measureText(msg);
            float pillW = Math.max(168f, Math.min(240f, msgW + 48f));
            float cx = segOuterRect.centerX();
            tempRect.set(cx - pillW * 0.5f, 14f, cx + pillW * 0.5f, 50f);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF171C28);
            canvas.drawRoundRect(tempRect, 18f, 18f, paint);

            borderPaint.setStrokeWidth(1.1f);
            borderPaint.setColor(0x28FFFFFF);
            canvas.drawRoundRect(tempRect, 18f, 18f, borderPaint);

            paint.setColor(dotColor);
            canvas.drawCircle(tempRect.left + 20f, tempRect.centerY(), 4f, paint);

            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF5F7FA);
            String clipped = TextUtils.ellipsize(msg, textPaint, pillW - 40f, TextUtils.TruncateAt.END).toString();
            canvas.drawText(clipped, tempRect.left + 32f, tempRect.centerY() + 4.8f, textPaint);
        }

        private void drawBrightnessButton(Canvas canvas) {
            float cx = 692f;
            float cy = 32f;
            float r = 18f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF171B26);
            canvas.drawCircle(cx, cy, r, paint);
            borderPaint.setStrokeWidth(1.0f);
            borderPaint.setColor(0x1AFFFFFF);
            canvas.drawCircle(cx, cy, r, borderPaint);

            int sunColor = brightnessIdx == 2 ? 0xFFFFD60A : (brightnessIdx == 1 ? 0xFFF5F7FA : 0xFF8E95A5);
            paint.setColor(sunColor);
            canvas.drawCircle(cx, cy, 4.2f, paint);

            borderPaint.setStrokeCap(Paint.Cap.ROUND);
            borderPaint.setStrokeWidth(1.6f);
            borderPaint.setColor(sunColor);
            for (int i = 0; i < 8; i++) {
                double ang = i * Math.PI / 4.0;
                float r0 = 6.8f;
                float r1 = (brightnessIdx == 0) ? 8.2f : 9.6f;
                canvas.drawLine(
                        cx + (float) Math.cos(ang) * r0,
                        cy + (float) Math.sin(ang) * r0,
                        cx + (float) Math.cos(ang) * r1,
                        cy + (float) Math.sin(ang) * r1,
                        borderPaint
                );
            }
            borderPaint.setStrokeCap(Paint.Cap.BUTT);
        }

        private void drawHomeButton(Canvas canvas) {
            float cx = 740f;
            float cy = 32f;
            float r = 18f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF171B26);
            canvas.drawCircle(cx, cy, r, paint);
            borderPaint.setStrokeWidth(1.0f);
            borderPaint.setColor(0x1AFFFFFF);
            canvas.drawCircle(cx, cy, r, borderPaint);

            borderPaint.setStrokeCap(Paint.Cap.ROUND);
            borderPaint.setStrokeJoin(Paint.Join.ROUND);
            borderPaint.setStrokeWidth(1.8f);
            borderPaint.setColor(0xFFE5E9F0);
            iconPath.reset();
            iconPath.moveTo(cx - 7.5f, cy - 0.5f);
            iconPath.lineTo(cx, cy - 7.5f);
            iconPath.lineTo(cx + 7.5f, cy - 0.5f);
            iconPath.moveTo(cx - 5.5f, cy - 1.5f);
            iconPath.lineTo(cx - 5.5f, cy + 6.8f);
            iconPath.lineTo(cx + 5.5f, cy + 6.8f);
            iconPath.lineTo(cx + 5.5f, cy - 1.5f);
            canvas.drawPath(iconPath, borderPaint);
            borderPaint.setStrokeCap(Paint.Cap.BUTT);
            borderPaint.setStrokeJoin(Paint.Join.MITER);
        }

        private void drawGlassTileFrame(Canvas canvas, RectF r, int idx, boolean isDockPage, boolean pressed, boolean danger) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setAlpha(255);
            if (danger) {
                paint.setColor(0xFF4C1118);
            } else if (pressed) {
                paint.setColor(0xFF202636);
            } else {
                paint.setColor(0xFF141822);
            }
            canvas.drawRoundRect(r, 26f, 26f, paint);

            if (!danger) {
                Shader glow = isDockPage ? dockGlowShaders[idx] : macroGlowShaders[idx];
                if (glow != null) {
                    canvas.save();
                    canvas.clipPath(tileClipPaths[idx]);
                    paint.setShader(glow);
                    canvas.drawCircle(r.centerX(), r.top + 66f, 84f, paint);
                    paint.setShader(null);
                    canvas.restore();
                }
            }

            // 顶部细微镜面高光线
            paint.setColor(danger ? 0x44FF453A : 0x20FFFFFF);
            canvas.drawRect(r.left + 28f, r.top + 1.0f, r.right - 28f, r.top + 2.0f, paint);

            borderPaint.setStrokeWidth(1.1f);
            borderPaint.setColor(danger ? 0x99FF453A : (pressed ? 0x3CFFFFFF : 0x1EFFFFFF));
            canvas.drawRoundRect(r, 26f, 26f, borderPaint);

            // 显式复位 Alpha，防止后续 Shader 绘图继承顶部高光透明度
            paint.setAlpha(255);
        }

        private void drawDockGrid(Canvas canvas, long nowMs) {
            paint.setAlpha(255);
            for (int i = 0; i < dockTiles.length; i++) {
                DockTile tile = dockTiles[i];
                RectF r = tileRects[i];
                boolean pressed = (i == pressedIndex && nowMs < pressedUntilMs);

                canvas.save();
                if (pressed) {
                    canvas.scale(0.945f, 0.945f, r.centerX(), r.centerY());
                }

                drawGlassTileFrame(canvas, r, i, true, pressed, false);

                float icx = r.centerX();
                float icy = r.top + 66f;
                drawAppIconSquircle(canvas, i, tile.iconId, icx, icy);

                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(17f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFFF5F7FA);
                canvas.drawText(tile.title, r.centerX(), r.bottom - 24f, textPaint);

                canvas.restore();
            }
        }

        private void drawAppIconSquircle(Canvas canvas, int idx, String iconId, float cx, float cy) {
            float half = 37f;
            float corner = 20f;
            paint.setAlpha(255);

            // 柔和悬浮阴影底座（无 BlurMaskFilter，纯低透圆形底垫）
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(0x48000000);
            iconBoxRect.set(cx - half + 1f, cy - half + 4f, cx + half - 1f, cy + half + 5f);
            canvas.drawRoundRect(iconBoxRect, corner, corner, paint);

            iconBoxRect.set(cx - half, cy - half, cx + half, cy + half);

            if ("pet".equals(iconId) && petAvatarShader != null && petAvatarBitmap != null) {
                paint.setAlpha(255);
                paint.setShader(iconShaders[idx]);
                canvas.drawRoundRect(iconBoxRect, corner, corner, paint);
                paint.setShader(null);

                float bw = Math.max(1f, petAvatarBitmap.getWidth());
                float bh = Math.max(1f, petAvatarBitmap.getHeight());
                float scale = (half * 2f * 1.08f) / Math.min(bw, bh);
                shaderMatrix.reset();
                shaderMatrix.setScale(scale, scale);
                shaderMatrix.postTranslate(cx - bw * scale * 0.5f, cy - bh * scale * 0.5f);
                petAvatarShader.setLocalMatrix(shaderMatrix);
                paint.setAlpha(255);
                paint.setShader(petAvatarShader);
                canvas.drawRoundRect(iconBoxRect, corner, corner, paint);
                paint.setShader(null);

                borderPaint.setStrokeWidth(1.2f);
                borderPaint.setColor(0x44FFFFFF);
                canvas.drawRoundRect(iconBoxRect, corner, corner, borderPaint);
                return;
            }

            paint.setAlpha(255);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(iconShaders[idx]);
            canvas.drawRoundRect(iconBoxRect, corner, corner, paint);
            paint.setShader(null);

            borderPaint.setStrokeWidth(1.0f);
            borderPaint.setColor(0x28FFFFFF);
            canvas.drawRoundRect(iconBoxRect, corner, corner, borderPaint);

            if ("quota".equals(iconId)) {
                // Apple Activity 风格三色同心圆环
                borderPaint.setStrokeCap(Paint.Cap.ROUND);
                borderPaint.setStrokeWidth(5.0f);
                borderPaint.setColor(0x26FFFFFF);
                canvas.drawCircle(cx, cy, 23f, borderPaint);
                canvas.drawCircle(cx, cy, 15f, borderPaint);
                canvas.drawCircle(cx, cy, 7f, borderPaint);

                borderPaint.setColor(0xFF32D74B);
                arcRect.set(cx - 23f, cy - 23f, cx + 23f, cy + 23f);
                canvas.drawArc(arcRect, -90f, 260f, false, borderPaint);

                borderPaint.setColor(0xFFFF9F0A);
                arcRect.set(cx - 15f, cy - 15f, cx + 15f, cy + 15f);
                canvas.drawArc(arcRect, -90f, 205f, false, borderPaint);

                borderPaint.setColor(0xFF64D2FF);
                arcRect.set(cx - 7f, cy - 7f, cx + 7f, cy + 7f);
                canvas.drawArc(arcRect, -90f, 295f, false, borderPaint);
                borderPaint.setStrokeCap(Paint.Cap.BUTT);
            } else if ("monitor".equals(iconId)) {
                // 科技海蓝精绘仪表表盘弧 + 金属针心
                borderPaint.setStrokeCap(Paint.Cap.ROUND);
                borderPaint.setStrokeWidth(4.5f);
                borderPaint.setColor(0x52FFFFFF);
                arcRect.set(cx - 20f, cy - 18f, cx + 20f, cy + 22f);
                canvas.drawArc(arcRect, 142f, 256f, false, borderPaint);
                borderPaint.setColor(0xFFFFFFFF);
                canvas.drawArc(arcRect, 142f, 175f, false, borderPaint);

                borderPaint.setStrokeWidth(3.2f);
                canvas.drawLine(cx, cy + 3.5f, cx + 10.5f, cy - 8f, borderPaint);
                paint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx, cy + 3.5f, 4.2f, paint);
                paint.setColor(0xFF0A84FF);
                canvas.drawCircle(cx, cy + 3.5f, 1.8f, paint);
                borderPaint.setStrokeCap(Paint.Cap.BUTT);
            } else if ("music".equals(iconId)) {
                // Apple Music 风格饱满纯白双八分音符
                paint.setColor(0xFFFFFFFF);
                canvas.save();
                canvas.rotate(-12f, cx, cy + 8f);
                tempRect.set(cx - 15.5f, cy + 4.5f, cx - 3.5f, cy + 14.5f);
                canvas.drawOval(tempRect, paint);
                tempRect.set(cx + 3.5f, cy + 1.5f, cx + 15.5f, cy + 11.5f);
                canvas.drawOval(tempRect, paint);
                canvas.restore();

                borderPaint.setStrokeCap(Paint.Cap.ROUND);
                borderPaint.setStrokeWidth(3.5f);
                borderPaint.setColor(0xFFFFFFFF);
                canvas.drawLine(cx - 4.6f, cy + 8f, cx - 4.6f, cy - 14f, borderPaint);
                canvas.drawLine(cx + 13.6f, cy + 5f, cx + 13.6f, cy - 17.5f, borderPaint);
                borderPaint.setStrokeWidth(5.6f);
                canvas.drawLine(cx - 4.6f, cy - 14f, cx + 13.6f, cy - 17.5f, borderPaint);
                borderPaint.setStrokeCap(Paint.Cap.BUTT);
            } else if ("flip".equals(iconId)) {
                // 深石墨灰精工翻页时钟 09 | 41
                paint.setColor(0xFF2B3242);
                tempRect.set(cx - 24f, cy - 16f, cx - 2f, cy + 16f);
                canvas.drawRoundRect(tempRect, 6f, 6f, paint);
                tempRect.set(cx + 2f, cy - 16f, cx + 24f, cy + 16f);
                canvas.drawRoundRect(tempRect, 6f, 6f, paint);

                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(15f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFFFFFFFF);
                canvas.drawText("09", cx - 13f, cy + 5.5f, textPaint);
                textPaint.setColor(0xFFFFD60A);
                canvas.drawText("41", cx + 13f, cy + 5.5f, textPaint);

                paint.setColor(0x8812151F);
                canvas.drawRect(cx - 24f, cy - 0.6f, cx + 24f, cy + 0.6f, paint);
            } else if ("focus".equals(iconId)) {
                // 翡翠森绿纯白秒表表冠与指针
                borderPaint.setStrokeCap(Paint.Cap.ROUND);
                borderPaint.setStrokeWidth(3.8f);
                borderPaint.setColor(0x4DFFFFFF);
                canvas.drawCircle(cx, cy + 2f, 18.5f, borderPaint);
                borderPaint.setColor(0xFFFFFFFF);
                arcRect.set(cx - 18.5f, cy - 16.5f, cx + 18.5f, cy + 20.5f);
                canvas.drawArc(arcRect, -90f, 245f, false, borderPaint);
                canvas.drawLine(cx - 5.5f, cy - 21f, cx + 5.5f, cy - 21f, borderPaint);
                canvas.drawLine(cx, cy - 21f, cx, cy - 16.5f, borderPaint);
                canvas.drawLine(cx, cy + 2f, cx, cy - 8f, borderPaint);
                canvas.drawLine(cx, cy + 2f, cx + 7f, cy + 5.5f, borderPaint);
                borderPaint.setStrokeCap(Paint.Cap.BUTT);
            } else if ("board".equals(iconId)) {
                // 蔚蓝天空柔金太阳 + 层次立体白云
                paint.setColor(0xFFFFD60A);
                canvas.drawCircle(cx - 9f, cy - 8f, 10f, paint);
                paint.setColor(0xD8FFFFFF);
                canvas.drawCircle(cx - 3.5f, cy + 3.5f, 9.5f, paint);
                paint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx + 8.5f, cy + 1f, 12f, paint);
                tempRect.set(cx - 13f, cy + 3.5f, cx + 19.5f, cy + 14.5f);
                canvas.drawRoundRect(tempRect, 5.5f, 5.5f, paint);
            } else if ("wallpaper".equals(iconId)) {
                // 暮光紫靛双层雪峰 + 暖金满月 + 双星芒
                paint.setColor(0x99FFFFFF);
                iconPath.reset();
                iconPath.moveTo(cx - 22f, cy + 16f);
                iconPath.lineTo(cx - 7f, cy - 7f);
                iconPath.lineTo(cx + 8f, cy + 16f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);

                paint.setColor(0xF0FFFFFF);
                iconPath.reset();
                iconPath.moveTo(cx - 3f, cy + 16f);
                iconPath.lineTo(cx + 10f, cy - 2f);
                iconPath.lineTo(cx + 23f, cy + 16f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);

                paint.setColor(0xFFFFE58F);
                canvas.drawCircle(cx + 12f, cy - 12f, 4.6f, paint);
                paint.setColor(0xE6FFFFFF);
                canvas.drawCircle(cx - 14f, cy - 14f, 1.8f, paint);
                canvas.drawCircle(cx - 1f, cy - 18f, 1.4f, paint);
            }
        }

        private void drawMacroGrid(Canvas canvas, DeckState.Snapshot snap, long nowMs) {
            paint.setAlpha(255);
            boolean lockArmed = DeckState.getInstance().isLockArmed(nowMs);
            for (int i = 0; i < macroTiles.length; i++) {
                MacroTile tile = macroTiles[i];
                RectF r = tileRects[i];
                boolean pressed = (i == pressedIndex && nowMs < pressedUntilMs);
                boolean armedThis = tile.isLock && lockArmed;
                boolean ackedThis = tile.id.equals(lastTriggeredAction)
                        && lastTriggeredSeq > 0L
                        && snap != null
                        && snap.lastAckedSeq >= lastTriggeredSeq;

                canvas.save();
                if (pressed) {
                    canvas.scale(0.945f, 0.945f, r.centerX(), r.centerY());
                }

                drawGlassTileFrame(canvas, r, i, false, pressed, armedThis);

                if (ackedThis) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(0xFF30D158);
                    canvas.drawCircle(r.right - 20f, r.top + 20f, 3.8f, paint);
                }

                float icx = r.centerX();
                float icy = r.top + 66f;
                paint.setStyle(Paint.Style.FILL);
                if (armedThis) {
                    paint.setColor(0x4DFF453A);
                } else if (pressed) {
                    paint.setColor(0xFFF5F7FA);
                } else {
                    paint.setColor(0x16FFFFFF);
                }
                canvas.drawCircle(icx, icy, 31f, paint);

                int iconCol = armedThis ? 0xFFFF6961 : (pressed ? 0xFF0B0E14 : 0xFFF5F7FA);
                drawMacroVectorIcon(canvas, tile.id, icx, icy, iconCol);

                textPaint.setTypeface(tfMedium);
                textPaint.setTextSize(17f);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(armedThis ? 0xFFFF8A80 : 0xFFF5F7FA);
                canvas.drawText(armedThis ? "再按锁屏" : tile.title, r.centerX(), r.bottom - 24f, textPaint);

                canvas.restore();
            }
        }

        private void drawMacroVectorIcon(Canvas canvas, String id, float cx, float cy, int color) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            borderPaint.setColor(color);
            borderPaint.setStrokeCap(Paint.Cap.ROUND);
            borderPaint.setStrokeJoin(Paint.Join.ROUND);

            if ("mute_toggle".equals(id) || "vol_down".equals(id) || "vol_up".equals(id)) {
                iconPath.reset();
                iconPath.moveTo(cx - 15f, cy - 4.5f);
                iconPath.lineTo(cx - 9f, cy - 4.5f);
                iconPath.lineTo(cx - 2f, cy - 11f);
                iconPath.lineTo(cx - 2f, cy + 11f);
                iconPath.lineTo(cx - 9f, cy + 4.5f);
                iconPath.lineTo(cx - 15f, cy + 4.5f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);

                borderPaint.setStrokeWidth(2.6f);
                if ("mute_toggle".equals(id)) {
                    canvas.drawLine(cx + 4f, cy - 5.5f, cx + 14f, cy + 5.5f, borderPaint);
                    canvas.drawLine(cx + 14f, cy - 5.5f, cx + 4f, cy + 5.5f, borderPaint);
                } else if ("vol_down".equals(id)) {
                    canvas.drawLine(cx + 4.5f, cy, cx + 14f, cy, borderPaint);
                } else {
                    arcRect.set(cx - 3f, cy - 8f, cx + 9f, cy + 8f);
                    canvas.drawArc(arcRect, -50f, 100f, false, borderPaint);
                    canvas.drawLine(cx + 10.5f, cy, cx + 17.5f, cy, borderPaint);
                    canvas.drawLine(cx + 14f, cy - 3.5f, cx + 14f, cy + 3.5f, borderPaint);
                }
            } else if ("media_toggle".equals(id)) {
                iconPath.reset();
                iconPath.moveTo(cx - 13f, cy - 10f);
                iconPath.lineTo(cx - 0.5f, cy);
                iconPath.lineTo(cx - 13f, cy + 10f);
                iconPath.close();
                canvas.drawPath(iconPath, paint);
                tempRect.set(cx + 3f, cy - 9.5f, cx + 7f, cy + 9.5f);
                canvas.drawRoundRect(tempRect, 2f, 2f, paint);
                tempRect.set(cx + 10.5f, cy - 9.5f, cx + 14.5f, cy + 9.5f);
                canvas.drawRoundRect(tempRect, 2f, 2f, paint);
            } else if ("screenshot".equals(id)) {
                borderPaint.setStrokeWidth(2.6f);
                float d = 13.5f, arm = 6f;
                canvas.drawLine(cx - d, cy - d, cx - d + arm, cy - d, borderPaint);
                canvas.drawLine(cx - d, cy - d, cx - d, cy - d + arm, borderPaint);
                canvas.drawLine(cx + d, cy - d, cx + d - arm, cy - d, borderPaint);
                canvas.drawLine(cx + d, cy - d, cx + d, cy - d + arm, borderPaint);
                canvas.drawLine(cx - d, cy + d, cx - d + arm, cy + d, borderPaint);
                canvas.drawLine(cx - d, cy + d, cx - d, cy + d - arm, borderPaint);
                canvas.drawLine(cx + d, cy + d, cx + d - arm, cy + d, borderPaint);
                canvas.drawLine(cx + d, cy + d, cx + d, cy + d - arm, borderPaint);
                borderPaint.setStrokeWidth(2.0f);
                canvas.drawLine(cx - 4.5f, cy, cx + 4.5f, cy, borderPaint);
                canvas.drawLine(cx, cy - 4.5f, cx, cy + 4.5f, borderPaint);
            } else if ("show_desktop".equals(id)) {
                borderPaint.setStrokeWidth(2.4f);
                tempRect.set(cx - 15f, cy - 11.5f, cx + 15f, cy + 8.5f);
                canvas.drawRoundRect(tempRect, 4f, 4f, borderPaint);
                canvas.drawLine(cx - 9f, cy + 13.5f, cx + 9f, cy + 13.5f, borderPaint);
                canvas.drawLine(cx - 8f, cy + 3.5f, cx + 8f, cy + 3.5f, borderPaint);
            } else if ("open_terminal".equals(id)) {
                borderPaint.setStrokeWidth(2.2f);
                tempRect.set(cx - 15f, cy - 11.5f, cx + 15f, cy + 11.5f);
                canvas.drawRoundRect(tempRect, 4.5f, 4.5f, borderPaint);
                borderPaint.setStrokeWidth(2.4f);
                canvas.drawLine(cx - 8.5f, cy - 4f, cx - 3f, cy + 0.5f, borderPaint);
                canvas.drawLine(cx - 3f, cy + 0.5f, cx - 8.5f, cy + 5f, borderPaint);
                canvas.drawLine(cx + 0.5f, cy + 5f, cx + 8.5f, cy + 5f, borderPaint);
            } else if ("lock_pc".equals(id)) {
                borderPaint.setStrokeWidth(2.8f);
                arcRect.set(cx - 7.5f, cy - 14.5f, cx + 7.5f, cy - 0.5f);
                canvas.drawArc(arcRect, 180f, 180f, false, borderPaint);
                canvas.drawLine(cx - 7.5f, cy - 7.5f, cx - 7.5f, cy - 2f, borderPaint);
                canvas.drawLine(cx + 7.5f, cy - 7.5f, cx + 7.5f, cy - 2f, borderPaint);
                tempRect.set(cx - 11.5f, cy - 2f, cx + 11.5f, cy + 14f);
                canvas.drawRoundRect(tempRect, 4.5f, 4.5f, paint);
                paint.setColor(0xFF141822);
                canvas.drawCircle(cx, cy + 5.2f, 2.3f, paint);
            }
            borderPaint.setStrokeCap(Paint.Cap.BUTT);
            borderPaint.setStrokeJoin(Paint.Join.MITER);
        }

        private void drawRippleOverlay(Canvas canvas, long nowMs) {
            if (rippleStartMs < 0L) {
                return;
            }
            long age = nowMs - rippleStartMs;
            if (age < 0L || age >= RIPPLE_DURATION_MS) {
                return;
            }
            float p = age / (float) RIPPLE_DURATION_MS;
            float eased = 1f - (1f - p) * (1f - p);
            borderPaint.setColor(0xFFFFFFFF);
            borderPaint.setAlpha((int) (130 * (1f - p)));
            borderPaint.setStrokeWidth(2.0f * (1f - p * 0.4f));
            canvas.drawCircle(rippleX, rippleY, 24f + 42f * eased, borderPaint);
            borderPaint.setAlpha(255);
        }

        private void drawPageIndicator(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            float dotX = 376f;
            for (int p = 0; p < 2; p++) {
                boolean isCur = (p == currentPage);
                float dw = isCur ? 18f : 5f;
                tempRect.set(dotX, 458f, dotX + dw, 463f);
                paint.setColor(isCur ? 0xFFE5E9F0 : 0xFF3A4254);
                canvas.drawRoundRect(tempRect, 2.5f, 2.5f, paint);
                dotX += dw + 7f;
            }
        }
    }
}
