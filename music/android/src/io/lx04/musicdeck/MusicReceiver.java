package io.lx04.musicdeck;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * 接收并鉴权来自 PC 持久化 SSH 桥接的媒体同步与缩略图广播。
 */
public final class MusicReceiver extends BroadcastReceiver {
    public static final String ACTION_UPDATE = "io.lx04.musicdeck.ACTION_UPDATE";
    private static final int MAX_PAYLOAD_B64_LEN = 32768;
    private static final int DEFAULT_ACCENT = 0xFFF59E0B;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_UPDATE.equals(intent.getAction())) {
            return;
        }
        String b64 = intent.getStringExtra("payload_b64");
        if (b64 == null || b64.isEmpty() || b64.length() >= MAX_PAYLOAD_B64_LEN) {
            return;
        }
        try {
            byte[] decoded = Base64.decode(b64, Base64.URL_SAFE | Base64.NO_WRAP);
            String jsonText = new String(decoded, StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(jsonText);

            String coverB64 = obj.optString("cover_b64", "");
            byte[] coverBytes = null;
            if (!coverB64.isEmpty()) {
                coverBytes = Base64.decode(coverB64, Base64.URL_SAFE | Base64.NO_WRAP);
            }

            int accent = MusicState.parseHexColorOrDefault(obj.optString("accent_color", ""), DEFAULT_ACCENT);
            int secondary = MusicState.parseHexColorOrDefault(obj.optString("secondary_color", ""), 0);
            long nowMs = System.currentTimeMillis();

            MusicState.Snapshot snap = new MusicState.Snapshot(
                    obj.optString("source", ""),
                    obj.optString("stream", ""),
                    obj.optLong("sequence", 0L),
                    obj.optLong("sent_ms", 0L),
                    nowMs,
                    obj.optString("status", "Idle"),
                    obj.optString("title", ""),
                    obj.optString("artist", ""),
                    obj.optString("album", ""),
                    obj.optString("app_name", "桌面媒体"),
                    (float) obj.optDouble("position_s", 0.0),
                    (float) obj.optDouble("duration_s", 0.0),
                    accent,
                    secondary,
                    obj.optString("cover_sha256", ""),
                    coverBytes,
                    MusicModels.parseLrc(obj.optString("lrc", ""))
            );

            MusicState state = MusicState.getInstance();
            if (state.accept(snap)) {
                String suffix = state.isNeedCover() ? ":need_cover" : "";
                setResultData("accepted:" + snap.stream + ":" + snap.sequence + suffix);
            }
        } catch (Exception ignored) {
            // 忽略非法数据包，保障主进程稳态
        }
    }
}
