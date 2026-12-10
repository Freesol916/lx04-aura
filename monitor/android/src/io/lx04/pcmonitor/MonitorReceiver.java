package io.lx04.pcmonitor;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * 接收并鉴权来自 PC 持久化 SSH 桥接的硬件遥测广播。
 */
public final class MonitorReceiver extends BroadcastReceiver {
    public static final String ACTION_UPDATE = "io.lx04.pcmonitor.ACTION_UPDATE";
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

            long nowMs = System.currentTimeMillis();
            MonitorState.Sample sample = new MonitorState.Sample(
                    obj.optString("source", ""),
                    obj.optString("stream", ""),
                    obj.optLong("sequence", 0L),
                    obj.optLong("sent_ms", 0L),
                    nowMs,
                    obj.optString("host_name", "PC"),
                    obj.optString("cpu_name", "CPU"),
                    (float) obj.optDouble("cpu_pct", 0.0),
                    (float) obj.optDouble("ram_used_gb", 0.0),
                    (float) obj.optDouble("ram_total_gb", 0.0),
                    (float) obj.optDouble("ram_pct", 0.0),
                    obj.optBoolean("gpu_available", false),
                    obj.optString("gpu_name", "GPU"),
                    (float) obj.optDouble("gpu_pct", 0.0),
                    (float) obj.optDouble("gpu_temp_c", 0.0),
                    (float) obj.optDouble("gpu_vram_used_gb", 0.0),
                    (float) obj.optDouble("gpu_vram_total_gb", 0.0),
                    (float) obj.optDouble("gpu_power_w", 0.0),
                    (float) obj.optDouble("net_rx_kbps", 0.0),
                    (float) obj.optDouble("net_tx_kbps", 0.0),
                    obj.optInt("battery_pct", -1),
                    obj.optBoolean("ac_online", true),
                    (float) obj.optDouble("lx04_temp_c", 0.0)
            );
            if (MonitorState.getInstance().accept(sample)) {
                setResultData("accepted:" + sample.stream + ":" + sample.sequence);
            }
        } catch (Exception ignored) {
            // 忽略非法或畸形载荷，不中断宿主进程
        }
    }
}
