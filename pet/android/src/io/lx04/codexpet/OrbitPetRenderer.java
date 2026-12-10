package io.lx04.codexpet;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 适配 LX04 硬件加速层的高性能原生 Canvas 渲染器：
 * - GitHub Model Muses 拟人立绘（GPT 白龙娘 / Claude 橘白礼服 / Gemini 星猫娘 / DeepSeek 鲸鱼女仆，6×10 网格形变）
 * - GitHub openpet-ai-girls 像素精灵（9 动作逐帧演出）
 * - 手表双额度太空猫与像素蟹
 */
final class OrbitPetRenderer {
    static final String CHAR_GPT_MUSE = "gpt_muse";
    static final String CHAR_CLAUDE_MUSE = "claude_muse";
    static final String CHAR_GEMINI_MUSE = "gemini_muse";
    static final String CHAR_DEEPSEEK_MUSE = "deepseek_muse";

    static final String CHAR_GPT_GIRL = "gpt_girl";
    static final String CHAR_CLAUDE_GIRL = "claude_girl";
    static final String CHAR_GEMINI_GIRL = "gemini_girl";
    static final String CHAR_MAID = "maid";
    static final String CHAR_CODEX = "codex_cat";
    static final String CHAR_CLAWD = "clawd";

    static final int CODEX_ACCENT = Color.rgb(52, 232, 196);
    static final int CODEX_SEC = Color.rgb(89, 201, 255);
    static final int CODEX_HALO = Color.rgb(22, 77, 89);

    static final int GPT_MUSE_ACCENT = Color.rgb(150, 200, 255);
    static final int GPT_MUSE_SEC = Color.rgb(236, 244, 255);

    static final int DEEPSEEK_ACCENT = Color.rgb(77, 107, 254);
    static final int DEEPSEEK_SEC = Color.rgb(96, 205, 255);

    static final int CLAWD_ACCENT = Color.rgb(255, 154, 92);
    static final int CLAWD_SEC = Color.rgb(255, 174, 201);
    static final int CLAWD_HALO = Color.rgb(79, 45, 71);

    static final int GEMINI_ACCENT = Color.rgb(124, 155, 255);
    static final int GEMINI_SEC = Color.rgb(244, 114, 182);
    static final int GEMINI_TER = Color.rgb(52, 211, 153);
    static final int GEMINI_STAR_GOLD = Color.rgb(255, 214, 102);

    static final int CLAUDE_PETAL_ORANGE = Color.rgb(217, 119, 87);
    static final int CLAUDE_PETAL_PEACH = Color.rgb(242, 194, 155);
    static final int GPT_CLOUD_BLUE = Color.rgb(120, 170, 255);

    static final int ALERT_AMBER = Color.rgb(255, 198, 119);
    static final int THINK_PINK = Color.rgb(255, 150, 185);

    private static final long PULSE_DURATION_MS = 640L;
    private static final long BURST_LIFE_MS = 680L;
    private static final int MAX_BURST_PARTICLES = 24;

    private final Context appContext;
    private Bitmap codexBitmap;
    private Bitmap clawdBitmap;
    private Bitmap gptAvatarBitmap;
    private Bitmap claudeAvatarBitmap;
    private Bitmap geminiAvatarBitmap;

    private final HashMap<String, Bitmap> museAvatars = new HashMap<>();
    private final HashMap<String, Float> museAnchorX = new HashMap<>();
    private final HashMap<String, Float> museNeckY = new HashMap<>();
    private Bitmap museBodyBitmap;
    private Bitmap museGlowBitmap;
    private String loadedMuseChar = "";
    private final float[] museVerts = new float[(MuseMotion.COLS + 1) * (MuseMotion.ROWS + 1) * 2];
    private final Paint museGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    // 同一时刻仅懒加载一张精灵表，控制 1GB 内存上限
    private Bitmap girlSheetBitmap;
    private String loadedGirlSheetChar = "";
    private int sheetCellW = 160;
    private int sheetCellH = 176;
    private final HashMap<String, int[]> girlRowFrames = new HashMap<>();

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect srcRect = new Rect();
    private final RectF oval = new RectF();
    private final RectF dstRect = new RectF();
    private final Path glintArc = new Path();
    private final Path starPath = new Path();

    private RadialGradient codexNebula, clawdNebula, geminiNebula, oceanNebula;
    private RadialGradient codexGlassDark, clawdGlassDark, geminiGlassDark, oceanGlassDark;
    private RadialGradient codexGlassLight, clawdGlassLight, geminiGlassLight, oceanGlassLight;
    private RadialGradient codexGlow, clawdGlow, geminiGlow, oceanGlow;
    private float cachedScaleRadius = -1f;

    private RadialGradient auroraA, auroraB;
    private int cachedAuroraC1 = 0, cachedAuroraC2 = 0;
    private float cachedAuroraRadius = 360f;

    private long pulseStartedMs = -1L;
    private String pulseTargetChar = "";
    private boolean pulseCommitted = false;

    private final HashMap<String, Long> miniBounceEnd = new HashMap<>();

    // 触摸烟花粒子池（绘制过程零内存分配）
    private final float[] bpX = new float[MAX_BURST_PARTICLES];
    private final float[] bpY = new float[MAX_BURST_PARTICLES];
    private final float[] bpVx = new float[MAX_BURST_PARTICLES];
    private final float[] bpVy = new float[MAX_BURST_PARTICLES];
    private final float[] bpSize = new float[MAX_BURST_PARTICLES];
    private final int[] bpColor = new int[MAX_BURST_PARTICLES];
    private final boolean[] bpStar = new boolean[MAX_BURST_PARTICLES];
    private final long[] bpBirthMs = new long[MAX_BURST_PARTICLES];
    private int bpCursor = 0;

    private float rippleX = 0f, rippleY = 0f;
    private long rippleBirthMs = -1L;
    private int rippleColor = CODEX_ACCENT;

    OrbitPetRenderer(Context context) {
        this.appContext = context.getApplicationContext();
        codexBitmap = loadAssetBitmap(context, "mascots/codex_cat.png");
        clawdBitmap = loadAssetBitmap(context, "mascots/clawd.png");
        gptAvatarBitmap = loadAssetBitmap(context, "mascots/gpt_avatar.png");
        claudeAvatarBitmap = loadAssetBitmap(context, "mascots/claude_avatar.png");
        geminiAvatarBitmap = loadAssetBitmap(context, "mascots/gemini_avatar.png");
        for (String mid : new String[]{CHAR_GPT_MUSE, CHAR_CLAUDE_MUSE, CHAR_GEMINI_MUSE, CHAR_DEEPSEEK_MUSE}) {
            museAvatars.put(mid, loadAssetBitmap(context, "mascots/" + mid + "_avatar.png"));
        }
        loadMusesMetadata(context);
        loadGirlsMetadata(context);

        strokePaint.setStyle(Paint.Style.STROKE);
        dashPaint.setStyle(Paint.Style.STROKE);
        dashPaint.setPathEffect(new DashPathEffect(new float[]{12f, 9f}, 0f));
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    static boolean isMuseCharacter(String charId) {
        return CHAR_GPT_MUSE.equals(charId)
            || CHAR_CLAUDE_MUSE.equals(charId)
            || CHAR_GEMINI_MUSE.equals(charId)
            || CHAR_DEEPSEEK_MUSE.equals(charId);
    }

    static boolean isGirlCharacter(String charId) {
        return CHAR_GPT_GIRL.equals(charId)
            || CHAR_CLAUDE_GIRL.equals(charId)
            || CHAR_GEMINI_GIRL.equals(charId);
    }

    static boolean isHumanCharacter(String charId) {
        return isGirlCharacter(charId) || isMuseCharacter(charId);
    }

    static boolean isValidCharacter(String charId) {
        return CHAR_MAID.equals(charId)
            || CHAR_CODEX.equals(charId)
            || CHAR_CLAWD.equals(charId)
            || isGirlCharacter(charId)
            || isMuseCharacter(charId);
    }

    static String displayName(String charId) {
        if (CHAR_GPT_MUSE.equals(charId)) return "GPT 白龙娘";
        if (CHAR_CLAUDE_MUSE.equals(charId)) return "Claude 橘白礼服娘";
        if (CHAR_GEMINI_MUSE.equals(charId)) return "Gemini 星猫娘";
        if (CHAR_DEEPSEEK_MUSE.equals(charId)) return "DeepSeek 鲸鱼女仆";
        if (CHAR_GPT_GIRL.equals(charId)) return "GPT 娘（精灵）";
        if (CHAR_CLAUDE_GIRL.equals(charId)) return "Claude 娘（精灵）";
        if (CHAR_GEMINI_GIRL.equals(charId)) return "Gemini 娘（精灵）";
        if (CHAR_MAID.equals(charId)) return "蓝发女仆";
        if (CHAR_CLAWD.equals(charId)) return "Clawd 小蟹";
        return "Codex 太空猫";
    }

    static int primaryAccentFor(String character) {
        if (CHAR_GPT_MUSE.equals(character)) return GPT_MUSE_ACCENT;
        if (CHAR_DEEPSEEK_MUSE.equals(character)) return DEEPSEEK_ACCENT;
        if (CHAR_CLAUDE_MUSE.equals(character) || CHAR_CLAUDE_GIRL.equals(character) || CHAR_CLAWD.equals(character)) {
            return CLAWD_ACCENT;
        }
        if (CHAR_GEMINI_MUSE.equals(character) || CHAR_GEMINI_GIRL.equals(character)) {
            return GEMINI_ACCENT;
        }
        return CODEX_ACCENT;
    }

    static int secondaryAccentFor(String character) {
        if (CHAR_GPT_MUSE.equals(character)) return GPT_MUSE_SEC;
        if (CHAR_DEEPSEEK_MUSE.equals(character)) return DEEPSEEK_SEC;
        if (CHAR_CLAUDE_MUSE.equals(character) || CHAR_CLAUDE_GIRL.equals(character) || CHAR_CLAWD.equals(character)) {
            return CLAWD_SEC;
        }
        if (CHAR_GEMINI_MUSE.equals(character) || CHAR_GEMINI_GIRL.equals(character)) {
            return GEMINI_SEC;
        }
        return CODEX_SEC;
    }

    private void loadMusesMetadata(Context context) {
        String[] ids = new String[]{CHAR_GPT_MUSE, CHAR_CLAUDE_MUSE, CHAR_GEMINI_MUSE, CHAR_DEEPSEEK_MUSE};
        for (String id : ids) {
            museAnchorX.put(id, 0.5f);
            museNeckY.put(id, 0.28f);
        }
        try (InputStream in = context.getAssets().open("mascots/muses_meta.json");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            JSONObject meta = new JSONObject(out.toString("UTF-8"));
            JSONObject chars = meta.optJSONObject("characters");
            if (chars != null) {
                for (String id : ids) {
                    JSONObject item = chars.optJSONObject(id);
                    if (item != null) {
                        museAnchorX.put(id, (float) item.optDouble("anchor_x_norm", 0.5));
                        museNeckY.put(id, (float) item.optDouble("neck_y_norm", 0.28));
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void loadGirlsMetadata(Context context) {
        int[] fallbackRows = new int[]{6, 8, 8, 4, 5, 8, 6, 6, 6};
        girlRowFrames.put(CHAR_GPT_GIRL, fallbackRows);
        girlRowFrames.put(CHAR_CLAUDE_GIRL, fallbackRows);
        girlRowFrames.put(CHAR_GEMINI_GIRL, fallbackRows);
        try (InputStream in = context.getAssets().open("mascots/girls_meta.json");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            JSONObject meta = new JSONObject(out.toString("UTF-8"));
            sheetCellW = Math.max(32, meta.optInt("cell_w", 160));
            sheetCellH = Math.max(32, meta.optInt("cell_h", 176));
            JSONObject chars = meta.optJSONObject("characters");
            if (chars != null) {
                for (String key : new String[]{CHAR_GPT_GIRL, CHAR_CLAUDE_GIRL, CHAR_GEMINI_GIRL}) {
                    JSONObject item = chars.optJSONObject(key);
                    JSONArray arr = item != null ? item.optJSONArray("row_frames") : null;
                    if (arr != null && arr.length() >= 9) {
                        int[] counts = new int[9];
                        for (int r = 0; r < 9; r++) counts[r] = Math.max(1, arr.optInt(r, 6));
                        girlRowFrames.put(key, counts);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void ensureMuseBodyLoaded(String charId) {
        if (!isMuseCharacter(charId)) {
            if (museBodyBitmap != null && !museBodyBitmap.isRecycled()) museBodyBitmap.recycle();
            if (museGlowBitmap != null && !museGlowBitmap.isRecycled()) museGlowBitmap.recycle();
            museBodyBitmap = null;
            museGlowBitmap = null;
            loadedMuseChar = "";
            return;
        }
        if (charId.equals(loadedMuseChar) && museBodyBitmap != null && !museBodyBitmap.isRecycled()) {
            return;
        }
        if (museBodyBitmap != null && !museBodyBitmap.isRecycled()) museBodyBitmap.recycle();
        if (museGlowBitmap != null && !museGlowBitmap.isRecycled()) museGlowBitmap.recycle();
        museBodyBitmap = loadAssetBitmap(appContext, "mascots/" + charId + "_body.webp");
        museGlowBitmap = null;
        loadedMuseChar = charId;
        if (museBodyBitmap != null && !museBodyBitmap.isRecycled()) {
            try {
                Paint blurPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                blurPaint.setMaskFilter(new BlurMaskFilter(7f, BlurMaskFilter.Blur.NORMAL));
                int[] offset = new int[2];
                Bitmap alphaBmp = museBodyBitmap.extractAlpha(blurPaint, offset);
                if (alphaBmp != null) {
                    Bitmap glow = Bitmap.createBitmap(
                        museBodyBitmap.getWidth(), museBodyBitmap.getHeight(), Bitmap.Config.ARGB_8888);
                    Canvas offC = new Canvas(glow);
                    Paint accentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    accentPaint.setColor(primaryAccentFor(charId));
                    offC.drawBitmap(alphaBmp, offset[0], offset[1], accentPaint);
                    alphaBmp.recycle();
                    museGlowBitmap = glow;
                }
            } catch (Exception ignored) {
                museGlowBitmap = null;
            }
        }
    }

    private void ensureGirlSheetLoaded(String charId) {
        if (!isGirlCharacter(charId)) {
            if (girlSheetBitmap != null && !girlSheetBitmap.isRecycled()) {
                girlSheetBitmap.recycle();
            }
            girlSheetBitmap = null;
            loadedGirlSheetChar = "";
            return;
        }
        if (charId.equals(loadedGirlSheetChar) && girlSheetBitmap != null && !girlSheetBitmap.isRecycled()) {
            return;
        }
        if (girlSheetBitmap != null && !girlSheetBitmap.isRecycled()) {
            girlSheetBitmap.recycle();
        }
        girlSheetBitmap = loadAssetBitmap(appContext, "mascots/" + charId + "_sheet.webp");
        loadedGirlSheetChar = charId;
    }

    private static Bitmap loadAssetBitmap(Context context, String path) {
        try (InputStream in = context.getAssets().open(path)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inScaled = false;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeStream(in, null, opts);
        } catch (Exception ignored) {
            return null;
        }
    }

    void close() {
        Bitmap[] list = new Bitmap[]{
            codexBitmap, clawdBitmap, gptAvatarBitmap, claudeAvatarBitmap, geminiAvatarBitmap,
            girlSheetBitmap, museBodyBitmap, museGlowBitmap
        };
        for (Bitmap b : list) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
        for (Bitmap b : museAvatars.values()) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
        museAvatars.clear();
        codexBitmap = clawdBitmap = gptAvatarBitmap = claudeAvatarBitmap = geminiAvatarBitmap = null;
        girlSheetBitmap = museBodyBitmap = museGlowBitmap = null;
        loadedGirlSheetChar = "";
        loadedMuseChar = "";
    }

    void startPulseTransition(String targetChar, long nowMs) {
        pulseStartedMs = nowMs;
        pulseTargetChar = targetChar;
        pulseCommitted = false;
    }

    boolean isPulseActive(long nowMs) {
        return pulseStartedMs >= 0L && (nowMs - pulseStartedMs) < PULSE_DURATION_MS;
    }

    String pollPulseCommit(long nowMs) {
        if (pulseStartedMs < 0L || pulseCommitted) return null;
        if (nowMs - pulseStartedMs >= (long) (PULSE_DURATION_MS * 0.34f)) {
            pulseCommitted = true;
            return pulseTargetChar;
        }
        return null;
    }

    void drawPulseAt(Canvas canvas, float cx, float cy, float radius, long nowMs) {
        if (!isPulseActive(nowMs)) return;
        canvas.save();
        canvas.translate(cx, cy);
        drawPulseOverlay(canvas, radius, nowMs);
        canvas.restore();
    }

    void triggerMiniBounce(String character, long nowMs) {
        if (character != null) {
            miniBounceEnd.put(character, nowMs + 700L);
        }
    }

    void spawnTouchBurst(float screenX, float screenY, String character, long nowMs) {
        int c1 = primaryAccentFor(character);
        int c2 = secondaryAccentFor(character);
        int c3 = (CHAR_GEMINI_GIRL.equals(character) || CHAR_GEMINI_MUSE.equals(character)) ? GEMINI_STAR_GOLD : Color.WHITE;
        for (int i = 0; i < 14; i++) {
            int slot = bpCursor++ % MAX_BURST_PARTICLES;
            double angle = (Math.PI * 2.0 * i) / 14.0 + ((i % 3) - 1) * 0.14;
            float speed = 95f + (i % 4) * 38f;
            bpX[slot] = screenX;
            bpY[slot] = screenY;
            bpVx[slot] = (float) (Math.cos(angle) * speed);
            bpVy[slot] = (float) (Math.sin(angle) * speed) - 22f;
            bpSize[slot] = 3.2f + (i % 3) * 1.4f;
            bpColor[slot] = (i % 3 == 0) ? c1 : ((i % 3 == 1) ? c2 : c3);
            bpStar[slot] = (i % 2 == 0);
            bpBirthMs[slot] = nowMs;
        }
        rippleX = screenX;
        rippleY = screenY;
        rippleBirthMs = nowMs;
        rippleColor = c1;
    }

    boolean hasActiveBurst(long nowMs) {
        if (rippleBirthMs >= 0L && (nowMs - rippleBirthMs) < BURST_LIFE_MS) return true;
        for (int i = 0; i < MAX_BURST_PARTICLES; i++) {
            if (bpBirthMs[i] > 0L && (nowMs - bpBirthMs[i]) < BURST_LIFE_MS) return true;
        }
        return false;
    }

    void drawTouchBursts(Canvas canvas, long nowMs) {
        if (rippleBirthMs >= 0L) {
            long age = nowMs - rippleBirthMs;
            if (age >= 0L && age < BURST_LIFE_MS) {
                float p = age / (float) BURST_LIFE_MS;
                float eased = 1f - (1f - p) * (1f - p);
                strokePaint.setColor(rippleColor);
                strokePaint.setAlpha((int) (185 * (1f - p)));
                strokePaint.setStrokeWidth(2.6f * (1f - p * 0.5f));
                canvas.drawCircle(rippleX, rippleY, 16f + 78f * eased, strokePaint);
                if (p > 0.15f) {
                    float p2 = (p - 0.15f) / 0.85f;
                    strokePaint.setColor(Color.WHITE);
                    strokePaint.setAlpha((int) (140 * (1f - p2)));
                    strokePaint.setStrokeWidth(1.6f);
                    canvas.drawCircle(rippleX, rippleY, 10f + 56f * p2, strokePaint);
                }
            }
        }
        paint.setShader(null);
        for (int i = 0; i < MAX_BURST_PARTICLES; i++) {
            long birth = bpBirthMs[i];
            if (birth <= 0L) continue;
            long age = nowMs - birth;
            if (age < 0L || age >= BURST_LIFE_MS) continue;
            float p = age / (float) BURST_LIFE_MS;
            float sec = age / 1000f;
            float drag = 1f - 0.35f * p;
            float px = bpX[i] + bpVx[i] * sec * drag;
            float py = bpY[i] + bpVy[i] * sec * drag + 48f * sec * sec;
            float sz = bpSize[i] * (1f - p * 0.45f);
            int alpha = (int) (240 * (1f - p * p));
            paint.setColor(bpColor[i]);
            paint.setAlpha(alpha);
            if (bpStar[i]) {
                drawTinyStar(canvas, px, py, sz * 1.45f, bpColor[i], alpha);
            } else {
                canvas.drawCircle(px, py, sz, paint);
            }
        }
        paint.setAlpha(255);
    }

    void drawAuroraBackground(Canvas canvas, String character, String platform, boolean dark, long nowMs) {
        int baseBg = dark ? Color.rgb(7, 9, 14) : Color.rgb(242, 244, 248);
        canvas.drawColor(baseBg);

        int c1 = primaryAccentFor(character);
        int c2 = ("antigravity".equals(platform) && !isHumanCharacter(character)) ? CLAWD_ACCENT : secondaryAccentFor(character);

        if (cachedAuroraC1 != c1 || cachedAuroraC2 != c2 || auroraA == null) {
            cachedAuroraC1 = c1;
            cachedAuroraC2 = c2;
            auroraA = new RadialGradient(0f, 0f, cachedAuroraRadius,
                new int[]{Color.argb(42, Color.red(c1), Color.green(c1), Color.blue(c1)),
                    Color.argb(12, Color.red(c1), Color.green(c1), Color.blue(c1)), Color.TRANSPARENT},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
            auroraB = new RadialGradient(0f, 0f, cachedAuroraRadius * 1.12f,
                new int[]{Color.argb(34, Color.red(c2), Color.green(c2), Color.blue(c2)),
                    Color.argb(10, Color.red(c2), Color.green(c2), Color.blue(c2)), Color.TRANSPARENT},
                new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP);
        }

        float t = nowMs / 1000f;
        float ax = 190f + (float) Math.sin(t * 0.35f) * 28f;
        float ay = 190f + (float) Math.cos(t * 0.28f) * 20f;
        float bx = 630f + (float) Math.cos(t * 0.31f) * 30f;
        float by = 320f + (float) Math.sin(t * 0.24f) * 22f;

        canvas.save();
        canvas.translate(ax, ay);
        paint.setShader(auroraA);
        paint.setAlpha(dark ? 195 : 105);
        canvas.drawCircle(0f, 0f, cachedAuroraRadius, paint);
        canvas.restore();

        canvas.save();
        canvas.translate(bx, by);
        paint.setShader(auroraB);
        paint.setAlpha(dark ? 185 : 95);
        canvas.drawCircle(0f, 0f, cachedAuroraRadius * 1.12f, paint);
        canvas.restore();

        paint.setShader(null);
        paint.setAlpha(255);
    }

    private void ensureShaders(float domeRadius) {
        if (Math.abs(cachedScaleRadius - domeRadius) < 1f && codexNebula != null) return;
        cachedScaleRadius = domeRadius;

        codexNebula = new RadialGradient(0f, 0f, domeRadius * 1.52f,
            new int[]{Color.argb(155, 22, 86, 94), Color.argb(52, 11, 21, 34), Color.TRANSPARENT},
            new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP);
        clawdNebula = new RadialGradient(0f, 0f, domeRadius * 1.52f,
            new int[]{Color.argb(155, 92, 46, 68), Color.argb(52, 20, 15, 34), Color.TRANSPARENT},
            new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP);
        geminiNebula = new RadialGradient(0f, 0f, domeRadius * 1.52f,
            new int[]{Color.argb(155, 58, 72, 145), Color.argb(52, 26, 20, 56), Color.TRANSPARENT},
            new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP);
        oceanNebula = new RadialGradient(0f, 0f, domeRadius * 1.52f,
            new int[]{Color.argb(155, 24, 52, 120), Color.argb(52, 10, 18, 42), Color.TRANSPARENT},
            new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP);

        codexGlassDark = new RadialGradient(-domeRadius * 0.24f, -domeRadius * 0.26f, domeRadius * 1.16f,
            new int[]{Color.argb(230, 14, 56, 68), Color.argb(242, 7, 16, 26), Color.argb(250, 3, 7, 14)},
            new float[]{0f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        clawdGlassDark = new RadialGradient(-domeRadius * 0.24f, -domeRadius * 0.26f, domeRadius * 1.16f,
            new int[]{Color.argb(230, 56, 28, 52), Color.argb(242, 15, 13, 28), Color.argb(250, 6, 7, 14)},
            new float[]{0f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        geminiGlassDark = new RadialGradient(-domeRadius * 0.24f, -domeRadius * 0.26f, domeRadius * 1.16f,
            new int[]{Color.argb(230, 34, 42, 88), Color.argb(242, 12, 15, 34), Color.argb(250, 5, 7, 16)},
            new float[]{0f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        oceanGlassDark = new RadialGradient(-domeRadius * 0.24f, -domeRadius * 0.26f, domeRadius * 1.16f,
            new int[]{Color.argb(230, 16, 34, 78), Color.argb(242, 8, 14, 32), Color.argb(250, 4, 7, 16)},
            new float[]{0f, 0.68f, 1f}, Shader.TileMode.CLAMP);

        codexGlassLight = new RadialGradient(-domeRadius * 0.24f, -domeRadius * 0.26f, domeRadius * 1.16f,
            new int[]{Color.argb(238, 225, 250, 245), Color.argb(228, 202, 236, 240), Color.argb(238, 178, 214, 230)},
            new float[]{0f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        clawdGlassLight = new RadialGradient(-domeRadius * 0.24f, -domeRadius * 0.26f, domeRadius * 1.16f,
            new int[]{Color.argb(238, 255, 241, 234), Color.argb(228, 244, 224, 236), Color.argb(238, 224, 206, 228)},
            new float[]{0f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        geminiGlassLight = new RadialGradient(-domeRadius * 0.24f, -domeRadius * 0.26f, domeRadius * 1.16f,
            new int[]{Color.argb(238, 236, 242, 255), Color.argb(228, 220, 224, 250), Color.argb(238, 204, 210, 242)},
            new float[]{0f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        oceanGlassLight = new RadialGradient(-domeRadius * 0.24f, -domeRadius * 0.26f, domeRadius * 1.16f,
            new int[]{Color.argb(238, 232, 240, 255), Color.argb(228, 214, 226, 250), Color.argb(238, 196, 212, 244)},
            new float[]{0f, 0.68f, 1f}, Shader.TileMode.CLAMP);

        codexGlow = new RadialGradient(0f, 0f, domeRadius * 0.80f,
            new int[]{Color.argb(145, 52, 232, 196), Color.argb(55, 89, 201, 255), Color.TRANSPARENT},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        clawdGlow = new RadialGradient(0f, 0f, domeRadius * 0.80f,
            new int[]{Color.argb(145, 255, 154, 92), Color.argb(55, 255, 174, 201), Color.TRANSPARENT},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        geminiGlow = new RadialGradient(0f, 0f, domeRadius * 0.80f,
            new int[]{Color.argb(145, 124, 155, 255), Color.argb(60, 244, 114, 182), Color.TRANSPARENT},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        oceanGlow = new RadialGradient(0f, 0f, domeRadius * 0.80f,
            new int[]{Color.argb(145, 96, 140, 255), Color.argb(55, 140, 220, 255), Color.TRANSPARENT},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    private int themeGroup(String character) {
        if (CHAR_CLAUDE_GIRL.equals(character) || CHAR_CLAUDE_MUSE.equals(character) || CHAR_CLAWD.equals(character)) return 1;
        if (CHAR_GEMINI_GIRL.equals(character) || CHAR_GEMINI_MUSE.equals(character)) return 2;
        if (CHAR_GPT_MUSE.equals(character) || CHAR_DEEPSEEK_MUSE.equals(character)) return 3;
        return 0;
    }

    private RadialGradient nebulaShaderFor(int tGroup) {
        if (tGroup == 1) return clawdNebula;
        if (tGroup == 2) return geminiNebula;
        if (tGroup == 3) return oceanNebula;
        return codexNebula;
    }

    private RadialGradient glassShaderFor(int tGroup, boolean darkTheme) {
        if (darkTheme) {
            if (tGroup == 1) return clawdGlassDark;
            if (tGroup == 2) return geminiGlassDark;
            if (tGroup == 3) return oceanGlassDark;
            return codexGlassDark;
        }
        if (tGroup == 1) return clawdGlassLight;
        if (tGroup == 2) return geminiGlassLight;
        if (tGroup == 3) return oceanGlassLight;
        return codexGlassLight;
    }

    private RadialGradient glowShaderFor(int tGroup) {
        if (tGroup == 1) return clawdGlow;
        if (tGroup == 2) return geminiGlow;
        if (tGroup == 3) return oceanGlow;
        return codexGlow;
    }

    private static int miniBgColorFor(int tGroup) {
        if (tGroup == 1) return Color.rgb(38, 22, 34);
        if (tGroup == 2) return Color.rgb(22, 26, 56);
        if (tGroup == 3) return Color.rgb(14, 24, 58);
        return Color.rgb(12, 42, 48);
    }

    void drawStage(Canvas canvas, String character, String state, String actionKey, long actionStartMs,
                   long nowMs, float cx, float cy, float domeRadius, boolean darkTheme, boolean alert, float pressDip) {
        int tGroup = themeGroup(character);
        boolean isClawd = CHAR_CLAWD.equals(character);
        boolean isGirl = isGirlCharacter(character);
        boolean isMuse = isMuseCharacter(character);
        boolean soft = isGirl || isMuse;
        ensureGirlSheetLoaded(isGirl ? character : null);
        ensureMuseBodyLoaded(isMuse ? character : null);

        int accent = primaryAccentFor(character);
        int sec = secondaryAccentFor(character);
        if (alert) accent = blendColor(accent, ALERT_AMBER, 0.48f);

        ensureShaders(domeRadius);

        float t = nowMs / 1000f;
        float speed = ("working".equals(state) || "organizing".equals(state)) ? 1.85f
            : ("thinking".equals(state) ? 1.25f : ("waiting".equals(state) ? 1.55f : 0.78f));
        if ("offline".equals(state) || "paused".equals(state)) speed = 0.28f;

        canvas.save();
        canvas.translate(cx, cy);

        // 1. 外圈极光星云光晕
        paint.setShader(nebulaShaderFor(tGroup));
        paint.setAlpha(darkTheme ? 235 : 95);
        canvas.drawCircle(0f, 0f, domeRadius * 1.52f, paint);

        // 2. 玻璃星舱底球
        paint.setShader(glassShaderFor(tGroup, darkTheme));
        paint.setAlpha(255);
        canvas.drawCircle(0f, 0f, domeRadius, paint);
        paint.setShader(null);

        // Dual outer rim rings (adds extra amber pulse wave when alert/waiting)
        strokePaint.setColor(accent);
        strokePaint.setAlpha(alert ? (int) (115 + 100 * (0.5f + 0.5f * Math.sin(t * 5.2f))) : (darkTheme ? 120 : 160));
        strokePaint.setStrokeWidth(alert ? 2.6f : 1.6f);
        canvas.drawCircle(0f, 0f, domeRadius, strokePaint);

        if ("waiting".equals(state) || alert) {
            float wave = (t * 0.9f) % 1f;
            strokePaint.setColor(ALERT_AMBER);
            strokePaint.setAlpha((int) (185 * (1f - wave)));
            strokePaint.setStrokeWidth(2.0f * (1f - wave * 0.4f));
            canvas.drawCircle(0f, 0f, domeRadius * (1.01f + 0.16f * wave), strokePaint);
        }

        dashPaint.setColor(sec);
        dashPaint.setAlpha(darkTheme ? 82 : 102);
        dashPaint.setStrokeWidth(1.25f);
        canvas.drawCircle(0f, 0f, domeRadius * 1.095f, dashPaint);

        // 3. Drifting theme-matched particles (petals / sparkles / pixel cubes)
        drawParticles(canvas, character, accent, sec, domeRadius, t * speed, darkTheme, alert);

        // 4. Tilted dual-ring holographic orbits
        drawOrbits(canvas, domeRadius, accent, sec, t * speed, darkTheme);

        // 4b. Rising energy beams while actively executing tools / working
        if ("working".equals(state) || "organizing".equals(state)) {
            drawWorkingBeams(canvas, domeRadius, accent, sec, t);
        }

        // 5. 角色运动学与形变控制
        float dx = 0f, dy = 0f, scaleX = 1f, scaleY = 1f, rotDeg = 0f;
        float breath = (float) Math.sin(t * (alert ? 4.4f : 2.3f));
        dy += breath * (soft ? 2.6f : 4.2f);

        if ("thinking".equals(state)) {
            rotDeg += (float) Math.sin(t * 2.2f) * (soft ? 1.8f : 3.5f);
            dx += (float) Math.sin(t * 1.6f) * 2.2f;
        } else if ("working".equals(state) || "organizing".equals(state)) {
            float hop = Math.abs((float) Math.sin(t * 4.4f));
            dy -= hop * (soft ? 4.2f : 7.5f);
            scaleX = 1f + 0.025f * (1f - hop);
            scaleY = 1f - 0.025f * (1f - hop);
        } else if ("waiting".equals(state)) {
            dx += (float) Math.sin(t * 3.6f) * (soft ? 4.0f : 7.5f);
            rotDeg += (float) Math.sin(t * 3.6f) * (soft ? 2.2f : 4.5f);
        } else if ("completed".equals(state)) {
            float jump = Math.abs((float) Math.sin(t * 4.8f));
            dy -= jump * (soft ? 7.5f : 14f);
            scaleX = 1f + 0.04f * jump;
            scaleY = 1f + 0.04f * jump;
        } else if ("error".equals(state)) {
            dy += 6f;
            dx += (float) Math.sin(t * 22f) * 2.5f;
            rotDeg -= 4f;
        } else if ("offline".equals(state) || "paused".equals(state)) {
            dy = (soft ? 4f : 9f) + (float) Math.sin(t * 1.3f) * 1.8f;
            scaleY = 0.96f;
            scaleX = 1.03f;
        }

        if (actionKey != null && !actionKey.isEmpty() && nowMs >= actionStartMs) {
            float ap = Math.min(1f, (nowMs - actionStartMs) / 2600f);
            float env = (float) Math.sin(Math.PI * ap);
            if ("greet".equals(actionKey)) {
                rotDeg += (float) Math.sin(ap * Math.PI * 3f) * (soft ? 4.5f : 10f) * env;
                dy -= 4f * env;
            } else if ("bounce".equals(actionKey)) {
                float b = Math.abs((float) Math.sin(ap * Math.PI * 3f));
                dy -= b * (soft ? 12f : 22f);
                scaleX = 1f - 0.05f * b;
                scaleY = 1f + 0.07f * b;
            } else if ("dash".equals(actionKey)) {
                dx += (float) Math.sin(ap * Math.PI * 2f) * (soft ? 22f : 28f);
                rotDeg += (float) Math.sin(ap * Math.PI * 2f) * (soft ? 5f : 11f);
            } else if ("spin".equals(actionKey)) {
                float spinWave = (float) Math.cos(ap * Math.PI * 2f);
                scaleX *= (Math.abs(spinWave) * 0.86f + 0.14f) * (spinWave >= 0f ? 1f : -1f);
                dy -= 9f * env;
            } else if ("pulse".equals(actionKey)) {
                float s = 1f + 0.10f * (float) Math.sin(ap * Math.PI * 2f) * (1f - ap * 0.4f);
                scaleX *= s;
                scaleY *= s;
                strokePaint.setColor(accent);
                strokePaint.setAlpha((int) (215 * (1f - ap)));
                strokePaint.setStrokeWidth(2.6f);
                canvas.drawCircle(0f, 0f, domeRadius * (0.45f + 0.65f * ap), strokePaint);
            } else if ("shy".equals(actionKey)) {
                scaleX *= (1f - 0.06f * env);
                scaleY *= (1f - 0.05f * env);
                dx += (float) Math.sin(ap * Math.PI * 6f) * 3.5f;
                paint.setShader(null);
                paint.setColor(THINK_PINK);
                paint.setAlpha((int) (135 * env));
                canvas.drawCircle(-domeRadius * 0.32f, 2f, 9f, paint);
                canvas.drawCircle(domeRadius * 0.32f, 2f, 9f, paint);
            } else if ("focus".equals(actionKey)) {
                dx *= 0.25f;
                dy = -3f * env;
                strokePaint.setColor(sec);
                strokePaint.setAlpha((int) (185 * env));
                strokePaint.setStrokeWidth(2f);
                canvas.drawCircle(0f, 0f, domeRadius * 0.78f, strokePaint);
            } else if ("nap".equals(actionKey)) {
                dy = (soft ? 6f : 12f) * env + (float) Math.sin(t * 1.4f) * 1.5f;
                scaleY *= (1f - 0.04f * env);
                scaleX *= (1f + 0.03f * env);
            }
        }

        if (pressDip > 0.005f) {
            dy += 7f * pressDip;
            scaleX *= (1f - 0.07f * pressDip);
            scaleY *= (1f - 0.07f * pressDip);
        }

        if (pulseStartedMs >= 0L) {
            long elapsed = nowMs - pulseStartedMs;
            if (elapsed >= 0L && elapsed < PULSE_DURATION_MS) {
                float p = elapsed / (float) PULSE_DURATION_MS;
                if (p < 0.34f) {
                    float shrink = 1f - 0.35f * (p / 0.34f);
                    scaleX *= shrink;
                    scaleY *= shrink;
                } else {
                    float enter = (p - 0.34f) / 0.66f;
                    float pop = 0.72f + 0.28f * easeOutBack(enter);
                    scaleX *= pop;
                    scaleY *= pop;
                }
            }
        }

        // 6. 全息磁悬浮双椭圆底座
        float shadowY = domeRadius * (soft ? 0.66f : 0.56f);
        float shadowFactor = 1f - Math.max(-0.25f, Math.min(0.25f, dy / 50f));
        paint.setShader(null);
        paint.setColor(accent);
        paint.setAlpha((int) ((darkTheme ? 78 : 96) * shadowFactor));
        oval.set(-domeRadius * 0.44f * shadowFactor, shadowY - 7f, domeRadius * 0.44f * shadowFactor, shadowY + 7f);
        canvas.drawOval(oval, paint);
        strokePaint.setColor(accent);
        strokePaint.setAlpha(darkTheme ? 155 : 165);
        strokePaint.setStrokeWidth(1.4f);
        canvas.drawOval(oval, strokePaint);

        dashPaint.setColor(sec);
        dashPaint.setAlpha(darkTheme ? 120 : 135);
        dashPaint.setStrokeWidth(1.2f);
        oval.set(-domeRadius * 0.56f * shadowFactor, shadowY - 10f, domeRadius * 0.56f * shadowFactor, shadowY + 10f);
        canvas.drawOval(oval, dashPaint);

        // 7. 角色背光光晕与形象绘制（网格立绘 / 像素精灵表 / 宠物插画）
        canvas.save();
        canvas.translate(dx, dy);
        canvas.rotate(rotDeg);
        canvas.scale(scaleX, scaleY);

        if (isMuse) {
            canvas.save();
            canvas.translate(0f, -domeRadius * 0.45f);
            paint.setShader(glowShaderFor(tGroup));
            paint.setAlpha(darkTheme ? 215 : 125);
            canvas.drawCircle(0f, 0f, domeRadius * 0.95f, paint);
            paint.setShader(null);
            canvas.restore();
            drawMuseBody(canvas, character, state, t, domeRadius);
        } else {
            paint.setShader(glowShaderFor(tGroup));
            paint.setAlpha(darkTheme ? 215 : 125);
            canvas.drawCircle(0f, 0f, domeRadius * 0.78f, paint);
            paint.setShader(null);

            if (isGirl && girlSheetBitmap != null && !girlSheetBitmap.isRecycled()) {
                drawGirlSpritesheetFrame(canvas, character, state, actionKey, actionStartMs, nowMs, domeRadius);
            } else {
                Bitmap bmp = isClawd ? clawdBitmap : codexBitmap;
                if (bmp != null && !bmp.isRecycled()) {
                    float targetW = isClawd ? domeRadius * 1.30f : domeRadius * 1.18f;
                    float targetH = targetW * bmp.getHeight() / Math.max(1f, bmp.getWidth());
                    float yShift = isClawd ? -domeRadius * 0.04f : -domeRadius * 0.07f;
                    dstRect.set(-targetW / 2f, yShift - targetH / 2f, targetW / 2f, yShift + targetH / 2f);
                    bmpPaint.setFilterBitmap(!isClawd);
                    bmpPaint.setAlpha(("offline".equals(state) || "paused".equals(state)) ? 210 : 255);
                    canvas.drawBitmap(bmp, null, dstRect, bmpPaint);
                }
            }
        }
        canvas.restore();

        // 8. 状态叠加图标与 Model Muses 专属氛围特效
        if ("thinking".equals(state)) {
            for (int i = 0; i < 3; i++) {
                float ang = t * 2.2f + i * 2.09f;
                float bx = domeRadius * 0.42f + (float) Math.cos(ang) * 14f;
                float by = -domeRadius * 0.50f + (float) Math.sin(ang) * 6f;
                int bc = (i == 0) ? accent : sec;
                paint.setColor(bc);
                paint.setAlpha(205);
                canvas.drawCircle(bx, by, 3.6f + (i % 2) * 1.1f, paint);
            }
        } else if ("completed".equals(state)) {
            for (int i = 0; i < 4; i++) {
                float phase = ((t * 1.3f + i * 0.25f) % 1f);
                float sx = (i - 1.5f) * domeRadius * 0.36f;
                float sy = -domeRadius * 0.42f - phase * 22f;
                drawTinyStar(canvas, sx, sy, 6.5f * (1f - 0.35f * phase), i % 2 == 0 ? accent : sec, (int) (220 * Math.sin(Math.PI * phase)));
            }
        } else if ("offline".equals(state) || "paused".equals(state) || "nap".equals(actionKey)) {
            textPaint.setColor(sec);
            textPaint.setTextSize(16f);
            float drift = (t * 18f) % 24f;
            textPaint.setAlpha((int) (210 * (1f - drift / 24f)));
            canvas.drawText("Z", domeRadius * 0.46f, -domeRadius * 0.36f - drift, textPaint);
            textPaint.setTextSize(12f);
            textPaint.setAlpha((int) (160 * (1f - ((drift + 10f) % 24f) / 24f)));
            canvas.drawText("z", domeRadius * 0.62f, -domeRadius * 0.48f - ((drift + 10f) % 24f), textPaint);
        }

        if (isMuse) {
            drawMuseSignature(canvas, character, domeRadius, t);
        }

        // 9. Glass dome highlight sweep
        drawGlassGlint(canvas, domeRadius, t, darkTheme);

        // 10. Expanding concentric pulse transition overlay (symmetric, no left rotation)
        if (isPulseActive(nowMs)) {
            drawPulseOverlay(canvas, domeRadius, nowMs);
        }

        canvas.restore();
    }

    private void drawMuseBody(Canvas canvas, String character, String state, float t, float domeRadius) {
        if (museBodyBitmap == null || museBodyBitmap.isRecycled()) return;
        int bw = museBodyBitmap.getWidth();
        int bh = museBodyBitmap.getHeight();
        float targetH = domeRadius * 2.25f;
        float targetW = targetH * bw / Math.max(1f, (float) bh);
        float bottom = domeRadius * 0.70f;
        float top = bottom - targetH;

        Float ax = museAnchorX.get(character);
        Float ny = museNeckY.get(character);
        float anchorX = ax != null ? ax : 0.5f;
        float neckYN = ny != null ? ny : 0.28f;
        float left = -anchorX * targetW;

        float[] p = MuseMotion.stateParams(state);
        float tt = t * p[4];
        MuseMotion.computeVerts(
            museVerts, MuseMotion.COLS, MuseMotion.ROWS,
            left, top, targetW, targetH, tt,
            p[0] * targetH, p[1], p[2], neckYN, p[3] * targetW
        );

        if (museGlowBitmap != null && !museGlowBitmap.isRecycled()) {
            int glowAlpha = (int) (70 + 50 * (0.5f + 0.5f * Math.sin(t * 2.4f)));
            museGlowPaint.setAlpha(glowAlpha);
            canvas.drawBitmapMesh(museGlowBitmap, MuseMotion.COLS, MuseMotion.ROWS, museVerts, 0, null, 0, museGlowPaint);
        }
        bmpPaint.setFilterBitmap(true);
        bmpPaint.setAlpha(("offline".equals(state) || "paused".equals(state)) ? 215 : 255);
        canvas.drawBitmapMesh(museBodyBitmap, MuseMotion.COLS, MuseMotion.ROWS, museVerts, 0, null, 0, bmpPaint);
    }

    private void drawMuseSignature(Canvas canvas, String character, float domeRadius, float t) {
        paint.setShader(null);
        if (CHAR_DEEPSEEK_MUSE.equals(character)) {
            // 6 个深海上升气泡（零分配描边圆）
            for (int i = 0; i < 6; i++) {
                float cycle = (t * (0.24f + (i % 3) * 0.05f) + i * 0.17f) % 1f;
                float y = domeRadius * (0.56f - cycle * 2.06f);
                float baseX = ((i % 2 == 0) ? -1f : 1f) * domeRadius * (0.36f + (i % 3) * 0.14f);
                float x = baseX + (float) Math.sin(t * 2.2f + i * 1.4f) * 6f;
                float r = 2.5f + (i % 4) * 1.15f;
                int alpha = (int) (175 * Math.sin(Math.PI * cycle));
                strokePaint.setColor(i % 2 == 0 ? DEEPSEEK_SEC : DEEPSEEK_ACCENT);
                strokePaint.setAlpha(Math.max(0, Math.min(255, alpha)));
                strokePaint.setStrokeWidth(1.3f);
                canvas.drawCircle(x, y, r, strokePaint);
            }
            return;
        }
        if (CHAR_GEMINI_MUSE.equals(character)) {
            // 头部周围 4 个紫/蓝/金轮换闪烁四角星
            float[] sx = new float[]{-0.62f, 0.62f, -0.75f, 0.75f};
            float[] sy = new float[]{-1.28f, -1.26f, -0.72f, -0.70f};
            for (int i = 0; i < 4; i++) {
                float pulse = 0.55f + 0.45f * (float) Math.sin(t * 3.1f + i * 1.57f);
                int phase = ((int) (t * 0.9f) + i) % 3;
                int c = (phase == 0) ? Color.rgb(155, 114, 255)
                    : (phase == 1 ? Color.rgb(79, 163, 255) : GEMINI_STAR_GOLD);
                float arm = 5.2f + 3.4f * pulse;
                float px = sx[i] * domeRadius + (float) Math.sin(t * 1.3f + i) * 3f;
                float py = sy[i] * domeRadius + (float) Math.cos(t * 1.1f + i) * 3f;
                drawTinyStar(canvas, px, py, arm, c, (int) (135 + 115 * pulse));
            }
            return;
        }
        if (CHAR_CLAUDE_MUSE.equals(character)) {
            // 5 片暖橙/浅桃花瓣缓慢飘落
            for (int i = 0; i < 5; i++) {
                float cycle = (t * (0.16f + (i % 3) * 0.03f) + i * 0.21f) % 1f;
                float y = domeRadius * (-1.55f + cycle * 2.18f);
                float baseX = (i - 2) * domeRadius * 0.30f;
                float x = baseX + (float) Math.sin(t * 1.6f + i * 1.9f) * 10f;
                float ang = t * 52f + i * 48f;
                int alpha = (int) (195 * Math.sin(Math.PI * cycle));
                paint.setColor(i % 2 == 0 ? CLAUDE_PETAL_ORANGE : CLAUDE_PETAL_PEACH);
                paint.setAlpha(Math.max(0, Math.min(255, alpha)));
                canvas.save();
                canvas.translate(x, y);
                canvas.rotate(ang);
                oval.set(-3.2f, -1.6f, 3.2f, 1.6f);
                canvas.drawOval(oval, paint);
                canvas.restore();
            }
            return;
        }
        if (CHAR_GPT_MUSE.equals(character)) {
            // 右手附近上下浮动的蓝色小云团 + 3 个白色闪点
            float cx = domeRadius * 0.62f;
            float cy = -domeRadius * 0.95f + (float) Math.sin(t * 2.1f) * 4.5f;
            paint.setColor(GPT_CLOUD_BLUE);
            paint.setAlpha(235);
            canvas.drawCircle(cx - 5.5f, cy + 1.5f, 5.2f, paint);
            canvas.drawCircle(cx + 5.5f, cy + 1.5f, 5.2f, paint);
            canvas.drawCircle(cx, cy - 2.2f, 6.4f, paint);
            oval.set(cx - 8f, cy - 1.5f, cx + 8f, cy + 6.5f);
            canvas.drawRoundRect(oval, 4f, 4f, paint);

            paint.setColor(Color.WHITE);
            paint.setAlpha(185);
            canvas.drawCircle(cx - 2.2f, cy - 4.2f, 1.8f, paint);

            paint.setColor(Color.rgb(24, 48, 96));
            paint.setAlpha(230);
            canvas.drawCircle(cx - 2.5f, cy + 1.0f, 1.15f, paint);
            canvas.drawCircle(cx + 2.5f, cy + 1.0f, 1.15f, paint);

            float[] sx = new float[]{0.46f, 0.78f, -0.56f};
            float[] sy = new float[]{-1.22f, -0.78f, -1.16f};
            for (int i = 0; i < 3; i++) {
                float p = 0.45f + 0.55f * (float) Math.sin(t * 2.8f + i * 2.1f);
                drawTinyStar(canvas, sx[i] * domeRadius, sy[i] * domeRadius, 3.2f + 2.2f * p, Color.WHITE, (int) (110 + 135 * p));
            }
        }
    }

    private void drawGirlSpritesheetFrame(Canvas canvas, String character, String state, String actionKey,
                                          long actionStartMs, long nowMs, float domeRadius) {
        int row = resolveGirlRow(state, actionKey, actionStartMs, nowMs);
        int[] counts = girlRowFrames.get(character);
        int frameCount = (counts != null && row >= 0 && row < counts.length) ? counts[row] : 6;
        float fps = (row == 1 || row == 2 || row == 4 || row == 7) ? 10.5f : (row == 5 ? 5.5f : 7.0f);

        int col;
        if (actionKey != null && !actionKey.isEmpty() && nowMs >= actionStartMs && row != 0) {
            long elapsed = nowMs - actionStartMs;
            col = (int) ((elapsed * fps) / 1000f) % frameCount;
        } else {
            col = (int) ((nowMs * fps) / 1000f) % frameCount;
        }

        int sx = col * sheetCellW;
        int sy = row * sheetCellH;
        srcRect.set(sx, sy, sx + sheetCellW, sy + sheetCellH);

        float targetW = domeRadius * 1.44f;
        float targetH = targetW * sheetCellH / Math.max(1f, (float) sheetCellW);
        float yShift = -domeRadius * 0.08f;
        dstRect.set(-targetW / 2f, yShift - targetH / 2f, targetW / 2f, yShift + targetH / 2f);
        bmpPaint.setFilterBitmap(true);
        bmpPaint.setAlpha(("offline".equals(state) || "paused".equals(state)) ? 215 : 255);
        canvas.drawBitmap(girlSheetBitmap, srcRect, dstRect, bmpPaint);
    }

    private int resolveGirlRow(String state, String actionKey, long actionStartMs, long nowMs) {
        if (actionKey != null && !actionKey.isEmpty() && nowMs >= actionStartMs) {
            if ("greet".equals(actionKey)) return 3;
            if ("bounce".equals(actionKey)) return 4;
            if ("dash".equals(actionKey)) {
                float ap = Math.min(1f, (nowMs - actionStartMs) / 2600f);
                return ap < 0.5f ? 1 : 2;
            }
            if ("shy".equals(actionKey) || "spin".equals(actionKey)) return 8;
            if ("nap".equals(actionKey)) return 5;
            if ("focus".equals(actionKey)) return 6;
            if ("pulse".equals(actionKey)) return 7;
        }
        if ("working".equals(state) || "organizing".equals(state)) return 7;
        if ("thinking".equals(state)) return 6;
        if ("waiting".equals(state)) return 3;
        if ("completed".equals(state)) return 4;
        if ("offline".equals(state) || "paused".equals(state) || "error".equals(state)) return 5;
        return 0;
    }

    void drawMini(Canvas canvas, String character, long nowMs, float cx, float cy, float radius, boolean selected, boolean alert) {
        int tGroup = themeGroup(character);
        boolean isClawd = CHAR_CLAWD.equals(character);
        boolean isMuse = isMuseCharacter(character);
        int accent = primaryAccentFor(character);
        int sec = secondaryAccentFor(character);
        if (alert) accent = blendColor(accent, ALERT_AMBER, 0.5f);

        float t = nowMs / 1000f;
        float bob = (float) Math.sin(t * 2.6f + tGroup * 1.1f) * 2.0f;
        Long endObj = character != null ? miniBounceEnd.get(character) : null;
        long bounceEnd = endObj != null ? endObj : 0L;

        float bounceScale = 1f;
        if (nowMs < bounceEnd) {
            float p = 1f - (bounceEnd - nowMs) / 700f;
            float jump = Math.abs((float) Math.sin(p * Math.PI * 2f));
            bob -= jump * 6.5f;
            bounceScale = 1f + 0.12f * jump;
        }

        canvas.save();
        canvas.translate(cx, cy);

        paint.setShader(null);
        paint.setColor(miniBgColorFor(tGroup));
        paint.setAlpha(242);
        canvas.drawCircle(0f, 0f, radius, paint);

        strokePaint.setColor(accent);
        strokePaint.setAlpha(selected ? 245 : 155);
        strokePaint.setStrokeWidth(selected ? 2.2f : 1.4f);
        canvas.drawCircle(0f, 0f, radius, strokePaint);

        if (selected) {
            dashPaint.setColor(sec);
            dashPaint.setAlpha(140);
            dashPaint.setStrokeWidth(1.2f);
            canvas.drawCircle(0f, 0f, radius + 4.2f, dashPaint);
        }

        // 迷你倾斜轨道圈
        canvas.save();
        canvas.rotate(tGroup == 1 ? 20f : -20f);
        strokePaint.setColor(sec);
        strokePaint.setAlpha(95);
        strokePaint.setStrokeWidth(1.0f);
        oval.set(-radius * 0.94f, -radius * 0.34f, radius * 0.94f, radius * 0.34f);
        canvas.drawOval(oval, strokePaint);
        float nodeAng = t * (tGroup == 1 ? -1.4f : 1.4f);
        paint.setColor(Color.WHITE);
        paint.setAlpha(215);
        canvas.drawCircle((float) Math.cos(nodeAng) * radius * 0.94f, (float) Math.sin(nodeAng) * radius * 0.34f, 2.2f, paint);
        canvas.restore();

        Bitmap bmp;
        if (isMuse) bmp = museAvatars.get(character);
        else if (CHAR_GPT_GIRL.equals(character)) bmp = gptAvatarBitmap;
        else if (CHAR_CLAUDE_GIRL.equals(character)) bmp = claudeAvatarBitmap;
        else if (CHAR_GEMINI_GIRL.equals(character)) bmp = geminiAvatarBitmap;
        else bmp = isClawd ? clawdBitmap : codexBitmap;

        if (bmp != null && !bmp.isRecycled()) {
            canvas.save();
            canvas.translate(0f, bob);
            canvas.scale(bounceScale, bounceScale);
            float targetW = isMuse ? radius * 1.92f
                : (isGirlCharacter(character) ? radius * 1.56f : (isClawd ? radius * 1.42f : radius * 1.32f));
            float targetH = targetW * bmp.getHeight() / Math.max(1f, bmp.getWidth());
            dstRect.set(-targetW / 2f, -targetH / 2f, targetW / 2f, targetH / 2f);
            bmpPaint.setFilterBitmap(!isClawd);
            bmpPaint.setAlpha(255);
            canvas.drawBitmap(bmp, null, dstRect, bmpPaint);
            canvas.restore();
        }
        canvas.restore();
    }

    private void drawParticles(Canvas canvas, String character, int accent, int sec,
                               float domeRadius, float phase, boolean darkTheme, boolean alert) {
        paint.setShader(null);
        boolean isClawd = CHAR_CLAWD.equals(character);
        boolean isGemini = CHAR_GEMINI_GIRL.equals(character) || CHAR_GEMINI_MUSE.equals(character);
        boolean isClaude = CHAR_CLAUDE_GIRL.equals(character) || CHAR_CLAUDE_MUSE.equals(character);

        for (int i = 0; i < 20; i++) {
            float angle = i * 2.39996f + phase * (0.28f + (i % 3) * 0.08f);
            float rad = domeRadius * (0.34f + ((i * 37) % 58) / 100f);
            float x = (float) Math.cos(angle) * rad;
            float y = (float) Math.sin(angle) * rad * 0.74f;
            if (isClaude) {
                y = ((y + phase * 18f + domeRadius) % (domeRadius * 1.6f)) - domeRadius * 0.8f;
            }
            int c;
            if (alert && i % 4 == 0) c = ALERT_AMBER;
            else if (isGemini && i % 3 == 2) c = GEMINI_TER;
            else c = (i % 3 == 0) ? sec : accent;
            int alpha = (int) ((darkTheme ? 165 : 130) * (0.45f + 0.55f * Math.sin(phase * 1.7f + i)));
            paint.setColor(c);
            paint.setAlpha(alpha);
            if (isClawd && i % 3 == 0) {
                float sz = 2.4f + (i % 3) * 1.1f;
                canvas.drawRect(x - sz / 2f, y - sz / 2f, x + sz / 2f, y + sz / 2f, paint);
            } else if ((isGemini || isClaude) && i % 4 == 0) {
                drawTinyStar(canvas, x, y, 3.6f + (i % 2) * 1.6f, c, alpha);
            } else {
                canvas.drawCircle(x, y, 1.4f + (i % 3) * 0.7f, paint);
            }
        }
    }

    private void drawWorkingBeams(Canvas canvas, float domeRadius, int accent, int sec, float t) {
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 5; i++) {
            float x = (i - 2) * domeRadius * 0.28f;
            float cycle = (t * 0.9f + i * 0.21f) % 1f;
            float bottom = domeRadius * 0.62f - cycle * domeRadius * 0.95f;
            float top = bottom - 22f;
            strokePaint.setColor(i % 2 == 0 ? accent : sec);
            strokePaint.setAlpha((int) (135 * Math.sin(Math.PI * cycle)));
            strokePaint.setStrokeWidth(1.8f);
            canvas.drawLine(x, bottom, x, top, strokePaint);
        }
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawTinyStar(Canvas canvas, float cx, float cy, float arm, int color, int alpha) {
        float waist = Math.max(0.9f, arm * 0.28f);
        starPath.reset();
        starPath.moveTo(cx, cy - arm);
        starPath.lineTo(cx + waist, cy - waist);
        starPath.lineTo(cx + arm, cy);
        starPath.lineTo(cx + waist, cy + waist);
        starPath.lineTo(cx, cy + arm);
        starPath.lineTo(cx - waist, cy + waist);
        starPath.lineTo(cx - arm, cy);
        starPath.lineTo(cx - waist, cy - waist);
        starPath.close();
        paint.setShader(null);
        paint.setColor(color);
        paint.setAlpha(Math.max(0, Math.min(255, alpha)));
        canvas.drawPath(starPath, paint);
    }

    private void drawOrbits(Canvas canvas, float domeRadius, int accent, int sec, float phase, boolean darkTheme) {
        float rx1 = domeRadius * 0.94f, ry1 = domeRadius * 0.31f;
        float rx2 = domeRadius * 0.88f, ry2 = domeRadius * 0.39f;

        canvas.save();
        canvas.rotate(-19f);
        strokePaint.setColor(accent);
        strokePaint.setAlpha(darkTheme ? 92 : 125);
        strokePaint.setStrokeWidth(1.25f);
        oval.set(-rx1, -ry1, rx1, ry1);
        canvas.drawOval(oval, strokePaint);
        drawOrbitNode(canvas, phase * 1.1f, rx1, ry1, accent, 3.0f);
        drawOrbitNode(canvas, phase * 1.1f + (float) Math.PI, rx1, ry1, accent, 2.2f);
        canvas.restore();

        canvas.save();
        canvas.rotate(24f);
        strokePaint.setColor(sec);
        strokePaint.setAlpha(darkTheme ? 78 : 108);
        strokePaint.setStrokeWidth(1.15f);
        oval.set(-rx2, -ry2, rx2, ry2);
        canvas.drawOval(oval, strokePaint);
        drawOrbitNode(canvas, -phase * 0.85f + 0.7f, rx2, ry2, sec, 2.7f);
        drawOrbitNode(canvas, -phase * 0.85f + 0.7f + (float) Math.PI, rx2, ry2, sec, 2.0f);
        canvas.restore();
    }

    private void drawOrbitNode(Canvas canvas, float angle, float rx, float ry, int glowColor, float coreR) {
        float x = (float) Math.cos(angle) * rx;
        float y = (float) Math.sin(angle) * ry;
        paint.setShader(null);
        paint.setColor(glowColor);
        paint.setAlpha(85);
        canvas.drawCircle(x, y, coreR * 2.5f, paint);
        paint.setColor(Color.WHITE);
        paint.setAlpha(235);
        canvas.drawCircle(x, y, coreR, paint);
    }

    private void drawGlassGlint(Canvas canvas, float domeRadius, float t, boolean darkTheme) {
        float sweepCycle = (t % 6.0f) / 6.0f;
        float sweepAlpha = sweepCycle < 0.16f ? (float) Math.sin(Math.PI * sweepCycle / 0.16f) : 0f;
        strokePaint.setColor(Color.WHITE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setAlpha((int) ((darkTheme ? 95 : 140) + 75 * sweepAlpha));
        strokePaint.setStrokeWidth(2.4f);
        float r = domeRadius * 0.86f;
        oval.set(-r, -r, r, r);
        glintArc.reset();
        glintArc.addArc(oval, 200f, 52f);
        canvas.drawPath(glintArc, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);

        paint.setShader(null);
        paint.setColor(Color.WHITE);
        paint.setAlpha((int) (130 + 90 * sweepAlpha));
        canvas.drawCircle(-domeRadius * 0.34f, -domeRadius * 0.78f, 2.3f, paint);
    }

    private void drawPulseOverlay(Canvas canvas, float domeRadius, long nowMs) {
        float p = Math.max(0f, Math.min(1f, (nowMs - pulseStartedMs) / (float) PULSE_DURATION_MS));
        int c1 = primaryAccentFor(pulseTargetChar);
        int c2 = secondaryAccentFor(pulseTargetChar);

        for (int i = 0; i < 3; i++) {
            float delay = i * 0.14f;
            if (p <= delay) continue;
            float rp = Math.min(1f, (p - delay) / (1f - delay));
            float eased = 1f - (1f - rp) * (1f - rp);
            float radius = domeRadius * (0.28f + 1.15f * eased);
            int alpha = (int) (235 * (1f - rp) * (1f - rp * 0.35f));
            strokePaint.setColor(i == 1 ? c2 : c1);
            strokePaint.setAlpha(alpha);
            strokePaint.setStrokeWidth(3.2f - i * 0.7f);
            canvas.drawCircle(0f, 0f, radius, strokePaint);
        }

        float starFade = 1f - Math.min(1f, p / 0.82f);
        if (starFade > 0.02f) {
            float arm = domeRadius * (0.30f + 0.88f * (1f - (1f - p) * (1f - p)));
            drawTinyStar(canvas, 0f, 0f, arm, Color.WHITE, (int) (215 * starFade));
        }
    }

    private static float easeOutBack(float t) {
        float c1 = 1.70158f;
        float c3 = c1 + 1f;
        float x = Math.max(0f, Math.min(1f, t)) - 1f;
        return 1f + c3 * x * x * x + c1 * x * x;
    }

    static int blendColor(int from, int to, float ratio) {
        float inv = 1f - ratio;
        int r = (int) (Color.red(from) * inv + Color.red(to) * ratio);
        int g = (int) (Color.green(from) * inv + Color.green(to) * ratio);
        int b = (int) (Color.blue(from) * inv + Color.blue(to) * ratio);
        return Color.rgb(r, g, b);
    }
}
