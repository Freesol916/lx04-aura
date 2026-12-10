"""Real-device SSH delivery and recovery check; stop the normal bridge first."""
import json
import pathlib
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "pet" / "bridge"))
from bridge import Bridge


def main():
    config = json.loads((ROOT / "pet/bridge/config.json").read_text(encoding="utf-8-sig"))
    if config.get("transport") != "ssh":
        raise RuntimeError("Configure the SSH bridge first")
    # Neither the device serial nor an ADB executable is usable during this check.
    config["adb"] = str(ROOT / "artifacts" / "ADB-INTENTIONALLY-ABSENT.exe")
    config["serial"] = "NO-USB-DEVICE"
    runtime = ROOT / "artifacts" / "wifi-check-runtime"
    runtime.mkdir(parents=True, exist_ok=True)
    real_ssh_config = pathlib.Path(config["ssh"]["config"])
    ssh_text = real_ssh_config.read_text(encoding="utf-8-sig")
    test_ssh_config = runtime / "ssh-config"
    test_ssh_config.write_text(ssh_text, encoding="utf-8")
    config["ssh"]["config"] = str(test_ssh_config)
    bridge = Bridge(config, runtime)

    def received():
        args = [config["ssh"]["executable"], "-F", str(real_ssh_config), "-T", "-o", "BatchMode=yes",
                "lx04", "cat /data/data/io.lx04.codexpet/shared_prefs/codex-state.xml"]
        for _ in range(12):
            result = subprocess.run(args, capture_output=True, check=True, timeout=8,
                                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            prefs = ET.fromstring(result.stdout)
            values = {item.get("name"): item.text if item.tag == "string" else item.get("value") for item in prefs}
            if values.get("stream") == bridge.stream and int(values.get("sequence", -1)) == bridge.sequence:
                snapshot = json.loads(values["snapshot"])
                assert snapshot["source"] == "codex-local-events"
                return snapshot
            time.sleep(.15)
        raise AssertionError("Device did not persist the delivered SSH state")

    try:
        bridge.run(once=True)
        initial = received()
        assert initial["session_id"], "Expected a real Codex session"
        assert not pathlib.Path(config["adb"]).exists()
        # Break only this check's SSH destination; the device service stays untouched.
        offline_text = re.sub(r"(?m)^\s*HostName\s+.*$", "    HostName 127.0.0.1", ssh_text)
        offline_text = re.sub(r"(?m)^\s*Port\s+.*$", "    Port 1", offline_text)
        bridge.transport.close()
        test_ssh_config.write_text(offline_text, encoding="utf-8")
        try:
            bridge.run(once=True)
        except RuntimeError:
            pass
        else:
            raise AssertionError("Deliberately unreachable SSH destination unexpectedly succeeded")
        assert not json.loads((runtime / "connection.json").read_text())["connected"]
        test_ssh_config.write_text(ssh_text, encoding="utf-8")
        bridge.run(once=True)
        restored = received()
        status = json.loads((runtime / "connection.json").read_text())
        assert status["connected"] and status["transport"] == "ssh"
        record = {"transport":"ssh", "adb_unavailable": True, "real_codex_state_received":True,
                  "failed_connection_detected":True, "delivery_recovered":True,
                  "same_stream_after_recovery":status["stream"] == bridge.stream,
                  "session_id":restored["session_id"], "state":restored["state"],
                  "checked_ms":int(time.time()*1000)}
        (ROOT / "artifacts/codex-pet-wifi-check.json").write_text(json.dumps(record, indent=2), encoding="utf-8")
        print(json.dumps(record, indent=2))
    finally:
        bridge.close()
        test_ssh_config.write_text(ssh_text, encoding="utf-8")


if __name__ == "__main__":
    main()
