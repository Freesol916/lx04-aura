"""编译产物 lx04-focusclock.apk 无线安装脚本（清理残留并校对 SHA-256）。"""

from __future__ import annotations

import hashlib
import subprocess
import sys
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
SSH_CONFIG = (BASE_DIR.parent / "ssh" / "config").resolve()
DEFAULT_APK = BASE_DIR / "build" / "lx04-focusclock.apk"
PKG_NAME = "io.lx04.focusclock"


def run_ssh(remote_cmd: str) -> subprocess.CompletedProcess:
    return subprocess.run(
        ["ssh", "-F", str(SSH_CONFIG), "lx04", remote_cmd],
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
    local_sha = hashlib.sha256(apk_path.read_bytes()).hexdigest().lower()

    print("[1/3] 清理音箱 /data/app 残留临时目录...")
    run_ssh("rm -rf /data/app/vmdl*.tmp")

    print(f"[2/3] 通过持久化 SSH 流式安装 {apk_path.name} ({apk_path.stat().st_size} bytes)...")
    size = apk_path.stat().st_size
    with apk_path.open("rb") as fp:
        proc = subprocess.run(
            ["ssh", "-F", str(SSH_CONFIG), "lx04", f"pm install -r -S {size}"],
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
    verify = run_ssh(f"p=$(pm path {PKG_NAME} | head -n 1 | cut -d: -f2); sha256sum \"$p\"")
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
