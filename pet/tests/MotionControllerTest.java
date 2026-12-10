package io.lx04.codexpet;
import java.util.HashMap;
import java.util.Random;

public final class MotionControllerTest {
    static MotionController motion() {
        HashMap<String, Long> durations = new HashMap<>();
        for (String key : MotionController.ACTIONS.keySet()) durations.put(key, 10000L);
        for (String key : new String[]{"idle","thinking","working","waiting","completed","error","sleep"}) durations.put(key,10000L);
        return new MotionController(durations, new Random(4));
    }
    static void check(boolean value, String description) { if (!value) throw new AssertionError(description); }
    public static void main(String[] args) {
        MotionController m=motion(); m.update("working","turn1",1000,false);
        m.play("snack",2000); m.update("thinking","turn1",6000,false);
        check(m.clip.equals("snack"),"Manual action should finish despite ordinary tool/thought transitions");
        m.update("waiting","turn1",6500,false);
        check(m.clip.equals("waiting"),"An explicit request for user attention should interrupt an action");
        m=motion(); m.update("completed","turn1",1000,false); long first=m.started;
        m.update("completed","turn1",4000,false);
        check(m.clip.equals("completed") && m.started==first,"One completion must not restart its celebration");
        m.update("completed","turn1",12000,false);
        check(m.clip.equals("idle"),"A celebration must return to idle");
        m=motion(); m.update("idle","turn1",1000,true); m.update("idle","turn1",40000,true);
        check(!m.clip.equals("idle") && !m.clip.equals("completed"),"Ambient motion should vary without faking task completion");
        m.update("working","turn2",41000,true);
        check(m.clip.equals("working"),"A new task should interrupt an old ambient motion");
        m=motion(); m.update("idle","turn1",1000,false); m.update("idle","turn1",80000,false);
        check(m.clip.equals("idle"),"The ambient motion setting must be respected");
        m.tap(81000,false); String firstTap=m.clip; m.tap(92000,false);
        check(!m.clip.equals(firstTap),"Successive taps should produce different reactions");
        m.tap(92200,true); check(m.clip.equals("touch_tickled"),"Double tap should trigger tickles");
        check(m.availableActions().length==16,"All sixteen original-character interactions must be selectable");
        System.out.println("MotionController: 10 behavior checks passed.");
    }
}
