package io.lx04.deskboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 线程安全的天气预报与可勾选待办状态仓库，含防闪烁乐观勾选保护（纯 Java 可单测）。
 */
public final class BoardState {
    public static final String EXPECTED_SOURCE = "lx04-deskboard-bridge";
    public static final String EXPECTED_STREAM = "lx04-deskboard-v1";
    public static final long STALE_THRESHOLD_MS = 15000L;
    public static final long OPTIMISTIC_HOLD_MS = 4000L;
    public static final int MAX_TODOS = 6;

    public interface Listener {
        void onBoardUpdated();
    }

    public static final class DayForecast {
        public final String label;
        public final String icon;
        public final String desc;
        public final int tMax;
        public final int tMin;

        public DayForecast(String label, String icon, String desc, int tMax, int tMin) {
            this.label = safe(label, 12);
            this.icon = safe(icon, 20);
            this.desc = safe(desc, 16);
            this.tMax = tMax;
            this.tMin = tMin;
        }
    }

    public static final class WeatherData {
        public final String city;
        public final float tempC;
        public final float apparentC;
        public final int humidity;
        public final float windKmh;
        public final String desc;
        public final String icon;
        public final String updatedHm;
        public final List<DayForecast> forecast;

        public WeatherData(
                String city,
                float tempC,
                float apparentC,
                int humidity,
                float windKmh,
                String desc,
                String icon,
                String updatedHm,
                List<DayForecast> forecast) {
            this.city = safe(city, 18);
            this.tempC = tempC;
            this.apparentC = apparentC;
            this.humidity = Math.max(0, Math.min(100, humidity));
            this.windKmh = Math.max(0f, windKmh);
            this.desc = safe(desc, 20);
            this.icon = safe(icon, 20);
            this.updatedHm = safe(updatedHm, 12);
            this.forecast = forecast == null
                    ? Collections.<DayForecast>emptyList()
                    : Collections.unmodifiableList(new ArrayList<DayForecast>(forecast));
        }
    }

    public static final class TodoItem {
        public final String id;
        public final String text;
        public final boolean done;
        public final String tag;

        public TodoItem(String id, String text, boolean done, String tag) {
            this.id = safe(id, 24);
            this.text = safe(text, 40);
            this.done = done;
            this.tag = safe(tag, 8);
        }
    }

    public static final class Snapshot {
        public final String source;
        public final String stream;
        public final long sequence;
        public final long sentMs;
        public final long receivedAtMs;
        public final WeatherData weather;
        public final List<TodoItem> todos;

        public Snapshot(
                String source,
                String stream,
                long sequence,
                long sentMs,
                long receivedAtMs,
                WeatherData weather,
                List<TodoItem> todos) {
            this.source = safe(source, 48);
            this.stream = safe(stream, 48);
            this.sequence = sequence;
            this.sentMs = sentMs;
            this.receivedAtMs = receivedAtMs;
            this.weather = weather;
            int limit = todos == null ? 0 : Math.min(MAX_TODOS, todos.size());
            List<TodoItem> copy = new ArrayList<TodoItem>(limit);
            for (int i = 0; i < limit; i++) {
                copy.add(todos.get(i));
            }
            this.todos = Collections.unmodifiableList(copy);
        }
    }

    private static final class PendingToggle {
        final boolean done;
        final long expiresAtMs;

        PendingToggle(boolean done, long expiresAtMs) {
            this.done = done;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static final BoardState INSTANCE = new BoardState();

    private Snapshot latest = null;
    private long lastSequence = 0L;
    private long lastSentMs = 0L;
    private long actionSeq = 0L;
    private boolean liveNetworkSeen = false;
    private final Map<String, PendingToggle> pendingLocalToggles = new HashMap<String, PendingToggle>();
    private final List<Listener> listeners = new ArrayList<Listener>();

    public BoardState() {
    }

    public static BoardState getInstance() {
        return INSTANCE;
    }

    private static String safe(String val, int maxLen) {
        if (val == null) {
            return "";
        }
        String t = val.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }

    public synchronized boolean accept(Snapshot incoming, boolean isLiveBroadcast) {
        if (incoming == null) {
            return false;
        }
        if (!EXPECTED_SOURCE.equals(incoming.source) || !EXPECTED_STREAM.equals(incoming.stream)) {
            return false;
        }
        if (isLiveBroadcast) {
            if (incoming.sequence <= 0L) {
                return false;
            }
            if (latest != null && liveNetworkSeen && incoming.sequence <= lastSequence) {
                boolean freshRestart = incoming.sequence == 1L && incoming.sentMs > lastSentMs + 1500L;
                if (!freshRestart) {
                    return false;
                }
            }
            lastSequence = incoming.sequence;
            lastSentMs = incoming.sentMs;
            liveNetworkSeen = true;
        } else if (latest != null) {
            return false;
        }

        long now = incoming.receivedAtMs;
        List<TodoItem> mergedTodos = new ArrayList<TodoItem>(incoming.todos.size());
        for (int i = 0; i < incoming.todos.size(); i++) {
            TodoItem item = incoming.todos.get(i);
            PendingToggle hold = pendingLocalToggles.get(item.id);
            if (hold != null) {
                if (now <= hold.expiresAtMs) {
                    mergedTodos.add(new TodoItem(item.id, item.text, hold.done, item.tag));
                    continue;
                } else {
                    pendingLocalToggles.remove(item.id);
                }
            }
            mergedTodos.add(item);
        }

        latest = new Snapshot(
                incoming.source,
                incoming.stream,
                incoming.sequence,
                incoming.sentMs,
                incoming.receivedAtMs,
                incoming.weather,
                mergedTodos
        );
        notifyListenersLocked();
        return true;
    }

    public synchronized TodoItem toggleTodoLocal(String todoId, long nowMs) {
        if (latest == null || todoId == null || todoId.isEmpty()) {
            return null;
        }
        List<TodoItem> nextList = new ArrayList<TodoItem>(latest.todos.size());
        TodoItem toggled = null;
        for (int i = 0; i < latest.todos.size(); i++) {
            TodoItem cur = latest.todos.get(i);
            if (cur.id.equals(todoId)) {
                boolean newDone = !cur.done;
                toggled = new TodoItem(cur.id, cur.text, newDone, cur.tag);
                nextList.add(toggled);
                pendingLocalToggles.put(todoId, new PendingToggle(newDone, nowMs + OPTIMISTIC_HOLD_MS));
            } else {
                nextList.add(cur);
            }
        }
        if (toggled == null) {
            return null;
        }
        latest = new Snapshot(
                latest.source,
                latest.stream,
                latest.sequence,
                latest.sentMs,
                latest.receivedAtMs,
                latest.weather,
                nextList
        );
        notifyListenersLocked();
        return toggled;
    }

    public synchronized Snapshot getLatest() {
        return latest;
    }

    public synchronized boolean isStale(long nowMs) {
        if (latest == null || !liveNetworkSeen) {
            return true;
        }
        return nowMs - latest.receivedAtMs > STALE_THRESHOLD_MS;
    }

    public synchronized void seedActionSeq(long seq) {
        if (seq > actionSeq) {
            actionSeq = seq;
        }
    }

    public synchronized long nextActionSeq() {
        actionSeq += 1L;
        return actionSeq;
    }

    public static String buildToggleActionJson(String todoId, boolean done, long seq, long tsMs) {
        if (todoId == null || !todoId.matches("[A-Za-z0-9_-]{1,24}")) {
            throw new IllegalArgumentException("Invalid todo_id: " + todoId);
        }
        return "{\"action\":\"toggle_todo\",\"todo_id\":\"" + todoId
                + "\",\"done\":" + done + ",\"seq\":" + seq + ",\"ts\":" + tsMs + "}";
    }

    public synchronized void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public synchronized void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void notifyListenersLocked() {
        for (int i = 0; i < listeners.size(); i++) {
            listeners.get(i).onBoardUpdated();
        }
    }
}
