"""LX04 无线 SSH 断线共享自愈模块（供各后台桥接复用）。"""

from __future__ import annotations

import os
import re
import subprocess
import time
from pathlib import Path
from typing import Optional, Tuple

CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0
_HOSTNAME_RE = re.compile(r"(?m)^\s*HostName\s+(\S+)")
_SERIAL_RE = re.compile(r"(?m)^\$script:LX04Serial\s*=\s*'([^']+)'")
_ADB_RE = re.compile(r"(?m)^\$script:LX04Adb\s*=\s*'([^']+)'")


def _root_dir() -> Path:
    return Path(__file__).resolve().parent


def _resolve_device_params(ssh_config_path: Path) -> Tuple[str, str, str, Path]:
    root = _root_dir()
    host_ip = ""
    if ssh_config_path.exists():
        m = _HOSTNAME_RE.search(ssh_config_path.read_text(encoding="utf-8-sig", errors="replace"))
        if m:
            host_ip = m.group(1).strip()

    serial = ""
    local_ps1 = root / "LX04.Local.ps1"
    if local_ps1.exists():
        m = _SERIAL_RE.search(local_ps1.read_text(encoding="utf-8-sig", errors="replace"))
        if m:
            serial = m.group(1).strip()

    adb_path = str(Path.home() / ".codex" / "toolchains" / "android-sdk" / "platform-tools" / "adb.exe")
    common_ps1 = root / "LX04.Common.ps1"
    if common_ps1.exists():
        text = common_ps1.read_text(encoding="utf-8-sig", errors="replace")
        m = _ADB_RE.search(text)
        if m:
            raw = m.group(1).strip()
            raw = raw.replace("$env:USERPROFILE", str(Path.home()))
            if Path(raw).exists():
                adb_path = raw
    if not Path(adb_path).exists():
        adb_path = "adb"

    return (host_ip, serial, adb_path, root / "ssh" / "known_hosts")


def maybe_heal_ssh(ssh_config_path: Path, cooldown_sec: float = 25.0) -> bool:
    """在连续 SSH 失败时安全自愈音箱 Dropbear 服务；通过文件时间戳全局冷却防并发冲击。"""
    root = _root_dir()
    runtime_dir = root / "ssh" / ".heal"
    runtime_dir.mkdir(parents=True, exist_ok=True)
    stamp_file = runtime_dir / "last_heal.txt"
    now = time.time()
    try:
        if stamp_file.exists():
            last = float(stamp_file.read_text(encoding="utf-8").strip() or "0")
            if now - last < cooldown_sec:
                return False
        stamp_file.write_text(f"{now:.3f}", encoding="utf-8")
    except OSError:
        pass

    host_ip, serial, adb_exe, known_hosts = _resolve_device_params(ssh_config_path)
    if host_ip and serial:
        endpoint = f"{host_ip}:5555"
        try:
            subprocess.run([adb_exe, "connect", endpoint], timeout=6, capture_output=True, creationflags=CREATE_NO_WINDOW)
            sn = subprocess.run(
                [adb_exe, "-s", endpoint, "shell", "getprop ro.serialno"],
                timeout=6, capture_output=True, text=True, encoding="utf-8", errors="replace",
                creationflags=CREATE_NO_WINDOW,
            )
            if sn.returncode == 0 and sn.stdout.strip() == serial:
                key_chk = subprocess.run(
                    [adb_exe, "-s", endpoint, "shell", "/data/local/lx04-ssh/dropbearkey -y -f /data/local/lx04-ssh/host_ed25519_key"],
                    timeout=6, capture_output=True, text=True, encoding="utf-8", errors="replace",
                    creationflags=CREATE_NO_WINDOW,
                )
                remote_pub = ""
                for line in (key_chk.stdout or "").splitlines():
                    if line.startswith("ssh-ed25519 "):
                        remote_pub = line.split()[1].strip()
                        break
                pinned_text = known_hosts.read_text(encoding="utf-8", errors="replace") if known_hosts.exists() else ""
                if remote_pub and remote_pub in pinned_text:
                    res = subprocess.run(
                        [adb_exe, "-s", endpoint, "shell", "/system/bin/sh /data/local/lx04-ssh/start.sh"],
                        timeout=12, capture_output=True, text=True, encoding="utf-8", errors="replace",
                        creationflags=CREATE_NO_WINDOW,
                    )
                    if res.returncode == 0:
                        return True
        except (OSError, subprocess.SubprocessError):
            pass

    # 若 5555 不可达（可能音箱换了局域网 IP），调用 pet 恢复工具重扫并更新 ssh/config
    pet_bridge = root / "pet" / "bridge" / "bridge.py"
    pet_cfg = root / "pet" / "bridge" / "config.json"
    if pet_bridge.exists() and pet_cfg.exists():
        try:
            res = subprocess.run(
                ["python", str(pet_bridge), "--config", str(pet_cfg), "--recover"],
                timeout=20, capture_output=True, text=True, encoding="utf-8", errors="replace",
                creationflags=CREATE_NO_WINDOW,
            )
            return res.returncode == 0
        except (OSError, subprocess.SubprocessError):
            pass
    return False
