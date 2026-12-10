"""Install the signed APK using the pinned SSH link, with a remote hash check."""
import argparse
import hashlib
import json
import pathlib
import re
import subprocess
import time

ROOT = pathlib.Path(__file__).resolve().parent


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", type=pathlib.Path, default=ROOT / "bridge/config.json")
    args = parser.parse_args()
    settings = json.loads(args.config.read_text(encoding="utf-8-sig"))
    config = settings["ssh"]
    apk = ROOT / "build/lx04-codex-pet.apk"
    apk_size = apk.stat().st_size
    with apk.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
    prefix = [config.get("executable", "ssh"), "-F", config["config"], "-T", "-o", "BatchMode=yes",
               "-o", "ConnectTimeout=5", config.get("host", "lx04")]
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    # Verify the pinned SSH endpoint and clean stale temporary install dirs left by aborted runs.
    subprocess.run(prefix + ["true"], check=True, timeout=8, capture_output=True, creationflags=flags)
    subprocess.run(prefix + ["rm -rf /data/app/vmdl*.tmp"], timeout=10, capture_output=True, creationflags=flags)
    installed = False
    started = time.monotonic()
    try:
        text = pathlib.Path(config["config"]).read_text(encoding="utf-8-sig")
        endpoint = re.search(r"(?m)^\s*HostName\s+(\S+)", text).group(1) + ":5555"
        adb = settings["adb"]
        subprocess.run([adb, "connect", endpoint], timeout=6, capture_output=True, creationflags=flags)
        identity = subprocess.run([adb, "-s", endpoint, "shell", "getprop ro.serialno"],
            timeout=6, capture_output=True, creationflags=flags)
        if identity.returncode == 0 and identity.stdout.decode().strip() == settings["serial"]:
            print(f"Streaming {apk_size / 1048576:.1f} MiB signed APK over LAN (may take 1-5 min over Wi-Fi)...", flush=True)
            result = subprocess.run([adb, "-s", endpoint, "install", "--streaming", "-r", str(apk)],
                timeout=600, capture_output=True, creationflags=flags)
            installed = result.returncode == 0 and b"Success" in result.stdout
            if not installed:
                err = (result.stderr or result.stdout or b"").decode("utf-8", "replace").strip()
                print(f"LAN ADB streaming failed ({err[-200:]}); falling back to SSH pm install...", flush=True)
    except (OSError, subprocess.TimeoutExpired):
        pass
    if not installed:
        # Stream directly into PackageInstaller; keeping another 126MiB in /data/local/tmp
        # can prevent updates on the LX04's small data partition.
        print(f"Streaming {apk_size / 1048576:.1f} MiB signed APK via SSH pm install...", flush=True)
        command = prefix + ["pm install -r -S " + str(apk_size)]
        with apk.open("rb") as source:
            result = subprocess.run(command, stdin=source, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                timeout=600, creationflags=flags)
        if result.returncode or b"Success" not in result.stdout:
            err = (result.stderr or result.stdout or b"").decode("utf-8", "replace").strip()
            raise RuntimeError("Streaming package installation failed: " + err[-240:])
    remote = 'p=$(pm path io.lx04.codexpet | head -n 1 | cut -d : -f 2); sha256sum "$p"'
    verified = subprocess.check_output(prefix + [remote], timeout=20, creationflags=flags).decode().split()[0]
    if verified != digest:
        raise RuntimeError("Installed APK does not match its local SHA-256")
    print(f"Signed pet APK installed over LAN in {time.monotonic() - started:.1f}s; SHA-256 verified over SSH.")


if __name__ == "__main__":
    main()
