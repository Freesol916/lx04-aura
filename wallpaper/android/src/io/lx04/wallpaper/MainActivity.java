package io.lx04.wallpaper;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Framework-only player. No network, WebView, foreground service or bundled codecs. */
public final class MainActivity extends Activity implements SurfaceHolder.Callback {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayList<JSONObject> items = new ArrayList<>();
    private final Random random = new Random();
    private FrameLayout root;
    private SurfaceView surface;
    private ImageView image;
    private TextView clock, empty, title;
    private LinearLayout controls;
    private Button toggle;
    private MediaPlayer player;
    private Bitmap bitmap;
    private SharedPreferences prefs;
    private File directory;
    private int index = 0, resumePosition = 0;
    private boolean active, ready, prepared, paused;
    private final Runnable hide = () -> controls.setVisibility(View.GONE);
    private final Runnable advance = () -> next(1, true);
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!active) return;
            clock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
            handler.postDelayed(this, 15000);
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("player", MODE_PRIVATE);
        directory = getExternalFilesDir(null);
        if (directory == null) directory = getFilesDir();
        directory.mkdirs();
        paused = prefs.getBoolean("paused", false);
        buildViews();
        loadLibrary();
        handleIntent(getIntent());
    }

    private int dp(float n) { return (int)(n * getResources().getDisplayMetrics().density + .5f); }
    private TextView text(String value, int size) {
        TextView view = new TextView(this);
        view.setText(value); view.setTextSize(size); view.setTextColor(Color.WHITE);
        return view;
    }
    private Button button(String value, View.OnClickListener click) {
        Button view = new Button(this);
        view.setText(value); view.setTextSize(14); view.setAllCaps(false);
        view.setMinWidth(0); view.setMinimumWidth(0); view.setOnClickListener(click);
        return view;
    }
    private void buildViews() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        root = new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
        surface = new SurfaceView(this); surface.getHolder().addCallback(this);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        image = new ImageView(this); image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackgroundColor(Color.BLACK);
        root.addView(image, new FrameLayout.LayoutParams(-1, -1));
        empty = text("LX04 壁纸\n\n在电脑上打开管理页，裁切后点击「导入音箱」\n\n点击屏幕显示控制栏", 20);
        empty.setGravity(Gravity.CENTER); empty.setBackgroundColor(Color.rgb(16, 21, 30));
        root.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        clock = text("", 44); clock.setShadowLayer(4, 0, 2, Color.BLACK);
        FrameLayout.LayoutParams clockLayout = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
        clockLayout.setMargins(dp(24), dp(20), dp(26), 0); root.addView(clock, clockLayout);
        controls = new LinearLayout(this); controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(14), dp(6), dp(14), dp(6)); controls.setBackgroundColor(0xDA111827);
        title = text("壁纸库为空", 14); title.setSingleLine(true); controls.addView(title);
        LinearLayout row = new LinearLayout(this);
        row.addView(button("上一张", v -> next(-1, false)), new LinearLayout.LayoutParams(0, dp(44), 1));
        toggle = button("暂停", v -> setPaused(!paused));
        row.addView(toggle, new LinearLayout.LayoutParams(0, dp(44), 1));
        row.addView(button("下一张", v -> next(1, false)), new LinearLayout.LayoutParams(0, dp(44), 1));
        row.addView(button("壁纸库", v -> showLibrary()), new LinearLayout.LayoutParams(0, dp(44), 1));
        row.addView(button("设置", v -> showSettings()), new LinearLayout.LayoutParams(0, dp(44), 1));
        row.addView(button("返回小爱", v -> goHome()), new LinearLayout.LayoutParams(0, dp(44), 1));
        controls.addView(row);
        root.addView(controls, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root); showControls(); applySettings();
    }

    private void loadLibrary() {
        String previous = prefs.getString("current", "");
        if (!items.isEmpty()) previous = items.get(index).optString("id");
        items.clear(); index = 0;
        File file = new File(directory, "library.json");
        if (file.isFile()) {
            try (FileInputStream input = new FileInputStream(file);
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096]; int count;
                while ((count = input.read(buffer)) != -1) {
                    bytes.write(buffer, 0, count);
                    if (bytes.size() > 1048576) throw new IOException("壁纸清单过大");
                }
                JSONArray list = new JSONObject(bytes.toString("UTF-8")).getJSONArray("items");
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.getJSONObject(i);
                    String name = item.optString("file");
                    if (!name.matches("[a-zA-Z0-9_-]+\\.(mp4|jpg|png)")) continue;
                    if (!new File(directory, name).isFile()) continue;
                    items.add(item);
                    if (item.optString("id").equals(previous)) index = items.size() - 1;
                }
            } catch (Exception e) { toast("读取壁纸库失败：" + e.getMessage()); }
        }
        updateLabels();
    }

    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent); }
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String command = intent.getStringExtra("command");
        if ("reload".equals(command) || "play".equals(command)) {
            releasePlayer(); resumePosition = 0; loadLibrary();
            String id = intent.getStringExtra("id");
            if (id != null) for (int i = 0; i < items.size(); i++) if (id.equals(items.get(i).optString("id"))) index = i;
            if ("play".equals(command)) paused = false;
            if (active) playCurrent();
        } else if ("pause".equals(command)) setPaused(true);
        else if ("resume".equals(command)) setPaused(false);
        else if ("next".equals(command)) next(1, false);
        else if ("previous".equals(command)) next(-1, false);
        else if ("home".equals(command)) goHome();
        else if ("settings".equals(command)) {
            SharedPreferences.Editor edit = prefs.edit();
            if (intent.hasExtra("muted")) edit.putBoolean("muted", intent.getBooleanExtra("muted", true));
            if (intent.hasExtra("clock")) edit.putBoolean("clock", intent.getBooleanExtra("clock", false));
            if (intent.hasExtra("mode")) edit.putString("mode", validMode(intent.getStringExtra("mode")));
            if (intent.hasExtra("interval")) edit.putInt("interval", Math.max(0, Math.min(86400, intent.getIntExtra("interval", 60))));
            edit.apply(); applySettings();
        }
        prefs.edit().putBoolean("paused", paused).apply(); updateLabels();
    }
    private String validMode(String mode) { return "order".equals(mode) || "random".equals(mode) ? mode : "single"; }

    private void releasePlayer() {
        handler.removeCallbacks(advance); prepared = false;
        if (player != null) { player.release(); player = null; }
    }
    private void clearBitmap() {
        image.setImageDrawable(null);
        if (bitmap != null) { bitmap.recycle(); bitmap = null; }
    }
    private void playCurrent() {
        if (!active) return;
        releasePlayer(); clearBitmap(); updateLabels();
        if (items.isEmpty()) { empty.setVisibility(View.VISIBLE); image.setVisibility(View.VISIBLE); return; }
        empty.setVisibility(View.GONE);
        JSONObject item = items.get(index);
        File file = new File(directory, item.optString("file"));
        prefs.edit().putString("current", item.optString("id")).apply();
        writeState();
        if (!"video".equals(item.optString("kind"))) {
            image.setVisibility(View.VISIBLE);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
            image.setImageBitmap(bitmap);
            if (bitmap == null) { empty.setText("图片无法读取\n请在电脑上重新导入"); empty.setVisibility(View.VISIBLE); }
            scheduleAdvance(); return;
        }
        image.setVisibility(View.GONE);
        if (!ready) return;
        try {
            MediaPlayer current = new MediaPlayer(); player = current;
            current.setDataSource(file.getAbsolutePath()); current.setDisplay(surface.getHolder());
            current.setOnPreparedListener(mp -> {
                if (player != mp || !active) return;
                prepared = true; configurePlayer();
                if (resumePosition > 0) { mp.seekTo(resumePosition); resumePosition = 0; }
                if (!paused) mp.start(); scheduleAdvance();
            });
            current.setOnCompletionListener(mp -> { if (!paused) next(1, true); });
            current.setOnErrorListener((mp, what, extra) -> {
                releasePlayer(); empty.setText("视频播放失败（" + what + "/" + extra + "）\n请用电脑管理页重新转换");
                empty.setVisibility(View.VISIBLE); return true;
            });
            current.prepareAsync();
        } catch (Exception e) { releasePlayer(); toast("播放失败：" + e.getMessage()); }
    }
    private void configurePlayer() {
        if (player == null || !prepared) return;
        try {
            float volume = prefs.getBoolean("muted", true) ? 0f : .5f;
            player.setVolume(volume, volume);
            player.setLooping("single".equals(prefs.getString("mode", "single")) || prefs.getInt("interval", 60) > 0);
            float speed = prefs.getFloat("speed", 1f);
            // setPlaybackParams may start a paused player; restore the requested state afterwards.
            player.setPlaybackParams(new PlaybackParams().setSpeed(speed));
            if (paused) player.pause();
        } catch (RuntimeException e) { toast("此视频不支持当前速度"); }
    }
    private void scheduleAdvance() {
        handler.removeCallbacks(advance);
        if (!active || paused || items.size() < 2 || "single".equals(prefs.getString("mode", "single"))) return;
        int seconds = prefs.getInt("interval", 60);
        if (!"video".equals(items.get(index).optString("kind")) && seconds == 0) seconds = 30;
        if (seconds > 0) handler.postDelayed(advance, seconds * 1000L);
    }
    private void next(int direction, boolean automatic) {
        if (items.isEmpty()) return;
        if (automatic && "random".equals(prefs.getString("mode", "single")) && items.size() > 1) {
            index = (index + 1 + random.nextInt(items.size() - 1)) % items.size();
        } else index = (index + direction + items.size()) % items.size();
        resumePosition = 0; playCurrent();
        if (!automatic) showControls();
    }
    private void setPaused(boolean value) {
        paused = value; prefs.edit().putBoolean("paused", value).apply();
        writeState();
        if (player != null && prepared) {
            try { if (paused) player.pause(); else player.start(); } catch (IllegalStateException ignored) {}
        }
        scheduleAdvance(); updateLabels(); showControls();
    }
    private void updateLabels() {
        if (title == null) return;
        title.setText(items.isEmpty() ? "壁纸库为空 · 使用电脑管理页导入" : (index + 1) + "/" + items.size() + "  " + items.get(index).optString("title"));
        toggle.setText(paused ? "播放" : "暂停");
    }
    private void applySettings() {
        if (clock == null) return;
        clock.setVisibility(prefs.getBoolean("clock", false) ? View.VISIBLE : View.GONE);
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        attrs.screenBrightness = prefs.getFloat("brightness", -1f); getWindow().setAttributes(attrs);
        configurePlayer(); scheduleAdvance();
        writeState();
    }
    private void writeState() {
        if (directory == null) return;
        try {
            JSONObject state = new JSONObject();
            state.put("current", prefs.getString("current", "")); state.put("paused", paused);
            state.put("active", active); state.put("muted", prefs.getBoolean("muted", true));
            state.put("clock", prefs.getBoolean("clock", false)); state.put("mode", prefs.getString("mode", "single"));
            state.put("interval", prefs.getInt("interval", 60)); state.put("speed", prefs.getFloat("speed", 1f));
            File temp = new File(directory, "player-state.json.tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) { out.write(state.toString().getBytes("UTF-8")); }
            temp.renameTo(new File(directory, "player-state.json"));
        } catch (Exception ignored) { /* Readback is optional and must never stop playback. */ }
    }
    private void showControls() {
        controls.setVisibility(View.VISIBLE); handler.removeCallbacks(hide); handler.postDelayed(hide, 4000);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_DOWN) showControls();
        return super.dispatchTouchEvent(event);
    }
    private void showLibrary() {
        loadLibrary();
        String[] labels = new String[items.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = items.get(i).optString("title");
        new AlertDialog.Builder(this).setTitle("本地壁纸 · " + items.size() + " 张")
            .setSingleChoiceItems(labels, items.isEmpty() ? -1 : index, (d, which) -> {
                index = which; resumePosition = 0; paused = false; prefs.edit().putBoolean("paused", false).apply();
                playCurrent(); d.dismiss();
            }).setNegativeButton("关闭", null).show();
    }
    private void showSettings() {
        LinearLayout layout = new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(22), dp(4), dp(22), dp(8));
        CheckBox mute = new CheckBox(this); mute.setText("壁纸静音"); mute.setChecked(prefs.getBoolean("muted", true)); layout.addView(mute);
        CheckBox showClock = new CheckBox(this); showClock.setText("显示时钟"); showClock.setChecked(prefs.getBoolean("clock", false)); layout.addView(showClock);
        Spinner mode = new Spinner(this);
        mode.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"单张循环", "顺序轮播", "随机轮播"}));
        String currentMode = prefs.getString("mode", "single"); mode.setSelection("order".equals(currentMode) ? 1 : "random".equals(currentMode) ? 2 : 0); layout.addView(mode);
        Spinner interval = new Spinner(this);
        final int[] seconds = {0, 15, 60, 300, 900};
        interval.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"播完切换（图片 30 秒）", "每 15 秒", "每分钟", "每 5 分钟", "每 15 分钟"}));
        int intervalIndex = 2;
        for (int i = 0; i < seconds.length; i++) if (seconds[i] == prefs.getInt("interval", 60)) intervalIndex = i;
        interval.setSelection(intervalIndex); layout.addView(interval);
        Spinner speed = new Spinner(this);
        final float[] rates = {.5f, .75f, 1f, 1.25f, 1.5f};
        speed.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"0.5 倍速", "0.75 倍速", "正常速度", "1.25 倍速", "1.5 倍速"}));
        int speedIndex = 2; for (int i = 0; i < rates.length; i++) if (rates[i] == prefs.getFloat("speed", 1f)) speedIndex = i;
        speed.setSelection(speedIndex); layout.addView(speed);
        TextView label = text("屏幕亮度（只作用于本应用）", 13); layout.addView(label);
        SeekBar brightness = new SeekBar(this); brightness.setMax(90);
        brightness.setProgress((int)(Math.max(.1f, prefs.getFloat("brightness", .7f)) * 100) - 10); layout.addView(brightness);
        ScrollView scroll = new ScrollView(this); scroll.addView(layout);
        new AlertDialog.Builder(this).setTitle("播放设置").setView(scroll)
            .setPositiveButton("保存", (d, w) -> {
                prefs.edit().putBoolean("muted", mute.isChecked()).putBoolean("clock", showClock.isChecked())
                    .putString("mode", new String[]{"single", "order", "random"}[mode.getSelectedItemPosition()])
                    .putInt("interval", seconds[interval.getSelectedItemPosition()])
                    .putFloat("speed", rates[speed.getSelectedItemPosition()])
                    .putFloat("brightness", (brightness.getProgress() + 10) / 100f).apply(); applySettings();
            }).setNegativeButton("取消", null).show();
    }
    private void goHome() {
        Intent intent = new Intent(Intent.ACTION_MAIN); intent.addCategory(Intent.CATEGORY_HOME);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(intent); finish();
    }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }
    @Override public void onBackPressed() { goHome(); }
    @Override protected void onResume() {
        super.onResume(); active = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        handler.removeCallbacks(tick); tick.run(); loadLibrary(); playCurrent(); showControls();
    }
    @Override protected void onPause() {
        active = false;
        if (player != null && prepared) try { resumePosition = player.getCurrentPosition(); } catch (RuntimeException ignored) {}
        releasePlayer(); clearBitmap(); handler.removeCallbacks(tick); handler.removeCallbacks(hide);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); super.onPause();
        writeState();
    }
    @Override protected void onDestroy() { releasePlayer(); clearBitmap(); handler.removeCallbacksAndMessages(null); super.onDestroy(); }
    @Override public void surfaceCreated(SurfaceHolder holder) { ready = true; if (active && player == null) playCurrent(); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}
    @Override public void surfaceDestroyed(SurfaceHolder holder) { ready = false; releasePlayer(); }
}
