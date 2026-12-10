"""Protocol boundaries and completion semantics; no live desktop actions."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import bridge


class NativeSpeechTests(unittest.TestCase):
    def line(self, content, stamp='123.500', pid=928):
        return f'{stamp}  {pid}  1234 I MICO.speech: [SpeechEventHandler] {content}'

    def test_real_firmware_final_event(self):
        self.assertEqual(bridge.parse_final(self.line('[SpeechManager]:MSG_ASR_FINAL_RESULT:大肥鱼电脑语音测试'), 928, 123),
                         ('test', '123.500'))

    def test_partials_tts_and_debug_callbacks_never_execute(self):
        for text in ('[TtsCard]: onAsrPartialResult=电脑打开计算器',
                     '[TtsCard]: onAsrResult=电脑打开计算器',
                     '[SpeechManager]:ttsRequest.content=电脑打开计算器'):
            self.assertIsNone(bridge.parse_final(self.line(text), 928, 123))

    def test_startup_history_wrong_pid_wrong_tag_rejected(self):
        line = self.line('[SpeechManager]:MSG_ASR_FINAL_RESULT:大肥鱼换一张壁纸')
        for value, pid, boundary in ((line, 928, 124), (line, 1031, 123),
                                      (line.replace('MICO.speech', 'other'), 928, 123)):
            self.assertIsNone(bridge.parse_final(value, pid, boundary))

    def test_exact_allowlist_rejects_negation_and_arbitrary_text(self):
        for phrase in ('不要大肥鱼打开计算器', '大肥鱼电脑打开计算器然后删除文件', '大肥鱼电脑打开终端',
                       '大肥鱼电脑语音测试; shutdown /s', '大肥鱼查询电脑任务状态以后关机'):
            self.assertIsNone(bridge.parse_final(self.line('[SpeechManager]:MSG_ASR_FINAL_RESULT:' + phrase), 928, 123))

    def test_punctuation_and_wake_word(self):
        self.assertEqual(bridge.match_command('小爱同学，请大肥鱼，电脑忙完了吗？'), 'status')

    def test_observed_native_transcription_variants(self):
        for phrase, action in (('电脑语音控制', 'test'), ('电脑打开计算机', 'calculator'), ('电脑测试', 'test')):
            self.assertEqual(bridge.parse_final(self.line('[SpeechManager]:MSG_ASR_FINAL_RESULT:大肥鱼' + phrase), 928, 123),
                             (action, '123.500'))

    def test_original_xiaoai_commands_are_left_alone(self):
        for phrase in ('打开计算器', '播放音乐', '电脑语音控制', '暂停壁纸', '小爱同学打开计算器'):
            self.assertIsNone(bridge.match_command(phrase))

    def test_new_prefix_and_same_sound_variant(self):
        self.assertEqual(bridge.match_command('大肥鱼'), 'test')
        self.assertEqual(bridge.match_command('大飞鱼，打开计算器'), 'calculator')
        self.assertEqual(bridge.match_command('大肥鱼，暂停音乐'), 'pause')
        self.assertEqual(bridge.match_command('大肥鱼，打开哔哩哔哩'), 'bilibili')
        self.assertEqual(bridge.match_command('大肥鱼，关闭哔哩哔哩'), 'bilibili_close')

    def test_quota_and_pet_switch_commands_and_prefix_boundary(self):
        self.assertEqual(bridge.match_command('大肥鱼，还有多少额度？'), 'quota')
        self.assertEqual(bridge.match_command('大肥鱼，打开额度页'), 'pet_quota')
        self.assertEqual(bridge.match_command('大肥鱼，打开陪伴时钟'), 'pet_clock')
        self.assertEqual(bridge.match_command('大肥鱼，切换女仆'), 'pet_maid')
        self.assertEqual(bridge.match_command('大肥鱼，切换猫咪'), 'pet_cat')
        self.assertEqual(bridge.match_command('大肥鱼，切换小蟹'), 'pet_clawd')
        for raw in ('查额度', '切换猫咪', '打开额度页', '打开陪伴时钟'):
            self.assertIsNone(bridge.match_command(raw))

    def test_unknown_action_never_reaches_speaker(self):
        with self.assertRaises(ValueError):
            bridge.execute('shell', None)


class CompletionTests(unittest.TestCase):
    def snapshot(self, phase, turn='a', sent=10000):
        return {'sent_ms': sent, 'sessions': [{'session_id': 'session', 'turn_id': turn, 'state': phase}]}

    def test_completed_at_startup_does_not_announce(self):
        self.assertEqual(bridge.CompletionTracker().update(self.snapshot('completed'), 10000), 0)

    def test_same_turn_announces_once(self):
        tracker = bridge.CompletionTracker()
        self.assertEqual(tracker.update(self.snapshot('working'), 10000), 0)
        self.assertEqual(tracker.update(self.snapshot('completed'), 10001), 1)
        self.assertEqual(tracker.update(self.snapshot('completed'), 10002), 0)

    def test_other_turn_and_aborted_turn_not_completion(self):
        tracker = bridge.CompletionTracker()
        tracker.update(self.snapshot('working'), 10000)
        self.assertEqual(tracker.update(self.snapshot('completed', 'b'), 10000), 0)
        tracker.update(self.snapshot('paused'), 10000)
        self.assertEqual(tracker.update(self.snapshot('completed'), 10000), 0)

    def test_stale_status_clears_active_transition(self):
        tracker = bridge.CompletionTracker()
        tracker.update(self.snapshot('working'), 10000)
        self.assertEqual(tracker.update(self.snapshot('completed'), 30000), 0)
        self.assertEqual(tracker.update(self.snapshot('completed', sent=30000), 30000), 0)

    def test_query_does_not_treat_stale_status_as_current(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'state.json'
            path.write_text(json.dumps({'sent_ms': 1000, 'active_count': 3}), encoding='utf-8')
            self.assertIn('断开', bridge.snapshot_status(path, now_ms=20000))
            self.assertIn('3个', bridge.snapshot_status(path, now_ms=1001))


class ActionTests(unittest.TestCase):
    def test_no_player_is_reported_instead_of_claiming_success(self):
        with patch.object(bridge, 'media_action', return_value={'ok': False, 'reason': 'no_media_session'}):
            self.assertIn('没有', bridge.execute('pause', None))

    def test_snapshot_quota_formatting_stale_and_reset(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'current.json'
            now_ms = 1795543000000
            now_s = now_ms // 1000
            path.write_text(json.dumps({
                'sent_ms': now_ms - 1000,
                'quota': {
                    'schema': 1,
                    'codex': {'observed_at': now_s - 60, 'five_hour': 100, 'weekly': 72, 'five_hour_reset': now_s + 3000, 'weekly_reset': now_s + 86400},
                    'antigravity': {
                        'observed_at': now_s - 60,
                        'gemini': {'five_hour': 67, 'five_hour_reset': now_s + 3600},
                        'claude_gpt': {'five_hour': 22, 'five_hour_reset': now_s - 5},
                    },
                },
            }), encoding='utf-8')
            reply = bridge.snapshot_quota(path, now_ms=now_ms)
            self.assertIn('Codex五小时剩余百分之百，一周剩余百分之72', reply)
            self.assertIn('Gemini剩余百分之67', reply)
            self.assertIn('Claude剩余百分之百', reply)
            self.assertIn('断开', bridge.snapshot_quota(path, now_ms=now_ms + 30000))

    def test_execute_pet_switch_calls_speaker_with_expected_extras(self):
        calls = []

        class FakeSpeaker:
            def start(self, component, **extras):
                calls.append((component, extras))

        fake = FakeSpeaker()
        self.assertIn('双额度', bridge.execute('pet_quota', fake))
        self.assertIn('猫咪', bridge.execute('pet_cat', fake))
        self.assertIn('小蟹', bridge.execute('pet_clawd', fake))
        self.assertEqual(calls, [
            (bridge.PET, {'page': 'quota'}),
            (bridge.PET, {'character': 'codex_cat', 'page': 'overview'}),
            (bridge.PET, {'character': 'clawd', 'page': 'overview'}),
        ])

    def test_execute_new_apps_routing_and_unique_phrases(self):
        seen_phrases = set()
        for phrases in bridge.COMMANDS.values():
            for phrase in phrases:
                self.assertNotIn(phrase, seen_phrases)
                seen_phrases.add(phrase)

        calls = []

        class FakeSpeaker:
            def start(self, component, **extras):
                calls.append((component, extras))

        fake = FakeSpeaker()
        self.assertIn('硬件监控', bridge.execute('monitor_open', fake))
        self.assertIn('大字', bridge.execute('monitor_bars', fake))
        self.assertIn('黑胶', bridge.execute('music_open', fake))
        self.assertIn('翻页时钟', bridge.execute('focus_open', fake))
        self.assertIn('番茄钟', bridge.execute('focus_pomodoro', fake))
        self.assertIn('控台', bridge.execute('deck_open', fake))
        self.assertIn('宏键盘', bridge.execute('deck_macros', fake))
        self.assertIn('天气', bridge.execute('board_open', fake))
        self.assertIn('白龙娘', bridge.execute('pet_gpt', fake))
        self.assertIn('Claude', bridge.execute('pet_claude', fake))
        self.assertIn('星猫娘', bridge.execute('pet_gemini', fake))
        self.assertIn('鲸鱼女仆', bridge.execute('pet_deepseek', fake))
        self.assertEqual(bridge.match_command('大肥鱼切换DeepSeek'), 'pet_deepseek')
        self.assertEqual(bridge.match_command('大肥鱼切换deepseek'), 'pet_deepseek')
        self.assertEqual(bridge.match_command('大肥鱼切换鲸鱼娘'), 'pet_deepseek')
        self.assertEqual(calls, [
            (bridge.MONITOR, {'page': 'dashboard'}),
            (bridge.MONITOR, {'page': 'bars'}),
            (bridge.MUSIC, {}),
            (bridge.FOCUS, {'mode': 'clock'}),
            (bridge.FOCUS, {'mode': 'pomodoro'}),
            (bridge.DECK, {'page': 'dock'}),
            (bridge.DECK, {'page': 'macros'}),
            (bridge.BOARD, {}),
            (bridge.PET, {'character': 'gpt_muse', 'page': 'overview'}),
            (bridge.PET, {'character': 'claude_muse', 'page': 'overview'}),
            (bridge.PET, {'character': 'gemini_muse', 'page': 'overview'}),
            (bridge.PET, {'character': 'deepseek_muse', 'page': 'overview'}),
        ])


if __name__ == '__main__':
    unittest.main()
