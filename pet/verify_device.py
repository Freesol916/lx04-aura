"""Brief display fixtures, rejection checks and heartbeat timeout on the real LX04.

Stop the live bridge before running; restart it afterwards. Fixtures are labelled
on the screen and never written into Codex's own files.
"""
import base64
import json
import pathlib
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET
import re
import shlex

ROOT = pathlib.Path(__file__).resolve().parent.parent
CONFIG = json.loads((ROOT / "pet/bridge/config.json").read_text(encoding="utf-8-sig"))
STREAM = str(uuid.uuid4())
sequence = 0
PET_PID = ""
SERIAL = CONFIG["serial"]
if CONFIG.get("transport") == "ssh":
    config_text = pathlib.Path(CONFIG["ssh"]["config"]).read_text(encoding="utf-8-sig")
    SERIAL = re.search(r"(?m)^\s*HostName\s+(\S+)", config_text).group(1) + ":5555"
    subprocess.run([CONFIG["adb"], "connect", SERIAL], check=True, capture_output=True, timeout=10)


def adb(*args):
    return subprocess.check_output([CONFIG["adb"], "-s", SERIAL, *args], timeout=15)


def stored():
    root = ET.fromstring(adb("shell", "cat /data/data/io.lx04.codexpet/shared_prefs/codex-state.xml"))
    fields = {e.attrib["name"]: e.text if e.tag == "string" else e.attrib.get("value") for e in root}
    return fields, json.loads(fields["snapshot"])


def send(state, stale=False, clock_offset=0):
    global sequence
    if not stale:
        sequence += 1
    now = int(time.time()*1000) + clock_offset
    payload = {"source":"codex-local-events", "stream":STREAM, "sequence":sequence-1 if stale else sequence,
               "sent_ms":now, "session_id":"display-verification", "turn_id":"test-turn",
               "title":"显示验证", "state":state, "detail":"短暂检查画面，随后恢复真实 Codex 状态",
               "started_ms":now-93000, "updated_ms":now, "active_count":0, "total_count":1, "sessions":[]}
    encoded = base64.urlsafe_b64encode(json.dumps(payload, ensure_ascii=False).encode()).decode()
    adb("shell", "am", "broadcast", "-n", "io.lx04.codexpet/.StateReceiver", "-a", "io.lx04.codexpet.UPDATE", "--es", "payload_b64", encoded)
    time.sleep(.35)
    return stored()


def capture(name):
    activity = adb("shell", "dumpsys activity activities")
    resumed = [line for line in activity.splitlines() if b"mResumedActivity" in line]
    if not any(b"io.lx04.codexpet" in line for line in resumed):
        raise RuntimeError("The pet app is not in the foreground; screen verification interrupted.")
    path = ROOT / "artifacts" / name
    path.write_bytes(adb("exec-out", "screencap", "-p"))


def clips():
    return adb("logcat", "-d", "--pid=" + PET_PID, "-s", "LX04Pet:D")


def choose_action(label):
    adb("shell", "input tap 174 24; sleep 0.8; input tap 391 24; sleep 0.4")
    adb("shell", "input tap 62 412")
    for _ in range(9):
        raw = adb("shell", "uiautomator dump --compressed /sdcard/codexpet-ui.xml >/dev/null; cat /sdcard/codexpet-ui.xml")
        root = ET.fromstring(raw[raw.index(b"<?xml"):])
        for node in root.iter("node"):
            if node.get("text") == label:
                x1,y1,x2,y2=map(int,re.findall(r"\d+",node.get("bounds")))
                adb("shell", f"input tap {(x1+x2)//2} {(y1+y2)//2}")
                time.sleep(.8)
                return
        adb("shell", "input swipe 430 355 430 175 220")
    raise AssertionError("Action not reachable in menu: " + label)


def main():
    global PET_PID, STREAM, sequence
    results = {}
    assert adb("shell", "getprop ro.serialno").decode().strip() == CONFIG["serial"]
    adb("shell", "am force-stop io.lx04.codexpet")
    adb("shell", "am start -W -n io.lx04.codexpet/.MainActivity")
    PET_PID = adb("shell", "pidof io.lx04.codexpet").decode().strip()
    time.sleep(.4)
    _, state = send("working")
    assert state["state"] == "working"
    adb("shell", "input tap 225 250")
    time.sleep(.5)
    adb("shell", "input tap 225 250")
    time.sleep(.5)
    assert b"clip=touch_shy" in clips()
    results["varied_tap_reactions"] = True
    adb("shell", "input tap 225 250; input tap 225 250")
    time.sleep(.6)
    assert b"clip=touch_tickled" in clips()
    capture("codex-pet-v2-tickled.png")
    results["double_tap_tickles"] = True
    choose_action("投喂零食")
    assert b"clip=snack" in clips()
    capture("codex-pet-v2-snack.png")
    send("thinking")
    time.sleep(.6)
    last_clip = [line for line in clips().splitlines() if b"clip=" in line][-1]
    assert b"clip=snack" in last_clip
    results["manual_action_survives_tool_phase_change"] = True
    choose_action("变个魔术")
    assert b"clip=magic" in clips()
    capture("codex-pet-v2-magic.png")
    results["menu_actions_selectable"] = True
    adb("shell", "input swipe 700 330 100 330 250")
    send("thinking")
    capture("codex-pet-clock-phase-check.png")
    _, state = send("waiting")
    assert state["state"] == "waiting"
    capture("codex-pet-waiting-check.png")
    results["waiting_delivery"] = True
    _, state = send("completed")
    assert state["state"] == "completed"
    capture("codex-pet-completed-check.png")
    results["completion_delivery"] = True
    fields, state = send("error", stale=True)
    assert state["state"] == "completed" and int(fields["sequence"]) == sequence
    results["stale_sequence_rejected"] = True
    adb("shell", "am", "broadcast", "-n", "io.lx04.codexpet/.StateReceiver", "-a", "io.lx04.codexpet.UPDATE", "--es", "payload_b64", "invalid-data")
    time.sleep(.2)
    assert stored()[1]["state"] == "completed"
    results["invalid_payload_rejected"] = True
    old_stream, old_sequence = STREAM, sequence
    STREAM, sequence = str(uuid.uuid4()), 0
    fields, state = send("working")
    new_stream = STREAM
    assert fields["stream"] == new_stream
    STREAM, sequence = old_stream, old_sequence+100
    fields, state = send("error")
    assert fields["stream"] == new_stream and state["state"] == "working"
    results["retired_stream_rejected"] = True
    STREAM, sequence = new_stream, 1
    fields, state = send("thinking", clock_offset=-60000)
    assert state["state"] == "thinking" and int(fields["sequence"]) == 2
    results["pc_clock_adjustment_accepted"] = True
    send("completed")
    time.sleep(16)
    capture("codex-pet-offline-check.png")
    results["heartbeat_timeout_captured"] = True
    (ROOT / "artifacts/codex-pet-device-check.json").write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(json.dumps(results))


if __name__ == "__main__":
    previous_tag = adb("shell", "getprop log.tag.LX04Pet").decode().strip()
    try:
        # Xiaomi firmware defaults to info-only logging; scope diagnostics to our tag.
        adb("shell", "setprop log.tag.LX04Pet D")
        main()
    finally:
        adb("shell", "setprop log.tag.LX04Pet " + shlex.quote(previous_tag))
