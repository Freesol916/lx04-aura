import io.lx04.deskboard.BoardState;
import java.util.Arrays;
import java.util.Collections;

public final class BoardStateTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }

    public static void main(String[] args) {
        BoardState state = new BoardState();

        BoardState.WeatherData weather = new BoardState.WeatherData(
                "北京", 12.5f, 10.2f, 42, 8.0f, "晴朗", "sun", "08:00",
                Collections.singletonList(new BoardState.DayForecast("今天", "sun", "晴", 15, 2))
        );
        BoardState.TodoItem t1 = new BoardState.TodoItem("t1", "写单测", false, "项目");
        BoardState.TodoItem t2 = new BoardState.TodoItem("t2", "看论文", true, "学习");

        BoardState.Snapshot s1 = new BoardState.Snapshot(
                BoardState.EXPECTED_SOURCE, BoardState.EXPECTED_STREAM,
                1L, 1000L, 10000L, weather, Arrays.asList(t1, t2)
        );
        assertTrue(state.accept(s1, true), "s1 accepted");
        assertTrue(!state.accept(s1, true), "s1 replay rejected");

        // 本地点击乐观勾选 t1 -> true，并在 4s 保护期内不被 PC 旧包 (done=false) 回滚
        BoardState.TodoItem toggled = state.toggleTodoLocal("t1", 10500L);
        assertTrue(toggled != null && toggled.done, "local toggle flipped t1 to true");

        BoardState.Snapshot stalePcFrame = new BoardState.Snapshot(
                BoardState.EXPECTED_SOURCE, BoardState.EXPECTED_STREAM,
                2L, 1500L, 11200L, weather, Arrays.asList(t1, t2)
        );
        assertTrue(state.accept(stalePcFrame, true), "s2 accepted");
        assertTrue(state.getLatest().todos.get(0).done, "optimistic hold preserved t1=true against stale PC push");

        // 超过 4s 后若 PC 依然发来明确的新状态则恢复跟随 PC
        BoardState.Snapshot laterPcFrame = new BoardState.Snapshot(
                BoardState.EXPECTED_SOURCE, BoardState.EXPECTED_STREAM,
                3L, 8000L, 16000L, weather, Arrays.asList(t1, t2)
        );
        assertTrue(state.accept(laterPcFrame, true), "s3 accepted");
        assertTrue(!state.getLatest().todos.get(0).done, "hold expired cleanly after 4s");

        // JSON 白名单校验
        String json = BoardState.buildToggleActionJson("t1", true, 5L, 99999L);
        assertTrue(json.equals("{\"action\":\"toggle_todo\",\"todo_id\":\"t1\",\"done\":true,\"seq\":5,\"ts\":99999}"), "toggle json ok");

        boolean rejected = false;
        try {
            BoardState.buildToggleActionJson("bad/id", true, 6L, 999L);
        } catch (IllegalArgumentException e) {
            rejected = true;
        }
        assertTrue(rejected, "invalid todo_id rejected");

        System.out.println("BoardStateTest PASSED");
    }
}
