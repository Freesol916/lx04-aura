"""board/bridge.py 单元测试：WMO 天气解析、待办白名单回写、注入拦截与防重放。"""

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import bridge  # noqa: E402


class BoardBridgeTests(unittest.TestCase):
    def test_wmo_mapping_and_forecast_parse(self):
        self.assertEqual(bridge.wmo_to_info(0), ("晴朗", "sun"))
        self.assertEqual(bridge.wmo_to_info(63), ("小到中雨", "rain"))
        self.assertEqual(bridge.wmo_to_info(95), ("雷阵雨", "storm"))

        raw = {
            "current": {
                "temperature_2m": 15.6,
                "apparent_temperature": 14.1,
                "relative_humidity_2m": 48,
                "wind_speed_10m": 12.4,
                "weather_code": 2,
            },
            "daily": {
                "time": ["2026-11-25", "2026-11-26", "2026-11-27"],
                "weather_code": [2, 0, 61],
                "temperature_2m_max": [18.4, 19.2, 14.0],
                "temperature_2m_min": [7.2, 8.1, 5.4],
            },
        }
        parsed = bridge.parse_open_meteo_forecast(raw, "北京", updated_hhmm="08:30")
        self.assertEqual(parsed["city"], "北京")
        self.assertEqual(parsed["icon"], "partly_cloudy")
        self.assertEqual(parsed["humidity"], 48)
        self.assertEqual(len(parsed["forecast"]), 3)
        self.assertEqual(parsed["forecast"][0]["label"], "今天")
        self.assertEqual(parsed["forecast"][1]["label"], "明天")
        self.assertEqual(parsed["forecast"][2]["icon"], "rain")

    def test_todo_store_whitelist_toggle_and_rejection(self):
        with tempfile.TemporaryDirectory() as tmp:
            todo_path = Path(tmp) / "todos.json"
            todo_path.write_text(
                json.dumps([{"id": "t1", "text": "写代码", "done": False, "tag": "工作"}]),
                encoding="utf-8",
            )
            store = bridge.TodoStore(todo_path)
            self.assertFalse(store.get_items()[0]["done"])

            self.assertTrue(store.apply_toggle("t1", True))
            self.assertTrue(store.get_items()[0]["done"])

            # 未知 id 或非法格式必须被拒绝
            self.assertFalse(store.apply_toggle("t999", False))
            self.assertFalse(store.apply_toggle("../etc/passwd", True))

    def test_extract_device_action_and_gate(self):
        good = f'{bridge.ACTION_BEGIN}\n{{"action":"toggle_todo","todo_id":"t1","done":true,"seq":3,"ts":1700000000000}}\n{bridge.ACTION_END}\n'
        self.assertEqual(bridge.extract_device_action(good), ("t1", True, 3, 1700000000000))

        bad_id = f'{bridge.ACTION_BEGIN}\n{{"action":"toggle_todo","todo_id":"bad/id","done":true,"seq":4}}\n{bridge.ACTION_END}\n'
        self.assertIsNone(bridge.extract_device_action(bad_id))

        with tempfile.TemporaryDirectory() as tmp:
            gate = bridge.ActionGate(Path(tmp) / "state.json")
            self.assertIsNone(gate.evaluate(("t1", True, 5, 1000), now_ms=50000))
            self.assertIsNone(gate.evaluate(("t1", True, 5, 51000), now_ms=51000))
            self.assertEqual(gate.evaluate(("t2", False, 6, 52000), now_ms=52000), ("t2", False))


if __name__ == "__main__":
    unittest.main()
