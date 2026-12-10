"""Break only this pet link, then verify resident recovery without a launcher or USB."""
import json
import pathlib
import subprocess
import sys
import time

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "pet/bridge"))
from link import run, set_ssh_host, ssh_host


def main():
    config = json.loads((ROOT / "pet/bridge/config.json").read_text(encoding="utf-8-sig"))
    status_path = ROOT / "pet/bridge/runtime/connection.json"
    before = json.loads(status_path.read_text(encoding="utf-8"))
    assert before["connected"] and before["bridge_version"] >= 3
    good_address = ssh_host(config)
    endpoint = good_address + ":5555"
    adb = config["adb"]
    assert run([adb, "-s", endpoint, "shell", "getprop ro.serialno"]).stdout.decode().strip() == config["serial"]
    started = time.monotonic()
    last_success_preserved = False
    restored = False
    try:
        # Model a changed address and a stopped service. Other apps stay untouched.
        set_ssh_host(config, "10.19.138.204")
        result = run([adb, "-s", endpoint, "shell", "/system/bin/sh /data/local/lx04-ssh/stop.sh"])
        assert result.returncode == 0
        ps = ("Get-CimInstance Win32_Process -Filter \"ParentProcessId=" + str(before["pid"]) +
              " AND Name='ssh.exe'\" | ForEach-Object { Stop-Process -Id $_.ProcessId }")
        subprocess.run(["powershell.exe", "-NoProfile", "-Command", ps], check=True,
                       creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        cutoff = int(time.time()*1000)
        while time.monotonic()-started < 90:
            status = json.loads(status_path.read_text(encoding="utf-8"))
            if not status["connected"] and status["last_success_ms"] > 0:
                last_success_preserved = True
            if (status["connected"] and status["sent_ms"] > cutoff and
                    status["connection_count"] > before["connection_count"] and ssh_host(config) == good_address):
                assert status["pid"] == before["pid"] and status["stream"] == before["stream"]
                restored = True
                break
            time.sleep(.5)
        assert restored, "Resident bridge did not recover the stopped service and stale address"
        record = {"recovered_without_manual_start":True, "stale_ip_replaced":True,
                  "ssh_service_restored":True, "same_resident_process":True,
                  "last_success_retained_during_failure":last_success_preserved,
                  "usb_used":False, "elapsed_seconds":round(time.monotonic()-started,1)}
        (ROOT / "artifacts/codex-pet-v2-recovery.json").write_text(json.dumps(record,indent=2),encoding="utf-8")
        print(json.dumps(record,indent=2))
    finally:
        if not restored:
            set_ssh_host(config, good_address)
            run([adb, "-s", endpoint, "shell", "/system/bin/sh /data/local/lx04-ssh/start.sh"])


if __name__ == "__main__":
    main()
