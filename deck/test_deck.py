"""deck/bridge.py 单元测试：涵盖动作白名单拦截、组合键序列、防重放与终端回退。"""

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import bridge  # noqa: E402


class DeckBridgeTests(unittest.TestCase):
    def test_extract_device_action_whitelist(self):
        good = f'{bridge.ACTION_BEGIN}\n{{"action":"screenshot","seq":4,"ts":1700000000000}}\n{bridge.ACTION_END}\n'
        self.assertEqual(bridge.extract_device_action(good), ("screenshot", 4, 1700000000000))

        bad = f'{bridge.ACTION_BEGIN}\n{{"action":"shutdown -s","seq":5}}\n{bridge.ACTION_END}\n'
        self.assertIsNone(bridge.extract_device_action(bad))

    def test_macro_executor_key_sequences_and_lock(self):
        events = []
        locked = []
        spawned = []

        exe = bridge.Win32MacroExecutor(
            key_tap_fn=lambda vk, up: events.append((vk, up)),
            lock_fn=lambda: locked.append(True) or True,
            spawn_fn=lambda cmd: spawned.append(cmd),
        )

        # 截图 Win + Shift + S，松开须严格逆序
        ok, _ = exe.execute("screenshot")
        self.assertTrue(ok)
        self.assertEqual(
            events,
            [
                (bridge.VK_LWIN, False),
                (bridge.VK_SHIFT, False),
                (bridge.VK_S, False),
                (bridge.VK_S, True),
                (bridge.VK_SHIFT, True),
                (bridge.VK_LWIN, True),
            ],
        )

        # 显示桌面 Win + D
        events.clear()
        exe.execute("show_desktop")
        self.assertEqual(
            events,
            [
                (bridge.VK_LWIN, False),
                (bridge.VK_D, False),
                (bridge.VK_D, True),
                (bridge.VK_LWIN, True),
            ],
        )

        # 锁屏与终端白名单
        exe.execute("lock_pc")
        self.assertEqual(locked, [True])
        exe.execute("open_terminal")
        self.assertEqual(len(spawned), 1)

        # 非白名单被拦截
        ok_bad, _ = exe.execute("calc.exe")
        self.assertFalse(ok_bad)

    def test_core_audio_priority_and_fallback(self):
        events = []
        calls = []

        def fake_audio(act: str):
            calls.append(act)
            if act == "vol_up":
                return (True, "音量 55%")
            if act == "mute_toggle":
                return (True, "已静音")
            return (False, "")

        exe = bridge.Win32MacroExecutor(
            key_tap_fn=lambda vk, up: events.append((vk, up)),
            audio_fn=fake_audio,
        )

        ok_up, msg_up = exe.execute("vol_up")
        self.assertTrue(ok_up)
        self.assertEqual(msg_up, "音量 55%")
        self.assertEqual(events, [])

        ok_mute, msg_mute = exe.execute("mute_toggle")
        self.assertTrue(ok_mute)
        self.assertEqual(msg_mute, "已静音")
        self.assertEqual(events, [])

        ok_down, _ = exe.execute("vol_down")
        self.assertTrue(ok_down)
        self.assertEqual(calls, ["vol_up", "mute_toggle", "vol_down"])
        self.assertEqual(len(events), 4)  # 2 次按键按下/抬起回退

    def test_action_gate_anti_replay(self):
        with tempfile.TemporaryDirectory() as tmp:
            gate = bridge.ActionGate(Path(tmp) / "state.json")
            self.assertIsNone(gate.evaluate(("vol_up", 7, 1000), now_ms=50000))
            self.assertEqual(gate.last_seq, 7)
            self.assertIsNone(gate.evaluate(("vol_up", 7, 51000), now_ms=51000))
            self.assertEqual(gate.evaluate(("vol_down", 8, 52000), now_ms=52000), ("vol_down", 8))


if __name__ == "__main__":
    unittest.main()
