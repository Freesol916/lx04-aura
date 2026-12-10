package io.lx04.codexpet;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.HashSet;

/** Receives display-only metadata from the privileged local bridge. No commands. */
public final class StateReceiver extends BroadcastReceiver {
    static final String CHANGED = "io.lx04.codexpet.STATE_CHANGED";
    private static final HashSet<String> STATES = new HashSet<>(Arrays.asList(
        "idle", "thinking", "working", "organizing", "waiting", "completed", "error", "paused", "syncing", "offline"));

    private static String clean(String value, int max) {
        if (value == null) return "";
        value = value.replaceAll("[\\p{Cntrl}&&[^\\n]]", "").trim();
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static int optPercent(JSONObject raw, String key) {
        if (raw == null || raw.isNull(key)) return -1;
        Object v = raw.opt(key);
        if (!(v instanceof Number)) return -1;
        int pct = ((Number) v).intValue();
        return (pct >= 0 && pct <= 100) ? pct : -1;
    }

    private static long optEpoch(JSONObject raw, String key) {
        if (raw == null || raw.isNull(key)) return 0L;
        Object v = raw.opt(key);
        if (!(v instanceof Number)) return 0L;
        long sec = ((Number) v).longValue();
        return sec > 0L ? sec : 0L;
    }

    private static JSONObject sanitizeWindowBucket(JSONObject raw, boolean includeMeta) throws Exception {
        if (raw == null) return null;
        JSONObject out = new JSONObject();
        boolean hasValue = false;
        if (includeMeta) {
            long obs = optEpoch(raw, "observed_at");
            if (obs > 0L) out.put("observed_at", obs);
            String src = clean(raw.optString("source", ""), 32);
            if (!src.isEmpty()) out.put("source", src);
        }
        int five = optPercent(raw, "five_hour");
        if (five >= 0) {
            out.put("five_hour", five);
            hasValue = true;
        }
        int week = optPercent(raw, "weekly");
        if (week >= 0) {
            out.put("weekly", week);
            hasValue = true;
        }
        long fiveReset = optEpoch(raw, "five_hour_reset");
        if (fiveReset > 0L) out.put("five_hour_reset", fiveReset);
        long weekReset = optEpoch(raw, "weekly_reset");
        if (weekReset > 0L) out.put("weekly_reset", weekReset);
        return (hasValue || (includeMeta && out.has("observed_at"))) ? out : null;
    }

    static JSONObject sanitizeQuota(JSONObject raw) throws Exception {
        if (raw == null || raw.optInt("schema", 0) != 1) return null;
        JSONObject out = new JSONObject();
        out.put("schema", 1);

        JSONObject codex = sanitizeWindowBucket(raw.optJSONObject("codex"), true);
        if (codex != null) out.put("codex", codex);

        JSONObject rawAgy = raw.optJSONObject("antigravity");
        if (rawAgy != null) {
            JSONObject agy = new JSONObject();
            long obs = optEpoch(rawAgy, "observed_at");
            if (obs > 0L) agy.put("observed_at", obs);
            String src = clean(rawAgy.optString("source", ""), 32);
            if (!src.isEmpty()) agy.put("source", src);
            JSONObject gemini = sanitizeWindowBucket(rawAgy.optJSONObject("gemini"), false);
            if (gemini != null) agy.put("gemini", gemini);
            JSONObject claudeGpt = sanitizeWindowBucket(rawAgy.optJSONObject("claude_gpt"), false);
            if (claudeGpt != null) agy.put("claude_gpt", claudeGpt);
            if (agy.has("gemini") || agy.has("claude_gpt") || agy.has("observed_at")) {
                out.put("antigravity", agy);
            }
        }
        return (out.has("codex") || out.has("antigravity")) ? out : null;
    }

    private static JSONObject session(JSONObject input) throws Exception {
        JSONObject out = new JSONObject();
        String state = input.optString("state", "syncing");
        out.put("state", STATES.contains(state) ? state : "syncing");
        out.put("session_id", clean(input.optString("session_id"), 80));
        out.put("turn_id", clean(input.optString("turn_id"), 80));
        out.put("title", clean(input.optString("title", "Codex 会话"), 64));
        out.put("detail", clean(input.optString("detail"), 160));
        out.put("started_ms", Math.max(0, input.optLong("started_ms")));
        out.put("updated_ms", Math.max(0, input.optLong("updated_ms")));
        return out;
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (!"io.lx04.codexpet.UPDATE".equals(intent.getAction())) return;
        String encoded = intent.getStringExtra("payload_b64");
        if (encoded == null || encoded.length() > 24000) return;
        try {
            JSONObject input = new JSONObject(new String(Base64.decode(encoded, Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8"));
            if (!"codex-local-events".equals(input.optString("source"))) return;
            String stream = clean(input.optString("stream"), 80);
            long sequence = input.optLong("sequence", -1);
            if (stream.isEmpty() || sequence < 0) return;
            SharedPreferences prefs = context.getSharedPreferences("codex-state", Context.MODE_PRIVATE);
            String previousStream = prefs.getString("stream", "");
            long previousSequence = prefs.getLong("sequence", -1);
            if (stream.equals(previousStream) && sequence == previousSequence) {
                setResultData("accepted:" + stream + ":" + sequence); return;
            }
            if (stream.equals(previousStream) && sequence < previousSequence) return;
            JSONArray retired = new JSONArray(prefs.getString("retired_streams", "[]"));
            for (int i = 0; i < retired.length(); i++) if (stream.equals(retired.optString(i))) return;
            long sent = input.optLong("sent_ms", 0);
            if (sent <= 0) return;
            if (!previousStream.isEmpty() && !stream.equals(previousStream)) {
                JSONArray next = new JSONArray(); next.put(previousStream);
                for (int i = 0; i < Math.min(15, retired.length()); i++) next.put(retired.optString(i));
                retired = next;
            }
            JSONObject out = session(input);
            JSONArray sessions = new JSONArray();
            JSONArray list = input.optJSONArray("sessions");
            if (list != null) for (int i = 0; i < Math.min(12, list.length()); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item != null) sessions.put(session(item));
            }
            out.put("sessions", sessions);
            out.put("active_count", Math.max(0, input.optInt("active_count")));
            out.put("total_count", Math.max(0, input.optInt("total_count")));
            out.put("sent_ms", sent);
            out.put("source", "codex-local-events");

            JSONObject sanitizedQuota = sanitizeQuota(input.optJSONObject("quota"));
            if (sanitizedQuota == null) {
                try {
                    JSONObject prevSnapshot = new JSONObject(prefs.getString("snapshot", "{}"));
                    sanitizedQuota = sanitizeQuota(prevSnapshot.optJSONObject("quota"));
                } catch (Exception ignored) {}
            }
            if (sanitizedQuota != null) {
                out.put("quota", sanitizedQuota);
            }

            prefs.edit().putString("snapshot", out.toString()).putString("stream", stream)
                .putLong("sequence", sequence).putLong("sent_ms", sent)
                .putString("retired_streams", retired.toString())
                .putLong("received_elapsed", SystemClock.elapsedRealtime()).apply();
            setResultData("accepted:" + stream + ":" + sequence);
            context.sendBroadcast(new Intent(CHANGED).setPackage(context.getPackageName()));
        } catch (Exception ignored) { /* Invalid input never changes the last good display state. */ }
    }
}
