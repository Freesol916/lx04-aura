"""编译产物 lx04-pcmonitor.apk 安装脚本（自动清理残留临时包并校验 SHA-256）。"""

from __future__ import annotations

import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
CONFIG_PATH = BASE_DIR / "config.json"
DEFAULT_APK = BASE_DIR / "build" / "lx04-pcmonitor.apk"


def load_config() -> dict:
    raw = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    ssh_raw = os.path.expandvars(raw.get("ssh_config_path", "../ssh/config"))
    ssh_path = Path(ssh_raw)
    if not ssh_path.is_absolute():
        ssh_path = (BASE_DIR / ssh_path).resolve()
    raw["ssh_config_resolved"] = str(ssh_path)
    return raw


def run_ssh(cfg: dict, remote_cmd: str) -> subprocess.CompletedProcess:
    return subprocess.run(
        ["ssh", "-F", cfg["ssh_config_resolved"], cfg.get("ssh_host", "lx04"), remote_cmd],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=120,
    )


def install_apk(apk_path: Path) -> int:
    if not apk_path.exists():
        print(f"找不到 APK: {apk_path}", file=sys.stderr)
        return 1
    cfg = load_config()
    pkg = cfg.get("package_name", "io.lx04.pcmonitor")
    local_sha = hashlib.sha256(apk_path.read_bytes()).hexdigest().lower()

    print("[1/3] 清理音箱 /data/app 残留临时目录...")
    run_ssh(cfg, "rm -rf /data/app/vmdl*.tmp")

    print(f"[2/3] 通过持久化 SSH 流式安装 {apk_path.name} ({apk_path.stat().st_size} bytes)...")
    size = apk_path.stat().st_size
    with apk_path.open("rb") as fp:
        proc = subprocess.run(
            ["ssh", "-F", cfg["ssh_config_resolved"], cfg.get("ssh_host", "lx04"), f"pm install -r -S {size}"],
            stdin=fp,
            capture_output=True,
            timeout=120,
        )
    out = proc.stdout.decode("utf-8", errors="replace") + proc.stderr.decode("utf-8", errors="replace")
    print(out.strip())
    if proc.returncode != 0 or "Success" not in out:
        print("安装失败。", file=sys.stderr)
        return 1

    print("[3/3] 校对设备端 APK SHA-256...")
    verify = run_ssh(cfg, f"p=$(pm path {pkg} | head -n 1 | cut -d: -f2); sha256sum \"$p\"")
    remote_line = verify.stdout.strip()
    print(f"设备端校验: {remote_line}")
    if local_sha not in remote_line.lower():
        print(f"SHA-256 不一致！本地={local_sha}", file=sys.stderr)
        return 1
    print("SHA-256 一致，安装验收通过。")
    return 0


if __name__ == "__main__":
    apk = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else DEFAULT_APK
    raise SystemExit(install_apk(apk))
