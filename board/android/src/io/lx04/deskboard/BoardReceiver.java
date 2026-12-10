package io.lx04.deskboard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 接收并鉴权天气日程广播，同时缓存最新快照到本地 SharedPreferences 以支持离线秒显。
 */
public final class BoardReceiver extends BroadcastReceiver {
    public static final String ACTION_UPDATE = "io.lx04.deskboard.ACTION_UPDATE";
    public static final String PREFS_NAME = "lx04_board_cache";
    public static final String KEY_LAST_JSON = "last_payload_json";
    private static final int MAX_PAYLOAD_B64_LEN = 16384;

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
            BoardState.Snapshot snap = parseSnapshot(jsonText, System.currentTimeMillis());
            if (snap != null && BoardState.getInstance().accept(snap, true)) {
                saveCache(context, jsonText);
                setResultData("accepted:" + snap.stream + ":" + snap.sequence);
            }
        } catch (Exception ignored) {
        }
    }

    public static void restoreFromCache(Context context) {
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String cached = sp.getString(KEY_LAST_JSON, "");
            if (cached != null && !cached.isEmpty()) {
                BoardState.Snapshot snap = parseSnapshot(cached, System.currentTimeMillis());
                if (snap != null) {
                    BoardState.getInstance().accept(snap, false);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static void updateTodoInCache(Context context, String todoId, boolean done) {
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String cached = sp.getString(KEY_LAST_JSON, "");
            if (cached == null || cached.isEmpty()) {
                return;
            }
            JSONObject obj = new JSONObject(cached);
            JSONArray todos = obj.optJSONArray("todos");
            if (todos != null) {
                for (int i = 0; i < todos.length(); i++) {
                    JSONObject item = todos.optJSONObject(i);
                    if (item != null && todoId.equals(item.optString("id"))) {
                        item.put("done", done);
                        break;
                    }
                }
                sp.edit().putString(KEY_LAST_JSON, obj.toString()).apply();
            }
        } catch (Exception ignored) {
        }
    }

    private static void saveCache(Context context, String jsonText) {
        if (context == null) {
            return;
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_JSON, jsonText)
                .apply();
    }

    private static BoardState.Snapshot parseSnapshot(String jsonText, long nowMs) {
        try {
            JSONObject obj = new JSONObject(jsonText);
            JSONObject wObj = obj.optJSONObject("weather");
            BoardState.WeatherData weather = null;
            if (wObj != null) {
                JSONArray fcArr = wObj.optJSONArray("forecast");
                List<BoardState.DayForecast> forecast = new ArrayList<BoardState.DayForecast>();
                if (fcArr != null) {
                    for (int i = 0; i < Math.min(3, fcArr.length()); i++) {
                        JSONObject f = fcArr.optJSONObject(i);
                        if (f != null) {
                            forecast.add(new BoardState.DayForecast(
                                    f.optString("label", ""),
                                    f.optString("icon", "cloudy"),
                                    f.optString("desc", ""),
                                    f.optInt("tmax", 0),
                                    f.optInt("tmin", 0)
                            ));
                        }
                    }
                }
                weather = new BoardState.WeatherData(
                        wObj.optString("city", "北京"),
                        (float) wObj.optDouble("temp_c", 0.0),
                        (float) wObj.optDouble("apparent_c", 0.0),
                        wObj.optInt("humidity", 0),
                        (float) wObj.optDouble("wind_kmh", 0.0),
                        wObj.optString("desc", "多云"),
                        wObj.optString("icon", "cloudy"),
                        wObj.optString("updated_hm", "--:--"),
                        forecast
                );
            }

            JSONArray tArr = obj.optJSONArray("todos");
            List<BoardState.TodoItem> todos = new ArrayList<BoardState.TodoItem>();
            if (tArr != null) {
                for (int i = 0; i < Math.min(BoardState.MAX_TODOS, tArr.length()); i++) {
                    JSONObject t = tArr.optJSONObject(i);
                    if (t != null) {
                        String id = t.optString("id", "");
                        if (!id.isEmpty()) {
                            todos.add(new BoardState.TodoItem(
                                    id,
                                    t.optString("text", ""),
                                    t.optBoolean("done", false),
                                    t.optString("tag", "待办")
                            ));
                        }
                    }
                }
            }

            return new BoardState.Snapshot(
                    obj.optString("source", ""),
                    obj.optString("stream", ""),
                    obj.optLong("sequence", 0L),
                    obj.optLong("sent_ms", 0L),
                    nowMs,
                    weather,
                    todos
            );
        } catch (Exception e) {
            return null;
        }
    }
}
