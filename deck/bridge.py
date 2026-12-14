"""PC 端 StreamDeck 无线快捷宏控桥接（面向 LX04 快捷控台 `io.lx04.streamdeck`）。

功能：
1. 通过持久化 Dropbear SSH 会话轮询音箱私有 `action.json` 并下行回传最新执行确认。
2. 仅允许白名单动作枚举执行 PC 快捷操作，配合 `ActionGate` 防重放与防启动历史误触发。
"""

from __future__ import annotations

import argparse
import base64
import ctypes
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import time
from pathlib import Path
from typing import Any, Callable, Dict, Optional, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
try:
    from lx04_link_heal import maybe_heal_ssh
except ImportError:
    maybe_heal_ssh = None

try:  # 心跳：让控制中心能区分「进程在但卡死」与「正常」
    from lx04_hb import beat as _hb_beat
except Exception:  # 心跳只是增强信息，缺了不影响桥接本体
    def _hb_beat(*_a, **_k):
        return False

if os.name == "nt":
    import msvcrt

CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0
CREATE_NEW_CONSOLE = 0x00000010 if os.name == "nt" else 0
BASE64_RE = re.compile(r"^[A-Za-z0-9_=-]+$")
ACCEPTED_RE = re.compile(r'data="accepted:([^":\r\n]+):(\d+)"')
ACTION_BEGIN = "LX04-ACTION-BEGIN"
ACTION_END = "LX04-ACTION-END"

ALLOWED_ACTIONS = frozenset({
    "mute_toggle",
    "media_toggle",
    "vol_down",
    "vol_up",
    "screenshot",
    "show_desktop",
    "open_terminal",
    "lock_pc",
    "ping",
})

ACTION_LABELS = {
    "mute_toggle": "已切换静音",
    "media_toggle": "已切换播放/暂停",
    "vol_down": "音量已减小",
    "vol_up": "音量已增大",
    "screenshot": "已触发区域截屏",
    "show_desktop": "已切换显示桌面",
    "open_terminal": "已打开终端窗口",
    "lock_pc": "已锁定桌面",
    "ping": "控台连接正常",
}

VK_SHIFT = 0x10
VK_LWIN = 0x5B
VK_VOLUME_MUTE = 0xAD
VK_VOLUME_DOWN = 0xAE
VK_VOLUME_UP = 0xAF
VK_MEDIA_PLAY_PAUSE = 0xB3
VK_D = 0x44
VK_S = 0x53
INPUT_KEYBOARD = 1
KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002
EXTENDED_VKS = frozenset({VK_LWIN, VK_VOLUME_MUTE, VK_VOLUME_DOWN, VK_VOLUME_UP, VK_MEDIA_PLAY_PAUSE})


class CoreAudioController:
    """基于 Windows Core Audio COM (IAudioEndpointVolume) 的直控音量管理器。"""

    def __init__(self) -> None:
        self._available = False
        self._comtypes = None
        self._volume_iface = None
        if os.name != "nt":
            return
        try:
            import comtypes
            from ctypes import HRESULT, POINTER, byref, c_float, c_uint
            from ctypes.wintypes import BOOL, DWORD
            from comtypes import COMMETHOD, GUID, IUnknown

            class IAudioEndpointVolume(IUnknown):
                _iid_ = GUID("{5CDF2C82-841E-4546-9722-0CF74078229A}")
                _methods_ = [
                    COMMETHOD([], HRESULT, "RegisterControlChangeNotify", (["in"], ctypes.c_void_p, "pNotify")),
                    COMMETHOD([], HRESULT, "UnregisterControlChangeNotify", (["in"], ctypes.c_void_p, "pNotify")),
                    COMMETHOD([], HRESULT, "GetChannelCount", (["out"], POINTER(c_uint), "pnChannelCount")),
                    COMMETHOD([], HRESULT, "SetMasterVolumeLevel", (["in"], c_float, "fLevelDB"), (["in"], POINTER(GUID), "pguidEventContext")),
                    COMMETHOD([], HRESULT, "SetMasterVolumeLevelScalar", (["in"], c_float, "fLevel"), (["in"], POINTER(GUID), "pguidEventContext")),
                    COMMETHOD([], HRESULT, "GetMasterVolumeLevel", (["out"], POINTER(c_float), "pfLevelDB")),
                    COMMETHOD([], HRESULT, "GetMasterVolumeLevelScalar", (["out"], POINTER(c_float), "pfLevel")),
                    COMMETHOD([], HRESULT, "SetChannelVolumeLevel", (["in"], c_uint, "nChannel"), (["in"], c_float, "fLevelDB"), (["in"], POINTER(GUID), "pguidEventContext")),
                    COMMETHOD([], HRESULT, "SetChannelVolumeLevelScalar", (["in"], c_uint, "nChannel"), (["in"], c_float, "fLevel"), (["in"], POINTER(GUID), "pguidEventContext")),
                    COMMETHOD([], HRESULT, "GetChannelVolumeLevel", (["in"], c_uint, "nChannel"), (["out"], POINTER(c_float), "pfLevelDB")),
                    COMMETHOD([], HRESULT, "GetChannelVolumeLevelScalar", (["in"], c_uint, "nChannel"), (["out"], POINTER(c_float), "pfLevel")),
                    COMMETHOD([], HRESULT, "SetMute", (["in"], BOOL, "bMute"), (["in"], POINTER(GUID), "pguidEventContext")),
                    COMMETHOD([], HRESULT, "GetMute", (["out"], POINTER(BOOL), "pbMute")),
                ]

            class IMMDevice(IUnknown):
                _iid_ = GUID("{D666063F-1587-4E43-81F1-B948E807363F}")
                _methods_ = [
                    COMMETHOD([], HRESULT, "Activate", (["in"], POINTER(GUID), "iid"), (["in"], DWORD, "dwClsCtx"), (["in"], ctypes.c_void_p, "pActivationParams"), (["out"], POINTER(POINTER(IUnknown)), "ppInterface")),
                ]

            class IMMDeviceEnumerator(IUnknown):
                _iid_ = GUID("{A95664D2-9614-4F35-A746-DE8DB63617E6}")
                _methods_ = [
                    COMMETHOD([], HRESULT, "EnumAudioEndpoints", (["in"], ctypes.c_int, "dataFlow"), (["in"], DWORD, "dwStateMask"), (["out"], POINTER(ctypes.c_void_p), "ppDevices")),
                    COMMETHOD([], HRESULT, "GetDefaultAudioEndpoint", (["in"], ctypes.c_int, "dataFlow"), (["in"], ctypes.c_int, "role"), (["out"], POINTER(POINTER(IMMDevice)), "ppEndpoint")),
                ]

            self._comtypes = comtypes
            self._guid_cls = GUID
            self._enum_clsid = GUID("{BCDE0395-E52F-467C-8E3D-C4579291692E}")
            self._enum_iface = IMMDeviceEnumerator
            self._vol_iface = IAudioEndpointVolume
            self._byref = byref
            self._available = True
        except Exception:
            self._available = False

    def _get_endpoint(self):
        if not self._available or self._comtypes is None:
            return None
        self._comtypes.CoInitialize()
        enumerator = self._comtypes.CoCreateInstance(self._enum_clsid, interface=self._enum_iface)
        device = enumerator.GetDefaultAudioEndpoint(0, 1)
        unk = device.Activate(self._byref(self._vol_iface._iid_), 23, None)
        return unk.QueryInterface(self._vol_iface)

    def toggle_mute(self) -> Tuple[bool, str]:
        try:
            ep = self._get_endpoint()
            if ep is None:
                return (False, "")
            cur_mute = bool(ep.GetMute())
            new_mute = not cur_mute
            ep.SetMute(new_mute, self._byref(self._guid_cls()))
            return (True, "已静音" if new_mute else "已取消静音")
        except Exception:
            return (False, "")

    def step_volume(self, delta: float) -> Tuple[bool, str]:
        try:
            ep = self._get_endpoint()
            if ep is None:
                return (False, "")
            cur = float(ep.GetMasterVolumeLevelScalar())
            nxt = max(0.0, min(1.0, cur + delta))
            ctx = self._guid_cls()
            if delta > 0:
                ep.SetMute(False, self._byref(ctx))
            ep.SetMasterVolumeLevelScalar(nxt, self._byref(ctx))
            return (True, f"音量 {round(nxt * 100)}%")
        except Exception:
            return (False, "")


def detect_desktop_name() -> str:
    """只读探测当前进程所在 Windows 桌面名称（如 Default 或隔离桌面名）。"""
    if os.name != "nt":
        return "Default"
    try:
        u32 = ctypes.windll.user32
        k32 = ctypes.windll.kernel32
        hdesk = u32.GetThreadDesktop(k32.GetCurrentThreadId())
        buf = ctypes.create_unicode_buffer(256)
        needed = ctypes.c_uint32()
        if u32.GetUserObjectInformationW(hdesk, 2, buf, 512, ctypes.byref(needed)):
            return buf.value or "Default"
    except Exception:
        pass
    return "Default"


def write_json_atomic(path: Path, data: Dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp.replace(path)


class SingleInstanceLock:
    def __init__(self, lock_path: Path):
        self.lock_path = lock_path
        self._fp = None

    def acquire(self) -> bool:
        self.lock_path.parent.mkdir(parents=True, exist_ok=True)
        self._fp = open(self.lock_path, "a+", encoding="utf-8")
        try:
            if os.name == "nt":
                msvcrt.locking(self._fp.fileno(), msvcrt.LK_NBLCK, 1)
            self._fp.seek(0)
            self._fp.truncate()
            self._fp.write(f"{os.getpid()}\n")
            self._fp.flush()
            return True
        except OSError:
            self.release()
            return False

    def release(self) -> None:
        if self._fp is not None:
            try:
                if os.name == "nt":
                    self._fp.seek(0)
                    msvcrt.locking(self._fp.fileno(), msvcrt.LK_UNLCK, 1)
            except OSError:
                pass
            try:
                self._fp.close()
            except OSError:
                pass
            self._fp = None


def extract_device_action(output: str) -> Optional[Tuple[str, int, int]]:
    """安全解析 SSH 返回段内的 `action.json`，拒绝白名单以外的动作或畸形序号。"""
    if ACTION_BEGIN not in output or ACTION_END not in output:
        return None
    segment = output.split(ACTION_BEGIN, 1)[1].split(ACTION_END, 1)[0].strip()
    if not segment or len(segment) > 256:
        return None
    try:
        data = json.loads(segment)
    except ValueError:
        return None
    if not isinstance(data, dict):
        return None
    action = data.get("action")
    seq = data.get("seq")
    ts = data.get("ts", 0)
    if action not in ALLOWED_ACTIONS:
        return None
    if not isinstance(seq, int) or isinstance(seq, bool) or seq <= 0:
        return None
    if not isinstance(ts, int) or isinstance(ts, bool):
        ts = 0
    return (action, seq, ts)


class ActionGate:
    """防重放与冷启动历史动作吸收门控。"""

    def __init__(self, state_path: Path):
        self.state_path = state_path
        self.last_seq: int = self._load_last_seq()
        self.baseline_initialized: bool = False

    def _load_last_seq(self) -> int:
        if not self.state_path.exists():
            return 0
        try:
            data = json.loads(self.state_path.read_text(encoding="utf-8"))
            return max(0, int(data.get("last_seq", 0)))
        except (OSError, ValueError, TypeError):
            return 0

    def _save_last_seq(self) -> None:
        write_json_atomic(self.state_path, {"last_seq": self.last_seq, "updated_at": int(time.time())})

    def evaluate(self, parsed: Optional[Tuple[str, int, int]], now_ms: Optional[int] = None) -> Optional[Tuple[str, int]]:
        if parsed is None:
            self.baseline_initialized = True
            return None
        action, seq, ts_ms = parsed
        cur_ms = int(time.time() * 1000) if now_ms is None else now_ms

        if not self.baseline_initialized:
            self.baseline_initialized = True
            if ts_ms > 0 and cur_ms - ts_ms > 5000:
                if seq > self.last_seq:
                    self.last_seq = seq
                    self._save_last_seq()
                return None

        if seq <= self.last_seq:
            is_fresh_cold_tap = seq == 1 and ts_ms > 0 and abs(cur_ms - ts_ms) <= 3000
            if not is_fresh_cold_tap:
                return None

        self.last_seq = seq
        self._save_last_seq()
        return (action, seq)


class Win32MacroExecutor:
    """严格白名单 PC 快捷操作执行器（Core Audio / SMTC / SendInput，零 shell 拼接）。"""

    def __init__(
        self,
        key_tap_fn: Optional[Callable[[int, bool], None]] = None,
        lock_fn: Optional[Callable[[], bool]] = None,
        spawn_fn: Optional[Callable[[list], None]] = None,
        audio_fn: Optional[Callable[[str], Tuple[bool, str]]] = None,
        media_fn: Optional[Callable[[str], Tuple[bool, str]]] = None,
    ):
        self._custom_keys = key_tap_fn is not None
        self._key_event = key_tap_fn or self._win32_key_event
        self._lock_fn = lock_fn or self._win32_lock_workstation
        self._spawn_fn = spawn_fn or self._win32_spawn
        self._audio_controller: Optional[CoreAudioController] = None
        if audio_fn is not None:
            self._audio_fn = audio_fn
        elif not self._custom_keys and os.name == "nt":
            self._audio_controller = CoreAudioController()
            self._audio_fn = self._default_audio_action
        else:
            self._audio_fn = None

        if media_fn is not None:
            self._media_fn = media_fn
        elif not self._custom_keys and os.name == "nt":
            self._media_fn = self._default_media_action
        else:
            self._media_fn = None

    def _default_audio_action(self, action: str) -> Tuple[bool, str]:
        if self._audio_controller is None:
            return (False, "")
        if action == "mute_toggle":
            return self._audio_controller.toggle_mute()
        if action == "vol_down":
            return self._audio_controller.step_volume(-0.05)
        if action == "vol_up":
            return self._audio_controller.step_volume(0.05)
        return (False, "")

    @staticmethod
    def _default_media_action(action: str) -> Tuple[bool, str]:
        if action != "media_toggle":
            return (False, "")
        helper = Path(__file__).resolve().parent.parent / "music" / "smtc_helper.ps1"
        if not helper.exists():
            return (False, "")
        ps = shutil.which("powershell.exe") or "powershell.exe"
        try:
            res = subprocess.run(
                [ps, "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(helper), "-Action", "toggle"],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=4.0,
                creationflags=CREATE_NO_WINDOW,
            )
            if res.returncode == 0 and res.stdout.strip():
                data = json.loads(res.stdout.strip().splitlines()[-1])
                if data.get("action_executed") and data.get("action_reason") == "smtc_accepted":
                    return (True, "已切换播放/暂停")
        except Exception:
            pass
        return (False, "")

    @staticmethod
    def _win32_key_event(vk: int, is_up: bool) -> None:
        if os.name == "nt":
            class KEYBDINPUT(ctypes.Structure):
                _fields_ = [
                    ("wVk", ctypes.c_uint16),
                    ("wScan", ctypes.c_uint16),
                    ("dwFlags", ctypes.c_uint32),
                    ("time", ctypes.c_uint32),
                    ("dwExtraInfo", ctypes.c_size_t),
                ]

            class _INPUT_UNION(ctypes.Union):
                _fields_ = [("ki", KEYBDINPUT)]

            class INPUT(ctypes.Structure):
                _fields_ = [("type", ctypes.c_uint32), ("union", _INPUT_UNION)]

            scan = ctypes.windll.user32.MapVirtualKeyW(vk, 0) & 0xFFFF
            flags = 0
            if vk in EXTENDED_VKS:
                flags |= KEYEVENTF_EXTENDEDKEY
            if is_up:
                flags |= KEYEVENTF_KEYUP
            inp = INPUT(
                type=INPUT_KEYBOARD,
                union=_INPUT_UNION(ki=KEYBDINPUT(wVk=vk, wScan=scan, dwFlags=flags, time=0, dwExtraInfo=0)),
            )
            ctypes.windll.user32.SendInput(1, ctypes.byref(inp), ctypes.sizeof(INPUT))

    @staticmethod
    def _win32_lock_workstation() -> bool:
        if os.name == "nt":
            return bool(ctypes.windll.user32.LockWorkStation())
        return False

    @staticmethod
    def _win32_spawn(cmd: list) -> None:
        subprocess.Popen(cmd, creationflags=CREATE_NEW_CONSOLE)

    def tap_vk(self, vk: int, repeat: int = 1) -> None:
        for _ in range(repeat):
            self._key_event(vk, False)
            self._key_event(vk, True)

    def chord(self, *vks: int) -> None:
        for vk in vks:
            self._key_event(vk, False)
        time.sleep(0.02)
        for vk in reversed(vks):
            self._key_event(vk, True)

    def execute(self, action: str) -> Tuple[bool, str]:
        if action not in ALLOWED_ACTIONS:
            return (False, "动作不在白名单中")
        if action in ("mute_toggle", "vol_down", "vol_up") and self._audio_fn is not None:
            ok, msg = self._audio_fn(action)
            if ok:
                return (True, msg or ACTION_LABELS.get(action, "已执行"))
        if action == "media_toggle" and self._media_fn is not None:
            ok, msg = self._media_fn(action)
            if ok:
                return (True, msg or ACTION_LABELS.get(action, "已执行"))

        if action == "mute_toggle":
            self.tap_vk(VK_VOLUME_MUTE, 1)
        elif action == "media_toggle":
            self.tap_vk(VK_MEDIA_PLAY_PAUSE, 1)
        elif action == "vol_down":
            self.tap_vk(VK_VOLUME_DOWN, 2)
        elif action == "vol_up":
            self.tap_vk(VK_VOLUME_UP, 2)
        elif action == "screenshot":
            self.chord(VK_LWIN, VK_SHIFT, VK_S)
        elif action == "show_desktop":
            self.chord(VK_LWIN, VK_D)
        elif action == "open_terminal":
            wt = shutil.which("wt")
            if wt:
                self._spawn_fn([wt])
            else:
                ps = shutil.which("powershell.exe") or "powershell.exe"
                self._spawn_fn([ps, "-NoExit"])
        elif action == "lock_pc":
            self._lock_fn()
        elif action == "ping":
            pass
        return (True, ACTION_LABELS.get(action, "已执行"))


def parse_broadcast_ack(raw_text: str, stream: str, seq: int) -> bool:
    for m in ACCEPTED_RE.finditer(raw_text or ""):
        if m.group(1) == stream and int(m.group(2)) == seq:
            return True
    return False


class PersistentDeckSshLink:
    """持久化 Dropbear SSH 会话，下行推回执广播 + 上行读 action.json。"""

    def __init__(self, ssh_config: Path, ssh_host: str, receiver: str, action: str, action_file_device: str, stream: str):
        self.ssh_config = ssh_config
        self.ssh_host = ssh_host
        self.receiver = receiver
        self.action = action
        self.action_file_device = action_file_device
        self.stream = stream
        self._proc: Optional[subprocess.Popen] = None

    def _ensure_session(self) -> None:
        if self._proc is not None and self._proc.poll() is None:
            return
        self.close()
        cmd = [
            "ssh",
            "-F",
            str(self.ssh_config),
            "-o",
            "ConnectTimeout=5",
            "-o",
            "ServerAliveInterval=5",
            "-o",
            "ServerAliveCountMax=2",
            "-T",
            self.ssh_host,
            "sh",
        ]
        self._proc = subprocess.Popen(
            cmd,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
            creationflags=CREATE_NO_WINDOW,
        )

    def exchange(self, payload: Dict[str, Any]) -> Tuple[bool, Optional[Tuple[str, int, int]], str]:
        raw_json = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        b64 = base64.urlsafe_b64encode(raw_json.encode("utf-8")).decode("ascii")
        if not BASE64_RE.fullmatch(b64) or len(b64) >= 8192:
            return (False, None, "invalid_or_oversized_payload")

        script = (
            f"p='{b64}'; "
            'printf \'%s\' "$p" | grep -Eq \'^[A-Za-z0-9_=-]+$\' && [ ${#p} -lt 8192 ] && '
            f'am broadcast --include-stopped-packages -n {self.receiver} -a {self.action} --es payload_b64 "$p"; '
            f'printf \'\\n{ACTION_BEGIN}\\n\'; '
            f'cat "{self.action_file_device}" 2>/dev/null || true; '
            f'printf \'\\n{ACTION_END}\\nLX04-END\\n\'\n'
        )
        try:
            self._ensure_session()
            assert self._proc is not None and self._proc.stdin and self._proc.stdout
            self._proc.stdin.write(script)
            self._proc.stdin.flush()

            lines = []
            deadline = time.monotonic() + 6.0
            while time.monotonic() < deadline:
                line = self._proc.stdout.readline()
                if not line:
                    raise ConnectionError("SSH stdout EOF")
                if line.strip() == "LX04-END":
                    break
                lines.append(line)
            output = "".join(lines)
            accepted = parse_broadcast_ack(output, self.stream, int(payload["sequence"]))
            device_act = extract_device_action(output)
            return (accepted, device_act, "ok" if accepted else "no_ack")
        except (OSError, ConnectionError, ValueError) as exc:
            self.close()
            return (False, None, str(exc))

    def close(self) -> None:
        if self._proc is not None:
            try:
                if self._proc.stdin:
                    self._proc.stdin.close()
            except OSError:
                pass
            try:
                self._proc.terminate()
                self._proc.wait(timeout=1.5)
            except (OSError, subprocess.TimeoutExpired):
                try:
                    self._proc.kill()
                except OSError:
                    pass
            self._proc = None


def resolve_config(config_path: Path) -> Dict[str, Any]:
    raw = json.loads(config_path.read_text(encoding="utf-8"))
    base = config_path.parent
    ssh_raw = os.path.expandvars(raw.get("ssh_config_path", "../ssh/config"))
    ssh_path = Path(ssh_raw)
    if not ssh_path.is_absolute():
        ssh_path = (base / ssh_path).resolve()
    raw["ssh_config_resolved"] = str(ssh_path)
    return raw


def main(argv: Optional[list] = None) -> int:
    parser = argparse.ArgumentParser(description="LX04 StreamDeck 无线快捷宏控桥接")
    parser.add_argument(
        "--config",
        default=str(Path(__file__).resolve().parent / "config.json"),
        help="配置文件路径",
    )
    parser.add_argument("--dry-run", action="store_true", help="输出示例状态 JSON 并退出")
    args = parser.parse_args(argv)

    cfg_path = Path(args.config).resolve()
    cfg = resolve_config(cfg_path)
    runtime_dir = cfg_path.parent / "runtime"
    host_name = socket.gethostname()[:20] or "Windows-PC"

    if args.dry_run:
        snap = {
            "source": cfg.get("source", "lx04-streamdeck-bridge"),
            "stream": cfg.get("stream", "lx04-streamdeck-v1"),
            "sequence": 1,
            "sent_ms": int(time.time() * 1000),
            "host_name": host_name,
            "last_acked_seq": 0,
            "last_action_id": "",
            "last_result_label": "控台就绪",
        }
        write_json_atomic(runtime_dir / "current.json", snap)
        print(json.dumps(snap, ensure_ascii=False, indent=2))
        return 0

    lock = SingleInstanceLock(runtime_dir / "bridge.lock")
    if not lock.acquire():
        sys.stderr.write("deck bridge 已在运行中，拒绝重复启动。\n")
        return 1

    write_json_atomic(runtime_dir / "bridge.pid", {"pid": os.getpid(), "started_at": int(time.time())})
    link = PersistentDeckSshLink(
        ssh_config=Path(cfg["ssh_config_resolved"]),
        ssh_host=cfg.get("ssh_host", "lx04"),
        receiver=cfg.get("receiver_component", "io.lx04.streamdeck/.DeckReceiver"),
        action=cfg.get("action", "io.lx04.streamdeck.ACTION_UPDATE"),
        action_file_device=cfg.get(
            "action_file_device",
            "/sdcard/Android/data/io.lx04.streamdeck/files/action.json",
        ),
        stream=cfg.get("stream", "lx04-streamdeck-v1"),
    )
    gate = ActionGate(runtime_dir / "action_state.json")
    executor = Win32MacroExecutor()
    desktop_name = detect_desktop_name()
    desktop_isolated = desktop_name.lower() != "default"

    seq = 1
    interval = max(0.5, float(cfg.get("interval_sec", 1.0)))
    last_action_id = ""
    last_result_label = "控台在线就绪"
    fail_streak = 0

    try:
        while True:
            t0 = time.monotonic()
            _hb_beat("deck", seq=seq, link_ok=fail_streak == 0)
            payload = {
                "source": cfg.get("source", "lx04-streamdeck-bridge"),
                "stream": cfg.get("stream", "lx04-streamdeck-v1"),
                "sequence": seq,
                "sent_ms": int(time.time() * 1000),
                "host_name": host_name,
                "last_acked_seq": gate.last_seq,
                "last_action_id": last_action_id,
                "last_result_label": last_result_label,
            }
            accepted, device_act, reason = link.exchange(payload)
            if accepted:
                fail_streak = 0
            else:
                fail_streak += 1
                if fail_streak >= 3 and maybe_heal_ssh is not None:
                    if maybe_heal_ssh(Path(cfg["ssh_config_resolved"])):
                        link.close()
                        fail_streak = 0

            pending = gate.evaluate(device_act)
            if pending:
                act_name, act_seq = pending
                ok, label = executor.execute(act_name)
                if ok:
                    last_action_id = act_name
                    last_result_label = label

            write_json_atomic(runtime_dir / "current.json", payload)
            write_json_atomic(
                runtime_dir / "connection.json",
                {
                    "connected": accepted,
                    "sequence": seq,
                    "reason": reason,
                    "last_acked_seq": gate.last_seq,
                    "last_action_id": last_action_id,
                    "last_result_label": last_result_label,
                    "desktop_name": desktop_name,
                    "desktop_isolated": desktop_isolated,
                    "updated_at": int(time.time()),
                },
            )
            seq += 1
            elapsed = time.monotonic() - t0
            time.sleep(0.15 if pending else max(0.25, interval - elapsed))
    except KeyboardInterrupt:
        return 0
    finally:
        link.close()
        lock.release()


if __name__ == "__main__":
    raise SystemExit(main())
