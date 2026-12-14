"""PC 端 WinRT SMTC 音乐同步与安全反向触控桥接（面向 LX04 原生黑胶副屏）。

功能：
1. 调用 smtc_helper.ps1 读取 Windows 当前正在播放/暂停的媒体标题、歌手、专辑、进度与封面。
2. 仅当封面发生变化或音箱侧明确反馈 `:need_cover` 时，才使用 Pillow 裁剪为 160x160 JPEG 随包推送，
   并提取主色调作为音箱背景霓虹光晕色。
3. 在同一持久化 Dropbear SSH 会话中轮询设备私有 action.json，严格通过递增 seq + 白名单枚举
   (`prev|toggle|next|vol_down|vol_up`) 执行反向媒体按键控制。
"""

from __future__ import annotations

import argparse
import base64
import colorsys
import hashlib
import io
import json
import os
import queue
import re
import subprocess
import sys
import threading
import time
from pathlib import Path
from typing import Any, Callable, Dict, Optional, Tuple

from PIL import Image, ImageOps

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

from qqmusic_provider import (
    QQMusicApiClient,
    adjust_system_volume,
    query_qqmusic_window,
    send_qqmusic_appcommand,
)

if os.name == "nt":
    import msvcrt

CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0
BASE64_RE = re.compile(r"^[A-Za-z0-9_=-]+$")
ACCEPTED_RE = re.compile(r'data="accepted:([^":\r\n]+):(\d+)(:need_cover)?"')
ACTION_BEGIN = "LX04-ACTION-BEGIN"
ACTION_END = "LX04-ACTION-END"
ALLOWED_ACTIONS = frozenset({"prev", "toggle", "next", "vol_down", "vol_up"})
DEFAULT_ACCENT_HEX = "#F59E0B"
DEFAULT_SECONDARY_HEX = "#7C6CF0"

APP_NAME_HINTS = {
    "cloudmusic": "网易云音乐",
    "qqmusic": "QQ 音乐",
    "spotify": "Spotify",
    "kugou": "酷狗音乐",
    "kuwo": "酷我音乐",
    "applemusic": "Apple Music",
    "itunes": "iTunes",
    "msedge": "Microsoft Edge",
    "chrome": "Google Chrome",
    "firefox": "Firefox",
    "foobar2000": "foobar2000",
    "potplayer": "PotPlayer",
    "lx-music": "落雪音乐",
    "yesplaymusic": "YesPlayMusic",
}


def map_app_display_name(app_id: str) -> str:
    """将 Windows AUMID / exe 名映射为友好的中文或短品牌名。"""
    low = (app_id or "").strip().lower()
    if not low:
        return "桌面媒体"
    for key, label in APP_NAME_HINTS.items():
        if key in low:
            return label
    base = low.split("!")[-1]
    if base.endswith(".exe"):
        base = base[:-4]
    return base[:16] if base else "桌面媒体"


def _hsv_band(h: float, s: float, v: float) -> Tuple[int, int, int]:
    """把任意色相压进统一的饱和度/明度档位，保证不同封面的流光整体明暗一致。"""
    s = max(0.45, min(0.75, s))
    v = 0.68
    r, g, b = colorsys.hsv_to_rgb(h % 1.0, s, v)
    return (int(r * 255), int(g * 255), int(b * 255))


def _hex(rgb: Tuple[int, int, int]) -> str:
    return f"#{rgb[0]:02X}{rgb[1]:02X}{rgb[2]:02X}"


def extract_palette(img: Image.Image) -> Tuple[str, str]:
    """用中位切分（ColorThief / MMCQ 同族算法）取封面调色板，返回 (主色, 副色)。

    主色：面积 × 饱和度 × 明度适配度综合最高的色簇；
    副色：与主色色相差 >= 30°，再按「色相距离 + 面积」加权选出的第二色簇，
          没有合格候选时按主色 +42° 同类色补齐。
    两个色都会压进统一明度档（V=0.62），因此封面再亮也不会把背景冲白。
    """
    thumb = img.convert("RGB").resize((64, 64), Image.Resampling.BILINEAR)
    try:
        method = Image.Quantize.MEDIANCUT
    except AttributeError:  # 兼容老版本 Pillow
        method = 0
    q = thumb.quantize(colors=8, method=method, dither=Image.Dither.NONE)
    palette = q.getpalette() or []
    counts = q.getcolors() or []
    total = sum(c for c, _ in counts) or 1
    if not counts or len(palette) < 3:
        return DEFAULT_ACCENT_HEX, DEFAULT_SECONDARY_HEX

    cands = []
    for cnt, idx in counts:
        base = idx * 3
        if base + 2 >= len(palette):
            continue
        r, g, b = palette[base], palette[base + 1], palette[base + 2]
        h, s, v = colorsys.rgb_to_hsv(r / 255.0, g / 255.0, b / 255.0)
        share = cnt / total
        if v < 0.10 or v > 0.97:
            score = 0.0
        else:
            score = (s ** 1.15) * (0.55 + 0.45 * v) * (0.35 + 0.65 * (share ** 0.5))
        cands.append({"score": score, "share": share, "h": h, "s": s, "v": v})
    cands.sort(key=lambda c: c["score"], reverse=True)

    primary = cands[0]
    if primary["score"] < 0.10:
        # 封面整体偏灰/偏淡时不回退固定色，改取面积最大的色簇保底，
        # 保证背景流光始终来自封面本身，只是饱和度会被拉到统一档位。
        dom = max(cands, key=lambda c: c["share"])
        if dom["v"] < 0.10 or dom["v"] > 0.97:
            return DEFAULT_ACCENT_HEX, DEFAULT_SECONDARY_HEX
        primary = dict(dom)
        if primary["s"] < 0.05:
            # 真正无彩色（黑白灰）封面：给一个低饱和冷调，避免流光变成死灰
            primary["h"] = 210.0 / 360.0
            primary["s"] = 0.30
        else:
            # 米白、驼色这类低饱和暖调保留原色相，只把饱和度提一档
            primary["s"] = max(0.32, primary["s"])

    ph = primary["h"]
    best = None
    for c in cands[1:]:
        if c["s"] < 0.12:
            continue
        dh = abs(c["h"] - ph) * 360.0
        dh = min(dh, 360.0 - dh)
        if dh < 30.0:
            continue
        weighted = c["score"] * (1.0 + min(dh, 180.0) / 180.0 * 0.8)
        if best is None or weighted > best[0]:
            best = (weighted, c)

    pri_rgb = _hsv_band(ph, primary["s"], primary["v"])
    if best is not None:
        sec_h = best[1]["h"]
        sec_rgb = _hsv_band(sec_h, best[1]["s"], best[1]["v"])
    else:
        sec_rgb = _hsv_band(ph + 42.0 / 360.0, primary["s"], primary["v"])
    return _hex(pri_rgb), _hex(sec_rgb)


def process_cover_b64(raw_cover_b64: str) -> Tuple[str, str, str, str]:
    """裁切缩放封面为 160x160，返回 (jpeg_b64, sha256_short, 主色, 副色)。"""
    if not raw_cover_b64:
        return ("", "", DEFAULT_ACCENT_HEX, DEFAULT_SECONDARY_HEX)
    try:
        raw_bytes = base64.b64decode(raw_cover_b64)
        with Image.open(io.BytesIO(raw_bytes)) as src:
            rgb = src.convert("RGB")
            fitted = ImageOps.fit(rgb, (160, 160), method=Image.Resampling.LANCZOS)
            accent, secondary = extract_palette(fitted)
            out = io.BytesIO()
            fitted.save(out, format="JPEG", quality=78, optimize=True)
            jpeg_bytes = out.getvalue()
            sha = hashlib.sha256(jpeg_bytes).hexdigest()[:16]
            b64 = base64.urlsafe_b64encode(jpeg_bytes).decode("ascii")
            return (b64, sha, accent, secondary)
    except Exception:
        return ("", "", DEFAULT_ACCENT_HEX, DEFAULT_SECONDARY_HEX)


def extract_device_action(output: str) -> Optional[Tuple[str, int, int]]:
    """从 SSH 返回流中安全提取并白名单校验设备写入的反向操作指令。"""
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
    """反控动作门控：防重放、防冷启动误触发，同时容忍设备侧重装后 seq 归零。

    历史坑：早先只认「seq 必须严格递增」的水位，一旦 PC 侧水位被抬高（桥接重启、
    手动补过 seq、或设备 App 清数据导致计数回到 1），设备之后写的每一条 action.json
    都会被静默丢弃 —— 表现就是「按了没反应」，尤其暂停状态下最容易被察觉。

    现在的判定依据是「同一条指令只执行一次」：
    1. (seq, ts) 完全相同 → 视为同一个文件被重复读到，忽略；
    2. ts 不新于上次执行的 ts → 视为旧文件或乱序，忽略；
    3. 其余一律放行，seq 只用于记录，不再作为硬门槛。
    """

    def __init__(self, state_path: Path):
        self.state_path = state_path
        self.last_seq: int = 0
        self.last_ts: int = 0
        self._load_state()
        self.baseline_initialized: bool = False

    def _load_state(self) -> None:
        if not self.state_path.exists():
            return
        try:
            data = json.loads(self.state_path.read_text(encoding="utf-8"))
            self.last_seq = max(0, int(data.get("last_seq", 0)))
            self.last_ts = max(0, int(data.get("last_ts", 0)))
        except (OSError, ValueError, TypeError):
            self.last_seq, self.last_ts = 0, 0

    def _save_state(self) -> None:
        write_json_atomic(
            self.state_path,
            {"last_seq": self.last_seq, "last_ts": self.last_ts, "updated_at": int(time.time())},
        )

    def _remember(self, seq: int, ts_ms: int) -> None:
        self.last_seq = seq
        self.last_ts = max(self.last_ts, ts_ms)
        self._save_state()

    def evaluate(self, parsed: Optional[Tuple[str, int, int]], now_ms: Optional[int] = None) -> Optional[str]:
        """判断读取到的 action.json 是否应当触发 PC 控制。"""
        if parsed is None:
            self.baseline_initialized = True
            return None
        action, seq, ts_ms = parsed
        cur_ms = int(time.time() * 1000) if now_ms is None else now_ms

        # 同一条指令被重复读到（同一个文件、seq 与时间戳都一样）→ 只执行一次
        if ts_ms > 0 and seq == self.last_seq and ts_ms == self.last_ts:
            return None

        # 桥接刚启动时，若设备遗留超过 5 秒的旧操作，只同步基线不盲目触发按键
        if not self.baseline_initialized:
            self.baseline_initialized = True
            if ts_ms > 0 and cur_ms - ts_ms > 5000:
                self._remember(seq, ts_ms)
                return None

        # 时间戳不新于上次执行 → 旧文件或乱序，忽略（仍允许设备侧 seq 归零后重来）
        if ts_ms > 0 and self.last_ts > 0 and ts_ms <= self.last_ts:
            return None

        self._remember(seq, ts_ms)
        return action


class PositionSmoother:
    """把播放进度磨平：设备端是「快照 + 本地计时」外推，快照一抖歌词就来回蹭。

    规则：
    - 播放中按本地单调时钟外推，PC 采样只做缓慢纠偏（25%），进度绝不倒退；
    - 采样与预测差超过 2 秒 → 视为用户拖动/切歌，直接采用采样值；
    - 非播放状态（暂停/停止）直接用采样值，保证暂停时进度精准。
    """

    def __init__(self, correction: float = 0.25, snap_threshold: float = 2.0):
        self.correction = correction
        self.snap_threshold = snap_threshold
        self._pos: Optional[float] = None
        self._wall: float = 0.0
        self._playing = False

    def smooth(self, raw_pos: float, status: str, duration: float) -> float:
        now = time.monotonic()
        playing = status == "Playing"
        if not playing:
            self._pos, self._wall, self._playing = raw_pos, now, False
            return raw_pos

        if self._pos is None or not self._playing:
            self._pos, self._wall, self._playing = raw_pos, now, True
            return raw_pos

        predicted = self._pos + (now - self._wall)
        delta = raw_pos - predicted
        if abs(delta) > self.snap_threshold:
            out = raw_pos                      # 真跳变（seek/切歌）跟手
        else:
            out = predicted + delta * self.correction
            out = max(out, self._pos)          # 播放中一律不许回退
        if duration > 0:
            out = min(out, duration)
        self._pos, self._wall = out, now
        return out


def parse_broadcast_ack(raw_text: str, stream: str, seq: int) -> Tuple[bool, bool]:
    """返回 (是否确认接收, 音箱是否请求重发封面)。"""
    for m in ACCEPTED_RE.finditer(raw_text or ""):
        if m.group(1) == stream and int(m.group(2)) == seq:
            need_cover = m.group(3) == ":need_cover"
            return (True, need_cover)
    return (False, False)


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


class SmtcClient:
    """调用同目录 smtc_helper.ps1 读写 Windows SMTC 媒体会话并触发安全按键。

    常驻模式：helper 以 `-Serve` 启动一次，之后走 stdin/stdout 一问一答。
    单次启动 PowerShell 需要 ~2.1s，常驻后单次查询降到 1~3ms，这是副屏
    「切歌后歌词/封面迟迟不刷新」的根因。
    """

    JSON_PREFIX = "LX04-JSON "
    READY = "LX04-READY"

    def __init__(self, helper_path: Path, runner: Optional[Callable[..., Any]] = None, prefer_app: str = "qqmusic"):
        self.helper_path = helper_path
        self._runner = runner
        self.prefer_app = prefer_app
        self._proc: Optional[subprocess.Popen] = None
        self._lines: Optional["queue.Queue[Optional[str]]"] = None
        self._lock = threading.Lock()

    # ---------- 常驻进程管理 ----------
    def _alive(self) -> bool:
        return self._proc is not None and self._proc.poll() is None

    def _start(self) -> None:
        self.close()
        cmd = [
            "powershell",
            "-NoProfile",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(self.helper_path),
            "-Serve",
            "-PreferApp",
            self.prefer_app,
        ]
        proc = subprocess.Popen(
            cmd,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
            creationflags=CREATE_NO_WINDOW,
        )
        lines: "queue.Queue[Optional[str]]" = queue.Queue()

        def pump() -> None:
            try:
                assert proc.stdout is not None
                for raw in proc.stdout:
                    lines.put(raw.rstrip("\r\n"))
            except Exception:
                pass
            finally:
                lines.put(None)

        threading.Thread(target=pump, name="smtc-reader", daemon=True).start()
        self._proc = proc
        self._lines = lines

        deadline = time.monotonic() + 8.0
        while time.monotonic() < deadline:
            try:
                line = lines.get(timeout=0.2)
            except queue.Empty:
                continue
            if line is None:
                raise ConnectionError("smtc helper 启动即退出")
            if line.strip() == self.READY:
                return
        raise ConnectionError("smtc helper 就绪超时")

    def _ask(self, action: str, include_cover: bool, timeout: float = 3.0) -> Dict[str, Any]:
        if not self._alive():
            self._start()
        assert self._proc is not None and self._proc.stdin is not None and self._lines is not None
        cmd = action + (" cover" if include_cover else "")
        with self._lock:
            self._proc.stdin.write(cmd + "\n")
            self._proc.stdin.flush()
            deadline = time.monotonic() + timeout
            while True:
                remain = deadline - time.monotonic()
                if remain <= 0:
                    raise TimeoutError("smtc helper 响应超时")
                try:
                    line = self._lines.get(timeout=remain)
                except queue.Empty:
                    raise TimeoutError("smtc helper 响应超时")
                if line is None:
                    raise ConnectionError("smtc helper 会话中断")
                if line.startswith(self.JSON_PREFIX):
                    return json.loads(line[len(self.JSON_PREFIX):])

    def close(self) -> None:
        proc, self._proc = self._proc, None
        self._lines = None
        if proc is None:
            return
        try:
            if proc.stdin:
                proc.stdin.write("exit\n")
                proc.stdin.flush()
        except Exception:
            pass
        try:
            proc.wait(timeout=1.0)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass

    # ---------- 对外接口 ----------
    def query(self, action: str = "status", include_cover: bool = False) -> Dict[str, Any]:
        if action not in {"status", *ALLOWED_ACTIONS}:
            raise ValueError(f"Unsupported SMTC action: {action}")
        empty = {
            "ok": False,
            "status": "Idle",
            "title": "",
            "artist": "",
            "album": "",
            "app_id": "",
            "position_s": 0.0,
            "duration_s": 0.0,
            "cover_b64": "",
        }

        if self._runner is not None:
            cmd = [
                "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(self.helper_path),
                "-Action", action, "-PreferApp", self.prefer_app,
            ]
            if include_cover:
                cmd.append("-IncludeCover")
            try:
                stdout = str(self._runner(cmd))
                for line in reversed(stdout.splitlines()):
                    if line.startswith(self.JSON_PREFIX):
                        return json.loads(line[len(self.JSON_PREFIX):])
                return json.loads(stdout.splitlines()[-1]) if stdout.strip() else empty
            except (OSError, subprocess.SubprocessError, ValueError, IndexError):
                return empty

        for attempt in (1, 2):
            try:
                return self._ask(action, include_cover)
            except Exception:
                self.close()
                if attempt == 2:
                    return dict(empty)
        return dict(empty)


class PersistentMusicSshLink:
    """持久化设备 shell（默认 adb，可回退 ssh），同一通道完成广播下行 + action.json 上行拉取。

    adb 走 USB 直连：不占设备 Dropbear 会话槽位、不需要 2222 隧道，设备侧也不会多一个
    sshd 子进程 —— 对小音箱这类 1GB 设备是实打实的减负。
    """

    def __init__(
        self,
        ssh_config: Path,
        ssh_host: str,
        receiver: str,
        action: str,
        action_file_device: str,
        stream: str,
        transport: str = "adb",
        adb_path: Optional[str] = None,
        adb_serial: Optional[str] = None,
    ):
        self.ssh_config = ssh_config
        self.ssh_host = ssh_host
        self.receiver = receiver
        self.action = action
        self.action_file_device = action_file_device
        self.stream = stream
        self.transport = transport if (transport == "adb" and adb_path) else "ssh"
        self.adb_path = adb_path
        self.adb_serial = adb_serial
        self._proc: Optional[subprocess.Popen] = None

    def _build_cmd(self) -> list:
        if self.transport == "adb":
            cmd = [self.adb_path]
            if self.adb_serial:
                cmd += ["-s", self.adb_serial]
            return cmd + ["shell", "sh"]
        return [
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

    def _ensure_session(self) -> None:
        if self._proc is not None and self._proc.poll() is None:
            return
        self.close()
        self._proc = subprocess.Popen(
            self._build_cmd(),
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
            creationflags=CREATE_NO_WINDOW,
        )

    def _run_script(self, script: str, timeout: float = 6.0) -> str:
        """在同一条 sh 会话里发一段脚本并读到 LX04-END，返回输出正文。"""
        try:
            self._ensure_session()
            if self._proc is None or self._proc.stdin is None or self._proc.stdout is None:
                raise ConnectionError("SSH session unavailable")
            self._proc.stdin.write(script)
            self._proc.stdin.flush()

            lines = []
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline:
                line = self._proc.stdout.readline()
                if not line:
                    raise ConnectionError("SSH stdout EOF")
                if line.strip() == "LX04-END":
                    break
                lines.append(line)
            return "".join(lines)
        except (OSError, ConnectionError) as exc:
            self.close()
            raise ConnectionError(str(exc)) from exc

    def poll_action(self) -> Tuple[Optional[Tuple[str, int, int]], str]:
        """轻量帧：只 cat action.json，几毫秒到几十毫秒，用于 120ms 级按键拾取。"""
        script = (
            f'printf \'\\n{ACTION_BEGIN}\\n\'; '
            f'cat "{self.action_file_device}" 2>/dev/null || true; '
            f'printf \'\\n{ACTION_END}\\nLX04-END\\n\'\n'
        )
        try:
            output = self._run_script(script, timeout=2.5)
        except Exception as exc:   # 会话断了/被抢占都只当本帧无按键，绝不让主循环挂掉
            return (None, f"poll:{exc}")
        return (extract_device_action(output), output)

    def exchange(self, payload: Dict[str, Any]) -> Tuple[bool, bool, Optional[Tuple[str, int, int]], str]:
        raw_json = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        b64 = base64.urlsafe_b64encode(raw_json.encode("utf-8")).decode("ascii")
        if not BASE64_RE.fullmatch(b64) or len(b64) >= 32768:
            return (False, False, None, "invalid_or_oversized_payload")

        script = (
            f"p='{b64}'; "
            'printf \'%s\' "$p" | grep -Eq \'^[A-Za-z0-9_=-]+$\' && [ ${#p} -lt 32768 ] && '
            f'am broadcast --include-stopped-packages -n {self.receiver} -a {self.action} --es payload_b64 "$p"; '
            f'printf \'\\n{ACTION_BEGIN}\\n\'; '
            f'cat "{self.action_file_device}" 2>/dev/null || true; '
            f'printf \'\\n{ACTION_END}\\nLX04-END\\n\'\n'
        )
        try:
            output = self._run_script(script, timeout=6.0)
            seq = int(payload["sequence"])
            accepted, need_cover = parse_broadcast_ack(output, self.stream, seq)
            device_act = extract_device_action(output)
            return (accepted, need_cover, device_act, "ok" if accepted else "no_ack")
        except (ValueError, ConnectionError, OSError) as exc:
            return (False, False, None, str(exc))
        except Exception as exc:
            return (False, False, None, f"exchange:{exc}")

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


def enrich_track_with_qqmusic(
    info: Dict[str, Any],
    api_client: Optional[QQMusicApiClient],
    prefer_app: str = "qqmusic",
    win_info: Optional[Dict[str, Any]] = None,
    need_cover_fetch: bool = False,
) -> Dict[str, Any]:
    """将 SMTC 状态与 QQ 音乐主窗口标题及 QQ 音乐官方公开接口元数据/高清封面智能融合。"""
    merged = dict(info)
    app_low = str(merged.get("app_id", "")).lower()
    is_qq_prefer = "qqmusic" in (prefer_app or "qqmusic").lower()

    if is_qq_prefer and win_info and win_info.get("title"):
        if merged.get("status", "Idle") == "Idle" or "qqmusic" not in app_low:
            merged["status"] = "Playing"
            merged["title"] = win_info["title"]
            merged["artist"] = win_info.get("artist", "")
            merged["app_id"] = win_info.get("app_id", "QQMusic.exe")

    title = str(merged.get("title", "")).strip()
    artist = str(merged.get("artist", "")).strip()
    if title and api_client is not None:
        missing_meta = (not merged.get("album")) or float(merged.get("duration_s") or 0.0) <= 0.0
        missing_cover = need_cover_fetch and not merged.get("cover_b64")
        if missing_meta or missing_cover:
            meta = api_client.search_track(title, artist)
            if meta:
                if not merged.get("album") and meta.get("album"):
                    merged["album"] = meta["album"]
                if float(merged.get("duration_s") or 0.0) <= 0.0 and float(meta.get("duration_s") or 0.0) > 0.0:
                    merged["duration_s"] = meta["duration_s"]
                if not merged.get("artist") and meta.get("artist"):
                    merged["artist"] = meta["artist"]
                if missing_cover and meta.get("cover_url"):
                    b64 = api_client.download_cover_b64(meta["cover_url"])
                    if b64:
                        merged["cover_b64"] = b64
    return merged


class AsyncTrackEnricher:
    """切歌后的「联网元数据 / 高清封面 / LRC」全部丢到后台线程。

    主循环只读本地 SMTC 快照，绝不因为一次网络请求卡住 —— 这正是之前
    切歌后歌词和封面要等好几秒的原因。
    """

    def __init__(self, api_client: Optional[QQMusicApiClient], prefer_app: str = "qqmusic"):
        self.api = api_client
        self.prefer_app = prefer_app
        self._lock = threading.Lock()
        self._token = 0
        self._key = ""
        self._pending = False
        self._cover_b64 = ""
        self._lrc = ""
        self._lrc_ready = False

    def start(self, key: str, title: str, artist: str, status: str) -> None:
        with self._lock:
            self._token += 1
            token = self._token
            self._key = key
            self._cover_b64 = ""
            self._lrc = ""
            self._lrc_ready = False
            self._pending = bool(self.api) and status != "Idle" and bool(title)
        if not self._pending:
            return
        threading.Thread(
            target=self._work, args=(token, title, artist), name="track-enrich", daemon=True
        ).start()

    def _work(self, token: int, title: str, artist: str) -> None:
        cover: Dict[str, str] = {}
        lrc: Dict[str, str] = {}

        def fetch_cover() -> None:
            try:
                meta = self.api.search_track(title, artist) if self.api is not None else None
                if meta and meta.get("cover_url"):
                    cover["b64"] = self.api.download_cover_b64(meta["cover_url"]) or ""
            except Exception:
                pass

        def fetch_lrc() -> None:
            try:
                lrc["text"] = (self.api.fetch_lyrics_lrc(title, artist) or "") if self.api is not None else ""
            except Exception:
                pass

        threads = [
            threading.Thread(target=fetch_cover, name="enrich-cover", daemon=True),
            threading.Thread(target=fetch_lrc, name="enrich-lrc", daemon=True),
        ]
        for t in threads:
            t.start()
        for t in threads:
            t.join(timeout=8.0)

        with self._lock:
            if token != self._token:
                return
            self._cover_b64 = cover.get("b64", "")
            self._lrc = lrc.get("text", "")
            self._lrc_ready = True
            self._pending = False

    def poll(self, key: str) -> Dict[str, str]:
        """取走本曲目已就绪的后台结果（取一次即清空）。"""
        with self._lock:
            if key != self._key:
                return {}
            out: Dict[str, str] = {}
            if self._cover_b64:
                out["cover_b64"] = self._cover_b64
                self._cover_b64 = ""
            if self._lrc_ready:
                out["lrc"] = self._lrc
                self._lrc_ready = False
            return out


class ActionWatcher:
    """独立 SSH 通道高频轮询 action.json，把反向按键延迟压到几百毫秒。

    显示广播那条通道会被 `am broadcast` 占用 0.5~1 秒；若按键轮询挤在同一条通道上，
    用户按下去必然要等下一轮，手感就是"按了半天没反应"。这里另开一条连接专门 cat 文件。
    """

    MARK = "LX04-ACT-END"

    def __init__(
        self,
        ssh_config: Path,
        ssh_host: str,
        action_file_device: str,
        gate: ActionGate,
        poll_sec: float = 0.15,
    ):
        self.ssh_config = ssh_config
        self.ssh_host = ssh_host
        self.action_file_device = action_file_device
        self.gate = gate
        self.poll_sec = poll_sec
        self._proc: Optional[subprocess.Popen] = None
        self._stop = threading.Event()
        self._queue: "queue.Queue[str]" = queue.Queue()
        self._lock = threading.Lock()
        self._last_raw = ""
        self._thread: Optional[threading.Thread] = None

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="action-watch", daemon=True)
        self._thread.start()

    def pop(self) -> Optional[str]:
        try:
            return self._queue.get_nowait()
        except queue.Empty:
            return None

    def _ensure(self) -> None:
        if self._proc is not None and self._proc.poll() is None:
            return
        self._close_proc()
        cmd = [
            "ssh",
            "-F",
            str(self.ssh_config),
            "-o",
            "ConnectTimeout=5",
            "-o",
            "ServerAliveInterval=5",
            "-T",
            self.ssh_host,
            "sh",
        ]
        self._proc = subprocess.Popen(
            cmd,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
            creationflags=CREATE_NO_WINDOW,
        )

    def _close_proc(self) -> None:
        proc, self._proc = self._proc, None
        if proc is None:
            return
        try:
            if proc.stdin:
                proc.stdin.close()
        except Exception:
            pass
        try:
            proc.terminate()
            proc.wait(timeout=1.0)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass

    def _run(self) -> None:
        while not self._stop.is_set():
            try:
                self._ensure()
                assert self._proc is not None and self._proc.stdin and self._proc.stdout
                self._proc.stdin.write(f'cat "{self.action_file_device}" 2>/dev/null; echo {self.MARK}\n')
                self._proc.stdin.flush()
                lines = []
                while True:
                    line = self._proc.stdout.readline()
                    if not line:
                        raise ConnectionError("action watch ssh EOF")
                    if line.strip() == self.MARK:
                        break
                    lines.append(line.strip())
                self._consume("".join(lines))
            except Exception:
                self._close_proc()
                self._stop.wait(0.5)
                continue
            self._stop.wait(self.poll_sec)

    def _consume(self, raw: str) -> None:
        if not raw or raw == self._last_raw:
            return
        self._last_raw = raw
        try:
            data = json.loads(raw)
        except ValueError:
            return
        if not isinstance(data, dict):
            return
        action = data.get("action")
        seq = data.get("seq")
        ts = data.get("ts", 0)
        if action not in ALLOWED_ACTIONS:
            return
        if not isinstance(seq, int) or isinstance(seq, bool) or seq <= 0:
            return
        if not isinstance(ts, int) or isinstance(ts, bool):
            ts = 0
        with self._lock:
            decided = self.gate.evaluate((action, seq, ts))
        if decided:
            self._queue.put(decided)

    def push(self, act: str) -> None:
        """主通道 ack 里发现的动作也塞进同一队列，交给执行线程立刻处理。"""
        if act:
            self._queue.put(act)

    def pop(self, timeout: Optional[float] = None) -> Optional[str]:
        try:
            if timeout is None:
                return self._queue.get_nowait()
            return self._queue.get(timeout=timeout)
        except queue.Empty:
            return None

    def stop(self) -> None:
        self._stop.set()
        self._close_proc()


class ActionExecutor:
    """把设备按键放到独立线程立即执行，不必等下一轮 am broadcast 空出来。

    延迟链路因此变成：设备写文件 → 高频通道 150ms 内读到 → 立刻按 SMTC 键，
    实测从 2.0s 降到 0.3~0.5s。
    """

    def __init__(self, watcher: Optional[ActionWatcher], client: "SmtcClient", log_path: Optional[Path] = None):
        self.watcher = watcher
        self.client = client
        self.log_path = log_path
        self.refresh_cover = threading.Event()
        self._stop = threading.Event()
        self._active = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._queue: "queue.Queue[str]" = queue.Queue(maxsize=32)

    def submit(self, act: str) -> None:
        """由主循环投递按键，执行线程立刻按掉，不阻塞取帧。"""
        try:
            self._queue.put_nowait(act)
        except queue.Full:
            pass

    @property
    def busy(self) -> bool:
        return self._active.is_set()

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="action-exec", daemon=True)
        self._thread.start()

    def _run(self) -> None:
        while not self._stop.is_set():
            try:
                act = self._queue.get(timeout=0.1)
            except queue.Empty:
                act = None
            if act is None and self.watcher is not None:
                act = self.watcher.pop(timeout=0)
            if act is None:
                continue
            self._active.set()
            try:
                self._apply(act)
            except Exception:
                pass
            finally:
                self._active.clear()

    def _apply(self, act: str) -> None:
        if act == "vol_up":
            if not adjust_system_volume(0.05):
                self.client.query(action="vol_up", include_cover=False)
        elif act == "vol_down":
            if not adjust_system_volume(-0.05):
                self.client.query(action="vol_down", include_cover=False)
        else:
            res = self.client.query(action=act, include_cover=False)
            if not res.get("action_executed"):
                send_qqmusic_appcommand(act)
            if act in ("next", "prev", "toggle"):
                self.refresh_cover.set()
        if self.log_path is not None:
            try:
                write_json_atomic(self.log_path, {"action": act, "executed_ms": int(time.time() * 1000)})
            except Exception:
                pass

    def stop(self) -> None:
        self._stop.set()


def main(argv: Optional[list] = None) -> int:
    parser = argparse.ArgumentParser(description="LX04 黑胶音乐副屏与反向控台桥接")
    parser.add_argument(
        "--config",
        default=str(Path(__file__).resolve().parent / "config.json"),
        help="配置文件路径",
    )
    parser.add_argument("--dry-run", action="store_true", help="仅采样一次 SMTC + QQ 音乐会话并退出")
    args = parser.parse_args(argv)

    cfg_path = Path(args.config).resolve()
    cfg = resolve_config(cfg_path)
    runtime_dir = cfg_path.parent / "runtime"
    prefer_app = str(cfg.get("prefer_app", "qqmusic"))
    qq_api_enabled = bool(cfg.get("qqmusic_api_enabled", True))
    client = SmtcClient(cfg_path.parent / "smtc_helper.ps1", prefer_app=prefer_app)
    qq_api = QQMusicApiClient() if qq_api_enabled else None

    if args.dry_run:
        raw_info = client.query(action="status", include_cover=True)
        win_info = query_qqmusic_window()
        info = enrich_track_with_qqmusic(raw_info, qq_api, prefer_app=prefer_app, win_info=win_info, need_cover_fetch=True)
        cover_b64, cover_sha, accent, secondary = process_cover_b64(info.get("cover_b64", ""))
        snap = {
            "source": cfg.get("source", "lx04-musicdeck-bridge"),
            "stream": cfg.get("stream", "lx04-musicdeck-v1"),
            "sequence": 1,
            "sent_ms": int(time.time() * 1000),
            "status": info.get("status", "Idle"),
            "title": info.get("title", ""),
            "artist": info.get("artist", ""),
            "album": info.get("album", ""),
            "app_name": map_app_display_name(info.get("app_id", "")),
            "position_s": float(info.get("position_s", 0.0)),
            "duration_s": float(info.get("duration_s", 0.0)),
            "accent_color": accent,
            "secondary_color": secondary,
            "cover_sha256": cover_sha,
            "cover_bytes_b64_len": len(cover_b64),
        }
        write_json_atomic(runtime_dir / "current.json", snap)
        print(json.dumps(snap, ensure_ascii=False, indent=2))
        return 0

    lock = SingleInstanceLock(runtime_dir / "bridge.lock")
    if not lock.acquire():
        sys.stderr.write("music bridge 已在运行中，拒绝重复启动。\n")
        return 1

    write_json_atomic(runtime_dir / "bridge.pid", {"pid": os.getpid(), "started_at": int(time.time())})
    link = PersistentMusicSshLink(
        ssh_config=Path(cfg["ssh_config_resolved"]),
        ssh_host=cfg.get("ssh_host", "lx04"),
        receiver=cfg.get("receiver_component", "io.lx04.musicdeck/.MusicReceiver"),
        action=cfg.get("action", "io.lx04.musicdeck.ACTION_UPDATE"),
        action_file_device=cfg.get(
            "action_file_device",
            "/sdcard/Android/data/io.lx04.musicdeck/files/action.json",
        ),
        stream=cfg.get("stream", "lx04-musicdeck-v1"),
        transport=str(cfg.get("transport", "adb")),
        adb_path=cfg.get("adb_path"),
        adb_serial=cfg.get("adb_serial"),
    )
    gate = ActionGate(runtime_dir / "action_state.json")

    seq = 1
    interval = max(0.6, float(cfg.get("interval_sec", 1.2)))
    last_track_key = ""
    cached_cover_b64 = ""
    cached_cover_sha = ""
    cached_accent = DEFAULT_ACCENT_HEX
    cached_secondary = DEFAULT_SECONDARY_HEX
    cached_lrc = ""
    last_acked_sha = ""
    force_cover_next = True
    fail_streak = 0
    enricher = AsyncTrackEnricher(qq_api, prefer_app=prefer_app)
    pos_smoother = PositionSmoother()
    watcher: Optional[ActionWatcher] = None
    if bool(cfg.get("action_watcher_enabled", False)):
        watcher = ActionWatcher(
            ssh_config=Path(cfg["ssh_config_resolved"]),
            ssh_host=cfg.get("ssh_host", "lx04"),
            action_file_device=cfg.get(
                "action_file_device",
                "/sdcard/Android/data/io.lx04.musicdeck/files/action.json",
            ),
            gate=gate,
        )
        watcher.start()
    executor = ActionExecutor(watcher, client, runtime_dir / "action_exec.json")
    executor.start()
    tick_sec = max(0.08, float(cfg.get("action_tick_sec", 0.12)))
    last_full = 0.0

    try:
        while True:
            t0 = time.monotonic()
            _hb_beat("music", seq=seq)
            # ---- 高速轻量帧：同一条会话里只 cat action.json，按键 100ms 级拾取 ----
            act_raw, _ = link.poll_action()
            pending = gate.evaluate(act_raw)
            if pending:
                executor.submit(pending)

            if executor.refresh_cover.is_set():
                executor.refresh_cover.clear()
                force_cover_next = True

            # ---- 重帧：按 interval 下发画面/歌词/封面 ----
            if (time.monotonic() - last_full) >= interval or force_cover_next:
                need_cover_now = force_cover_next or not cached_cover_sha
                raw_info = client.query(action="status", include_cover=need_cover_now)
                win_info = query_qqmusic_window() if "qqmusic" in prefer_app.lower() else None
                # 只做本地合并；任何联网动作都在后台线程，主循环不被网络拖住
                info = enrich_track_with_qqmusic(raw_info, None, prefer_app=prefer_app, win_info=win_info)
                track_key = f"{info.get('title','')}|{info.get('artist','')}|{info.get('album','')}"

                if track_key != last_track_key:
                    last_track_key = track_key
                    pos_smoother = PositionSmoother()
                    cached_cover_b64 = ""
                    cached_cover_sha = ""
                    cached_lrc = ""
                    enricher.start(
                        track_key,
                        str(info.get("title", "")),
                        str(info.get("artist", "")),
                        str(info.get("status", "Idle")),
                    )
                    if not need_cover_now:
                        raw_info = client.query(action="status", include_cover=True)
                        info = enrich_track_with_qqmusic(raw_info, None, prefer_app=prefer_app, win_info=win_info)

                # 后台线程刚拿到的歌词/封面，下一帧立刻用上
                extra = enricher.poll(track_key)
                if extra.get("lrc"):
                    cached_lrc = extra["lrc"]
                if extra.get("cover_b64") and not cached_cover_b64:
                    e_b64, e_sha, e_acc, e_sec = process_cover_b64(extra["cover_b64"])
                    if e_b64:
                        cached_cover_b64 = e_b64
                        cached_cover_sha = e_sha
                        cached_accent = e_acc
                        cached_secondary = e_sec

                if info.get("cover_b64"):
                    c_b64, c_sha, c_acc, c_sec = process_cover_b64(info["cover_b64"])
                    if c_b64:
                        cached_cover_b64 = c_b64
                        cached_cover_sha = c_sha
                        cached_accent = c_acc
                        cached_secondary = c_sec
                elif info.get("status") == "Idle":
                    cached_cover_b64 = ""
                    cached_cover_sha = ""
                    cached_accent = DEFAULT_ACCENT_HEX
                    cached_secondary = DEFAULT_SECONDARY_HEX

                send_cover = bool(cached_cover_b64) and (
                    force_cover_next or cached_cover_sha != last_acked_sha
                )
                payload = {
                    "source": cfg.get("source", "lx04-musicdeck-bridge"),
                    "stream": cfg.get("stream", "lx04-musicdeck-v1"),
                    "sequence": seq,
                    "sent_ms": int(time.time() * 1000),
                    "status": info.get("status", "Idle"),
                    "title": (info.get("title", "") or "")[:80],
                    "artist": (info.get("artist", "") or "")[:60],
                    "album": (info.get("album", "") or "")[:60],
                    "app_name": map_app_display_name(info.get("app_id", "")),
                    "position_s": round(
                        pos_smoother.smooth(
                            float(info.get("position_s", 0.0)),
                            str(info.get("status", "Idle")),
                            float(info.get("duration_s", 0.0)),
                        ),
                        2,
                    ),
                    "duration_s": round(float(info.get("duration_s", 0.0)), 1),
                    "accent_color": cached_accent,
                    "secondary_color": cached_secondary,
                    "cover_sha256": cached_cover_sha,
                    "cover_b64": cached_cover_b64 if send_cover else "",
                    "lrc": cached_lrc,
                }

                accepted, need_cover, device_act, reason = link.exchange(payload)
                last_full = time.monotonic()
                if accepted:
                    fail_streak = 0
                    if send_cover or not cached_cover_sha:
                        last_acked_sha = cached_cover_sha
                    force_cover_next = need_cover
                else:
                    fail_streak += 1
                    force_cover_next = True
                    if fail_streak >= 3 and maybe_heal_ssh is not None:
                        if maybe_heal_ssh(Path(cfg["ssh_config_resolved"])):
                            link.close()
                            fail_streak = 0

                # 重帧里带回来的 action.json 也过一遍 gate（(seq,ts) 去重，不会重复执行）
                fallback_act = gate.evaluate(device_act)
                if fallback_act:
                    executor.submit(fallback_act)

                public_snap = dict(payload)
                public_snap["cover_included"] = send_cover
                public_snap["lrc_lines"] = payload["lrc"].count("[00:")
                public_snap.pop("cover_b64", None)
                public_snap.pop("lrc", None)
                write_json_atomic(runtime_dir / "current.json", public_snap)
                write_json_atomic(
                    runtime_dir / "connection.json",
                    {
                        "connected": accepted,
                        "sequence": seq,
                        "reason": reason,
                        "status": payload["status"],
                        "last_action_seq": gate.last_seq,
                        "updated_at": int(time.time()),
                    },
                )
                seq += 1

            elapsed = time.monotonic() - t0
            sleep_sec = 0.06 if executor.busy else max(0.06, tick_sec - elapsed)
            time.sleep(sleep_sec)
    except KeyboardInterrupt:
        return 0
    finally:
        executor.stop()
        if watcher is not None:
            watcher.stop()
        link.close()
        client.close()
        lock.release()


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except SystemExit:
        raise
    except BaseException:
        import traceback

        crash_log = Path(__file__).resolve().parent / "runtime" / "bridge.crash.log"
        try:
            crash_log.parent.mkdir(parents=True, exist_ok=True)
            with crash_log.open("a", encoding="utf-8") as fh:
                fh.write(f"\n--- {time.strftime('%Y-%m-%d %H:%M:%S')} ---\n")
                traceback.print_exc(file=fh)
        except OSError:
            pass
        raise
