package io.lx04.codexpet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/** Animation timing is independent of the real Codex task state. */
final class MotionController {
    static final LinkedHashMap<String, String[]> ACTIONS = new LinkedHashMap<>();
    static {
        ACTIONS.put("touch", new String[]{"挥手", "收到摸摸，我又有精神啦。"});
        ACTIONS.put("touch_shy", new String[]{"害羞", "突然被摸到，有一点点害羞。"});
        ACTIONS.put("touch_happy", new String[]{"开心跳跳", "你一来，我就开心起来啦！"});
        ACTIONS.put("touch_tickled", new String[]{"挠痒痒", "哈哈，好痒好痒。"});
        ACTIONS.put("touch_angry", new String[]{"傲娇一下", "哼，再摸一下就原谅你。"});
        ACTIONS.put("stretch", new String[]{"伸懒腰", "伸个懒腰，你也活动一下吧。"});
        ACTIONS.put("yawn", new String[]{"打哈欠", "有点困，但还想陪着你。"});
        ACTIONS.put("hum", new String[]{"哼首歌", "给你哼一首没声音的小曲。"});
        ACTIONS.put("flower", new String[]{"送你一朵花", "这朵小花送给认真做事的你。"});
        ACTIONS.put("snack", new String[]{"投喂零食", "啊呜，谢谢你的零食！"});
        ACTIONS.put("magic", new String[]{"变个魔术", "看仔细啦，惊喜就要出现。"});
        ACTIONS.put("cat", new String[]{"一起撸猫", "小猫也来陪我们啦。"});
        ACTIONS.put("dance", new String[]{"跳支舞", "工作间隙，轻轻摇摆一下。"});
        ACTIONS.put("bubbles", new String[]{"鲸鱼吐泡泡", "把烦恼都装进泡泡里。"});
        ACTIONS.put("code", new String[]{"认真敲代码", "我也坐好，陪你认真做事。"});
        ACTIONS.put("ponder", new String[]{"碎碎念思考", "嗯，让我换个角度想一想。"});
    }

    static final LinkedHashMap<String, String[]> ORBIT_ACTIONS = new LinkedHashMap<>();
    static {
        ORBIT_ACTIONS.put("greet", new String[]{"元气打招呼", "Hi！星舱信号满格，今天也陪着你。"});
        ORBIT_ACTIONS.put("bounce", new String[]{"开心连跳", "收到抚摸！轨道能量充得满满的。"});
        ORBIT_ACTIONS.put("dash", new String[]{"引力冲刺", "咻——穿过星轨来给你加油啦！"});
        ORBIT_ACTIONS.put("spin", new String[]{"蓄力翻滚", "看我一个漂亮的零重力空翻！"});
        ORBIT_ACTIONS.put("pulse", new String[]{"星芒脉冲", "同心光阵充能完毕，状态超稳！"});
        ORBIT_ACTIONS.put("shy", new String[]{"害羞晃晃", "突然戳我玻璃舱，怪不好意思的。"});
        ORBIT_ACTIONS.put("focus", new String[]{"认真守护", "紧紧盯着当前轮次与剩余额度！"});
        ORBIT_ACTIONS.put("nap", new String[]{"打盹卖萌", "先在光环垫上眯一小会儿～"});
    }

    private static final String[] IDLE = {"stretch", "hum", "flower", "snack", "magic", "cat", "dance", "bubbles", "yawn"};
    private static final String[] TOUCH = {"touch", "touch_shy", "touch_happy", "touch_tickled", "touch_angry"};
    private static final String[] ORBIT_IDLE = {"greet", "pulse", "nap", "focus"};
    private static final String[] ORBIT_TOUCH = {"greet", "bounce", "dash", "spin", "pulse", "shy"};
    private static final long ORBIT_ACTION_DURATION_MS = 2600L;

    private final Map<String, Long> durations;
    private final Random random;
    String clip = "idle", actionBubble = "";
    long started;
    boolean once;
    private long actionEnd, nextAmbient, pendingSince;
    private String lastState = "", lastTurn = "", celebrated = "", pending = "";
    private int tapIndex;

    String orbitAction = "", orbitBubble = "";
    long orbitStarted, orbitEnd;
    private long orbitNextAmbient;
    private int orbitTapIndex;

    MotionController(Map<String, Long> durations, Random random) {
        this.durations = durations;
        this.random = random;
    }

    String[] availableActions() {
        ArrayList<String> keys = new ArrayList<>();
        for (String key : ACTIONS.keySet()) if (durations.containsKey(key)) keys.add(key);
        return keys.toArray(new String[0]);
    }

    String[] availableOrbitActions() {
        return ORBIT_ACTIONS.keySet().toArray(new String[0]);
    }

    void play(String name, long now) {
        if (!ACTIONS.containsKey(name) || !durations.containsKey(name)) return;
        start(name, true, now);
        actionEnd = now + durations.get(name);
        actionBubble = ACTIONS.get(name)[1];
        nextAmbient = actionEnd + 18000 + random.nextInt(14001);
    }

    void playOrbit(String name, long now) {
        if (!ORBIT_ACTIONS.containsKey(name)) return;
        orbitAction = name;
        orbitStarted = now;
        orbitEnd = now + ORBIT_ACTION_DURATION_MS;
        orbitBubble = ORBIT_ACTIONS.get(name)[1];
        orbitNextAmbient = orbitEnd + 18000 + random.nextInt(14001);
    }

    void tap(long now, boolean doubleTap) {
        play(doubleTap && durations.containsKey("touch_tickled") ? "touch_tickled" : TOUCH[tapIndex++ % TOUCH.length], now);
    }

    void tapOrbit(long now, boolean doubleTap) {
        String key = doubleTap ? "spin" : ORBIT_TOUCH[orbitTapIndex++ % ORBIT_TOUCH.length];
        playOrbit(key, now);
    }

    private void start(String name, boolean once, long now) {
        if (!durations.containsKey(name)) name = "idle";
        if (!clip.equals(name) || once || this.once) { clip = name; started = now; this.once = once; }
    }

    private void cancel() { actionEnd = 0; actionBubble = ""; }

    private void cancelOrbit() { orbitAction = ""; orbitBubble = ""; orbitEnd = 0; }

    void update(String state, String turn, long now, boolean ambientEnabled) {
        boolean newTurn = !turn.equals(lastTurn);
        boolean urgent = ("waiting".equals(state) || "error".equals(state)) && !state.equals(lastState);
        if (urgent || (newTurn && !lastTurn.isEmpty())) {
            cancel();
            cancelOrbit();
        }
        lastTurn = turn;
        lastState = state;
        if (nextAmbient == 0) nextAmbient = now + 18000 + random.nextInt(14001);
        if (orbitNextAmbient == 0) orbitNextAmbient = now + 18000 + random.nextInt(14001);

        // Maintain parallel orbit action timing so switching to Cat/Clawd behaves consistently.
        if (now >= orbitEnd) {
            cancelOrbit();
            if ("completed".equals(state) && !turn.equals(celebrated)) {
                playOrbit("bounce", now);
            } else if (ambientEnabled && now >= orbitNextAmbient && ("idle".equals(state) || "working".equals(state) || "thinking".equals(state))) {
                String orbitPick = "idle".equals(state)
                    ? ORBIT_IDLE[random.nextInt(ORBIT_IDLE.length)]
                    : ("working".equals(state) ? "focus" : "pulse");
                playOrbit(orbitPick, now);
            }
        }

        if ("completed".equals(state) && !turn.equals(celebrated)) {
            celebrated = turn;
            cancel();
            start("completed", true, now);
            actionEnd = now + durations.getOrDefault("completed", 10000L);
            return;
        }
        if (now < actionEnd) return;
        cancel();
        if (ambientEnabled && now >= nextAmbient && ("idle".equals(state) || "working".equals(state) || "thinking".equals(state))) {
            String[] pool = "idle".equals(state) ? IDLE : "working".equals(state) ? new String[]{"code"} : new String[]{"ponder"};
            String name = pool[random.nextInt(pool.length)];
            if (durations.containsKey(name)) { play(name, now); return; }
            nextAmbient = now + 18000;
        }
        String desired = state;
        if ("completed".equals(state) || "syncing".equals(state)) desired = "idle";
        if ("offline".equals(state) || "paused".equals(state)) desired = "sleep";
        if (!durations.containsKey(desired)) desired = "idle";
        if (!pending.equals(desired)) { pending = desired; pendingSince = now; }
        // Brief tool/thought alternations should not keep resetting the animation.
        if (urgent || newTurn || now - pendingSince >= 700 || once) start(desired, false, now);
    }
}
