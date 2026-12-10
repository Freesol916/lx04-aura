"""music/bridge.py 单元测试：涵盖封面裁剪着色、反向动作白名单与反重放逻辑。"""

import base64
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parent))

import bridge  # noqa: E402
import qqmusic_provider  # noqa: E402


class MusicBridgeTests(unittest.TestCase):
    def test_app_name_mapping(self):
        self.assertEqual(bridge.map_app_display_name("cloudmusic.exe"), "网易云音乐")
        self.assertEqual(bridge.map_app_display_name("SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify"), "Spotify")
        self.assertEqual(bridge.map_app_display_name("customplayer.exe"), "customplayer")

    def test_process_cover_b64_resizes_and_extracts_accent(self):
        im = Image.new("RGB", (320, 200), (20, 160, 240))
        buf = io.BytesIO()
        im.save(buf, format="PNG")
        raw_b64 = base64.b64encode(buf.getvalue()).decode("ascii")

        jpeg_b64, sha, accent, secondary = bridge.process_cover_b64(raw_b64)
        self.assertTrue(len(jpeg_b64) > 100)
        self.assertEqual(len(sha), 16)
        self.assertRegex(accent, r"^#[0-9A-F]{6}$")
        self.assertRegex(secondary, r"^#[0-9A-F]{6}$")

        decoded = base64.urlsafe_b64decode(jpeg_b64.encode("ascii"))
        with Image.open(io.BytesIO(decoded)) as out_im:
            self.assertEqual(out_im.size, (160, 160))

    def test_extract_device_action_whitelist_blocks_injection(self):
        good = (
            'data="accepted:lx04-musicdeck-v1:10"\n'
            f'{bridge.ACTION_BEGIN}\n{{"action":"next","seq":5,"ts":1700000000000}}\n{bridge.ACTION_END}\n'
        )
        self.assertEqual(bridge.extract_device_action(good), ("next", 5, 1700000000000))

        bad_cmd = f'{bridge.ACTION_BEGIN}\n{{"action":"rm -rf /","seq":6}}\n{bridge.ACTION_END}\n'
        self.assertIsNone(bridge.extract_device_action(bad_cmd))

        bad_seq = f'{bridge.ACTION_BEGIN}\n{{"action":"toggle","seq":true}}\n{bridge.ACTION_END}\n'
        self.assertIsNone(bridge.extract_device_action(bad_seq))

    def test_action_gate_anti_replay_and_stale_baseline(self):
        with tempfile.TemporaryDirectory() as tmp:
            state_file = Path(tmp) / "action_state.json"
            gate = bridge.ActionGate(state_file)
            # 启动前设备遗留 30 秒前的旧按钮，只吸收基线不执行动作
            self.assertIsNone(gate.evaluate(("next", 10, 1000), now_ms=40000))
            self.assertEqual(gate.last_seq, 10)
            # 同一个文件被重复读到（seq + ts 都相同）不可重复触发
            self.assertIsNone(gate.evaluate(("next", 10, 1000), now_ms=41000))
            # 新点击 seq=11 放行
            self.assertEqual(gate.evaluate(("toggle", 11, 42000), now_ms=42000), "toggle")
            # 设备 App 清数据/重装后 seq 回到 1，只要时间戳更新过就必须放行，不能永久卡死
            self.assertEqual(gate.evaluate(("vol_up", 1, 44000), now_ms=44500), "vol_up")
            # 时间戳倒退的旧文件 → 忽略，防止旧指令重放
            self.assertIsNone(gate.evaluate(("next", 12, 43000), now_ms=45000))
            # 设备计数器落后于 PC 已执行过的 seq，只要 ts 是新的也必须执行（本次修复的核心回归点）
            self.assertEqual(gate.evaluate(("toggle", 2, 46000), now_ms=46000), "toggle")
            self.assertEqual(gate.last_seq, 2)

    def test_parse_broadcast_ack_need_cover(self):
        out = 'Broadcast completed: result=0, data="accepted:lx04-musicdeck-v1:7:need_cover"'
        self.assertEqual(bridge.parse_broadcast_ack(out, "lx04-musicdeck-v1", 7), (True, True))

    def test_qqmusic_window_and_api_parsers(self):
        self.assertIsNone(qqmusic_provider.parse_qqmusic_window_title("QQ音乐"))
        self.assertEqual(
            qqmusic_provider.parse_qqmusic_window_title("晴天 - 周杰伦 - QQ音乐"),
            ("晴天", "周杰伦"),
        )
        self.assertEqual(
            qqmusic_provider.parse_qqmusic_window_title("夜曲 - 周杰伦"),
            ("夜曲", "周杰伦"),
        )

        mock_musicu = {
            "req_1": {
                "data": {
                    "body": {
                        "song": {
                            "list": [
                                {
                                    "name": "晴天",
                                    "singer": [{"name": "周杰伦"}],
                                    "album": {"name": "叶惠美", "mid": "000MkMni19ClKG"},
                                    "interval": 269,
                                }
                            ]
                        }
                    }
                }
            }
        }
        parsed = qqmusic_provider.parse_musicu_search_response(mock_musicu)
        self.assertIsNotNone(parsed)
        self.assertEqual(parsed["album"], "叶惠美")
        self.assertEqual(parsed["duration_s"], 269.0)
        self.assertEqual(
            parsed["cover_url"],
            "https://y.gtimg.cn/music/photo_new/T002R300x300M000000MkMni19ClKG.jpg",
        )

        mock_single = {
            "code": 0,
            "data": [
                {
                    "name": "晴天",
                    "singer": [{"name": "周杰伦"}],
                    "album": {"name": "叶惠美", "mid": "000MkMni19ClKG"},
                    "interval": 269,
                }
            ],
        }
        single_parsed = qqmusic_provider.parse_single_song_response(mock_single)
        self.assertIsNotNone(single_parsed)
        self.assertEqual(single_parsed["album"], "叶惠美")
        self.assertEqual(single_parsed["cover_url"], parsed["cover_url"])

        class FakeApi:
            def search_track(self, title, artist=""):
                return parsed

            def download_cover_b64(self, cover_url):
                return "ZmFrZV9qcGVn"

        merged = bridge.enrich_track_with_qqmusic(
            {"status": "Idle", "title": "", "artist": "", "album": "", "app_id": ""},
            FakeApi(),
            prefer_app="qqmusic",
            win_info={"title": "晴天", "artist": "周杰伦", "app_id": "QQMusic.exe"},
            need_cover_fetch=True,
        )
        self.assertEqual(merged["status"], "Playing")
        self.assertEqual(merged["app_id"], "QQMusic.exe")
        self.assertEqual(merged["album"], "叶惠美")
        self.assertEqual(merged["duration_s"], 269.0)
        self.assertEqual(merged["cover_b64"], "ZmFrZV9qcGVn")


if __name__ == "__main__":
    unittest.main()
