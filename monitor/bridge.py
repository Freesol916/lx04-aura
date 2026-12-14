"""PC 端硬件实时指标采集与持久化 SSH 推送桥（面向 LX04 硬件监控副屏）。

采集主机 CPU、内存、NVIDIA GPU、网卡吞吐与电池状态，
并通过持久化 Dropbear SSH 会话以广播形式推送给音箱 `io.lx04.pcmonitor`，
同时回收音箱侧 `thermal_zone0` 芯片温度用于副屏展示。
"""

from __future__ import annotations

import argparse
import base64
import ctypes
import ctypes.wintypes as wintypes
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import time
import winreg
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
DEFAULT_INTERVAL_SEC = 1.5
BASE64_RE = re.compile(r"^[A-Za-z0-9_=-]+$")
ACCEPTED_RE = re.compile(r'data="accepted:([^":\r\n]+):(\d+)"')
THERMAL_RE = re.compile(r"LX04_THERMAL=(\d+)")


class _FILETIME(ctypes.Structure):
    _fields_ = [
        ("dwLowDateTime", wintypes.DWORD),
        ("dwHighDateTime", wintypes.DWORD),
    ]


class _MEMORYSTATUSEX(ctypes.Structure):
    _fields_ = [
        ("dwLength", wintypes.DWORD),
        ("dwMemoryLoad", wintypes.DWORD),
        ("ullTotalPhys", ctypes.c_uint64),
        ("ullAvailPhys", ctypes.c_uint64),
        ("ullTotalPageFile", ctypes.c_uint64),
        ("ullAvailPageFile", ctypes.c_uint64),
        ("ullTotalVirtual", ctypes.c_uint64),
        ("ullAvailVirtual", ctypes.c_uint64),
        ("sullAvailExtendedVirtual", ctypes.c_uint64),
    ]


class _SYSTEM_POWER_STATUS(ctypes.Structure):
    _fields_ = [
        ("ACLineStatus", ctypes.c_ubyte),
        ("BatteryFlag", ctypes.c_ubyte),
        ("BatteryLifePercent", ctypes.c_ubyte),
        ("SystemStatusFlag", ctypes.c_ubyte),
        ("BatteryLifeTime", wintypes.DWORD),
        ("BatteryFullLifeTime", wintypes.DWORD),
    ]


class _MIB_IFROW(ctypes.Structure):
    _fields_ = [
        ("wszName", ctypes.c_wchar * 256),
        ("dwIndex", wintypes.DWORD),
        ("dwType", wintypes.DWORD),
        ("dwMtu", wintypes.DWORD),
        ("dwSpeed", wintypes.DWORD),
        ("dwPhysAddrLen", wintypes.DWORD),
        ("bPhysAddr", ctypes.c_ubyte * 8),
        ("dwAdminStatus", wintypes.DWORD),
        ("dwOperStatus", wintypes.DWORD),
        ("dwLastChange", wintypes.DWORD),
        ("dwInOctets", wintypes.DWORD),
        ("dwInUcastPkts", wintypes.DWORD),
        ("dwInNUcastPkts", wintypes.DWORD),
        ("dwInDiscards", wintypes.DWORD),
        ("dwInErrors", wintypes.DWORD),
        ("dwInUnknownProtos", wintypes.DWORD),
        ("dwOutOctets", wintypes.DWORD),
        ("dwOutUcastPkts", wintypes.DWORD),
        ("dwOutNUcastPkts", wintypes.DWORD),
        ("dwOutDiscards", wintypes.DWORD),
        ("dwOutErrors", wintypes.DWORD),
        ("dwOutQLen", wintypes.DWORD),
        ("dwDescrLen", wintypes.DWORD),
        ("bDescr", ctypes.c_ubyte * 256),
    ]


def _filetime_to_int(ft: _FILETIME) -> int:
    return (ft.dwHighDateTime << 32) | ft.dwLowDateTime


def shorten_cpu_name(raw_name: str) -> str:
    """将 Windows 注册表中的冗长处理器名称精简为适合 4 寸屏显示的短名。"""
    text = (raw_name or "").strip()
    if not text:
        return "PC CPU"
    for token in ("(R)", "(TM)", "(tm)", "Processor", "with Radeon Graphics"):
        text = text.replace(token, "")
    if " w/ " in text:
        text = text.split(" w/ ", 1)[0]
    text = re.sub(r"\s+", " ", text).strip()
    return text[:26] if len(text) > 26 else text


def shorten_gpu_name(raw_name: str) -> str:
    """将 nvidia-smi 返回的完整显卡名称精简为紧凑标签。"""
    text = (raw_name or "").strip()
    if not text:
        return "GPU"
    for prefix in ("NVIDIA GeForce ", "NVIDIA "):
        if text.startswith(prefix):
            text = text[len(prefix):]
    if text.endswith(" GPU"):
        text = text[:-4]
    text = re.sub(r"\s+", " ", text).strip()
    return text[:22] if len(text) > 22 else text


def read_cpu_short_name() -> str:
    """从 Windows 注册表读取处理器型号并精简。"""
    if os.name != "nt":
        return "CPU"
    try:
        key_path = r"HARDWARE\DESCRIPTION\System\CentralProcessor\0"
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, key_path) as handle:
            value, _ = winreg.QueryValueEx(handle, "ProcessorNameString")
            return shorten_cpu_name(str(value))
    except OSError:
        return "PC CPU"


class CpuSampler:
    """基于 Win32 GetSystemTimes 的无依赖 CPU 使用率差分采样器。"""

    def __init__(self, times_reader: Optional[Callable[[], Tuple[int, int, int]]] = None):
        self._reader = times_reader or self._win32_system_times
        self._prev: Optional[Tuple[int, int, int]] = None

    @staticmethod
    def _win32_system_times() -> Tuple[int, int, int]:
        if os.name != "nt":
            return (0, 0, 0)
        idle = _FILETIME()
        kernel = _FILETIME()
        user = _FILETIME()
        ok = ctypes.windll.kernel32.GetSystemTimes(
            ctypes.byref(idle), ctypes.byref(kernel), ctypes.byref(user)
        )
        if not ok:
            return (0, 0, 0)
        return (_filetime_to_int(idle), _filetime_to_int(kernel), _filetime_to_int(user))

    def sample_percent(self, warmup_sec: float = 0.2) -> float:
        """采样当前 CPU 总体使用率百分比；首次调用时自动进行短窗口基准测量。"""
        if self._prev is None:
            self._prev = self._reader()
            if warmup_sec > 0:
                time.sleep(warmup_sec)
            else:
                return 0.0
        curr = self._reader()
        idle_diff = curr[0] - self._prev[0]
        kernel_diff = curr[1] - self._prev[1]
        user_diff = curr[2] - self._prev[2]
        self._prev = curr
        # Windows GetSystemTimes 中 kernel 时间已包含 idle 时间
        total = kernel_diff + user_diff
        if total <= 0:
            return 0.0
        busy = max(0, total - idle_diff)
        pct = (busy * 100.0) / float(total)
        return round(max(0.0, min(100.0, pct)), 1)


def sample_memory() -> Dict[str, float]:
    """读取主机物理内存使用量与占用百分比。"""
    if os.name != "nt":
        return {"ram_used_gb": 0.0, "ram_total_gb": 0.0, "ram_pct": 0.0}
    stat = _MEMORYSTATUSEX()
    stat.dwLength = ctypes.sizeof(_MEMORYSTATUSEX)
    if not ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(stat)):
        return {"ram_used_gb": 0.0, "ram_total_gb": 0.0, "ram_pct": 0.0}
    total_gb = stat.ullTotalPhys / (1024.0 ** 3)
    avail_gb = stat.ullAvailPhys / (1024.0 ** 3)
    used_gb = max(0.0, total_gb - avail_gb)
    pct = (used_gb * 100.0 / total_gb) if total_gb > 0 else 0.0
    return {
        "ram_used_gb": round(used_gb, 1),
        "ram_total_gb": round(total_gb, 1),
        "ram_pct": round(max(0.0, min(100.0, pct)), 1),
    }


def sample_battery() -> Dict[str, Any]:
    """读取电池电量与交流电源接入状态。"""
    if os.name != "nt":
        return {"battery_pct": -1, "ac_online": True}
    status = _SYSTEM_POWER_STATUS()
    if not ctypes.windll.kernel32.GetSystemPowerStatus(ctypes.byref(status)):
        return {"battery_pct": -1, "ac_online": True}
    pct = int(status.BatteryLifePercent)
    if pct == 255 or pct > 100:
        pct = -1
    return {
        "battery_pct": pct,
        "ac_online": status.ACLineStatus == 1,
    }


def parse_nvidia_smi_line(line: str) -> Optional[Dict[str, Any]]:
    """解析 nvidia-smi 单行 CSV 输出为标准化字典。"""
    parts = [part.strip() for part in (line or "").split(",")]
    if len(parts) < 6:
        return None

    def to_float(raw: str, default: float = 0.0) -> float:
        if raw in ("", "[N/A]", "N/A", "[Not Supported]"):
            return default
        try:
            return float(raw)
        except ValueError:
            return default

    vram_used_mib = to_float(parts[3], 0.0)
    vram_total_mib = to_float(parts[4], 0.0)
    return {
        "gpu_available": True,
        "gpu_name": shorten_gpu_name(parts[0]),
        "gpu_pct": round(max(0.0, min(100.0, to_float(parts[1], 0.0))), 1),
        "gpu_temp_c": round(to_float(parts[2], 0.0), 1),
        "gpu_vram_used_gb": round(vram_used_mib / 1024.0, 2),
        "gpu_vram_total_gb": round(vram_total_mib / 1024.0, 2),
        "gpu_power_w": round(to_float(parts[5], 0.0), 1),
    }


class GpuSampler:
    """基于 nvidia-smi CLI 的 NVIDIA 显卡指标采集器。"""

    def __init__(self, runner: Optional[Callable[..., Any]] = None):
        self._runner = runner
        self._exe = self._find_nvidia_smi()

    @staticmethod
    def _find_nvidia_smi() -> Optional[str]:
        found = shutil.which("nvidia-smi")
        if found:
            return found
        fallback = Path(r"C:\Windows\System32\nvidia-smi.exe")
        return str(fallback) if fallback.exists() else None

    def sample(self) -> Dict[str, Any]:
        empty = {
            "gpu_available": False,
            "gpu_name": "No GPU",
            "gpu_pct": 0.0,
            "gpu_temp_c": 0.0,
            "gpu_vram_used_gb": 0.0,
            "gpu_vram_total_gb": 0.0,
            "gpu_power_w": 0.0,
        }
        if not self._exe and self._runner is None:
            return empty
        cmd = [
            self._exe or "nvidia-smi",
            "--query-gpu=name,utilization.gpu,temperature.gpu,memory.used,memory.total,power.draw",
            "--format=csv,noheader,nounits",
        ]
        try:
            if self._runner is not None:
                stdout = str(self._runner(cmd))
            else:
                res = subprocess.run(
                    cmd,
                    capture_output=True,
                    text=True,
                    timeout=2.0,
                    creationflags=CREATE_NO_WINDOW,
                )
                if res.returncode != 0:
                    return empty
                stdout = res.stdout
            for line in stdout.splitlines():
                parsed = parse_nvidia_smi_line(line)
                if parsed:
                    return parsed
        except (OSError, subprocess.SubprocessError):
            return empty
        return empty


class NetworkSampler:
    """基于 Win32 GetIfTable 的去重物理网卡速率采集器（KB/s）。"""

    _EXCLUDED_DESC_TOKENS = ("filter", "qos", "wfp", "virtual", "loopback", "kernel debug", "npcap")

    def __init__(self, reader: Optional[Callable[[], Tuple[int, int]]] = None):
        self._reader = reader or self._win32_read_totals
        self._prev_bytes: Optional[Tuple[int, int]] = None
        self._prev_time: Optional[float] = None

    @classmethod
    def _is_physical_candidate(cls, if_type: int, oper_status: int, descr: str, phys_len: int) -> bool:
        if if_type not in (6, 71):  # 6=以太网, 71=Wi-Fi
            return False
        if oper_status == 0 or phys_len <= 0:
            return False
        low = descr.lower()
        return not any(tok in low for tok in cls._EXCLUDED_DESC_TOKENS)

    @classmethod
    def _win32_read_totals(cls) -> Tuple[int, int]:
        if os.name != "nt":
            return (0, 0)
        iphlpapi = ctypes.windll.iphlpapi
        size = wintypes.DWORD(0)
        # 122 = ERROR_INSUFFICIENT_BUFFER
        iphlpapi.GetIfTable(None, ctypes.byref(size), False)
        if size.value <= 4:
            return (0, 0)
        buf = (ctypes.c_ubyte * size.value)()
        ret = iphlpapi.GetIfTable(buf, ctypes.byref(size), False)
        if ret != 0:
            return (0, 0)

        num_entries = ctypes.c_uint32.from_buffer(buf, 0).value
        row_size = ctypes.sizeof(_MIB_IFROW)
        by_mac: Dict[Tuple[int, bytes], Tuple[int, int]] = {}
        offset = 4
        for idx in range(num_entries):
            if offset + row_size > size.value:
                break
            row = _MIB_IFROW.from_buffer(buf, offset)
            offset += row_size
            descr_len = min(int(row.dwDescrLen), 256)
            descr = bytes(row.bDescr[:descr_len]).rstrip(b"\x00").decode("ascii", errors="ignore")
            phys_len = min(int(row.dwPhysAddrLen), 8)
            if not cls._is_physical_candidate(int(row.dwType), int(row.dwOperStatus), descr, phys_len):
                continue
            mac_key = (int(row.dwType), bytes(row.bPhysAddr[:phys_len]))
            in_oct = int(row.dwInOctets)
            out_oct = int(row.dwOutOctets)
            prev_in, prev_out = by_mac.get(mac_key, (0, 0))
            # 按物理 MAC 去重取最大流量计数，避免同一块物理网卡下的过滤驱动翻倍统计
            by_mac[mac_key] = (max(prev_in, in_oct), max(prev_out, out_oct))
        total_in = sum(val[0] for val in by_mac.values())
        total_out = sum(val[1] for val in by_mac.values())
        return (total_in, total_out)

    def sample_kbps(self, now: Optional[float] = None) -> Tuple[float, float]:
        """返回自上次采样以来的 (下行 KB/s, 上行 KB/s)。"""
        ts = time.monotonic() if now is None else now
        rx_total, tx_total = self._reader()
        if self._prev_bytes is None or self._prev_time is None:
            self._prev_bytes = (rx_total, tx_total)
            self._prev_time = ts
            return (0.0, 0.0)
        elapsed = ts - self._prev_time
        if elapsed <= 0.05:
            return (0.0, 0.0)
        rx_delta = max(0, rx_total - self._prev_bytes[0])
        tx_delta = max(0, tx_total - self._prev_bytes[1])
        self._prev_bytes = (rx_total, tx_total)
        self._prev_time = ts
        return (
            round(rx_delta / 1024.0 / elapsed, 1),
            round(tx_delta / 1024.0 / elapsed, 1),
        )


def parse_thermal_millic(raw_text: str) -> Optional[float]:
    """解析 SSH 返回体中的 `LX04_THERMAL=57000` 为摄氏度浮点数。"""
    match = THERMAL_RE.search(raw_text or "")
    if not match:
        return None
    val = int(match.group(1))
    if val <= 0:
        return None
    temp_c = val / 1000.0 if val > 200 else float(val)
    return round(temp_c, 1)


def parse_broadcast_ack(raw_text: str, stream: str, seq: int) -> bool:
    """校验广播返回中是否包含与当前序列号严格匹配的 accepted 回执。"""
    for m in ACCEPTED_RE.finditer(raw_text or ""):
        if m.group(1) == stream and int(m.group(2)) == seq:
            return True
    return False


class HostMetricsCollector:
    """汇总全部主机指标并拼装为标准监控载荷。"""

    def __init__(self, source: str = "lx04-pcmonitor-bridge", stream: str = "lx04-pcmonitor-v1"):
        self.source = source
        self.stream = stream
        self.host_name = socket.gethostname()[:20] or "Windows-PC"
        self.cpu_name = read_cpu_short_name()
        self.cpu = CpuSampler()
        self.gpu = GpuSampler()
        self.net = NetworkSampler()

    def collect(self, seq: int, lx04_temp_c: float = 0.0, warmup_cpu_sec: float = 0.2) -> Dict[str, Any]:
        if warmup_cpu_sec > 0:
            self.net.sample_kbps()
        cpu_pct = self.cpu.sample_percent(warmup_sec=warmup_cpu_sec)
        mem = sample_memory()
        gpu = self.gpu.sample()
        bat = sample_battery()
        rx_kbps, tx_kbps = self.net.sample_kbps()
        return {
            "source": self.source,
            "stream": self.stream,
            "sequence": int(seq),
            "sent_ms": int(time.time() * 1000),
            "host_name": self.host_name,
            "cpu_name": self.cpu_name,
            "cpu_pct": cpu_pct,
            "ram_used_gb": mem["ram_used_gb"],
            "ram_total_gb": mem["ram_total_gb"],
            "ram_pct": mem["ram_pct"],
            "gpu_available": gpu["gpu_available"],
            "gpu_name": gpu["gpu_name"],
            "gpu_pct": gpu["gpu_pct"],
            "gpu_temp_c": gpu["gpu_temp_c"],
            "gpu_vram_used_gb": gpu["gpu_vram_used_gb"],
            "gpu_vram_total_gb": gpu["gpu_vram_total_gb"],
            "gpu_power_w": gpu["gpu_power_w"],
            "net_rx_kbps": rx_kbps,
            "net_tx_kbps": tx_kbps,
            "battery_pct": bat["battery_pct"],
            "ac_online": bat["ac_online"],
            "lx04_temp_c": round(lx04_temp_c, 1) if lx04_temp_c > 0 else 0.0,
        }


class PersistentSshSender:
    """持久化 Dropbear SSH 会话广播发送器，附带设备温控数值回传。"""

    def __init__(self, ssh_config: Path, ssh_host: str, receiver: str, action: str, stream: str):
        self.ssh_config = ssh_config
        self.ssh_host = ssh_host
        self.receiver = receiver
        self.action = action
        self.stream = stream
        self._proc: Optional[subprocess.Popen] = None
        self.last_lx04_temp_c: float = 0.0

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

    def send_payload(self, payload: Dict[str, Any]) -> Tuple[bool, str]:
        raw_json = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        b64 = base64.urlsafe_b64encode(raw_json.encode("utf-8")).decode("ascii")
        if not BASE64_RE.fullmatch(b64) or len(b64) >= 8192:
            return (False, "invalid_or_oversized_payload")

        script = (
            f"p='{b64}'; "
            'printf \'%s\' "$p" | grep -Eq \'^[A-Za-z0-9_=-]+$\' && [ ${#p} -lt 8192 ] && '
            "{ T=$(cat /sys/class/thermal/thermal_zone0/temp 2>/dev/null || echo 0); "
            '[ "$T" = "0" ] && T=$(cat /sys/class/thermal/thermal_zone1/temp 2>/dev/null || echo 0); '
            'echo "LX04_THERMAL=$T"; '
            f'am broadcast --include-stopped-packages -n {self.receiver} -a {self.action} --es payload_b64 "$p"; '
            "}; printf '\\nLX04-END\\n'\n"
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
            temp_c = parse_thermal_millic(output)
            if temp_c is not None:
                self.last_lx04_temp_c = temp_c
            seq = int(payload["sequence"])
            if parse_broadcast_ack(output, self.stream, seq):
                return (True, "ok")
            if "Broadcast completed" in output:
                return (False, "missing_receiver_ack")
            return (False, output.strip()[:160] or "no_ack")
        except (OSError, ConnectionError, ValueError) as exc:
            self.close()
            return (False, str(exc))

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


def write_json_atomic(path: Path, data: Dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp.replace(path)


class SingleInstanceLock:
    """利用 Windows msvcrt 文件锁防止同时运行多个硬件监控桥接实例。"""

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
    parser = argparse.ArgumentParser(description="LX04 PC 硬件监控实时桥接")
    parser.add_argument(
        "--config",
        default=str(Path(__file__).resolve().parent / "config.json"),
        help="配置文件路径",
    )
    parser.add_argument("--dry-run", action="store_true", help="仅本地采样一次并输出 JSON")
    args = parser.parse_args(argv)

    cfg_path = Path(args.config).resolve()
    cfg = resolve_config(cfg_path)
    runtime_dir = cfg_path.parent / "runtime"
    collector = HostMetricsCollector(
        source=cfg.get("source", "lx04-pcmonitor-bridge"),
        stream=cfg.get("stream", "lx04-pcmonitor-v1"),
    )

    if args.dry_run:
        snap = collector.collect(seq=1, lx04_temp_c=0.0, warmup_cpu_sec=0.25)
        write_json_atomic(runtime_dir / "current.json", snap)
        print(json.dumps(snap, ensure_ascii=False, indent=2))
        return 0

    lock = SingleInstanceLock(runtime_dir / "bridge.lock")
    if not lock.acquire():
        sys.stderr.write("monitor bridge 已在运行中，拒绝重复启动。\n")
        return 1

    write_json_atomic(runtime_dir / "bridge.pid", {"pid": os.getpid(), "started_at": int(time.time())})
    sender = PersistentSshSender(
        ssh_config=Path(cfg["ssh_config_resolved"]),
        ssh_host=cfg.get("ssh_host", "lx04"),
        receiver=cfg.get("receiver_component", "io.lx04.pcmonitor/.MonitorReceiver"),
        action=cfg.get("action", "io.lx04.pcmonitor.ACTION_UPDATE"),
        stream=cfg.get("stream", "lx04-pcmonitor-v1"),
    )

    seq = 1
    interval = max(0.8, float(cfg.get("interval_sec", DEFAULT_INTERVAL_SEC)))
    fail_streak = 0
    try:
        while True:
            t0 = time.monotonic()
            _hb_beat("monitor", seq=seq, ok=None if seq == 1 else (fail_streak == 0))
            snap = collector.collect(
                seq=seq,
                lx04_temp_c=sender.last_lx04_temp_c,
                warmup_cpu_sec=0.15 if seq == 1 else 0.0,
            )
            ok, reason = sender.send_payload(snap)
            if ok:
                fail_streak = 0
            else:
                fail_streak += 1
                if fail_streak >= 3 and maybe_heal_ssh is not None:
                    if maybe_heal_ssh(Path(cfg["ssh_config_resolved"])):
                        sender.close()
                        fail_streak = 0
            # 若本轮回传了最新的温度，先记录到 current.json 以便本地查看
            if sender.last_lx04_temp_c > 0:
                snap["lx04_temp_c"] = sender.last_lx04_temp_c
            write_json_atomic(runtime_dir / "current.json", snap)
            write_json_atomic(
                runtime_dir / "connection.json",
                {
                    "connected": ok,
                    "sequence": seq,
                    "reason": reason,
                    "transport": "ssh",
                    "lx04_temp_c": snap["lx04_temp_c"],
                    "updated_at": int(time.time()),
                },
            )
            seq += 1
            elapsed = time.monotonic() - t0
            sleep_sec = max(0.2, interval - elapsed)
            time.sleep(sleep_sec)
    except KeyboardInterrupt:
        return 0
    finally:
        sender.close()
        lock.release()


if __name__ == "__main__":
    raise SystemExit(main())
