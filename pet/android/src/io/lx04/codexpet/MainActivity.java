package io.lx04.codexpet;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Random;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int PAGE_OVERVIEW = 0;
    private static final int PAGE_QUOTA = 1;
    private static final int PAGE_CLOCK = 2;

    private static final String THEME_AUTO = "auto";
    private static final String THEME_DARK = "dark";
    private static final String THEME_LIGHT = "light";

    private PetView pet;
    private SharedPreferences settings;
    private final BroadcastReceiver changed = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (pet != null) pet.readSnapshot(); }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        settings = getSharedPreferences("settings", MODE_PRIVATE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        pet = new PetView(this);
        setContentView(pet);
        registerReceiver(changed, new IntentFilter(StateReceiver.CHANGED));
        applyBrightness();
        immerse();
        applyLaunchIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyLaunchIntent(intent);
    }

    private void applyLaunchIntent(Intent intent) {
        if (intent == null || pet == null) return;
        String pageArg = intent.getStringExtra("page");
        if ("overview".equals(pageArg)) pet.setPage(PAGE_OVERVIEW);
        else if ("quota".equals(pageArg)) pet.setPage(PAGE_QUOTA);
        else if ("clock".equals(pageArg)) pet.setPage(PAGE_CLOCK);

        String charArg = intent.getStringExtra("character");
        if (OrbitPetRenderer.isValidCharacter(charArg)) {
            pet.switchCharacter(charArg);
        }
    }

    private void immerse() {
        pet.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private void applyBrightness() {
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        attrs.screenBrightness = settings.getFloat("brightness", .65f);
        getWindow().setAttributes(attrs);
    }

    private void home() {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
        finish();
    }

    private void menu() {
        new AlertDialog.Builder(this).setTitle("AGY × Codex 桌面伴侣 v2.1")
            .setItems(new String[]{"切换宠物角色 (10款)", "选择互动动作", "外观与显示设置", "角色与数据来源", "返回小爱"}, (d, which) -> {
                if (which == 0) chooseCharacter();
                else if (which == 1) actions();
                else if (which == 2) preferences();
                else if (which == 3) new AlertDialog.Builder(this).setTitle("角色与数据来源")
                    .setMessage("• GPT/Claude/Gemini/DeepSeek 立绘：Model Muses（ZipZipPipe 等，非商业署名；DeepSeek 为 CC BY-NC-SA 4.0），详见 assets/mascots/MUSES_CREDITS.txt。\n\n"
                        + "• GPT 娘 / Claude 娘 / Gemini 娘：来自 GitHub AwesomeHou/openpet-ai-girls 开源二次元 AI 拟人精灵表，支持 9 动作逐帧演出。\n\n"
                        + "• 蓝发女仆（dsh-pet）：来自 PC2005-cloud/dsh-pet (MIT)。\n\n"
                        + "• Codex 太空猫 & Clawd 小蟹：适配自本地手表双额度仪表盘项目。\n\n"
                        + "• 双平台项目与额度：本地状态桥只读同步 Antigravity & Codex 项目元数据与实时配额，不上传对话正文或密钥。")
                    .setPositiveButton("知道了", null).show();
                else home();
            }).setNegativeButton("关闭", null).show();
    }

    private void chooseCharacter() {
        final String[] keys = {
            OrbitPetRenderer.CHAR_GPT_MUSE,
            OrbitPetRenderer.CHAR_CLAUDE_MUSE,
            OrbitPetRenderer.CHAR_GEMINI_MUSE,
            OrbitPetRenderer.CHAR_DEEPSEEK_MUSE,
            OrbitPetRenderer.CHAR_GPT_GIRL,
            OrbitPetRenderer.CHAR_CLAUDE_GIRL,
            OrbitPetRenderer.CHAR_GEMINI_GIRL,
            OrbitPetRenderer.CHAR_MAID,
            OrbitPetRenderer.CHAR_CODEX,
            OrbitPetRenderer.CHAR_CLAWD
        };
        final String[] names = {
            "GPT · 白龙娘（Model Muses 立绘）",
            "Claude · 橘白礼服娘（Model Muses 立绘）",
            "Gemini · 星猫娘（Model Muses 立绘）",
            "DeepSeek · 鲸鱼女仆（Model Muses 立绘）",
            "GPT 娘 · 9 动作像素精灵",
            "Claude 娘 · 9 动作像素精灵",
            "Gemini 娘 · 9 动作像素精灵",
            "蓝发女仆（16 种原版动画）",
            "Codex 太空猫（极光星舱）",
            "Clawd 小蟹（像素星云舱）"
        };
        String cur = pet.character;
        int checked = 0;
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(cur)) checked = i;
        new AlertDialog.Builder(this).setTitle("切换桌面搭子")
            .setSingleChoiceItems(names, checked, (d, which) -> {
                pet.switchCharacter(keys[which]);
                d.dismiss();
                immerse();
            }).setNegativeButton("关闭", null).show();
    }

    private void actions() {
        if (OrbitPetRenderer.CHAR_MAID.equals(pet.character)) {
            String[] keys = pet.motion.availableActions();
            String[] labels = new String[keys.length];
            for (int i = 0; i < keys.length; i++) labels[i] = MotionController.ACTIONS.get(keys[i])[0];
            new AlertDialog.Builder(this).setTitle("女仆互动 · " + keys.length + " 种动作")
                .setItems(labels, (d, which) -> {
                    pet.motion.play(keys[which], SystemClock.elapsedRealtime());
                    pet.refreshState();
                    pet.invalidate();
                    immerse();
                }).setNegativeButton("关闭", null).show();
        } else {
            String[] keys = pet.motion.availableOrbitActions();
            String[] labels = new String[keys.length];
            for (int i = 0; i < keys.length; i++) labels[i] = MotionController.ORBIT_ACTIONS.get(keys[i])[0];
            String title = OrbitPetRenderer.displayName(pet.character) + "互动";
            new AlertDialog.Builder(this).setTitle(title + " · " + keys.length + " 种动作")
                .setItems(labels, (d, which) -> {
                    pet.motion.playOrbit(keys[which], SystemClock.elapsedRealtime());
                    pet.refreshState();
                    pet.invalidate();
                    immerse();
                }).setNegativeButton("关闭", null).show();
        }
    }

    private void preferences() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(28, 6, 28, 8);

        TextView sizeLabel = new TextView(this);
        sizeLabel.setText("宠物大小");
        box.addView(sizeLabel);
        SeekBar size = new SeekBar(this);
        size.setMax(50);
        size.setProgress((int) (settings.getFloat("scale", .92f) * 100) - 70);
        box.addView(size);

        TextView lightLabel = new TextView(this);
        lightLabel.setText("本应用亮度");
        box.addView(lightLabel);
        SeekBar light = new SeekBar(this);
        light.setMax(90);
        light.setProgress((int) (settings.getFloat("brightness", .65f) * 100) - 10);
        box.addView(light);

        TextView themeLabel = new TextView(this);
        themeLabel.setText("背景主题模式");
        themeLabel.setPadding(0, 10, 0, 2);
        box.addView(themeLabel);

        RadioGroup themeGroup = new RadioGroup(this);
        themeGroup.setOrientation(RadioGroup.HORIZONTAL);
        String curTheme = settings.getString("theme", THEME_AUTO);
        RadioButton rbAuto = new RadioButton(this); rbAuto.setText("跟随角色"); rbAuto.setId(1);
        RadioButton rbDark = new RadioButton(this); rbDark.setText("极光深空"); rbDark.setId(2);
        RadioButton rbLight = new RadioButton(this); rbLight.setText("清爽浅色"); rbLight.setId(3);
        themeGroup.addView(rbAuto);
        themeGroup.addView(rbDark);
        themeGroup.addView(rbLight);
        themeGroup.check(THEME_DARK.equals(curTheme) ? 2 : (THEME_LIGHT.equals(curTheme) ? 3 : 1));
        box.addView(themeGroup);

        CheckBox bubbles = new CheckBox(this);
        bubbles.setText("显示宠物气泡");
        bubbles.setChecked(settings.getBoolean("bubbles", true));
        box.addView(bubbles);

        CheckBox ambient = new CheckBox(this);
        ambient.setText("自动穿插小动作");
        ambient.setChecked(settings.getBoolean("ambient", true));
        box.addView(ambient);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        new AlertDialog.Builder(this).setTitle("外观与显示设置").setView(scroll).setNegativeButton("取消", null)
            .setPositiveButton("保存", (d, w) -> {
                int checkedId = themeGroup.getCheckedRadioButtonId();
                String nextTheme = checkedId == 2 ? THEME_DARK : (checkedId == 3 ? THEME_LIGHT : THEME_AUTO);
                settings.edit()
                    .putFloat("scale", (size.getProgress() + 70) / 100f)
                    .putFloat("brightness", (light.getProgress() + 10) / 100f)
                    .putString("theme", nextTheme)
                    .putBoolean("bubbles", bubbles.isChecked())
                    .putBoolean("ambient", ambient.isChecked())
                    .apply();
                applyBrightness();
                pet.invalidate();
                immerse();
            }).show();
    }

    @Override protected void onResume() { super.onResume(); if (pet != null) { immerse(); pet.resume(); } }
    @Override protected void onPause() { if (pet != null) pet.pause(); super.onPause(); }
    @Override protected void onDestroy() { unregisterReceiver(changed); if (pet != null) pet.close(); super.onDestroy(); }
    @Override public void onBackPressed() { home(); }

    private final class PetView extends View {
        private final TimeZone shanghaiTz = TimeZone.getTimeZone("Asia/Shanghai");
        private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface tfMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Typeface tfLight = Typeface.create("sans-serif-light", Typeface.NORMAL);
        private final SimpleDateFormat fmtTime = new SimpleDateFormat("HH:mm", Locale.CHINA);
        private final SimpleDateFormat fmtDateLong = new SimpleDateFormat("M月d日 EEEE", Locale.CHINA);
        private final SimpleDateFormat fmtDateShort = new SimpleDateFormat("M月d日 E", Locale.CHINA);
        private final Date tmpDate = new Date();

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF cardRect = new RectF();
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final ExecutorService decoder = Executors.newSingleThreadExecutor();
        private final LruCache<String, Bitmap> frames = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
            @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
        };
        private final HashSet<String> pending = new HashSet<>();
        private final OrbitPetRenderer orbitRenderer;

        private JSONObject manifest = new JSONObject(), snapshot = new JSONObject(), selected = new JSONObject();
        private String focus = "", clip = "idle", state = "syncing", previousState = "", previousTurn = "";
        private String character;
        private int page = PAGE_OVERVIEW;
        private long received, clipStarted = SystemClock.elapsedRealtime(), lastTap;
        private MotionController motion;
        private float downX, downY, pressDip;
        private boolean active, disposed, oneShot, pressing, longPressed, swiping;
        private Bitmap lastFrame;

        private final Runnable longPressTask = () -> {
            if (pressing && !swiping && !disposed) {
                longPressed = true;
                pressing = false;
                menu();
            }
        };

        private final Runnable tick = new Runnable() {
            @Override public void run() {
                if (!active || disposed) return;
                long nowElapsed = SystemClock.elapsedRealtime();
                String commitChar = orbitRenderer.pollPulseCommit(nowElapsed);
                if (commitChar != null) {
                    applyCharacterInternal(commitChar);
                }
                pressDip += ((pressing ? 1f : 0f) - pressDip) * 0.42f;
                if (!pressing && pressDip < 0.01f) pressDip = 0f;
                refreshState();
                invalidate();
                long delay = (orbitRenderer.isPulseActive(nowElapsed) || orbitRenderer.hasActiveBurst(nowElapsed)
                    || pressDip > 0.01f) ? 40L : (OrbitPetRenderer.CHAR_MAID.equals(character) ? 83L : 62L);
                handler.postDelayed(this, delay);
            }
        };

        PetView(Context c) {
            super(c);
            setLayerType(View.LAYER_TYPE_HARDWARE, null);
            fmtTime.setTimeZone(shanghaiTz);
            fmtDateLong.setTimeZone(shanghaiTz);
            fmtDateShort.setTimeZone(shanghaiTz);
            strokePaint.setStyle(Paint.Style.STROKE);
            orbitRenderer = new OrbitPetRenderer(c);

            String savedChar = settings.getString("character", OrbitPetRenderer.CHAR_GPT_MUSE);
            if (!settings.getBoolean("v2_default_char_applied", false)) {
                savedChar = OrbitPetRenderer.CHAR_GPT_GIRL;
                settings.edit().putString("character", savedChar).putBoolean("v2_default_char_applied", true).apply();
            }
            if (!settings.getBoolean("v3_muse_default_applied", false)) {
                savedChar = OrbitPetRenderer.CHAR_GPT_MUSE;
                settings.edit().putString("character", savedChar).putBoolean("v3_muse_default_applied", true).apply();
            } else if (!OrbitPetRenderer.isValidCharacter(savedChar)) {
                savedChar = OrbitPetRenderer.CHAR_GPT_MUSE;
            }
            character = savedChar;

            try { manifest = new JSONObject(readAsset("pet-manifest.json")).getJSONObject("animations"); } catch (Exception ignored) {}
            HashMap<String, Long> durations = new HashMap<>();
            for (Iterator<String> i = manifest.keys(); i.hasNext();) {
                String key = i.next();
                JSONObject info = manifest.optJSONObject(key);
                durations.put(key, info.optInt("frames", 1) * 1000L / Math.max(1, info.optInt("fps", 12)));
            }
            motion = new MotionController(durations, new Random());
            readSnapshot();
        }

        private String readAsset(String path) throws Exception {
            try (InputStream in = getAssets().open(path); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) != -1) out.write(b, 0, n);
                return out.toString("UTF-8");
            }
        }

        void setPage(int nextPage) {
            if (nextPage < PAGE_OVERVIEW || nextPage > PAGE_CLOCK) return;
            page = nextPage;
            invalidate();
        }

        void switchCharacter(String nextChar) {
            if (nextChar == null || !OrbitPetRenderer.isValidCharacter(nextChar)) {
                return;
            }
            if (nextChar.equals(character)) return;
            if (page == PAGE_QUOTA) {
                applyCharacterInternal(nextChar);
                invalidate();
                return;
            }
            long nowElapsed = SystemClock.elapsedRealtime();
            orbitRenderer.startPulseTransition(nextChar, nowElapsed);
            invalidate();
        }

        private void applyCharacterInternal(String nextChar) {
            character = nextChar;
            settings.edit().putString("character", nextChar).apply();
            if (!OrbitPetRenderer.CHAR_MAID.equals(nextChar)) {
                lastFrame = null;
            }
        }

        void readSnapshot() {
            SharedPreferences prefs = getSharedPreferences("codex-state", MODE_PRIVATE);
            try { snapshot = new JSONObject(prefs.getString("snapshot", "{}")); } catch (Exception e) { snapshot = new JSONObject(); }
            received = prefs.getLong("received_elapsed", 0);
            refreshState();
            invalidate();
        }

        private JSONObject currentSession() {
            JSONArray list = snapshot.optJSONArray("sessions");
            if (!focus.isEmpty() && list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject s = list.optJSONObject(i);
                    if (s != null && focus.equals(s.optString("session_id"))) return s;
                }
            }
            focus = "";
            return snapshot;
        }

        private int currentSessionIndex(JSONArray list) {
            if (list == null || list.length() == 0) return 0;
            String id = selected.optString("session_id");
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item != null && id.equals(item.optString("session_id"))) return i;
            }
            return 0;
        }

        private long clockMs() {
            long delta = SystemClock.elapsedRealtime() - received;
            return snapshot.optLong("sent_ms", System.currentTimeMillis()) + Math.max(0, delta);
        }

        private void refreshState() {
            selected = currentSession();
            long age = SystemClock.elapsedRealtime() - received;
            state = snapshot.has("sent_ms") ? (age < 0 || age > 15000 ? "offline" : selected.optString("state", "syncing")) : "syncing";
            String currentTurn = selected.optString("session_id") + ":" + selected.optString("turn_id");
            if (!currentTurn.equals(previousTurn)) {
                if (!"idle".equals(state) && !"offline".equals(state) && !"syncing".equals(state)) {
                    if (page == PAGE_CLOCK) page = PAGE_OVERVIEW;
                }
                previousTurn = currentTurn;
            }
            if (!state.equals(previousState)) {
                if ("waiting".equals(state) || "error".equals(state)) {
                    page = PAGE_OVERVIEW;
                }
                previousState = state;
            }
            motion.update(state, currentTurn, SystemClock.elapsedRealtime(), settings.getBoolean("ambient", true));
            if (!clip.equals(motion.clip) || clipStarted != motion.started) {
                android.util.Log.d("LX04Pet", "clip=" + motion.clip + " state=" + state + " char=" + character);
            }
            clip = motion.clip;
            clipStarted = motion.started;
            oneShot = motion.once;
        }

        private int frameCount() {
            JSONObject info = manifest.optJSONObject(clip);
            return info == null ? 1 : Math.max(1, info.optInt("frames", 1));
        }

        private void frame(String name, int index) {
            final String key = name + ":" + index;
            synchronized (pending) {
                if (disposed || frames.get(key) != null || pending.contains(key)) return;
                pending.add(key);
            }
            final String filename = String.format(Locale.US, "pet/%s/%04d.webp", name, index);
            decoder.execute(() -> {
                Bitmap bitmap = null;
                try (InputStream in = getAssets().open(filename)) {
                    BitmapFactory.Options options = new BitmapFactory.Options();
                    options.inScaled = false;
                    options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    bitmap = BitmapFactory.decodeStream(in, null, options);
                } catch (Exception ignored) {}
                if (!disposed && bitmap != null) frames.put(key, bitmap);
                synchronized (pending) { pending.remove(key); }
                if (!disposed) postInvalidate();
            });
        }

        private void sprite(Canvas c, float centerX, float bottom, float width) {
            int count = frameCount();
            long elapsed = SystemClock.elapsedRealtime() - clipStarted;
            int index = (int) (elapsed * 12 / 1000);
            index = oneShot ? Math.min(count - 1, index) : index % count;
            Bitmap ready = frames.get(clip + ":" + index);
            if (ready != null) lastFrame = ready;
            for (int i = 0; i < 5; i++) frame(clip, (index + i) % count);
            if (lastFrame != null) {
                float h = width * lastFrame.getHeight() / lastFrame.getWidth();
                paint.setColor(Color.WHITE);
                paint.setAlpha(255);
                paint.setFilterBitmap(true);
                rect.set(centerX - width / 2f, bottom - h, centerX + width / 2f, bottom);
                c.drawBitmap(lastFrame, null, rect, paint);
            }
        }

        private boolean isDarkSurface() {
            if (page == PAGE_QUOTA) return true;
            String theme = settings.getString("theme", THEME_AUTO);
            if (THEME_DARK.equals(theme)) return true;
            if (THEME_LIGHT.equals(theme)) return false;
            return !OrbitPetRenderer.CHAR_MAID.equals(character);
        }

        private int accentForState(boolean dark) {
            if ("waiting".equals(state)) return dark ? Color.rgb(255, 198, 119) : Color.rgb(168, 108, 22);
            if ("completed".equals(state)) return dark ? OrbitPetRenderer.CODEX_ACCENT : Color.rgb(22, 138, 106);
            if ("error".equals(state)) return dark ? Color.rgb(255, 126, 134) : Color.rgb(176, 62, 74);
            if ("offline".equals(state) || "paused".equals(state)) return dark ? Color.rgb(122, 138, 158) : Color.rgb(96, 113, 138);
            if (OrbitPetRenderer.CHAR_CLAUDE_MUSE.equals(character)
                || OrbitPetRenderer.CHAR_CLAUDE_GIRL.equals(character)
                || OrbitPetRenderer.CHAR_CLAWD.equals(character)) {
                return dark ? OrbitPetRenderer.CLAWD_ACCENT : Color.rgb(208, 96, 54);
            }
            if (OrbitPetRenderer.CHAR_GEMINI_MUSE.equals(character) || OrbitPetRenderer.CHAR_GEMINI_GIRL.equals(character)) {
                return dark ? OrbitPetRenderer.GEMINI_ACCENT : Color.rgb(88, 110, 225);
            }
            if (OrbitPetRenderer.CHAR_GPT_MUSE.equals(character)) {
                return dark ? OrbitPetRenderer.GPT_MUSE_ACCENT : Color.rgb(52, 104, 190);
            }
            if (OrbitPetRenderer.CHAR_DEEPSEEK_MUSE.equals(character)) {
                return dark ? OrbitPetRenderer.DEEPSEEK_ACCENT : Color.rgb(46, 72, 200);
            }
            if (OrbitPetRenderer.CHAR_GPT_GIRL.equals(character) || OrbitPetRenderer.CHAR_CODEX.equals(character)) {
                return dark ? OrbitPetRenderer.CODEX_ACCENT : Color.rgb(18, 140, 118);
            }
            return dark ? Color.rgb(112, 178, 255) : Color.rgb(59, 99, 184);
        }

        private String label() {
            switch (state) {
                case "working": return "执行工具";
                case "thinking": return "正在处理";
                case "organizing": return "整理结果";
                case "waiting": return "等待你处理";
                case "completed": return "本轮回复就绪";
                case "error": return "发生异常";
                case "paused": return "本轮已中断";
                case "offline": return "状态未连接";
                case "idle": return "陪伴待机";
                default: return "正在同步";
            }
        }

        private String bubble() {
            if (!OrbitPetRenderer.CHAR_MAID.equals(character)) {
                if (!motion.orbitBubble.isEmpty()) return motion.orbitBubble;
                String plat = selected.optString("platform", snapshot.optString("platform", "codex"));
                String proj = selected.optString("title", "");
                if (OrbitPetRenderer.CHAR_GPT_MUSE.equals(character)) {
                    switch (state) {
                        case "working": return proj.isEmpty() ? "指尖小云团唤醒，正调动工具加速构建～" : ("正以白龙灵力推进「" + proj + "」工具调用～");
                        case "thinking": return "白龙沉静凝思中，指尖云团正在聚拢思路。";
                        case "waiting": return "有几处要点需要你确认，我跟小云团一起等你拍板。";
                        case "completed": return "太好了，这一轮任务圆满完成！";
                        case "error": return "诶，遇到点小状况，我们回主屏查一下日志吧。";
                        case "offline": return "龙翼暂歇，等你重新连接电脑与星舱。";
                        case "paused": return "节奏先放缓一会儿，随时可以再呼唤我。";
                        default: return "antigravity".equals(plat)
                            ? "白龙与蓝色小云团静候侧畔，双平台配额充盈。"
                            : "GPT 白龙娘沉静待命，指尖云团为你守护 Codex。";
                    }
                }
                if (OrbitPetRenderer.CHAR_CLAUDE_MUSE.equals(character)) {
                    switch (state) {
                        case "working": return proj.isEmpty() ? "翻开典籍逐行核验并谨慎执行工具…" : ("翻阅手札，正在严谨打磨「" + proj + "」细节…");
                        case "thinking": return "捧书静思，仔细推敲每处边界条件与代码结构。";
                        case "waiting": return "这处设计想先征询你的意见，请从容决定。";
                        case "completed": return "逻辑已复核妥当，成品请优雅查收。";
                        case "error": return "发现一处疏漏，让我们沉着定位并温和修复它。";
                        case "offline": return "先合上书卷小憩，待连接恢复再与你并肩。";
                        case "paused": return "不妨品一杯茶歇口气，随时回来继续推敲。";
                        default: return "Claude 橘白礼服娘与你并肩，留意今日额度节律。";
                    }
                }
                if (OrbitPetRenderer.CHAR_GEMINI_MUSE.equals(character)) {
                    switch (state) {
                        case "working": return proj.isEmpty() ? "四角星光全开！多模态链路正在疾速推进！" : ("向着「" + proj + "」撒满星辰灵感全速冲刺✦");
                        case "thinking": return "猫耳竖起捕捉灵光中，星辰正帮你拼接方案✦";
                        case "waiting": return "喵呜～这边有一小步要你来定夺一下哦！";
                        case "completed": return "哇哦大成功！四角星正在为你闪耀庆祝✦";
                        case "error": return "哎呀撞到星石啦，回电脑看一眼报错提示吧～";
                        case "offline": return "先收起猫尾在紫蓝星夜里打个小盹 zzz";
                        case "paused": return "暂停蓄力完成！随时喊我重新点火发射✦";
                        default: return "Gemini 星猫娘元气上线！随时点亮你的双平台！";
                    }
                }
                if (OrbitPetRenderer.CHAR_DEEPSEEK_MUSE.equals(character)) {
                    switch (state) {
                        case "working": return proj.isEmpty() ? "鲸尾轻摆下潜，女仆正在高效调度工具节点～" : ("深海女仆就位！正在为你潜心打理「" + proj + "」～");
                        case "thinking": return "在静谧深海中冒泡深思，推演最精巧的解法…";
                        case "waiting": return "主人，这里需要您确认一下方向，气泡正等着呢～";
                        case "completed": return "任务完美送达，DeepSeek 鲸鱼女仆向您行礼！";
                        case "error": return "潜航遇上一点暗流，回桌面看看异常信息吧。";
                        case "offline": return "先回到蔚蓝深海里歇一会儿，连线后立刻浮上来。";
                        case "paused": return "女仆暂退一步待命，需要时随时呼唤我哦。";
                        default: return "DeepSeek 鲸鱼女仆伴你左右，深海静谧又高效。";
                    }
                }
                if (OrbitPetRenderer.CHAR_GPT_GIRL.equals(character)) {
                    switch (state) {
                        case "working": return proj.isEmpty() ? "正在全速执行工具节点～" : ("正全力推进「" + proj + "」工具调用！");
                        case "thinking": return "薄荷脑高速演算中，马上就有思路了！";
                        case "waiting": return "需要你确认一下方案，我先挥挥手等你～";
                        case "completed": return "耶！这一轮顺利搞定，来击个掌！";
                        case "error": return "诶呀出了点小插曲，回电脑看看报错吧。";
                        case "offline": return "电脑暂时不在，我先在星舱里打个盹。";
                        case "paused": return "已经暂停啦，随时喊我继续写代码～";
                        default: return "antigravity".equals(plat)
                            ? "Codex & AGY 双线守护中，配额充足哟！"
                            : "Codex 元气在线，随时准备帮你写代码！";
                    }
                }
                if (OrbitPetRenderer.CHAR_CLAUDE_GIRL.equals(character)) {
                    switch (state) {
                        case "working": return proj.isEmpty() ? "仔细审核代码并安全执行工具中…" : ("在「" + proj + "」认真打磨每处细节～");
                        case "thinking": return "唔…让我捧脸再推敲一轮逻辑与边界。";
                        case "waiting": return "这里有个设计想听听你的看法呢。";
                        case "completed": return "太棒了！结果已整理妥当，请查收！";
                        case "error": return "发现一处小异常，我们一起温和排查掉它～";
                        case "offline": return "信号暂断，在暖橙星舱安静等你回来。";
                        case "paused": return "好呀，歇一会再回来继续并肩思考！";
                        default: return "今天也陪你优雅编写高质量代码，留意额度哦。";
                    }
                }
                if (OrbitPetRenderer.CHAR_GEMINI_GIRL.equals(character)) {
                    switch (state) {
                        case "working": return proj.isEmpty() ? "彩虹加速全开！工具链疾跑中！" : ("向着「" + proj + "」的星辰大海全速冲刺！");
                        case "thinking": return "多模态灵光闪现中，正在拼接全景方案✦";
                        case "waiting": return "喂喂～这边有一步需要你拍板决定哦！";
                        case "completed": return "完美通关！看我的彩虹星星庆祝跳✦";
                        case "error": return "哎呀碰壁了！快回主屏点亮新思路～";
                        case "offline": return "先收起彩虹在星轨里小憩一会儿 zzz";
                        case "paused": return "节奏由你掌握，随时再出发！";
                        default: return "Gemini × Codex 双核同步就绪，闪闪发光中！";
                    }
                }
                boolean isClawd = OrbitPetRenderer.CHAR_CLAWD.equals(character);
                switch (state) {
                    case "working": return isClawd ? "能量条全速推进中！" : "量子星舱伴你一起执行工具。";
                    case "thinking": return isClawd ? "夹夹思考，正在梳理思路～" : "喵呜，正在梳理上下文思路。";
                    case "waiting": return "需要你确认一下，我随时待命。";
                    case "completed": return isClawd ? "太棒啦！本轮任务完成！" : "搞定这一轮，击个猫爪掌！";
                    case "error": return "发现一点异常，我们回电脑看看。";
                    case "offline": return "等电脑重新连上，我一直在舱里守着。";
                    case "paused": return "先在星舱小憩一会儿，等你继续。";
                    case "syncing": return "正在同步你的 AGY 与 Codex。";
                    default: return isClawd ? "星云待机中，随时关注配额哦。" : "不忙的时候，也陪你看星轨。";
                }
            }
            if (!motion.actionBubble.isEmpty()) return motion.actionBubble;
            switch (state) {
                case "working": return "忙着呢，但也在陪你。";
                case "thinking": return "让我再理一理思路。";
                case "waiting": return "我等你回来，再一起继续。";
                case "completed": return "这一轮做好啦，击个掌！";
                case "error": return "别急，我们再看看。";
                case "offline": return "等电脑回来，我就在这里。";
                case "paused": return "先歇一歇，等你继续。";
                case "syncing": return "正在连接你的 Codex。";
                default: return "不工作的时候，也陪着你。";
            }
        }

        private String elapsed() {
            long started = selected.optLong("started_ms");
            if (started == 0 || "idle".equals(state) || "syncing".equals(state)) return "—";
            long end = ("completed".equals(state) || "paused".equals(state) || "error".equals(state))
                ? selected.optLong("updated_ms", clockMs()) : clockMs();
            long seconds = Math.max(0, (end - started) / 1000);
            return seconds >= 3600
                ? String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60);
        }

        private int optPct(JSONObject obj, String key) {
            if (obj == null || obj.isNull(key)) return -1;
            int val = obj.optInt(key, -1);
            return (val >= 0 && val <= 100) ? val : -1;
        }

        private void text(Canvas c, String value, float x, float y, float size, int color, boolean bold) {
            paint.setColor(color);
            paint.setTextSize(size);
            paint.setTypeface(bold ? tfMedium : tfRegular);
            paint.setTextAlign(Paint.Align.LEFT);
            c.drawText(value, x, y, paint);
        }

        private void centerText(Canvas c, String value, float cx, float y, float size, int color, boolean bold) {
            paint.setColor(color);
            paint.setTextSize(size);
            paint.setTypeface(bold ? tfMedium : tfRegular);
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(value, cx, y, paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }

        private void rightText(Canvas c, String value, float rx, float y, float size, int color, boolean bold) {
            paint.setColor(color);
            paint.setTextSize(size);
            paint.setTypeface(bold ? tfMedium : tfRegular);
            paint.setTextAlign(Paint.Align.RIGHT);
            c.drawText(value, rx, y, paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }

        private void lightText(Canvas c, String value, float x, float y, float size, int color) {
            paint.setColor(color);
            paint.setTextSize(size);
            paint.setTypeface(tfLight);
            paint.setTextAlign(Paint.Align.LEFT);
            c.drawText(value, x, y, paint);
        }

        private void lightRightText(Canvas c, String value, float rx, float y, float size, int color) {
            paint.setColor(color);
            paint.setTextSize(size);
            paint.setTypeface(tfLight);
            paint.setTextAlign(Paint.Align.RIGHT);
            c.drawText(value, rx, y, paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }

        private String compactReset(int rawPct, int effPct, long resetAtSec, long nowSec) {
            if (rawPct < 0 || effPct < 0) return "--";
            if (effPct >= 100 || resetAtSec <= 0L || nowSec <= 0L || resetAtSec <= nowSec) return "已满";
            return QuotaModel.formatReset("", rawPct, effPct, resetAtSec, nowSec).trim();
        }

        private String compactSync(long obsSec, long nowSec) {
            if (!QuotaModel.hasValidObservation(obsSec, nowSec)) return "--";
            tmpDate.setTime(obsSec * 1000L);
            return fmtTime.format(tmpDate);
        }

        private String shortened(String value, float width, float size) {
            paint.setTextSize(size);
            if (paint.measureText(value) <= width) return value;
            int n = paint.breakText(value, true, Math.max(1f, width - paint.measureText("…")), null);
            return value.substring(0, Math.max(0, n)) + "…";
        }

        private float lines(Canvas c, String value, float x, float y, float width, float size, int color, int max, float lineStep) {
            paint.setTextSize(size);
            paint.setTypeface(tfRegular);
            for (int row = 0; row < max && !value.isEmpty(); row++) {
                int n = paint.breakText(value, true, width, null);
                if (n <= 0) break;
                String line = row == max - 1 ? shortened(value, width, size) : value.substring(0, n);
                text(c, line, x, y, size, color, false);
                value = value.substring(n);
                y += lineStep;
            }
            return y;
        }

        private void drawRoundCard(Canvas c, float l, float t, float r, float b, float rad, int fillTop, int fillBot, int border, int accentStart, int accentEnd) {
            cardRect.set(l, t, r, b);
            paint.setShader(null);
            paint.setColor(fillTop);
            c.drawRoundRect(cardRect, rad, rad, paint);
            strokePaint.setColor(border);
            strokePaint.setStrokeWidth(1.1f);
            c.drawRoundRect(cardRect, rad, rad, strokePaint);
            // 极简顶部玻璃高光细线
            paint.setColor(isDarkSurface() ? 0x1EFFFFFF : 0x60FFFFFF);
            c.drawRect(l + rad, t + 1f, r - rad, t + 2f, paint);
        }

        private void drawRoundCard(Canvas c, float l, float t, float r, float b, float rad, int fill, int border, int topAccent) {
            drawRoundCard(c, l, t, r, b, rad, fill, fill, border, 0, 0);
        }

        private void drawPlatformTag(Canvas c, float x, float y, String platform, boolean dark) {
            boolean isAgy = "antigravity".equals(platform);
            String label = isAgy ? "ANTIGRAVITY" : "CODEX";
            int textCol = isAgy
                ? (dark ? OrbitPetRenderer.CLAWD_ACCENT : Color.rgb(194, 78, 36))
                : (dark ? OrbitPetRenderer.CODEX_ACCENT : Color.rgb(12, 132, 114));
            int bgCol = isAgy
                ? (dark ? Color.argb(48, 255, 154, 92) : Color.argb(32, 234, 88, 12))
                : (dark ? Color.argb(46, 52, 232, 196) : Color.argb(32, 13, 148, 136));
            paint.setTextSize(11f);
            paint.setTypeface(tfMedium);
            float w = paint.measureText(label) + 16f;
            rect.set(x, y, x + w, y + 20f);
            paint.setColor(bgCol);
            c.drawRoundRect(rect, 7f, 7f, paint);
            strokePaint.setColor(textCol);
            strokePaint.setAlpha(140);
            strokePaint.setStrokeWidth(1.0f);
            c.drawRoundRect(rect, 7f, 7f, strokePaint);
            strokePaint.setAlpha(255);
            centerText(c, label, x + w / 2f, y + 14.2f, 11f, textCol, true);
        }

        private void drawEnergyBar(Canvas c, float x, float y, float w, float h, int rawPct, int effPct,
                                   long resetAt, long nowSec, long windowSec, int trackCol, int fillCol, int fillColEnd,
                                   boolean dark, long nowElapsed) {
            float rad = h / 2f;
            rect.set(x, y, x + w, y + h);
            paint.setColor(trackCol);
            c.drawRoundRect(rect, rad, rad, paint);

            if (effPct > 0) {
                boolean low = QuotaModel.isLow(effPct);
                int barStart = low ? OrbitPetRenderer.ALERT_AMBER : fillCol;
                int barEnd = low ? Color.rgb(255, 118, 118) : (fillColEnd != 0 ? fillColEnd : fillCol);
                float fillW = Math.max(h, w * effPct / 100f);
                rect.set(x, y, x + fillW, y + h);
                paint.setShader(new LinearGradient(x, y, x + fillW, y, barStart, barEnd, Shader.TileMode.CLAMP));
                c.drawRoundRect(rect, rad, rad, paint);
                paint.setShader(null);

                // Specular shimmer sweep every 3.4s inside the filled bar
                float cycle = ((nowElapsed % 3400L) / 3400f);
                if (cycle < 0.45f && fillW > 18f) {
                    float sp = cycle / 0.45f;
                    float sx = x - 24f + (fillW + 48f) * sp;
                    c.save();
                    c.clipRect(x, y, x + fillW, y + h);
                    paint.setShader(new LinearGradient(sx - 20f, y, sx + 20f, y,
                        new int[]{Color.TRANSPARENT, Color.argb(125, 255, 255, 255), Color.TRANSPARENT},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                    c.drawRect(sx - 20f, y, sx + 20f, y + h, paint);
                    paint.setShader(null);
                    c.restore();
                }

                // Luminous end cap glow
                float capX = Math.min(x + w - 2f, x + fillW);
                float capY = y + h / 2f;
                paint.setColor(barEnd);
                paint.setAlpha(120);
                c.drawCircle(capX, capY, h * 0.96f, paint);
                paint.setColor(Color.WHITE);
                paint.setAlpha(dark ? 235 : 195);
                c.drawCircle(capX, capY, Math.max(2f, h * 0.36f), paint);
                paint.setAlpha(255);
            }

            float pace = QuotaModel.paceRatio(rawPct, effPct, resetAt, nowSec, windowSec);
            if (pace >= 0f) {
                float px = x + Math.max(2f, Math.min(w - 2f, w * pace));
                boolean behind = QuotaModel.isPaceBehind(effPct, pace);
                paint.setColor(behind ? OrbitPetRenderer.ALERT_AMBER : (dark ? Color.rgb(245, 248, 250) : Color.rgb(42, 54, 72)));
                paint.setAlpha(225);
                rect.set(px - 1f, y - 2.5f, px + 1f, y + h + 2.5f);
                c.drawRoundRect(rect, 1f, 1f, paint);
                paint.setAlpha(255);
            }
        }

        private void drawSegmentedPill(Canvas c, float x, float y, float w, float h, String[] items, int selectedIdx,
                                       int bgCol, int borderCol, int activeFill, int activeText, int idleText) {
            rect.set(x, y, x + w, y + h);
            paint.setColor(bgCol);
            c.drawRoundRect(rect, h / 2f, h / 2f, paint);
            strokePaint.setColor(borderCol);
            strokePaint.setStrokeWidth(1.1f);
            c.drawRoundRect(rect, h / 2f, h / 2f, strokePaint);

            float segW = w / items.length;
            for (int i = 0; i < items.length; i++) {
                float sx = x + i * segW;
                boolean sel = (i == selectedIdx);
                if (sel) {
                    rect.set(sx + 2f, y + 2f, sx + segW - 2f, y + h - 2f);
                    paint.setColor(activeFill);
                    c.drawRoundRect(rect, (h - 4f) / 2f, (h - 4f) / 2f, paint);
                }
                paint.setTextSize(12.5f);
                paint.setTypeface(sel ? tfMedium : tfRegular);
                float tw = Math.max(1f, paint.measureText(items[i]));
                float ts = Math.min(12.5f, 12.5f * Math.max(8f, segW - 8f) / tw);
                centerText(c, items[i], sx + segW / 2f, y + h * 0.67f, ts, sel ? activeText : idleText, sel);
            }
        }

        private void drawBubble(Canvas c, float left, float top, float width, boolean dark) {
            if (!settings.getBoolean("bubbles", true)) return;
            rect.set(left, top, left + width, top + 38f);
            paint.setColor(dark ? Color.rgb(16, 30, 48) : Color.WHITE);
            c.drawRoundRect(rect, 14f, 14f, paint);
            strokePaint.setColor(dark ? Color.rgb(46, 86, 114) : Color.rgb(213, 222, 234));
            strokePaint.setStrokeWidth(1.1f);
            c.drawRoundRect(rect, 14f, 14f, strokePaint);
            String value = shortened(bubble(), width - 22f, 15.5f);
            centerText(c, value, left + width / 2f, top + 25f, 15.5f, dark ? Color.rgb(235, 243, 250) : Color.rgb(37, 51, 75), false);
        }

        private void drawActionBtn(Canvas c, float x, float y, boolean dark, int accent) {
            rect.set(x, y, x + 44f, y + 32f);
            paint.setColor(dark ? Color.argb(228, 20, 24, 34) : Color.WHITE);
            c.drawRoundRect(rect, 16f, 16f, paint);
            strokePaint.setColor(dark ? 0x1AFFFFFF : Color.rgb(212, 220, 232));
            strokePaint.setStrokeWidth(1.1f);
            c.drawRoundRect(rect, 16f, 16f, strokePaint);
            centerText(c, "✦", x + 22f, y + 21.5f, 15f, accent, true);
        }

        private void drawStageCharacter(Canvas c, float cx, float cy, float maidBottom, float maidWidth, float domeRadius,
                                        boolean dark, boolean alert, long nowElapsed) {
            if (OrbitPetRenderer.CHAR_MAID.equals(character)) {
                c.save();
                c.clipRect(cx - 190f, 54f, cx + 190f, 434f);
                sprite(c, cx, maidBottom, maidWidth);
                c.restore();
                orbitRenderer.drawPulseAt(c, cx, cy, domeRadius, nowElapsed);
            } else {
                orbitRenderer.drawStage(c, character, state, motion.orbitAction, motion.orbitStarted,
                    nowElapsed, cx, cy, domeRadius, dark, alert, pressDip);
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.scale(getWidth() / 800f, getHeight() / 480f);

            long nowMs = clockMs();
            long nowSec = nowMs / 1000L;
            long nowElapsed = SystemClock.elapsedRealtime();
            boolean dark = isDarkSurface();

            int cardBg = dark ? Color.argb(232, 20, 24, 34) : Color.argb(245, 255, 255, 255);
            int cardBgAlt = dark ? Color.argb(232, 20, 24, 34) : Color.argb(245, 255, 255, 255);
            int cardBorder = dark ? 0x16FFFFFF : Color.rgb(214, 222, 234);
            int cardBorderAlt = dark ? 0x16FFFFFF : Color.rgb(214, 222, 234);
            int ink = dark ? Color.rgb(245, 247, 251) : Color.rgb(24, 32, 46);
            int dim = dark ? Color.rgb(148, 158, 178) : Color.rgb(92, 104, 124);
            int muted = dark ? Color.rgb(96, 106, 126) : Color.rgb(144, 156, 174);
            int track = dark ? Color.argb(255, 34, 39, 52) : Color.rgb(230, 236, 244);
            int trackAlt = dark ? Color.argb(255, 34, 39, 52) : Color.rgb(230, 236, 244);
            int accent = accentForState(dark);

            int codexAccent = dark ? OrbitPetRenderer.CODEX_ACCENT : Color.rgb(13, 148, 136);
            int codexBlue = dark ? OrbitPetRenderer.CODEX_SEC : Color.rgb(37, 128, 206);
            int geminiAccent = dark ? OrbitPetRenderer.GEMINI_ACCENT : Color.rgb(88, 110, 225);
            int geminiPink = dark ? OrbitPetRenderer.GEMINI_SEC : Color.rgb(219, 39, 119);
            int claudeAccent = dark ? OrbitPetRenderer.CLAWD_ACCENT : Color.rgb(217, 119, 69);
            int claudeSec = dark ? OrbitPetRenderer.CLAWD_SEC : Color.rgb(245, 158, 11);

            String activePlatform = selected.optString("platform", snapshot.optString("platform", "codex"));
            orbitRenderer.drawAuroraBackground(canvas, character, activePlatform, dark, nowElapsed);

            // Extract real quota values from snapshot
            JSONObject quotaObj = snapshot.optJSONObject("quota");
            JSONObject qCodex = quotaObj != null ? quotaObj.optJSONObject("codex") : null;
            JSONObject qAgy = quotaObj != null ? quotaObj.optJSONObject("antigravity") : null;
            JSONObject qGemini = qAgy != null ? qAgy.optJSONObject("gemini") : null;
            JSONObject qClaude = qAgy != null ? qAgy.optJSONObject("claude_gpt") : null;

            long codexObs = qCodex != null ? qCodex.optLong("observed_at", 0L) : 0L;
            int c5Raw = optPct(qCodex, "five_hour");
            int c7Raw = optPct(qCodex, "weekly");
            long c5Rst = qCodex != null ? qCodex.optLong("five_hour_reset", 0L) : 0L;
            long c7Rst = qCodex != null ? qCodex.optLong("weekly_reset", 0L) : 0L;
            int c5Eff = QuotaModel.effectivePercent(c5Raw, c5Rst, codexObs, nowSec);
            int c7Eff = QuotaModel.effectivePercent(c7Raw, c7Rst, codexObs, nowSec);

            long agyObs = qAgy != null ? qAgy.optLong("observed_at", 0L) : 0L;
            int g5Raw = optPct(qGemini, "five_hour");
            int g7Raw = optPct(qGemini, "weekly");
            long g5Rst = qGemini != null ? qGemini.optLong("five_hour_reset", 0L) : 0L;
            long g7Rst = qGemini != null ? qGemini.optLong("weekly_reset", 0L) : 0L;
            int g5Eff = QuotaModel.effectivePercent(g5Raw, g5Rst, agyObs, nowSec);
            int g7Eff = QuotaModel.effectivePercent(g7Raw, g7Rst, agyObs, nowSec);

            int p5Raw = optPct(qClaude, "five_hour");
            int p7Raw = optPct(qClaude, "weekly");
            long p5Rst = qClaude != null ? qClaude.optLong("five_hour_reset", 0L) : 0L;
            long p7Rst = qClaude != null ? qClaude.optLong("weekly_reset", 0L) : 0L;
            int p5Eff = QuotaModel.effectivePercent(p5Raw, p5Rst, agyObs, nowSec);
            int p7Eff = QuotaModel.effectivePercent(p7Raw, p7Rst, agyObs, nowSec);

            boolean codexAlert = QuotaModel.isLow(c5Eff) || QuotaModel.isLow(c7Eff);
            boolean agyAlert = QuotaModel.isLow(g5Eff) || QuotaModel.isLow(p5Eff);
            boolean stageAlert;
            if (OrbitPetRenderer.CHAR_CLAUDE_MUSE.equals(character)
                || OrbitPetRenderer.CHAR_GEMINI_MUSE.equals(character)
                || OrbitPetRenderer.CHAR_CLAUDE_GIRL.equals(character)
                || OrbitPetRenderer.CHAR_GEMINI_GIRL.equals(character)
                || OrbitPetRenderer.CHAR_CLAWD.equals(character)) {
                stageAlert = agyAlert;
            } else if (OrbitPetRenderer.CHAR_DEEPSEEK_MUSE.equals(character)) {
                stageAlert = codexAlert || agyAlert;
            } else {
                stageAlert = codexAlert;
            }

            // --- 极简顶部导航与时间栏 (y: 0..48) ---
            int charIdx;
            if (OrbitPetRenderer.CHAR_GPT_MUSE.equals(character)) charIdx = 0;
            else if (OrbitPetRenderer.CHAR_CLAUDE_MUSE.equals(character)) charIdx = 1;
            else if (OrbitPetRenderer.CHAR_GEMINI_MUSE.equals(character)) charIdx = 2;
            else if (OrbitPetRenderer.CHAR_DEEPSEEK_MUSE.equals(character)) charIdx = 3;
            else charIdx = 4;

            String moreLabel;
            if (OrbitPetRenderer.CHAR_MAID.equals(character)) moreLabel = "女仆";
            else if (OrbitPetRenderer.CHAR_CODEX.equals(character)) moreLabel = "猫咪";
            else if (OrbitPetRenderer.CHAR_CLAWD.equals(character)) moreLabel = "小蟹";
            else if (OrbitPetRenderer.isGirlCharacter(character)) moreLabel = "精灵";
            else moreLabel = "···";

            int pillBg = dark ? Color.argb(215, 20, 24, 34) : Color.rgb(228, 234, 243);
            int pillBorder = dark ? 0x16FFFFFF : Color.rgb(198, 210, 226);
            int activeFill = dark ? Color.rgb(242, 244, 248) : Color.WHITE;
            int activeText = dark ? Color.rgb(11, 14, 20) : Color.rgb(22, 30, 44);
            drawSegmentedPill(canvas, 20f, 9f, 292f, 30f,
                new String[]{"GPT", "Claude", "Gemini", "DeepSeek", moreLabel}, charIdx,
                pillBg, pillBorder, activeFill, activeText, dim);

            drawSegmentedPill(canvas, 330f, 9f, 174f, 30f, new String[]{"总览", "额度", "时钟"}, page,
                pillBg, pillBorder, activeFill, activeText, dim);

            long age = nowElapsed - received;
            boolean reconnecting = snapshot.has("sent_ms") && age > 6500 && !"offline".equals(state);
            paint.setColor("offline".equals(state) ? muted : (reconnecting ? OrbitPetRenderer.ALERT_AMBER : accent));
            canvas.drawCircle(686f, 24f, 3.6f, paint);
            tmpDate.setTime(nowMs);
            lightRightText(canvas, fmtTime.format(tmpDate), 766f, 32f, 24f, ink);

            float scale = settings.getFloat("scale", .92f);

            if (page == PAGE_OVERVIEW) {
                // --- Page 0: Workspace Overview (AI Girl Stage + Project Card + Dual Quota Card) ---
                drawBubble(canvas, 22f, 58f, 360f, dark);
                drawStageCharacter(canvas, 204f, 266f, 428f, 580f * scale, 114f * Math.min(1.06f, scale),
                    dark, stageAlert, nowElapsed);
                drawActionBtn(canvas, 20f, 396f, dark, accent);

                // Top-Right Card: Project State
                boolean isAgyProj = "antigravity".equals(activePlatform);
                drawRoundCard(canvas, 400f, 56f, 766f, 204f, 22f, cardBg, cardBg, cardBorder, 0, 0);

                drawPlatformTag(canvas, 418f, 68f, activePlatform, dark);
                paint.setColor(accent);
                float stateDotX = isAgyProj ? 522f : 482f;
                canvas.drawCircle(stateDotX, 78f, 3.8f, paint);
                text(canvas, label(), stateDotX + 9f, 83f, 13.5f, accent, true);
                rightText(canvas, elapsed(), 748f, 82f, 12f, dim, false);

                String title = selected.optString("title", "AI 搭子");
                if ("offline".equals(state)) title = "等待连接";
                else if ("syncing".equals(state)) title = "正在连接";
                else if ("idle".equals(state) && (title.isEmpty() || "你的 Codex 搭子".equals(title))) title = "已就绪";
                text(canvas, shortened(title, 268f, 22.5f), 418f, 121f, 22.5f, ink, true);

                JSONArray sessions = snapshot.optJSONArray("sessions");
                int totalSess = Math.max(1, sessions != null ? sessions.length() : snapshot.optInt("total_count", 1));
                int curSessIdx = currentSessionIndex(sessions) + 1;
                if (totalSess > 1) {
                    rightText(canvas, curSessIdx + "/" + totalSess, 748f, 119f, 12.5f, dim, false);
                }

                String detail = selected.optString("detail", "");
                if ("offline".equals(state)) {
                    tmpDate.setTime(snapshot.optLong("sent_ms", nowMs));
                    detail = "上次同步 " + fmtTime.format(tmpDate);
                } else if ("idle".equals(state) && (detail.isEmpty() || detail.contains("Codex 任务"))) {
                    detail = "当前暂无进行中任务";
                } else if ("syncing".equals(state)) {
                    detail = "等待桌面端推送状态";
                }
                lines(canvas, detail, 418f, 152f, 326f, 13.5f, dim, 2, 19f);

                // Bottom-Right Card: Live Dual Quota Summary (Codex + Antigravity)
                drawRoundCard(canvas, 400f, 218f, 766f, 434f, 22f, cardBgAlt, cardBgAlt, cardBorder, 0, 0);

                // Codex sub-block
                paint.setColor(codexAccent);
                canvas.drawCircle(422f, 240f, 3.5f, paint);
                text(canvas, "Codex", 432f, 245f, 14.5f, codexAccent, true);
                text(canvas, "5H", 486f, 245f, 12f, dim, false);
                String c5Str = c5Eff >= 0 ? (c5Eff + "%") : "--";
                lightRightText(canvas, c5Str, 748f, 248f, 24f, QuotaModel.isLow(c5Eff) ? OrbitPetRenderer.ALERT_AMBER : ink);
                drawEnergyBar(canvas, 418f, 258f, 330f, 7f, c5Raw, c5Eff, c5Rst, nowSec, QuotaModel.WINDOW_5H_SECONDS, track, codexAccent, codexBlue, dark, nowElapsed);

                String c7Inline = c7Eff >= 0 ? ("7D " + c7Eff + "%") : "7D --";
                text(canvas, c7Inline, 418f, 286f, 12f, QuotaModel.isLow(c7Eff) ? OrbitPetRenderer.ALERT_AMBER : codexBlue, true);
                text(canvas, compactReset(c5Raw, c5Eff, c5Rst, nowSec), 490f, 286f, 12f, dim, false);
                rightText(canvas, compactSync(codexObs, nowSec), 748f, 286f, 11.5f,
                    QuotaModel.isFresh(codexObs, nowSec) ? muted : OrbitPetRenderer.ALERT_AMBER, false);

                paint.setColor(cardBorder);
                canvas.drawRect(418f, 301f, 748f, 302f, paint);

                // Antigravity sub-block
                paint.setColor(claudeAccent);
                canvas.drawCircle(422f, 321f, 3.5f, paint);
                text(canvas, "Antigravity", 432f, 326f, 14f, claudeAccent, true);
                rightText(canvas, compactSync(agyObs, nowSec), 748f, 326f, 11.5f,
                    QuotaModel.isFresh(agyObs, nowSec) ? muted : OrbitPetRenderer.ALERT_AMBER, false);

                // Gemini row
                text(canvas, "Gemini", 418f, 353f, 13f, geminiAccent, true);
                drawEnergyBar(canvas, 514f, 344f, 172f, 6.5f, g5Raw, g5Eff, g5Rst, nowSec, QuotaModel.WINDOW_5H_SECONDS, trackAlt, geminiAccent, geminiPink, dark, nowElapsed);
                lightRightText(canvas, g5Eff >= 0 ? (g5Eff + "%") : "--", 748f, 354f, 18f, QuotaModel.isLow(g5Eff) ? OrbitPetRenderer.ALERT_AMBER : ink);
                text(canvas, g7Eff >= 0 ? ("7D " + g7Eff + "%") : "7D --", 514f, 370f, 11f, dim, false);
                rightText(canvas, compactReset(g5Raw, g5Eff, g5Rst, nowSec), 748f, 370f, 11f, dim, false);

                // Claude/GPT row
                text(canvas, "Claude / GPT", 418f, 397f, 13f, claudeAccent, true);
                drawEnergyBar(canvas, 514f, 388f, 172f, 6.5f, p5Raw, p5Eff, p5Rst, nowSec, QuotaModel.WINDOW_5H_SECONDS, trackAlt, claudeAccent, claudeSec, dark, nowElapsed);
                lightRightText(canvas, p5Eff >= 0 ? (p5Eff + "%") : "--", 748f, 398f, 18f, QuotaModel.isLow(p5Eff) ? OrbitPetRenderer.ALERT_AMBER : ink);
                text(canvas, p7Eff >= 0 ? ("7D " + p7Eff + "%") : "7D --", 514f, 414f, 11f, dim, false);
                rightText(canvas, compactReset(p5Raw, p5Eff, p5Rst, nowSec), 748f, 414f, 11f, dim, false);

            } else if (page == PAGE_QUOTA) {
                // --- Page 1: 极简双平台额度全景 ---
                boolean useGirlFamily = OrbitPetRenderer.isGirlCharacter(character);
                String qCodexChar = useGirlFamily ? OrbitPetRenderer.CHAR_GPT_GIRL : OrbitPetRenderer.CHAR_GPT_MUSE;
                String qGeminiChar = useGirlFamily ? OrbitPetRenderer.CHAR_GEMINI_GIRL : OrbitPetRenderer.CHAR_GEMINI_MUSE;
                String qClaudeChar = useGirlFamily ? OrbitPetRenderer.CHAR_CLAUDE_GIRL : OrbitPetRenderer.CHAR_CLAUDE_MUSE;

                // Left Deck: Codex
                drawRoundCard(canvas, 20f, 58f, 384f, 434f, 24f, cardBg, cardBg, cardBorder, 0, 0);
                orbitRenderer.drawMini(canvas, qCodexChar, nowElapsed, 72f, 106f, 29f,
                    qCodexChar.equals(character), codexAlert);
                text(canvas, "Codex", 116f, 113f, 22f, ink, true);

                boolean codexFresh = QuotaModel.isFresh(codexObs, nowSec);
                String codexStamp = compactSync(codexObs, nowSec);
                paint.setTextSize(12f);
                paint.setTypeface(tfRegular);
                float codexStampW = paint.measureText(codexStamp);
                paint.setColor(QuotaModel.hasValidObservation(codexObs, nowSec)
                    ? (codexFresh ? codexAccent : OrbitPetRenderer.ALERT_AMBER) : muted);
                canvas.drawCircle(364f - codexStampW - 10f, 107f, 3.5f, paint);
                rightText(canvas, codexStamp, 364f, 111f, 12f,
                    (codexFresh || !QuotaModel.hasValidObservation(codexObs, nowSec)) ? dim : OrbitPetRenderer.ALERT_AMBER, false);

                paint.setColor(cardBorder);
                canvas.drawRect(44f, 148f, 362f, 149f, paint);

                // Codex 5H window
                text(canvas, "5H", 44f, 192f, 15f, codexAccent, true);
                lightRightText(canvas, c5Eff >= 0 ? (c5Eff + "%") : "--", 362f, 202f, 44f,
                    QuotaModel.isLow(c5Eff) ? OrbitPetRenderer.ALERT_AMBER : ink);
                drawEnergyBar(canvas, 44f, 220f, 318f, 11f, c5Raw, c5Eff, c5Rst, nowSec, QuotaModel.WINDOW_5H_SECONDS, track, codexAccent, codexBlue, dark, nowElapsed);
                text(canvas, compactReset(c5Raw, c5Eff, c5Rst, nowSec), 44f, 254f, 13f, dim, false);
                float c5Pace = QuotaModel.paceRatio(c5Raw, c5Eff, c5Rst, nowSec, QuotaModel.WINDOW_5H_SECONDS);
                if (c5Pace >= 0f) {
                    boolean behind = QuotaModel.isPaceBehind(c5Eff, c5Pace);
                    rightText(canvas, behind ? "偏快" : "充裕", 362f, 254f, 12f,
                        behind ? OrbitPetRenderer.ALERT_AMBER : muted, false);
                }

                paint.setColor(cardBorder);
                canvas.drawRect(44f, 282f, 362f, 283f, paint);

                // Codex 7D window
                text(canvas, "7D", 44f, 326f, 15f, codexBlue, true);
                lightRightText(canvas, c7Eff >= 0 ? (c7Eff + "%") : "--", 362f, 333f, 36f,
                    QuotaModel.isLow(c7Eff) ? OrbitPetRenderer.ALERT_AMBER : ink);
                drawEnergyBar(canvas, 44f, 351f, 318f, 9f, c7Raw, c7Eff, c7Rst, nowSec, QuotaModel.WINDOW_7D_SECONDS, track, codexBlue, codexAccent, dark, nowElapsed);
                text(canvas, compactReset(c7Raw, c7Eff, c7Rst, nowSec), 44f, 386f, 13f, dim, false);
                float c7Pace = QuotaModel.paceRatio(c7Raw, c7Eff, c7Rst, nowSec, QuotaModel.WINDOW_7D_SECONDS);
                if (c7Pace >= 0f) {
                    boolean behind = QuotaModel.isPaceBehind(c7Eff, c7Pace);
                    rightText(canvas, behind ? "偏快" : "平稳", 362f, 386f, 12f,
                        behind ? OrbitPetRenderer.ALERT_AMBER : muted, false);
                }

                // Right Deck: Antigravity (Gemini + Claude)
                drawRoundCard(canvas, 400f, 58f, 766f, 434f, 24f, cardBgAlt, cardBgAlt, cardBorderAlt, 0, 0);
                text(canvas, "Antigravity", 424f, 111f, 21f, ink, true);

                boolean agyFresh = QuotaModel.isFresh(agyObs, nowSec);
                String agyStamp = compactSync(agyObs, nowSec);
                paint.setTextSize(12f);
                paint.setTypeface(tfRegular);
                float agyStampW = paint.measureText(agyStamp);
                paint.setColor(QuotaModel.hasValidObservation(agyObs, nowSec)
                    ? (agyFresh ? codexAccent : OrbitPetRenderer.ALERT_AMBER) : muted);
                canvas.drawCircle(746f - agyStampW - 10f, 105f, 3.5f, paint);
                rightText(canvas, agyStamp, 746f, 109f, 12f,
                    (agyFresh || !QuotaModel.hasValidObservation(agyObs, nowSec)) ? dim : OrbitPetRenderer.ALERT_AMBER, false);

                paint.setColor(cardBorderAlt);
                canvas.drawRect(424f, 148f, 742f, 149f, paint);

                // Gemini section with mini avatar
                orbitRenderer.drawMini(canvas, qGeminiChar, nowElapsed, 448f, 206f, 26f,
                    qGeminiChar.equals(character), QuotaModel.isLow(g5Eff));
                text(canvas, "Gemini", 488f, 190f, 16f, geminiAccent, true);
                text(canvas, "5H", 554f, 190f, 12f, dim, false);
                lightRightText(canvas, g5Eff >= 0 ? (g5Eff + "%") : "--", 742f, 194f, 32f,
                    QuotaModel.isLow(g5Eff) ? OrbitPetRenderer.ALERT_AMBER : ink);
                drawEnergyBar(canvas, 488f, 208f, 254f, 8.5f, g5Raw, g5Eff, g5Rst, nowSec, QuotaModel.WINDOW_5H_SECONDS, trackAlt, geminiAccent, geminiPink, dark, nowElapsed);
                rect.set(488f, 224f, 608f, 228f);
                paint.setColor(trackAlt);
                cDrawRound(canvas, rect, 2f);
                if (g7Eff > 0) {
                    rect.set(488f, 224f, 488f + Math.max(4f, 120f * g7Eff / 100f), 228f);
                    paint.setColor(QuotaModel.isLow(g7Eff) ? OrbitPetRenderer.ALERT_AMBER : geminiAccent);
                    cDrawRound(canvas, rect, 2f);
                }
                text(canvas, g7Eff >= 0 ? ("7D " + g7Eff + "%") : "7D --", 488f, 250f, 12.5f,
                    QuotaModel.isLow(g7Eff) ? OrbitPetRenderer.ALERT_AMBER : dim, false);
                rightText(canvas, compactReset(g5Raw, g5Eff, g5Rst, nowSec), 742f, 250f, 12.5f, dim, false);

                paint.setColor(cardBorderAlt);
                canvas.drawRect(424f, 282f, 742f, 283f, paint);

                // Claude/GPT section with mini avatar
                orbitRenderer.drawMini(canvas, qClaudeChar, nowElapsed, 448f, 344f, 26f,
                    qClaudeChar.equals(character), QuotaModel.isLow(p5Eff));
                text(canvas, "Claude / GPT", 488f, 328f, 16f, claudeAccent, true);
                text(canvas, "5H", 604f, 328f, 12f, dim, false);
                lightRightText(canvas, p5Eff >= 0 ? (p5Eff + "%") : "--", 742f, 332f, 32f,
                    QuotaModel.isLow(p5Eff) ? OrbitPetRenderer.ALERT_AMBER : ink);
                drawEnergyBar(canvas, 488f, 346f, 254f, 8.5f, p5Raw, p5Eff, p5Rst, nowSec, QuotaModel.WINDOW_5H_SECONDS, trackAlt, claudeAccent, claudeSec, dark, nowElapsed);
                rect.set(488f, 362f, 608f, 366f);
                paint.setColor(trackAlt);
                cDrawRound(canvas, rect, 2f);
                if (p7Eff > 0) {
                    rect.set(488f, 362f, 488f + Math.max(4f, 120f * p7Eff / 100f), 366f);
                    paint.setColor(QuotaModel.isLow(p7Eff) ? OrbitPetRenderer.ALERT_AMBER : claudeAccent);
                    cDrawRound(canvas, rect, 2f);
                }
                text(canvas, p7Eff >= 0 ? ("7D " + p7Eff + "%") : "7D --", 488f, 388f, 12.5f,
                    QuotaModel.isLow(p7Eff) ? OrbitPetRenderer.ALERT_AMBER : dim, false);
                rightText(canvas, compactReset(p5Raw, p5Eff, p5Rst, nowSec), 742f, 388f, 12.5f, dim, false);

            } else {
                // --- Page 2: Apple StandBy 极简时钟 ---
                tmpDate.setTime(nowMs);
                lightText(canvas, fmtTime.format(tmpDate), 34f, 148f, 78f, ink);
                text(canvas, fmtDateLong.format(tmpDate), 38f, 186f, 18f, dim, false);

                drawPlatformTag(canvas, 38f, 212f, activePlatform, dark);
                float clockTitleX = "antigravity".equals(activePlatform) ? 142f : 102f;
                text(canvas, shortened(selected.optString("title", "已就绪"), 340f - clockTitleX, 18f), clockTitleX, 228f, 18f, ink, true);

                paint.setColor(accent);
                canvas.drawCircle(44f, 258f, 3.8f, paint);
                text(canvas, label(), 56f, 263f, 14f, accent, true);

                // Compact quota glass card
                drawRoundCard(canvas, 36f, 294f, 338f, 374f, 20f, cardBg, cardBorder, 0);
                text(canvas, "Codex", 52f, 325f, 13f, codexAccent, true);
                text(canvas, c5Eff >= 0 ? (c5Eff + "%") : "--", 122f, 325f, 14f, ink, true);
                rightText(canvas, c7Eff >= 0 ? ("7D " + c7Eff + "%") : "7D --", 322f, 325f, 12f, dim, false);
                paint.setColor(cardBorder);
                canvas.drawRect(52f, 337f, 322f, 338f, paint);
                text(canvas, "AGY", 52f, 361f, 13f, claudeAccent, true);
                text(canvas, g5Eff >= 0 ? ("GEM " + g5Eff + "%") : "GEM --", 122f, 361f, 13.5f, geminiAccent, true);
                rightText(canvas, p5Eff >= 0 ? ("CLD " + p5Eff + "%") : "CLD --", 322f, 361f, 13.5f, claudeAccent, true);

                drawActionBtn(canvas, 36f, 394f, dark, accent);

                drawBubble(canvas, 376f, 64f, 356f, dark);
                drawStageCharacter(canvas, 554f, 274f, 430f, 640f * scale, 122f * Math.min(1.06f, scale),
                    dark, stageAlert, nowElapsed);
            }

            // Touch burst particle fireworks above main scene
            orbitRenderer.drawTouchBursts(canvas, nowElapsed);

            // --- Bottom Safe Zone (y: 444..480, pure minimal page dots) ---
            float dotX = 374f;
            for (int p = 0; p < 3; p++) {
                boolean isCur = (p == page);
                float dw = isCur ? 18f : 6f;
                rect.set(dotX, 459f, dotX + dw, 464f);
                paint.setColor(isCur ? accent : muted);
                canvas.drawRoundRect(rect, 2.5f, 2.5f, paint);
                dotX += dw + 6f;
            }

            canvas.restore();
        }

        private void cDrawRound(Canvas c, RectF r, float radius) {
            c.drawRoundRect(r, radius, radius, paint);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX() * 800f / Math.max(1, getWidth());
            float y = e.getY() * 480f / Math.max(1, getHeight());
            int action = e.getAction();

            if (action == MotionEvent.ACTION_DOWN) {
                downX = x;
                downY = y;
                longPressed = false;
                swiping = false;
                pressing = (y >= 48f && y < 440f);
                handler.removeCallbacks(longPressTask);
                if (y >= 48f && y < 440f) {
                    handler.postDelayed(longPressTask, 650L);
                }
                invalidate();
                return true;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (Math.abs(x - downX) > 24f || Math.abs(y - downY) > 24f) {
                    swiping = true;
                    pressing = false;
                    handler.removeCallbacks(longPressTask);
                }
                return true;
            }

            if (action == MotionEvent.ACTION_CANCEL) {
                pressing = false;
                handler.removeCallbacks(longPressTask);
                invalidate();
                return true;
            }

            if (action == MotionEvent.ACTION_UP) {
                pressing = false;
                handler.removeCallbacks(longPressTask);
                if (longPressed) {
                    longPressed = false;
                    invalidate();
                    return true;
                }

                float dx = x - downX;
                float dy = y - downY;

                // Top navigation pills (y: 0..48)
                if (downY <= 48f && Math.abs(dx) < 30f) {
                    if (x >= 16f && x < 316f) {
                        int idx = Math.min(4, Math.max(0, (int) ((x - 20f) / 58.4f)));
                        if (idx == 0) switchCharacter(OrbitPetRenderer.CHAR_GPT_MUSE);
                        else if (idx == 1) switchCharacter(OrbitPetRenderer.CHAR_CLAUDE_MUSE);
                        else if (idx == 2) switchCharacter(OrbitPetRenderer.CHAR_GEMINI_MUSE);
                        else if (idx == 3) switchCharacter(OrbitPetRenderer.CHAR_DEEPSEEK_MUSE);
                        else chooseCharacter();
                        return true;
                    }
                    if (x >= 326f && x < 508f) {
                        int idx = Math.min(2, Math.max(0, (int) ((x - 330f) / 58f)));
                        page = idx;
                        invalidate();
                        return true;
                    }
                }

                // Horizontal swipe across pages
                if (Math.abs(dx) > 80f && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                    page = dx < 0f ? (page + 1) % 3 : (page + 2) % 3;
                    invalidate();
                    return true;
                }

                long now = SystemClock.elapsedRealtime();

                if (page == PAGE_OVERVIEW) {
                    if (x >= 12f && x <= 114f && y >= 386f && y <= 438f) {
                        actions();
                        return true;
                    }
                    if (x >= 400f && x <= 768f && y >= 56f && y <= 212f) {
                        cycleSession();
                        return true;
                    }
                    if (x >= 400f && x <= 768f && y >= 220f && y <= 436f) {
                        page = PAGE_QUOTA;
                        invalidate();
                        return true;
                    }
                    if (x < 396f && y >= 50f && y < 440f) {
                        tapCurrentCharacter(x, y, now);
                        return true;
                    }
                } else if (page == PAGE_QUOTA) {
                    boolean useGirlFamily = OrbitPetRenderer.isGirlCharacter(character);
                    String qCodexChar = useGirlFamily ? OrbitPetRenderer.CHAR_GPT_GIRL : OrbitPetRenderer.CHAR_GPT_MUSE;
                    String qGeminiChar = useGirlFamily ? OrbitPetRenderer.CHAR_GEMINI_GIRL : OrbitPetRenderer.CHAR_GEMINI_MUSE;
                    String qClaudeChar = useGirlFamily ? OrbitPetRenderer.CHAR_CLAUDE_GIRL : OrbitPetRenderer.CHAR_CLAUDE_MUSE;
                    if (x >= 30f && x <= 120f && y >= 68f && y <= 148f) {
                        orbitRenderer.triggerMiniBounce(qCodexChar, now);
                        orbitRenderer.spawnTouchBurst(74f, 108f, qCodexChar, now);
                        switchCharacter(qCodexChar);
                        return true;
                    }
                    if (x >= 412f && x <= 490f && y >= 158f && y <= 246f) {
                        orbitRenderer.triggerMiniBounce(qGeminiChar, now);
                        orbitRenderer.spawnTouchBurst(448f, 198f, qGeminiChar, now);
                        switchCharacter(qGeminiChar);
                        return true;
                    }
                    if (x >= 412f && x <= 490f && y >= 284f && y <= 378f) {
                        orbitRenderer.triggerMiniBounce(qClaudeChar, now);
                        orbitRenderer.spawnTouchBurst(448f, 330f, qClaudeChar, now);
                        switchCharacter(qClaudeChar);
                        return true;
                    }
                    if (x >= 20f && x <= 384f && y >= 60f && y <= 434f) {
                        orbitRenderer.triggerMiniBounce(qCodexChar, now);
                        orbitRenderer.spawnTouchBurst(x, y, qCodexChar, now);
                        invalidate();
                        return true;
                    }
                    if (x >= 400f && x <= 766f && y >= 136f && y <= 262f) {
                        orbitRenderer.triggerMiniBounce(qGeminiChar, now);
                        orbitRenderer.spawnTouchBurst(x, y, qGeminiChar, now);
                        invalidate();
                        return true;
                    }
                    if (x >= 400f && x <= 766f && y >= 264f && y <= 434f) {
                        orbitRenderer.triggerMiniBounce(qClaudeChar, now);
                        orbitRenderer.spawnTouchBurst(x, y, qClaudeChar, now);
                        invalidate();
                        return true;
                    }
                } else {
                    if (x >= 26f && x <= 130f && y >= 384f && y <= 438f) {
                        actions();
                        return true;
                    }
                    if (x >= 36f && x <= 338f && y >= 296f && y <= 376f) {
                        page = PAGE_QUOTA;
                        invalidate();
                        return true;
                    }
                    if (x >= 340f && y >= 50f && y < 440f) {
                        tapCurrentCharacter(x, y, now);
                        return true;
                    }
                }
                performClick();
                return true;
            }
            return true;
        }

        private void cycleSession() {
            JSONArray list = snapshot.optJSONArray("sessions");
            if (list != null && list.length() > 0) {
                int index = currentSessionIndex(list);
                JSONObject next = list.optJSONObject((index + 1) % list.length());
                if (next != null) focus = next.optString("session_id");
                refreshState();
                invalidate();
            }
        }

        private void tapCurrentCharacter(float touchX, float touchY, long now) {
            boolean doubleTap = (now - lastTap) < 330L;
            lastTap = now;
            orbitRenderer.spawnTouchBurst(touchX, touchY, character, now);
            if (OrbitPetRenderer.CHAR_MAID.equals(character)) {
                motion.tap(now, doubleTap);
            } else {
                motion.tapOrbit(now, doubleTap);
            }
            refreshState();
            invalidate();
        }

        @Override public boolean performClick() { super.performClick(); return true; }

        void resume() {
            active = true;
            readSnapshot();
            handler.removeCallbacks(tick);
            handler.post(tick);
        }

        void pause() {
            active = false;
            pressing = false;
            handler.removeCallbacks(longPressTask);
            handler.removeCallbacks(tick);
        }

        void close() {
            disposed = true;
            pause();
            decoder.shutdownNow();
            frames.evictAll();
            lastFrame = null;
            orbitRenderer.close();
        }
    }
}
