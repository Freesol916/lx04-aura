"""LX04 native final-ASR -> fixed desktop actions, over the pinned SSH link."""
from __future__ import annotations

import argparse
import base64
import ctypes
import json
import logging
from logging.handlers import RotatingFileHandler
import os
from pathlib import Path
import queue
import re
import shlex
import subprocess
import threading
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
RUNTIME = HERE / 'runtime'
NO_WINDOW = getattr(subprocess, 'CREATE_NO_WINDOW', 0)

try:  # 心跳：让控制中心能区分「进程在但卡死」与「正常」
    if str(ROOT) not in sys.path:
        sys.path.insert(0, str(ROOT))
    from lx04_hb import beat as _hb_beat
except Exception:  # 心跳只是增强信息，缺了不影响桥接本体
    def _hb_beat(*_a, **_k):
        return False
PET = 'io.lx04.codexpet/.MainActivity'
WALLPAPER = 'io.lx04.wallpaper/.MainActivity'
MONITOR = 'io.lx04.pcmonitor/.MainActivity'
MUSIC = 'io.lx04.musicdeck/.MainActivity'
FOCUS = 'io.lx04.focusclock/.MainActivity'
DECK = 'io.lx04.streamdeck/.MainActivity'
BOARD = 'io.lx04.deskboard/.MainActivity'
SCHEMA = 'com.xiaomi.micolauncher/.common.schema.SchemaActivity'
PLAYER_DIR = '/sdcard/Android/data/io.lx04.wallpaper/files/'
COMMANDS = {
    'test': ('测试', '电脑语音测试', '测试电脑语音', '电脑连接测试', '电脑语音控制', '电脑测试', '语音测试', '你在吗'),
    # Observed on this LX04: the spoken calculator test was transcribed as 计算机.
    'calculator': ('电脑打开计算器', '打开电脑计算器', '打开计算器', '电脑打开计算机'),
    'bilibili': ('打开哔哩哔哩', '打开电脑上的哔哩哔哩', '打开B站', '打开b站'),
    'bilibili_close': ('关闭哔哩哔哩', '关闭电脑上的哔哩哔哩', '关闭B站', '关闭b站'),
    'pause': ('暂停音乐', '暂停电脑音乐', '电脑暂停音乐', '暂停电脑播放', '电脑暂停播放'),
    'play': ('继续音乐', '播放音乐', '继续电脑音乐', '播放电脑音乐', '电脑播放音乐', '电脑继续播放'),
    'next': ('下一首', '电脑下一首', '电脑音乐下一首', '电脑切歌'),
    'previous': ('上一首', '电脑上一首', '电脑音乐上一首'),
    'volume_up': ('声音大一点', '音量大一点', '电脑音量大一点', '调高电脑音量', '电脑声音大一点'),
    'volume_down': ('声音小一点', '音量小一点', '电脑音量小一点', '调低电脑音量', '电脑声音小一点'),
    'status': ('忙完了吗', '任务状态', '电脑忙完了吗', '电脑任务状态', '查询电脑任务状态', '搭子忙完了吗', '电脑在干什么'),
    'wallpaper_next': ('换壁纸', '换一张壁纸', '换张壁纸', '音箱换壁纸', '下一张壁纸'),
    'wallpaper_previous': ('上一张壁纸',),
    'wallpaper_pause': ('暂停壁纸',),
    'wallpaper_resume': ('继续壁纸', '播放壁纸'),
    'wallpaper_open': ('打开壁纸', '显示壁纸'),
    'pet_open': ('打开宠物', '显示宠物', '打开搭子', '显示搭子'),
    'quota': ('查额度', '剩余额度', '还有多少额度', '查询额度', '看看额度', '额度还剩多少', '查一下额度'),
    'pet_quota': ('打开额度', '显示额度', '打开额度页', '显示额度页', '看额度'),
    'pet_clock': ('打开时钟', '显示时钟', '打开陪伴时钟', '显示陪伴时钟'),
    'pet_maid': ('切换女仆', '换成女仆', '切回女仆', '显示女仆'),
    'pet_cat': ('切换猫咪', '换成猫咪', '切换太空猫', '显示猫咪'),
    'pet_clawd': ('切换小蟹', '换成小蟹', '切换小螃蟹', '换成小螃蟹'),
    'pet_gpt': ('切换GPT娘', '换成GPT娘', '切换GPT', '显示GPT娘', '切换白龙娘', '换成白龙娘'),
    'pet_claude': ('切换Claude娘', '换成Claude娘', '切换Claude', '显示Claude娘'),
    'pet_gemini': ('切换Gemini娘', '换成Gemini娘', '切换Gemini', '显示Gemini娘', '切换星猫娘', '换成星猫娘'),
    'pet_deepseek': (
        '切换DeepSeek', '换成DeepSeek', '显示DeepSeek',
        '切换deepseek', '换成deepseek', '显示deepseek',
        '切换深度求索', '切换鲸鱼娘', '换成鲸鱼娘',
    ),
    'notify_on': ('打开任务播报', '开启任务播报'),
    'notify_off': ('关闭任务播报',),
    'monitor_open': ('打开硬件监控', '打开监控', '电脑性能', '显示硬件监控', '查看硬件监控'),
    'monitor_bars': ('打开监控大字', '大字监控', '显示监控大字'),
    'music_open': ('打开音乐副屏', '打开黑胶', '黑胶音乐', '显示音乐副屏', '打开唱片'),
    'focus_open': ('打开翻页时钟', '翻页时钟', '打开时钟屏'),
    'focus_pomodoro': ('打开番茄钟', '开始番茄钟', '专注时钟', '番茄专注'),
    'deck_open': ('打开控台', '打开快捷键', '打开中控', '打开全家桶'),
    'deck_macros': ('打开宏键盘', '电脑快捷键', '快捷宏'),
    'board_open': ('打开天气', '今日天气', '打开待办', '打开日程', '天气日程'),
}


def normalize(text):
    text = re.sub(r'[\s，。！？、,.!?：:；;]', '', text.strip())
    if text.startswith('小爱同学'):
        text = text[4:]
    if text.startswith('请'):
        text = text[1:]
    return text


PHRASES = {normalize(phrase): action for action, phrases in COMMANDS.items() for phrase in phrases}
TRIGGERS = ('大肥鱼', '大飞鱼')  # The second spelling is a same-sound ASR variant, not another wake word.
EPOCH = re.compile(r'^\s*(\d+\.\d+)\s+(\d+)\s+\d+\s+[VDIWEF]\s+MICO\.speech\s*:\s*(.*)$')
FINAL = re.compile(r'\[SpeechManager\]:MSG_ASR_FINAL_RESULT:([^\r\n]{1,160})$')


def match_command(text):
    text = normalize(text)
    for trigger in TRIGGERS:
        if text.startswith(trigger):
            body = text[len(trigger):]
            if body.startswith('请'):
                body = body[1:]
            return PHRASES.get(body) if body else 'test'
    return None


def final_text(line, native_pid, boundary):
    """Only this firmware's final event; never partials, TTS or stale history."""
    match = EPOCH.match(line)
    if not match or int(match[2]) != native_pid or float(match[1]) <= boundary:
        return None
    result = FINAL.search(match[3])
    if not result:
        return None
    return result[1], match[1]


def parse_final(line, native_pid, boundary):
    entry = final_text(line, native_pid, boundary)
    if not entry:
        return None
    action = match_command(entry[0])
    stamp = entry[1]
    return (action, stamp) if action else None


def atomic_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix('.tmp')
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding='utf-8')
    temporary.replace(path)


def snapshot_status(path=ROOT / 'pet/bridge/runtime/current.json', now_ms=None):
    now_ms = now_ms if now_ms is not None else int(time.time() * 1000)
    try:
        state = json.loads(path.read_text(encoding='utf-8-sig'))
        age = now_ms - int(state.get('sent_ms', 0))
        if not 0 <= age <= 15000:
            return '电脑状态同步已断开，请在电脑上启动宠物连接。'
        count = max(0, int(state.get('active_count', 0)))
        if count:
            return f'电脑目前有{count}个任务正在处理。'
        if state.get('state') == 'completed':
            return '电脑本轮任务已经完成，可以回到电脑查看结果。'
        if state.get('state') == 'error':
            return '电脑任务出现了异常，请回到电脑查看。'
        return '电脑现在没有正在处理的任务。'
    except (OSError, ValueError, TypeError):
        return '还没有取得电脑任务状态，请先启动宠物连接。'


def _effective_quota_pct(bucket, key, observed_at, now_sec):
    if not isinstance(bucket, dict):
        return None
    pct = bucket.get(key)
    if type(pct) is not int or not 0 <= pct <= 100:
        return None
    reset_at = bucket.get(f'{key}_reset')
    if type(reset_at) is int and reset_at > 0 and (not observed_at or reset_at > observed_at) and now_sec >= reset_at:
        return 100
    return pct


def _pct_phrase(value):
    return '百分之百' if value == 100 else f'百分之{value}'


def snapshot_quota(path=ROOT / 'pet/bridge/runtime/current.json', now_ms=None):
    now_ms = now_ms if now_ms is not None else int(time.time() * 1000)
    try:
        state = json.loads(path.read_text(encoding='utf-8-sig'))
        age = now_ms - int(state.get('sent_ms', 0))
        if not 0 <= age <= 15000:
            return '电脑状态同步已断开，请在电脑上启动宠物连接。'
        quota = state.get('quota') if isinstance(state.get('quota'), dict) else {}
        now_sec = now_ms // 1000
        parts = []

        codex = quota.get('codex') if isinstance(quota.get('codex'), dict) else {}
        codex_obs = codex.get('observed_at') if type(codex.get('observed_at')) is int else 0
        c5 = _effective_quota_pct(codex, 'five_hour', codex_obs, now_sec)
        c7 = _effective_quota_pct(codex, 'weekly', codex_obs, now_sec)
        if c5 is not None and c7 is not None:
            parts.append(f'Codex五小时剩余{_pct_phrase(c5)}，一周剩余{_pct_phrase(c7)}')
        elif c5 is not None:
            parts.append(f'Codex五小时剩余{_pct_phrase(c5)}')
        elif c7 is not None:
            parts.append(f'Codex一周剩余{_pct_phrase(c7)}')

        agy = quota.get('antigravity') if isinstance(quota.get('antigravity'), dict) else {}
        agy_obs = agy.get('observed_at') if type(agy.get('observed_at')) is int else 0
        g5 = _effective_quota_pct(agy.get('gemini'), 'five_hour', agy_obs, now_sec)
        p5 = _effective_quota_pct(agy.get('claude_gpt'), 'five_hour', agy_obs, now_sec)
        if g5 is not None and p5 is not None:
            parts.append(f'Antigravity的Gemini剩余{_pct_phrase(g5)}，Claude剩余{_pct_phrase(p5)}')
        elif g5 is not None:
            parts.append(f'Antigravity的Gemini剩余{_pct_phrase(g5)}')
        elif p5 is not None:
            parts.append(f'Antigravity的Claude剩余{_pct_phrase(p5)}')

        if not parts:
            return '暂未获取到最新的额度数据。'
        return '；'.join(parts) + '。'
    except (OSError, ValueError, TypeError):
        return '还没有取得电脑任务状态，请先启动宠物连接。'


class CompletionTracker:
    """Announce only observed active -> completed transitions of the SAME turn."""
    def __init__(self):
        self.active = set()
        self.announced = set()

    def update(self, state, now_ms):
        if not 0 <= now_ms - int(state.get('sent_ms', 0)) <= 15000:
            self.active.clear()
            return 0
        completed = 0
        for item in state.get('sessions', [state]):
            key = (str(item.get('session_id', '')), str(item.get('turn_id', '')))
            if not all(key):
                continue
            phase = item.get('state')
            if phase in {'thinking', 'working', 'organizing', 'waiting'}:
                self.active.add(key)
            elif phase == 'completed':
                if key in self.active and key not in self.announced:
                    completed += 1
                    self.announced.add(key)
                self.active.discard(key)
            elif phase in {'paused', 'error', 'idle', 'offline'}:
                self.active.discard(key)
        # A day's transitions are tiny; bound memory even across prolonged use.
        if len(self.announced) > 2048:
            self.announced.clear()
        return completed


class Speaker:
    def __init__(self):
        self.prefix = ['ssh', '-F', str(ROOT / 'ssh/config'), '-T', '-o', 'BatchMode=yes',
                       '-o', 'ConnectTimeout=4', '-o', 'ServerAliveInterval=3',
                       '-o', 'ServerAliveCountMax=2', '-o', 'LogLevel=ERROR', 'lx04']

    def shell(self, command, timeout=12):
        result = subprocess.run(self.prefix + [command], capture_output=True, timeout=timeout,
                                creationflags=NO_WINDOW)
        output = result.stdout.decode('utf-8', errors='replace')
        if result.returncode or 'Error:' in output or 'Exception' in output:
            raise RuntimeError('speaker_command_failed')
        return output

    def start(self, component, **extras):
        if component not in {PET, WALLPAPER, MONITOR, MUSIC, FOCUS, DECK, BOARD}:
            raise ValueError('Unsupported application')
        args = ['am', 'start', '-W', '-n', component]
        for key, value in extras.items():
            args += ['--es', key, str(value)]
        self.shell(shlex.join(args))

    def gate_heartbeat(self, native_pid):
        args = ['am', 'start-foreground-service', '-n', 'io.lx04.voicegate/.GateService',
                '--es', 'command', 'heartbeat', '--ei', 'native_pid', str(int(native_pid))]
        self.shell(shlex.join(args))

    def say(self, text, asr_stamp=None):
        encoded = base64.urlsafe_b64encode(text[:180].encode('utf-8')).decode('ascii')
        args = ['am', 'start-foreground-service', '-n', 'io.lx04.voicegate/.GateService',
                '--es', 'command', 'say', '--es', 'reply_b64', encoded]
        if asr_stamp is not None:
            args += ['--el', 'asr_ms', str(round(float(asr_stamp) * 1000))]
        self.shell(shlex.join(args))

    def direct_say(self, text):
        """Diagnostic path only; normal commands use the local selective gate."""
        # A separate transient task returns to the existing pet/wallpaper task.
        payload = json.dumps({'tts_text': text[:180], 'show_ui': False}, ensure_ascii=False)
        args = ['am', 'start', '-W', '-f', '0x58800000', '-n', SCHEMA,
                '-a', 'com.xiaomi.micolauncher.UBUS', '--es', 'path', 'mibrain',
                '--es', 'method', 'ai_tts_request', '--es', 'payload', payload]
        self.shell(shlex.join(args))

    def wallpaper(self, command=None):
        extras = {'command': command} if command else {}
        self.start(WALLPAPER, **extras)

    def listen(self, events, stop):
        retry = 1
        while not stop.is_set():
            # Pin the model and the native process, and mark the exact live boundary.
            command = r'''[ "$(getprop ro.product.model)" = LX04 ] || exit 65
native_pid=$(pidof com.xiaomi.micolauncher); native_pid=${native_pid%% *}
[ -n "$native_pid" ] || exit 66
printf 'LX04-VOICE-READY %s %s\n' "$native_pid" "$(date +%s.%N)"
exec timeout 90 logcat --pid="$native_pid" -v epoch -T 1 -s MICO.speech:I'''
            process = None
            try:
                process = subprocess.Popen(self.prefix + [command], stdout=subprocess.PIPE,
                    stderr=subprocess.DEVNULL, creationflags=NO_WINDOW)
                self.listener = process
                native_pid, boundary = None, None
                for raw in iter(lambda: process.stdout.readline(8193), b''):
                    if stop.is_set():
                        break
                    if len(raw) > 8192:
                        raise RuntimeError('oversized_line')
                    line = raw.decode('utf-8', errors='replace').rstrip('\r\n')
                    if line.startswith('LX04-VOICE-READY '):
                        _, native_pid, boundary = line.split()
                        native_pid, boundary = int(native_pid), float(boundary)
                        events.put(('connected', native_pid, boundary))
                        retry = 1
                    elif native_pid is not None:
                        result = parse_final(line, native_pid, boundary)
                        if result:
                            # Never retain other speech, account data or the raw log.
                            events.put(('action', *result))
                        else:
                            entry = final_text(line, native_pid, boundary)
                            if entry and normalize(entry[0]).startswith(TRIGGERS):
                                events.put(('unsupported', None, entry[1]))
                if process.poll() is None:
                    process.terminate()
                process.wait(timeout=5)
            except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired):
                if process is not None and process.poll() is None:
                    process.kill()
            finally:
                events.put(('disconnected', None, None))
            if not stop.is_set():
                stop.wait(retry)
                retry = min(15, retry * 2)


def media_action(action):
    powershell = Path(os.environ.get('WINDIR', 'C:/Windows')) / 'System32/WindowsPowerShell/v1.0/powershell.exe'
    result = subprocess.run([str(powershell), '-NoProfile', '-NonInteractive', '-File',
        str(HERE / 'windows_media.ps1'), '-Action', action], capture_output=True,
        timeout=18, creationflags=NO_WINDOW)
    try:
        return json.loads(result.stdout.decode('utf-8-sig').strip())
    except (ValueError, UnicodeError):
        return {'ok': False, 'reason': 'media_api_error'}


def volume_step(action):
    if action not in {'volume_up', 'volume_down'}:
        raise ValueError('Unsupported volume action')
    key = 0xAF if action == 'volume_up' else 0xAE
    user32 = ctypes.WinDLL('user32', use_last_error=True)
    user32.keybd_event.argtypes = [ctypes.c_ubyte, ctypes.c_ubyte, ctypes.c_uint32, ctypes.c_size_t]
    user32.keybd_event(key, 0, 0, 0)
    user32.keybd_event(key, 0, 2, 0)


def execute(action, speaker):
    if action not in COMMANDS:
        raise ValueError('Unknown fixed action')
    if action == 'test':
        return '大肥鱼在，电脑控制已连接。'
    if action == 'calculator':
        subprocess.Popen([str(Path(os.environ.get('WINDIR', 'C:/Windows')) / 'System32/calc.exe')],
                         creationflags=NO_WINDOW)
        return '已在电脑上打开计算器。'
    if action == 'bilibili':
        # Exact registered Start-menu AppID verified on this PC; no speech-derived path.
        subprocess.Popen([str(Path(os.environ.get('WINDIR', 'C:/Windows')) / 'explorer.exe'),
                          r'shell:AppsFolder\BiliBiliPC'], creationflags=NO_WINDOW)
        return '已在电脑上打开哔哩哔哩。'
    if action == 'bilibili_close':
        powershell = Path(os.environ.get('WINDIR', 'C:/Windows')) / 'System32/WindowsPowerShell/v1.0/powershell.exe'
        target = Path(os.environ.get('ProgramFiles', 'C:/Program Files')) / 'bilibili/哔哩哔哩.exe'
        result = subprocess.run([str(powershell), '-NoProfile', '-NonInteractive', '-File',
            str(HERE / 'close_window.ps1'), '-TargetPath', str(target)], capture_output=True,
            timeout=8, creationflags=NO_WINDOW)
        response = json.loads(result.stdout.decode('utf-8-sig').strip())
        return '已请求关闭哔哩哔哩窗口。' if response.get('ok') else '没有找到打开的哔哩哔哩窗口。'
    if action in {'pause', 'play', 'next', 'previous'}:
        result = media_action(action)
        if not result.get('ok'):
            if result.get('reason') == 'no_media_session':
                return '电脑上还没有可控制的播放器，请先播放一首音乐。'
            return '电脑当前的播放器没有接受这个操作。'
        return {'pause': '电脑音乐已暂停。', 'play': '电脑音乐已继续播放。',
                'next': '电脑音乐已切换到下一首。', 'previous': '电脑音乐已切换到上一首。'}[action]
    if action in {'volume_up', 'volume_down'}:
        volume_step(action)
        return '电脑音量已调高一格。' if action == 'volume_up' else '电脑音量已调低一格。'
    if action == 'status':
        return snapshot_status()
    if action == 'quota':
        return snapshot_quota()
    if action == 'pet_open':
        speaker.start(PET)
        return '已打开搭子。'
    if action == 'pet_quota':
        speaker.start(PET, page='quota')
        return '已切换到双额度页面。'
    if action == 'pet_clock':
        speaker.start(PET, page='clock')
        return '已打开陪伴时钟。'
    if action == 'pet_maid':
        speaker.start(PET, character='maid', page='overview')
        return '已切换为蓝发女仆。'
    if action == 'pet_cat':
        speaker.start(PET, character='codex_cat', page='overview')
        return '已切换为Codex猫咪。'
    if action == 'pet_clawd':
        speaker.start(PET, character='clawd', page='overview')
        return '已切换为Clawd小蟹。'
    if action == 'pet_gpt':
        speaker.start(PET, character='gpt_muse', page='overview')
        return '已切换为GPT白龙娘。'
    if action == 'pet_claude':
        speaker.start(PET, character='claude_muse', page='overview')
        return '已切换为Claude橘白礼服娘。'
    if action == 'pet_gemini':
        speaker.start(PET, character='gemini_muse', page='overview')
        return '已切换为Gemini星猫娘。'
    if action == 'pet_deepseek':
        speaker.start(PET, character='deepseek_muse', page='overview')
        return '已切换为DeepSeek鲸鱼女仆。'
    if action == 'monitor_open':
        speaker.start(MONITOR, page='dashboard')
        return '已打开电脑硬件监控屏。'
    if action == 'monitor_bars':
        speaker.start(MONITOR, page='bars')
        return '已切换到硬件监控大字视图。'
    if action == 'music_open':
        speaker.start(MUSIC)
        return '已打开黑胶音乐副屏。'
    if action == 'focus_open':
        speaker.start(FOCUS, mode='clock')
        return '已打开离线翻页时钟。'
    if action == 'focus_pomodoro':
        speaker.start(FOCUS, mode='pomodoro')
        return '已打开番茄钟专注屏。'
    if action == 'deck_open':
        speaker.start(DECK, page='dock')
        return '已打开音箱全家桶快捷控台。'
    if action == 'deck_macros':
        speaker.start(DECK, page='macros')
        return '已切换到PC无线宏键盘。'
    if action == 'board_open':
        speaker.start(BOARD)
        return '已打开天气与待办立牌。'
    if action.startswith('wallpaper_'):
        command = {'wallpaper_next': 'next', 'wallpaper_previous': 'previous',
                   'wallpaper_pause': 'pause', 'wallpaper_resume': 'resume',
                   'wallpaper_open': None}[action]
        speaker.wallpaper(command)
        return {'wallpaper_next': '已切换下一张壁纸。', 'wallpaper_previous': '已切换上一张壁纸。',
                'wallpaper_pause': '壁纸已暂停。', 'wallpaper_resume': '壁纸已继续播放。',
                'wallpaper_open': '已打开壁纸。'}[action]
    return '任务完成播报已开启。' if action == 'notify_on' else '任务完成播报已关闭。'


def acquire_lock():
    RUNTIME.mkdir(parents=True, exist_ok=True)
    handle = (RUNTIME / 'bridge.lock').open('a+b')
    handle.seek(0)
    handle.write(b'0')
    handle.flush()
    handle.seek(0)
    if os.name == 'nt':
        import msvcrt
        msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
    else:
        import fcntl
        fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
    return handle


def run():
    lock = acquire_lock()
    logger = logging.getLogger('lx04-voice')
    logger.setLevel(logging.INFO)
    handler = RotatingFileHandler(RUNTIME / 'bridge.log', maxBytes=512000, backupCount=1, encoding='utf-8')
    handler.setFormatter(logging.Formatter('%(asctime)s %(message)s'))
    logger.addHandler(handler)
    speaker = Speaker()
    events, stop = queue.Queue(), threading.Event()
    threading.Thread(target=speaker.listen, args=(events, stop), daemon=True).start()
    tracker = CompletionTracker()
    config_path = HERE / 'config.json'
    config = json.loads(config_path.read_text(encoding='utf-8-sig')) if config_path.exists() else {}
    notifications = bool(config.get('completion_notifications', True))
    (RUNTIME / 'bridge.pid').write_text(str(os.getpid()), encoding='ascii')
    state = {'app': 'lx04-voice', 'version': 4, 'trigger': '大肥鱼', 'pid': os.getpid(), 'connected': False,
             'completion_notifications': notifications, 'command_count': 0}
    seen = {}
    last_gate_heartbeat = 0
    logger.info('started')
    try:
        while not (RUNTIME / 'stop.request').exists():
            try:
                event, value, stamp = events.get(timeout=.5)
            except queue.Empty:
                event, value, stamp = None, None, None
            now_ms = int(time.time() * 1000)
            if event == 'connected':
                state.update(connected=True, native_pid=value, connected_ms=now_ms)
            elif event == 'disconnected':
                state['connected'] = False
            elif event == 'unsupported':
                try:
                    speaker.say('这个操作还没接入，请换个口令。', asr_stamp=stamp)
                    state.update(last_action='unsupported', last_action_ms=now_ms, last_result='unsupported')
                    logger.info('unsupported_prefixed_command')
                except (OSError, RuntimeError, subprocess.TimeoutExpired):
                    pass
            elif event == 'action':
                key = (value, stamp)
                if key not in seen:
                    seen[key] = time.monotonic()
                    seen = {k: v for k, v in seen.items() if time.monotonic() - v < 120}
                    try:
                        reply = execute(value, speaker)
                        if value in {'notify_on', 'notify_off'}:
                            notifications = value == 'notify_on'
                            atomic_json(config_path, {'completion_notifications': notifications})
                            state['completion_notifications'] = notifications
                        speaker.say(reply, asr_stamp=stamp)
                        state.update(last_action=value, last_action_ms=now_ms, last_result='ok',
                                     command_count=state['command_count'] + 1)
                        logger.info('action=%s result=ok', value)
                    except (OSError, RuntimeError, subprocess.TimeoutExpired, ValueError) as exc:
                        state.update(last_action=value, last_action_ms=now_ms, last_result='failed')
                        logger.info('action=%s result=failed error_type=%s', value, type(exc).__name__)
            if state['connected'] and now_ms - last_gate_heartbeat >= 8000:
                try:
                    speaker.gate_heartbeat(state['native_pid'])
                    state['audio_gate_ready'] = True
                    last_gate_heartbeat = now_ms
                except (OSError, RuntimeError, subprocess.TimeoutExpired):
                    state['audio_gate_ready'] = False
            try:
                current = json.loads((ROOT / 'pet/bridge/runtime/current.json').read_text(encoding='utf-8-sig'))
                completed = tracker.update(current, now_ms)
                if completed and notifications and state['connected']:
                    speaker.say('电脑有一个任务已经完成，可以查看结果了。' if completed == 1
                                else f'电脑有{completed}个任务已经完成，可以查看结果了。')
                    logger.info('completion_count=%d', completed)
            except (OSError, ValueError, TypeError, RuntimeError, subprocess.TimeoutExpired):
                pass
            state['updated_ms'] = int(time.time() * 1000)
            atomic_json(RUNTIME / 'connection.json', state)
            _hb_beat('voice', connected=state['connected'], commands=state['command_count'])
    except KeyboardInterrupt:
        pass
    finally:
        stop.set()
        process = getattr(speaker, 'listener', None)
        if process is not None and process.poll() is None:
            process.terminate()
        try:
            speaker.shell('am stopservice -n io.lx04.voicegate/.GateService', timeout=8)
        except (OSError, RuntimeError, subprocess.TimeoutExpired):
            pass
        state.update(connected=False, updated_ms=int(time.time() * 1000))
        atomic_json(RUNTIME / 'connection.json', state)
        (RUNTIME / 'stop.request').unlink(missing_ok=True)
        lock.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--list', action='store_true', help='Print supported phrases without executing them')
    parser.add_argument('--action', choices=tuple(COMMANDS), help='Test one fixed action directly (not a voice test)')
    args = parser.parse_args()
    if args.list:
        print(json.dumps({action: ['大肥鱼，' + phrase for phrase in phrases]
                          for action, phrases in COMMANDS.items()}, ensure_ascii=False, indent=2))
    elif args.action:
        speaker = Speaker()
        reply = execute(args.action, speaker)
        speaker.say(reply)
        print(reply)
    else:
        run()


if __name__ == '__main__':
    main()
