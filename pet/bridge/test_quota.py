import json
import pathlib
import tempfile
import time
import unittest
from unittest.mock import patch

import quota
from bridge import Bridge


class QuotaParserTests(unittest.TestCase):
    def test_parse_app_server_rate_limits(self):
        payload = {
            "rateLimitsByLimitId": {
                "codex": {
                    "limitId": "codex",
                    "primary": {"usedPercent": 17, "windowDurationMins": 300, "resetsAt": 1795556400},
                    "secondary": {"usedPercent": 28, "windowDurationMins": 10080, "resetsAt": 1795619000},
                }
            }
        }
        parsed = quota.parse_app_server_rate_limits(payload, observed_at=1795540000)
        self.assertEqual(parsed["source"], "app-server")
        self.assertEqual(parsed["observed_at"], 1795540000)
        self.assertEqual(parsed["five_hour"], 83)
        self.assertEqual(parsed["weekly"], 72)
        self.assertEqual(parsed["five_hour_reset"], 1795556400)
        self.assertEqual(parsed["weekly_reset"], 1795619000)

    def test_discover_codex_sessions_quota_fallback(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            sess_dir = root / "sessions" / "2026" / "11" / "24"
            sess_dir.mkdir(parents=True)
            rollout = sess_dir / "rollout-1111.jsonl"
            record = {
                "type": "event_msg",
                "timestamp": "2026-11-24T12:00:00Z",
                "payload": {
                    "type": "token_count",
                    "rate_limits": {
                        "primary": {"used_percent": 35.0, "window_minutes": 300, "resets_at": 1795538000},
                        "secondary": {"used_percent": 40.0, "window_minutes": 10080, "resets_at": 1795900000},
                    },
                },
            }
            rollout.write_text(json.dumps(record) + "\n", encoding="utf-8")
            parsed = quota.discover_codex_sessions_quota(root)
            self.assertIsNotNone(parsed)
            self.assertEqual(parsed["source"], "sessions")
            self.assertEqual(parsed["five_hour"], 65)
            self.assertEqual(parsed["weekly"], 60)

    def test_parse_agy_usage_json_and_tsv(self):
        json_text = json.dumps({
            "status": "SUCCESS",
            "command": {
                "data": {
                    "groups": [
                        {
                            "buckets": [
                                {"id": "gemini-5h", "remaining_fraction": 0.48, "reset_in_seconds": 3600},
                                {"id": "gemini-weekly", "remaining_fraction": 0.69, "reset_in_seconds": 86400},
                            ]
                        },
                        {
                            "buckets": [
                                {"id": "3p-5h", "remaining_fraction": 0.22, "reset_in_seconds": 1800},
                                {"id": "3p-weekly", "remaining_fraction": 0.61, "disabled": False},
                            ]
                        },
                    ]
                }
            },
        })
        snap = quota.parse_agy_usage_output(json_text, observed_at=1795500000)
        proj = quota.project_antigravity(snap, source="agy-cli")
        self.assertEqual(proj["gemini"]["five_hour"], 48)
        self.assertEqual(proj["gemini"]["weekly"], 69)
        self.assertEqual(proj["gemini"]["five_hour_reset"], 1795503600)
        self.assertEqual(proj["claude_gpt"]["five_hour"], 22)
        self.assertEqual(proj["claude_gpt"]["weekly"], 61)

        tsv_text = "Gemini\t5-hour\t91%\t2026-11-24T15:00:00Z\nClaude/GPT\tWeekly\t55%\t\n"
        snap_tsv = quota.parse_agy_usage_output(tsv_text, observed_at=1795500000)
        proj_tsv = quota.project_antigravity(snap_tsv, source="agy-cli")
        self.assertEqual(proj_tsv["gemini"]["five_hour"], 91)
        self.assertEqual(proj_tsv["claude_gpt"]["weekly"], 55)

    def test_antigravity_cache_freshness_skips_cli(self):
        with tempfile.TemporaryDirectory() as directory:
            cache = pathlib.Path(directory) / "agy.json"
            now = int(time.time())
            cache.write_text(json.dumps({
                "schema": 1,
                "observed_at": now - 10,
                "buckets": {
                    "gemini-5h": {"remaining_percent": 77, "reset_at": now + 3000, "disabled": False},
                    "3p-5h": {"remaining_percent": 88, "reset_at": now + 3000, "disabled": False},
                },
            }), encoding="utf-8")
            cfg = {"quota": {"antigravity_cache": str(cache), "cache_max_age": 45}}
            with patch("quota.discover_antigravity_live_quota") as live_mock:
                result = quota.read_antigravity_quota(cfg, allow_live=True)
                live_mock.assert_not_called()
            self.assertEqual(result["source"], "cache")
            self.assertEqual(result["gemini"]["five_hour"], 77)
            self.assertEqual(result["claude_gpt"]["five_hour"], 88)


class QuotaCollectorAndBridgeTests(unittest.TestCase):
    def test_collector_preserves_newer_live_codex_over_older_session(self):
        collector = quota.QuotaCollector({"quota": {"enabled": True}}, load_local=False)
        collector._merge(
            {"observed_at": 2000, "source": "app-server", "five_hour": 98, "weekly": 70, "five_hour_reset": 3000, "weekly_reset": 4000},
            None,
        )
        collector._merge(
            {"observed_at": 1500, "source": "sessions", "five_hour": 40, "weekly": 30, "five_hour_reset": 2500, "weekly_reset": 3500},
            None,
        )
        latest = collector.latest()
        self.assertEqual(latest["codex"]["five_hour"], 98)
        self.assertEqual(latest["codex"]["source"], "app-server")

    def test_bridge_snapshot_includes_quota(self):
        with tempfile.TemporaryDirectory() as directory:
            folder = pathlib.Path(directory)
            cache = folder / "agy.json"
            now = int(time.time())
            cache.write_text(json.dumps({
                "schema": 1,
                "observed_at": now - 5,
                "buckets": {
                    "gemini-5h": {"remaining_percent": 92, "reset_at": now + 5000, "disabled": False},
                    "3p-5h": {"remaining_percent": 64, "reset_at": now + 5000, "disabled": False},
                },
            }), encoding="utf-8")
            config = {
                "transport": "ssh",
                "codex_home": str(folder),
                "ssh": {"executable": "ssh", "config": str(folder / "ssh"), "host": "lx04", "persistent": False},
                "quota": {"enabled": True, "antigravity_cache": str(cache)},
            }
            bridge = Bridge(config, folder / "runtime")
            try:
                snap = bridge.snapshot()
                self.assertIn("quota", snap)
                self.assertEqual(snap["quota"]["schema"], 1)
                self.assertEqual(snap["quota"]["antigravity"]["gemini"]["five_hour"], 92)
                self.assertEqual(snap["quota"]["antigravity"]["claude_gpt"]["five_hour"], 64)
            finally:
                bridge.close()


if __name__ == "__main__":
    unittest.main()
