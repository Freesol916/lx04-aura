package io.lx04.voicegate;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A short, local audio gate for prefixed commands. No microphone or network access. */
public final class GateService extends Service {
    private static final Pattern LINE = Pattern.compile("^\\s*(\\d+\\.\\d+)\\s+(\\d+)\\s+\\d+\\s+[VDIWEF]\\s+MICO\\.speech\\s*:\\s*(.*)$");
    private static final String FINAL = "[SpeechManager]:MSG_ASR_FINAL_RESULT:";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audio;
    private SharedPreferences prefs;
    private volatile Process logger;
    private volatile int generation;
    private volatile boolean watching;
    private int nativePid, previousVolume, suppressed, forwarded, ignored;
    private long heartbeat, finalAt, finalStamp, latestFinal, started;
    private boolean gate, originalStarted, originalDone, ownSpeaking, stopping;
    private String pending, deferred;
    private final Runnable releaseTimeout = () -> finishGate();
    private final Runnable checkNoOriginal = () -> {
        if (gate && !originalStarted && SystemClock.elapsedRealtime() - finalAt >= 1600) {
            originalDone = true; maybeReply();
        }
    };
    private final Runnable checkBridge = new Runnable() {
        @Override public void run() {
            if (heartbeat > 0 && SystemClock.elapsedRealtime() - heartbeat > 25000 && !gate && !ownSpeaking) { stopSelf(); return; }
            handler.postDelayed(this, 5000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        started = System.currentTimeMillis();
        audio = (AudioManager)getSystemService(Context.AUDIO_SERVICE);
        prefs = getSharedPreferences("gate", MODE_PRIVATE);
        // Recover a saved volume before starting a new gate after a service restart.
        if (prefs.getBoolean("active", false)) {
            int old = prefs.getInt("volume", 0);
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 && old > 0)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, old, 0);
            prefs.edit().putBoolean("active", false).commit();
        }
        NotificationManager manager = (NotificationManager)getSystemService(Context.NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel("voice", "大肥鱼语音桥", NotificationManager.IMPORTANCE_MIN));
        startForeground(104, new Notification.Builder(this, "voice")
            .setContentTitle("大肥鱼语音桥").setContentText("扩展口令播报过滤")
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off).setOngoing(true).build());
        handler.postDelayed(checkBridge, 5000);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        int nextPid = intent.getIntExtra("native_pid", nativePid);
        if (nextPid > 0 && (nextPid != nativePid || !watching)) startLogger(nextPid);
        String command = intent.getStringExtra("command");
        if ("heartbeat".equals(command)) heartbeat = SystemClock.elapsedRealtime();
        else if ("say".equals(command)) {
            heartbeat = SystemClock.elapsedRealtime();
            String encoded = intent.getStringExtra("reply_b64");
            try {
                String text = new String(Base64.decode(encoded, Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
                if (text.length() <= 180) requestReply(text, intent.getLongExtra("asr_ms", 0));
            } catch (Exception ignoredException) { }
        } else if ("restore".equals(command)) restore();
        writeState();
        return START_NOT_STICKY;
    }

    private static boolean prefixed(String text) {
        text = text.replaceAll("[\\s，。！？、,.!?：:；;]", "");
        if (text.startsWith("小爱同学")) text = text.substring(4);
        if (text.startsWith("请")) text = text.substring(1);
        return text.startsWith("大肥鱼") || text.startsWith("大飞鱼");
    }

    private void startLogger(int pid) {
        generation++; int current = generation;
        Process old = logger; if (old != null) old.destroy();
        nativePid = pid;
        double boundary = System.currentTimeMillis() / 1000.0;
        new Thread(() -> {
            try {
                Process process = new ProcessBuilder("logcat", "--pid=" + pid, "-v", "epoch", "-T", "1", "-s", "MICO.speech:V").start();
                logger = process; watching = true; handler.post(() -> writeState());
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), "UTF-8"))) {
                    String line;
                    while (!stopping && generation == current && (line = reader.readLine()) != null) {
                        if (line.length() > 8192) continue;
                        Matcher match = LINE.matcher(line);
                        if (!match.matches() || Integer.parseInt(match.group(2)) != pid || Double.parseDouble(match.group(1)) <= boundary) continue;
                        long stamp = Math.round(Double.parseDouble(match.group(1)) * 1000);
                        String message = match.group(3);
                        int marker = message.indexOf(FINAL);
                        if (marker >= 0) {
                            boolean ours = prefixed(message.substring(marker + FINAL.length()));
                            handler.post(() -> onFinal(stamp, ours));
                        } else if (message.contains("[TtsCard]: onTtsPlayStart")) handler.post(() -> onTtsStart());
                        else if (message.contains("[TtsCard]: onTtsPlayEnd")) handler.post(() -> onTtsEnd());
                    }
                }
                process.destroy();
            } catch (Exception ignoredException) { }
            finally { if (generation == current) { watching = false; handler.post(() -> writeState()); } }
        }, "native-speech-gate").start();
    }

    private void onFinal(long stamp, boolean ours) {
        latestFinal = stamp;
        ownSpeaking = false;
        if (!ours || SystemClock.elapsedRealtime() - heartbeat > 20000) {
            pending = null; restore(); return;
        }
        if (!gate) {
            previousVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            prefs.edit().putBoolean("active", true).putInt("volume", previousVolume).commit();
            if (previousVolume > 0) audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
        }
        gate = true; finalStamp = stamp; finalAt = SystemClock.elapsedRealtime();
        originalStarted = false; originalDone = false; pending = null;
        handler.removeCallbacks(releaseTimeout); handler.removeCallbacks(checkNoOriginal);
        handler.postDelayed(releaseTimeout, 8000);
        handler.postDelayed(checkNoOriginal, 1700);
        writeState();
    }

    private void onTtsStart() {
        if (gate && !originalDone) { originalStarted = true; suppressed++; writeState(); }
    }

    private void onTtsEnd() {
        if (gate && originalStarted) { originalDone = true; maybeReply(); }
        else if (ownSpeaking) {
            ownSpeaking = false;
            if (deferred != null) { String text = deferred; deferred = null; nativeSay(text); }
        }
        writeState();
    }

    private void requestReply(String text, long stamp) {
        if (stamp > 0 && stamp < latestFinal) { ignored++; writeState(); return; }
        if (gate) {
            if (stamp > 0 && Math.abs(stamp - finalStamp) <= 2) { pending = text; maybeReply(); }
            else if (stamp == 0) deferred = text;
            else { ignored++; }
        } else if (ownSpeaking) deferred = text;
        else nativeSay(text);
    }

    private void maybeReply() { if (gate && originalDone && pending != null) finishGate(); }

    private void finishGate() {
        String text = pending; pending = null;
        restore();
        if (text != null) nativeSay(text);
        else if (deferred != null) { text = deferred; deferred = null; nativeSay(text); }
    }

    private void restore() {
        handler.removeCallbacks(releaseTimeout); handler.removeCallbacks(checkNoOriginal);
        if (gate) {
            // Respect a physical volume adjustment made while the short gate was active.
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 && previousVolume > 0)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, previousVolume, 0);
            gate = false;
            prefs.edit().putBoolean("active", false).commit();
        }
        writeState();
    }

    private void nativeSay(String text) {
        try {
            JSONObject payload = new JSONObject(); payload.put("tts_text", text); payload.put("show_ui", false);
            Intent intent = new Intent("com.xiaomi.micolauncher.UBUS");
            intent.setClassName("com.xiaomi.micolauncher", "com.xiaomi.micolauncher.common.schema.SchemaActivity");
            intent.setFlags(0x58800000);
            intent.putExtra("path", "mibrain"); intent.putExtra("method", "ai_tts_request");
            intent.putExtra("payload", payload.toString());
            ownSpeaking = true; forwarded++; startActivity(intent);
            // Network TTS can fail without a player-end event; never stall future replies.
            handler.postDelayed(() -> { ownSpeaking = false; }, 15000);
            writeState();
        } catch (Exception ignoredException) { ownSpeaking = false; }
    }

    private void writeState() {
        try {
            JSONObject out = new JSONObject();
            out.put("watching", watching); out.put("native_pid", nativePid); out.put("gate_active", gate);
            out.put("suppressed_original_replies", suppressed); out.put("forwarded_replies", forwarded);
            out.put("ignored_stale_replies", ignored); out.put("updated_ms", System.currentTimeMillis());
            out.put("started_ms", started); out.put("volume", audio.getStreamVolume(AudioManager.STREAM_MUSIC));
            File dir = getExternalFilesDir(null); if (dir == null) return;
            File temp = new File(dir, "state.tmp");
            try (FileOutputStream file = new FileOutputStream(temp)) { file.write(out.toString().getBytes("UTF-8")); }
            temp.renameTo(new File(dir, "state.json"));
        } catch (Exception ignoredException) { }
    }

    @Override public void onDestroy() {
        stopping = true; generation++;
        restore(); handler.removeCallbacksAndMessages(null);
        Process process = logger; if (process != null) process.destroy();
        watching = false; writeState(); stopForeground(true); super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
