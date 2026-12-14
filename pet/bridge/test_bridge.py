import base64
import contextlib
import io
import json
import os
import pathlib
import shlex
import subprocess
import sys
import random
import tempfile
import time
import unittest
from unittest.mock import patch
from bridge import AntigravityScanner, Bridge, DeviceTransport, Session, decode_record, infer_agy_workspace_title, infer_session_title
from link import RetryPolicy, NetworkRecovery


def accepted(args, **kwargs):
    remote = shlex.split(args[-1])
    payload = json.loads(base64.urlsafe_b64decode(remote[-1]))
    output = ('Broadcast completed: result=0, data="accepted:' + payload['stream'] + ':' + str(payload['sequence']) + '"\n').encode()
    return subprocess.CompletedProcess(args, 0, output, b'')


def snapshot(**extra):
    return {"stream":"test-stream", "sequence":1, "state":"working", **extra}


def event(typ, turn="t1", ms=1000000, **extra):
    return {"type": "event_msg", "timestamp": ms/1000, "payload": {"type":typ,"turn_id":turn,**extra}}


def tool(typ, call, ms=1001000, **extra):
    return {"type":"response_item","timestamp":ms/1000,"payload":{"type":typ,"call_id":call,**extra}}


class LifecycleTests(unittest.TestCase):
    def test_concurrent_tools_do_not_finish_each_other(self):
        s=Session("s","test");s.apply(event("task_started"))
        s.apply(tool("custom_tool_call","one",name="exec"));s.apply(tool("function_call","two",name="web"))
        s.apply(tool("custom_tool_call_output","one",ms=1002000))
        self.assertTrue(s.active);self.assertEqual(s.state,"working");self.assertEqual(set(s.tools),{"two"})
        s.apply(event("task_complete",ms=1003000));self.assertEqual(s.state,"completed");self.assertFalse(s.active)

    def test_late_old_turn_end_does_not_complete_new_turn(self):
        s=Session("s","test");s.apply(event("task_started"));s.apply(event("task_started",turn="t2",ms=1005000))
        s.apply(event("task_complete",turn="t1",ms=1006000))
        self.assertTrue(s.active);self.assertEqual(s.turn_id,"t2")

    def test_tool_failure_is_recoverable(self):
        s=Session("s","test");s.apply(event("task_started"))
        s.apply(event("item_completed",ms=1002000,item={"type":"CommandExecution","status":"failed"}))
        self.assertTrue(s.active);self.assertNotEqual(s.state,"error")

    def test_interrupt_is_not_success(self):
        s=Session("s","test");s.apply(event("task_started"));s.apply(event("turn_aborted",ms=1002000))
        self.assertEqual(s.state,"paused");self.assertFalse(s.active)

    def test_silence_does_not_finish_active_turn(self):
        s=Session("s","test");s.apply(event("task_started"))
        self.assertEqual(s.view(90000000)["state"],"thinking");self.assertTrue(s.active)

    def test_large_tool_result_metadata_is_enough(self):
        raw=b'{"timestamp":"2026-10-22T17:00:00Z","type":"response_item","payload":{"type":"custom_tool_call_output","call_id":"c1","output":"'+b'x'*(2*1024*1024)
        decoded=decode_record(raw)
        self.assertEqual(decoded["payload"]["call_id"],"c1")
        self.assertNotIn("output",decoded["payload"])


class TransportTests(unittest.TestCase):
    def config(self, folder):
        return {"transport":"ssh", "codex_home":str(folder),
                "ssh":{"executable":"ssh", "config":str(folder / "ssh config"), "host":"lx04", "persistent":False}}

    @patch("bridge.subprocess.run")
    def test_ssh_sends_only_encoded_state_and_never_requires_adb(self, run):
        with tempfile.TemporaryDirectory() as directory:
            transport = DeviceTransport(self.config(pathlib.Path(directory)))
            run.side_effect = accepted
            payload = snapshot(title="小爱音箱 DIY", source="codex-local-events")
            transport.send(payload)
            args = run.call_args.args[0]
            self.assertEqual(args[0], "ssh")
            self.assertIn("BatchMode=yes", args)
            self.assertIn("-F", args)
            remote = shlex.split(args[-1])
            self.assertEqual(remote[:2], ["am", "broadcast"])
            self.assertEqual(json.loads(base64.urlsafe_b64decode(remote[-1])), payload)
            self.assertNotIn(payload["title"], args[-1])
            self.assertEqual(run.call_args.kwargs["stdin"], subprocess.DEVNULL)

    @patch("bridge.subprocess.run")
    def test_ssh_failure_does_not_fall_back_to_usb(self, run):
        with tempfile.TemporaryDirectory() as directory:
            transport = DeviceTransport(self.config(pathlib.Path(directory)))
            run.return_value = subprocess.CompletedProcess([], 255, b"", b"Connection refused")
            with self.assertRaisesRegex(RuntimeError, "ssh"):
                transport.send(snapshot())
            self.assertEqual(run.call_count, 1)

    @patch("bridge.subprocess.run")
    def test_missing_broadcast_ack_and_permission_error_are_failures(self, run):
        with tempfile.TemporaryDirectory() as directory:
            transport = DeviceTransport(self.config(pathlib.Path(directory)))
            for output in (b"", b"SecurityException\nBroadcast completed: result=0"):
                run.return_value = subprocess.CompletedProcess([], 0, output, b"")
                with self.subTest(output=output), self.assertRaises(RuntimeError):
                    transport.send(snapshot())

    @patch("bridge.subprocess.run")
    def test_bridge_recovers_with_same_stream_after_link_failure(self, run):
        with tempfile.TemporaryDirectory() as directory, contextlib.redirect_stdout(io.StringIO()):
            folder = pathlib.Path(directory)
            bridge = Bridge(self.config(folder), folder / "runtime")
            run.return_value = subprocess.CompletedProcess([], 255, b"", b"offline")
            with self.assertRaises(RuntimeError):
                bridge.run(once=True)
            failed = json.loads((bridge.runtime / "connection.json").read_text())
            self.assertFalse(failed["connected"])
            self.assertEqual(bridge.last_sent, 0)
            self.assertFalse((bridge.runtime / "current.json").exists())
            run.side_effect = accepted
            bridge.run(once=True)
            recovered = json.loads((bridge.runtime / "connection.json").read_text())
            self.assertTrue(recovered["connected"])
            self.assertEqual(recovered["stream"], failed["stream"])
            self.assertEqual(recovered["transport"], "ssh")
            self.assertGreater(bridge.last_sent, 0)
            self.assertEqual(run.call_count, 2)

    @patch("bridge.subprocess.run", side_effect=accepted)
    def test_failed_connection_retains_last_confirmed_delivery(self, run):
        with tempfile.TemporaryDirectory() as directory, contextlib.redirect_stdout(io.StringIO()):
            folder = pathlib.Path(directory)
            bridge = Bridge(self.config(folder), folder / "runtime")
            bridge.run(once=True)
            last = bridge.last_success_ms
            run.side_effect = None
            run.return_value = subprocess.CompletedProcess([], 255, b"", b"offline")
            with self.assertRaises(RuntimeError): bridge.run(once=True)
            record = json.loads((bridge.runtime / "connection.json").read_text())
            self.assertEqual(record["last_success_ms"], last)
            self.assertEqual(record["sent_ms"], last)
            self.assertFalse(record["connected"])

    def test_explicit_usb_mode_remains_available(self):
        config = {"transport":"usb", "adb":"adb.exe", "serial":"usb-serial"}
        args = DeviceTransport(config).command("abc=")
        self.assertEqual(args[1:6], ["-s", "usb-serial", "shell", "am", "broadcast"])

    def test_persistent_session_reused_and_bad_ack_closes_it(self):
        stub = '''import sys,json,base64
for line in sys.stdin.buffer:
 p=json.loads(base64.urlsafe_b64decode(line))
 stream="wrong" if p.get("state")=="bad" else p["stream"]
 print('Broadcast completed: result=0, data="accepted:'+stream+':'+str(p["sequence"])+'"',flush=True)
 print("LX04-END",flush=True)
'''
        with tempfile.TemporaryDirectory() as directory:
            config = self.config(pathlib.Path(directory)); config["ssh"]["persistent"] = True
            transport = DeviceTransport(config)
            transport.prefix = [sys.executable, "-u", "-c", stub]
            try:
                transport.send(snapshot())
                first_pid = transport.process.pid
                transport.send(snapshot(sequence=2))
                self.assertEqual(transport.process.pid, first_pid)
                self.assertEqual(transport.connections, 1)
                with self.assertRaisesRegex(RuntimeError, "receiver"):
                    transport.send(snapshot(sequence=3, state="bad"))
                self.assertIsNone(transport.process)
                transport.send(snapshot(sequence=4))
                self.assertEqual(transport.connections, 2)
            finally:
                transport.close()


class RecoveryTests(unittest.TestCase):
    def test_retries_back_off_and_reset_after_success(self):
        policy = RetryPolicy(random.Random(3))
        delays = []
        for _ in range(7):
            policy.failed(100); delays.append(policy.next_attempt-100)
        self.assertGreater(delays[2], delays[1])
        self.assertTrue(all(0 < delay <= 16.5 for delay in delays))
        policy.succeeded()
        self.assertEqual(policy.failures, 0)
        policy.failed(200)
        self.assertLess(policy.next_attempt-200, 2)

    def recovery(self, folder):
        known = folder / "known_hosts"
        known.write_text("lx04-speaker ssh-ed25519 paired-public-key\n", encoding="utf-8")
        config_file = folder / "ssh-config"
        config_file.write_text('Host lx04\n HostName 192.168.1.22\n UserKnownHostsFile "'+known.as_posix()+'"\n', encoding="utf-8")
        return NetworkRecovery({"adb":"adb", "serial":"paired-serial", "ssh":{"config":str(config_file)},
            "recovery":{"enabled":True, "mac":"02:00:00:00:00:01"}})

    @patch("link.run")
    def test_unpaired_device_is_never_modified(self, run):
        with tempfile.TemporaryDirectory() as directory:
            recovery = self.recovery(pathlib.Path(directory))
            run.side_effect = [subprocess.CompletedProcess([],0,b"connected",b""),
                subprocess.CompletedProcess([],0,b"LX04\nanother-serial\n02:00:00:00:00:01\n",b"")]
            self.assertFalse(recovery._paired_endpoint("192.168.1.102"))
            self.assertEqual(run.call_count, 2)
            self.assertNotIn("start.sh", str(run.call_args_list))

    @patch("link.run")
    def test_changed_host_key_is_rejected_before_service_start(self, run):
        with tempfile.TemporaryDirectory() as directory:
            recovery = self.recovery(pathlib.Path(directory))
            run.side_effect = [subprocess.CompletedProcess([],0,b"connected",b""),
                subprocess.CompletedProcess([],0,b"LX04\npaired-serial\n02:00:00:00:00:01\nssh-ed25519 wrong-key\n",b"")]
            self.assertFalse(recovery._paired_endpoint("192.168.1.102"))
            self.assertEqual(run.call_count, 2)

    @patch("link.run")
    def test_address_is_saved_only_after_pinned_ssh_login(self, run):
        with tempfile.TemporaryDirectory() as directory:
            recovery = self.recovery(pathlib.Path(directory))
            good = subprocess.CompletedProcess([],0,b"ok",b"")
            identity = subprocess.CompletedProcess([],0,b"LX04\npaired-serial\n02:00:00:00:00:01\nssh-ed25519 paired-public-key\n",b"")
            run.side_effect = [good, identity, good, subprocess.CompletedProcess([],255,b"",b"untrusted")]
            self.assertFalse(recovery._paired_endpoint("192.168.1.102"))
            config_file = pathlib.Path(recovery.config["ssh"]["config"])
            self.assertIn("192.168.1.22", config_file.read_text())
            run.side_effect = [good, identity, good, good]
            self.assertTrue(recovery._paired_endpoint("192.168.1.102"))
            self.assertIn("192.168.1.102", config_file.read_text())

    def test_resumed_preferred_chat_can_be_older_than_recent_date_folders(self):
        with tempfile.TemporaryDirectory() as directory:
            folder = pathlib.Path(directory); day = folder / "sessions/2000/01/01"; day.mkdir(parents=True)
            session_id = "11111111-1111-1111-1111-111111111111"
            (day / ("rollout-old-"+session_id+".jsonl")).write_text(json.dumps(event("task_started"))+"\n", encoding="utf-8")
            config = {"codex_home":str(folder), "preferred_thread":session_id,"adb":"adb","serial":"s"}
            bridge = Bridge(config, folder / "runtime")
            self.assertEqual(bridge.snapshot()["session_id"], session_id)

    def test_infer_session_title_prefers_alias_then_cwd_basename(self):
        with tempfile.TemporaryDirectory() as directory:
            sid = "22222222-2222-2222-2222-222222222222"
            p = pathlib.Path(directory) / f"rollout-{sid}.jsonl"
            p.write_text(
                json.dumps({"type": "session_meta", "payload": {"cwd": r"D:\work\lx04-diy", "base_instructions": "x" * 24000}}) + "\n",
                encoding="utf-8",
            )
            self.assertEqual(infer_session_title(p, sid, {}), "lx04-diy")
            self.assertEqual(infer_session_title(p, sid, {sid: "自定义项目"}), "自定义项目")

    def test_discover_recent_sessions_beyond_24h_and_empty_dir_stays_idle(self):
        with tempfile.TemporaryDirectory() as directory:
            folder = pathlib.Path(directory)
            empty_bridge = Bridge({"codex_home": str(folder), "adb": "adb", "serial": "s"}, folder / "r1")
            try:
                self.assertEqual(empty_bridge.snapshot()["state"], "idle")
            finally:
                empty_bridge.close()

            day = folder / "sessions/2025/01/01"; day.mkdir(parents=True)
            sid = "33333333-3333-3333-3333-333333333333"
            rollout = day / f"rollout-{sid}.jsonl"
            rollout.write_text(
                json.dumps({"type": "session_meta", "payload": {"cwd": "/home/dev/demo-project"}}) + "\n" +  # path-ok 测试样例
                json.dumps(event("task_complete")) + "\n",
                encoding="utf-8",
            )
            three_days_ago = time.time() - 3 * 86400
            os.utime(rollout, (three_days_ago, three_days_ago))
            bridge = Bridge({"codex_home": str(folder), "adb": "adb", "serial": "s"}, folder / "r2")
            try:
                snap = bridge.snapshot()
                self.assertEqual(snap["session_id"], sid)
                self.assertEqual(snap["title"], "demo-project")
                self.assertEqual(snap["state"], "idle")
            finally:
                bridge.close()

    def test_antigravity_scanner_workspace_and_dual_platform_merge(self):
        import sqlite3
        with tempfile.TemporaryDirectory() as directory:
            folder = pathlib.Path(directory)
            codex_day = folder / "codex/sessions/2026/11/24"
            codex_day.mkdir(parents=True)
            sid = "44444444-4444-4444-4444-444444444444"
            (codex_day / f"rollout-{sid}.jsonl").write_text(
                json.dumps({"type": "session_meta", "payload": {"cwd": r"D:\work\codex-proj"}}) + "\n" +
                json.dumps(event("task_complete", ms=1700000000000)) + "\n",
                encoding="utf-8",
            )

            agy_dir = folder / "agy"
            agy_dir.mkdir(parents=True)
            cid = "aaaa1111-bbbb-2222-cccc-333344445555"
            tr_dir = agy_dir / "brain" / cid / ".system_generated" / "logs"
            tr_dir.mkdir(parents=True)
            (tr_dir / "transcript.jsonl").write_text(
                json.dumps({"step_index": 5, "type": "PLANNER_RESPONSE", "status": "RUNNING", "tool_calls": [{"name": "run_command"}], "content": "SECRET_NEVER_EXPOSE"}) + "\n",
                encoding="utf-8",
            )

            db_path = agy_dir / "conversation_summaries.db"
            conn = sqlite3.connect(str(db_path))
            conn.execute(
                "CREATE TABLE conversation_summaries (conversation_id text PRIMARY KEY, workspace_uris text, status text, not_fully_idle numeric, last_modified_time text, preview text)"
            )
            conn.execute(
                "INSERT INTO conversation_summaries VALUES (?, ?, ?, ?, ?, ?)",
                (cid, '["file:///d%3A/%E6%A1%8C%E9%9D%A2/%E5%B0%8F%E7%88%B1%E9%9F%B3%E7%AE%B1diy"]', "CASCADE_RUN_STATUS_RUNNING", 1, "2026-11-25 02:50:00.1234567+00:00", "SECRET_PREVIEW"),
            )
            conn.commit()
            conn.close()

            self.assertEqual(
                infer_agy_workspace_title('["file:///d%3A/%E6%A1%8C%E9%9D%A2/%E5%B0%8F%E7%88%B1%E9%9F%B3%E7%AE%B1diy"]', cid),
                "小爱音箱diy",
            )

            bridge = Bridge({"codex_home": str(folder / "codex"), "antigravity_home": str(agy_dir), "adb": "adb", "serial": "s"}, folder / "rt")
            try:
                snap = bridge.snapshot()
                self.assertEqual(snap["platform"], "antigravity")
                self.assertEqual(snap["title"], "小爱音箱diy")
                self.assertEqual(snap["state"], "working")
                self.assertEqual(snap["agy_active"], 1)
                self.assertEqual(snap["codex_total"], 1)
                self.assertEqual(len(snap["sessions"]), 2)
                serialized = json.dumps(snap, ensure_ascii=False)
                self.assertNotIn("SECRET_PREVIEW", serialized)
                self.assertNotIn("SECRET_NEVER_EXPOSE", serialized)
            finally:
                bridge.close()


if __name__=="__main__":unittest.main()
