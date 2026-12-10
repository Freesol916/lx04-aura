package io.lx04.streamdeck;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * 接收来自 PC 宏控桥接的状态与动作确认广播（需 android.permission.DUMP）。
 */
public final class DeckReceiver extends BroadcastReceiver {
    public static final String ACTION_UPDATE = "io.lx04.streamdeck.ACTION_UPDATE";
    private static final int MAX_PAYLOAD_B64_LEN = 8192;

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
            DeckState.Snapshot snap = new DeckState.Snapshot(
                    obj.optString("source", ""),
                    obj.optString("stream", ""),
                    obj.optLong("sequence", 0L),
                    obj.optLong("sent_ms", 0L),
                    System.currentTimeMillis(),
                    obj.optString("host_name", "PC"),
                    obj.optLong("last_acked_seq", 0L),
                    obj.optString("last_action_id", ""),
                    obj.optString("last_result_label", "")
            );
            if (DeckState.getInstance().accept(snap)) {
                setResultData("accepted:" + snap.stream + ":" + snap.sequence);
            }
        } catch (Exception ignored) {
        }
    }
}
