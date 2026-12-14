"""PC 端桌面实时天气、日历与双向待办桥接（面向 LX04 天气日程立牌 `io.lx04.deskboard`）。

功能：
1. 根据配置城市名通过 Open-Meteo 中文地理编码与实时预报接口拉取实时气温、湿度、体感、风速及 3 日预报。
2. 热读取本地 `todos.json`（最多截取前 6 条），并通过持久化 Dropbear SSH 推送给音箱。
3. 同一 SSH 会话回读音箱端私有 `action.json`，在安全白名单校验通过后反向更新本地 `todos.json`。
"""

from __future__ import annotations

import argparse
import base64
import datetime
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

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
BASE64_RE = re.compile(r"^[A-Za-z0-9_=-]+$")
ACCEPTED_RE = re.compile(r'data="accepted:([^":\r\n]+):(\d+)"')
TODO_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,24}$")
ACTION_BEGIN = "LX04-ACTION-BEGIN"
ACTION_END = "LX04-ACTION-END"
MAX_TODO_ITEMS = 6

CITY_FALLBACK_COORDS: Dict[str, Tuple[float, float]] = {
    "北京": (39.9042, 116.4074),
    "上海": (31.2304, 121.4737),
    "广州": (23.1291, 113.2644),
    "深圳": (22.5431, 114.0579),
    "杭州": (30.2741, 120.1551),
    "成都": (30.5728, 104.0668),
    "南京": (32.0603, 118.7969),
    "武汉": (30.5928, 114.3055),
    "西安": (34.3416, 108.9398),
    "重庆": (29.5630, 106.5516),
    "苏州": (31.2989, 120.5853),
    "天津": (39.3434, 117.3616),
}

WEEK_LABELS_CN = ("周一", "周二", "周三", "周四", "周五", "周六", "周日")


def wmo_to_info(code: int) -> Tuple[str, str]:
    """将 WMO 天气编码映射为 (中文天气描述, 矢量图标类型)。"""
    if code == 0:
        return ("晴朗", "sun")
    if code in (1, 2):
        return ("少云", "partly_cloudy")
    if code == 3:
        return ("多云转阴", "cloudy")
    if code in (45, 48):
        return ("有雾", "fog")
    if code in (51, 53, 55, 56, 57):
        return ("毛毛雨", "rain")
    if code in (61, 63, 65, 66, 67, 80, 81, 82):
        return ("阵雨" if code >= 80 else "小到中雨", "rain")
    if code in (71, 73, 75, 77, 85, 86):
        return ("降雪", "snow")
    if code in (95, 96, 99):
        return ("雷阵雨", "storm")
    return ("多云", "cloudy")


def format_forecast_day_label(date_str: str, index: int) -> str:
    if index == 0:
        return "今天"
    if index == 1:
        return "明天"
    try:
        dt = datetime.date.fromisoformat(date_str)
        return WEEK_LABELS_CN[dt.weekday()]
    except ValueError:
        return "后天"


def write_json_atomic(path: Path, data: Any) -> None:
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


def parse_open_meteo_forecast(raw: Dict[str, Any], city: str, updated_hhmm: Optional[str] = None) -> Dict[str, Any]:
    """将 Open-Meteo 预报响应转换为音箱立牌所需的紧凑数据结构。"""
    current = raw.get("current") or {}
    code = int(current.get("weather_code", 3))
    desc, icon = wmo_to_info(code)

    daily = raw.get("daily") or {}
    times = daily.get("time") or []
    codes = daily.get("weather_code") or []
    t_maxs = daily.get("temperature_2m_max") or []
    t_mins = daily.get("temperature_2m_min") or []

    forecast: List[Dict[str, Any]] = []
    for idx in range(min(3, len(times), len(codes), len(t_maxs), len(t_mins))):
        d_desc, d_icon = wmo_to_info(int(codes[idx]))
        forecast.append({
            "label": format_forecast_day_label(str(times[idx]), idx),
            "icon": d_icon,
            "desc": d_desc,
            "tmax": int(round(float(t_maxs[idx]))),
            "tmin": int(round(float(t_mins[idx]))),
        })

    return {
        "city": city,
        "temp_c": round(float(current.get("temperature_2m", 0.0)), 1),
        "apparent_c": round(float(current.get("apparent_temperature", 0.0)), 1),
        "humidity": int(round(float(current.get("relative_humidity_2m", 0)))),
        "wind_kmh": round(float(current.get("wind_speed_10m", 0.0)), 1),
        "desc": desc,
        "icon": icon,
        "updated_hm": updated_hhmm or datetime.datetime.now().strftime("%H:%M"),
        "forecast": forecast,
    }


class WeatherFetcher:
    """支持地理编码缓存与国内常用城市兜底的 Open-Meteo 天气拉取器。"""

    def __init__(
        self,
        city: str,
        geo_cache_path: Path,
        latitude: Optional[float] = None,
        longitude: Optional[float] = None,
        refresh_sec: float = 900.0,
        http_get: Optional[Callable[[str], Dict[str, Any]]] = None,
    ):
        self.city = (city or "北京").strip()
        self.geo_cache_path = geo_cache_path
        self.latitude = latitude
        self.longitude = longitude
        self.refresh_sec = max(60.0, refresh_sec)
        self._http_get = http_get or self._default_http_get
        self._cached_weather: Optional[Dict[str, Any]] = None
        self._last_fetch_mono: float = 0.0

    @staticmethod
    def _default_http_get(url: str) -> Dict[str, Any]:
        req = urllib.request.Request(url, headers={"User-Agent": "LX04-DeskBoard/1.0"})
        with urllib.request.urlopen(req, timeout=6.0) as resp:
            return json.loads(resp.read().decode("utf-8"))

    def _resolve_coords(self) -> Tuple[float, float]:
        if self.latitude is not None and self.longitude is not None:
            return (float(self.latitude), float(self.longitude))

        if self.geo_cache_path.exists():
            try:
                cache = json.loads(self.geo_cache_path.read_text(encoding="utf-8"))
                if cache.get("city") == self.city and "lat" in cache and "lon" in cache:
                    return (float(cache["lat"]), float(cache["lon"]))
            except (OSError, ValueError, TypeError):
                pass

        try:
            url = (
                "https://geocoding-api.open-meteo.com/v1/search?name="
                + urllib.parse.quote(self.city)
                + "&count=1&language=zh&format=json"
            )
            geo = self._http_get(url)
            results = geo.get("results") or []
            if results:
                lat = float(results[0]["latitude"])
                lon = float(results[0]["longitude"])
                write_json_atomic(self.geo_cache_path, {"city": self.city, "lat": lat, "lon": lon})
                return (lat, lon)
        except Exception:
            pass

        for key, coords in CITY_FALLBACK_COORDS.items():
            if key in self.city or self.city in key:
                return coords
        return CITY_FALLBACK_COORDS["北京"]

    def get_weather(self, force: bool = False) -> Dict[str, Any]:
        now = time.monotonic()
        if not force and self._cached_weather is not None and (now - self._last_fetch_mono) < self.refresh_sec:
            return self._cached_weather

        try:
            lat, lon = self._resolve_coords()
            url = (
                f"https://api.open-meteo.com/v1/forecast?latitude={lat:.4f}&longitude={lon:.4f}"
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m"
                "&daily=weather_code,temperature_2m_max,temperature_2m_min"
                "&timezone=auto&forecast_days=3"
            )
            raw = self._http_get(url)
            parsed = parse_open_meteo_forecast(raw, self.city)
            self._cached_weather = parsed
            self._last_fetch_mono = now
            return parsed
        except Exception:
            if self._cached_weather is not None:
                return self._cached_weather
            return {
                "city": self.city,
                "temp_c": 0.0,
                "apparent_c": 0.0,
                "humidity": 0,
                "wind_kmh": 0.0,
                "desc": "暂离线",
                "icon": "cloudy",
                "updated_hm": "--:--",
                "forecast": [],
            }


class TodoStore:
    """管理本地 `todos.json`，支持热感知变更与白名单安全勾选回写。"""

    def __init__(self, todos_path: Path):
        self.todos_path = todos_path
        self._last_mtime_ns: int = -1
        self._items: List[Dict[str, Any]] = []
        self.reload_if_changed()

    def reload_if_changed(self) -> bool:
        if not self.todos_path.exists():
            self._items = []
            return False
        try:
            stat = self.todos_path.stat()
            if stat.st_mtime_ns == self._last_mtime_ns:
                return False
            raw = json.loads(self.todos_path.read_text(encoding="utf-8"))
            if not isinstance(raw, list):
                return False
            normalized: List[Dict[str, Any]] = []
            for item in raw[:MAX_TODO_ITEMS]:
                if not isinstance(item, dict):
                    continue
                tid = str(item.get("id", "")).strip()
                if not TODO_ID_RE.fullmatch(tid):
                    continue
                normalized.append({
                    "id": tid,
                    "text": str(item.get("text", "")).strip()[:40],
                    "done": bool(item.get("done", False)),
                    "tag": str(item.get("tag", "待办")).strip()[:8] or "待办",
                })
            self._items = normalized
            self._last_mtime_ns = stat.st_mtime_ns
            return True
        except (OSError, ValueError, TypeError):
            return False

    def get_items(self) -> List[Dict[str, Any]]:
        self.reload_if_changed()
        return [dict(it) for it in self._items]

    def apply_toggle(self, todo_id: str, done: bool) -> bool:
        """白名单验证 `todo_id` 存在后再原子更新 `todos.json`。"""
        if not TODO_ID_RE.fullmatch(todo_id or ""):
            return False
        try:
            raw = json.loads(self.todos_path.read_text(encoding="utf-8"))
            if not isinstance(raw, list):
                return False
        except (OSError, ValueError):
            return False

        matched = False
        for item in raw:
            if isinstance(item, dict) and str(item.get("id", "")) == todo_id:
                item["done"] = bool(done)
                matched = True
                break
        if not matched:
            return False

        write_json_atomic(self.todos_path, raw)
        self._last_mtime_ns = -1
        self.reload_if_changed()
        return True


def extract_device_action(output: str) -> Optional[Tuple[str, bool, int, int]]:
    """从 SSH 返回段提取并严格校验待办勾选指令 `(todo_id, done, seq, ts_ms)`。"""
    if ACTION_BEGIN not in output or ACTION_END not in output:
        return None
    segment = output.split(ACTION_BEGIN, 1)[1].split(ACTION_END, 1)[0].strip()
    if not segment or len(segment) > 256:
        return None
    try:
        data = json.loads(segment)
    except ValueError:
        return None
    if not isinstance(data, dict) or data.get("action") != "toggle_todo":
        return None
    todo_id = data.get("todo_id")
    done = data.get("done")
    seq = data.get("seq")
    ts = data.get("ts", 0)
    if not isinstance(todo_id, str) or not TODO_ID_RE.fullmatch(todo_id):
        return None
    if not isinstance(done, bool):
        return None
    if not isinstance(seq, int) or isinstance(seq, bool) or seq <= 0:
        return None
    if not isinstance(ts, int) or isinstance(ts, bool):
        ts = 0
    return (todo_id, done, seq, ts)


class ActionGate:
    """防重放与冷历史吸收的待办勾选门控。"""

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

    def evaluate(
        self,
        parsed: Optional[Tuple[str, bool, int, int]],
        now_ms: Optional[int] = None,
    ) -> Optional[Tuple[str, bool]]:
        if parsed is None:
            self.baseline_initialized = True
            return None
        todo_id, done, seq, ts_ms = parsed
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
        return (todo_id, done)


def parse_broadcast_ack(raw_text: str, stream: str, seq: int) -> bool:
    for m in ACCEPTED_RE.finditer(raw_text or ""):
        if m.group(1) == stream and int(m.group(2)) == seq:
            return True
    return False


class PersistentBoardSshLink:
    """持久化 Dropbear SSH 会话，下行推天气+待办，上行读音箱勾选。"""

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

    def exchange(self, payload: Dict[str, Any]) -> Tuple[bool, Optional[Tuple[str, bool, int, int]], str]:
        raw_json = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        b64 = base64.urlsafe_b64encode(raw_json.encode("utf-8")).decode("ascii")
        if not BASE64_RE.fullmatch(b64) or len(b64) >= 16384:
            return (False, None, "invalid_or_oversized_payload")

        script = (
            f"p='{b64}'; "
            'printf \'%s\' "$p" | grep -Eq \'^[A-Za-z0-9_=-]+$\' && [ ${#p} -lt 16384 ] && '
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
    parser = argparse.ArgumentParser(description="LX04 天气日程与双向待办桥接")
    parser.add_argument(
        "--config",
        default=str(Path(__file__).resolve().parent / "config.json"),
        help="配置文件路径",
    )
    parser.add_argument("--dry-run", action="store_true", help="拉取一次天气并读取 todos.json 输出后退出")
    args = parser.parse_args(argv)

    cfg_path = Path(args.config).resolve()
    cfg = resolve_config(cfg_path)
    runtime_dir = cfg_path.parent / "runtime"

    fetcher = WeatherFetcher(
        city=cfg.get("city", "北京"),
        geo_cache_path=runtime_dir / "geo_cache.json",
        latitude=cfg.get("latitude"),
        longitude=cfg.get("longitude"),
        refresh_sec=float(cfg.get("weather_refresh_sec", 900)),
    )
    todos = TodoStore(cfg_path.parent / "todos.json")

    if args.dry_run:
        weather = fetcher.get_weather(force=True)
        snap = {
            "source": cfg.get("source", "lx04-deskboard-bridge"),
            "stream": cfg.get("stream", "lx04-deskboard-v1"),
            "sequence": 1,
            "sent_ms": int(time.time() * 1000),
            "weather": weather,
            "todos": todos.get_items(),
        }
        write_json_atomic(runtime_dir / "current.json", snap)
        print(json.dumps(snap, ensure_ascii=False, indent=2))
        return 0

    lock = SingleInstanceLock(runtime_dir / "bridge.lock")
    if not lock.acquire():
        sys.stderr.write("board bridge 已在运行中，拒绝重复启动。\n")
        return 1

    write_json_atomic(runtime_dir / "bridge.pid", {"pid": os.getpid(), "started_at": int(time.time())})
    link = PersistentBoardSshLink(
        ssh_config=Path(cfg["ssh_config_resolved"]),
        ssh_host=cfg.get("ssh_host", "lx04"),
        receiver=cfg.get("receiver_component", "io.lx04.deskboard/.BoardReceiver"),
        action=cfg.get("action", "io.lx04.deskboard.ACTION_UPDATE"),
        action_file_device=cfg.get(
            "action_file_device",
            "/sdcard/Android/data/io.lx04.deskboard/files/action.json",
        ),
        stream=cfg.get("stream", "lx04-deskboard-v1"),
    )
    gate = ActionGate(runtime_dir / "action_state.json")

    seq = 1
    interval = max(0.8, float(cfg.get("interval_sec", 1.5)))
    fail_streak = 0
    try:
        while True:
            t0 = time.monotonic()
            _hb_beat("board", seq=seq, link_ok=fail_streak == 0)
            weather = fetcher.get_weather(force=False)
            payload = {
                "source": cfg.get("source", "lx04-deskboard-bridge"),
                "stream": cfg.get("stream", "lx04-deskboard-v1"),
                "sequence": seq,
                "sent_ms": int(time.time() * 1000),
                "weather": weather,
                "todos": todos.get_items(),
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
            toggle_req = gate.evaluate(device_act)
            if toggle_req:
                todo_id, done_val = toggle_req
                todos.apply_toggle(todo_id, done_val)

            write_json_atomic(runtime_dir / "current.json", payload)
            write_json_atomic(
                runtime_dir / "connection.json",
                {
                    "connected": accepted,
                    "sequence": seq,
                    "reason": reason,
                    "city": weather.get("city", ""),
                    "temp_c": weather.get("temp_c", 0.0),
                    "last_action_seq": gate.last_seq,
                    "updated_at": int(time.time()),
                },
            )
            seq += 1
            elapsed = time.monotonic() - t0
            time.sleep(0.25 if toggle_req else max(0.25, interval - elapsed))
    except KeyboardInterrupt:
        return 0
    finally:
        link.close()
        lock.release()


if __name__ == "__main__":
    raise SystemExit(main())
