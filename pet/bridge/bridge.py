"""Display-only Codex Desktop event adapter. Never sends transcript text to LX04."""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime as dt
import json
import os
import pathlib
import re
import sqlite3
import subprocess
import time
import urllib.parse
import uuid
from dataclasses import dataclass, field
from typing import Optional, Tuple
from link import DeviceTransport, NetworkRecovery, RetryPolicy
from quota import QuotaCollector

try:  # 心跳：让控制中心能区分「进程在但卡死」与「正常」（本文件在 pet/bridge 下，根目录要上两级）
    import sys as _sys, pathlib as _pl
    _root = _pl.Path(__file__).resolve().parent.parent.parent
    if str(_root) not in _sys.path:
        _sys.path.insert(0, str(_root))
    from lx04_hb import beat as _hb_beat
except Exception:  # 心跳只是增强信息，缺了不影响桥接本体
    def _hb_beat(*_a, **_k):
        return False

MAX_LINE = 1024 * 1024
TAIL_BYTES = 8 * 1024 * 1024
TOOL_CALLS = {"function_call", "custom_tool_call"}
TOOL_OUTPUTS = {"function_call_output", "custom_tool_call_output"}
WAIT_TOOLS = ("request_user_input", "miwatch_decision")


def milliseconds(value, fallback=0):
    if isinstance(value, (int, float)):
        return int(value if value > 100_000_000_000 else value * 1000)
    if isinstance(value, str):
        try:
            return int(dt.datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp() * 1000)
        except ValueError:
            pass
    return fallback


@dataclass
class Session:
    session_id: str
    title: str
    turn_id: str = ""
    state: str = "syncing"
    active: bool = False
    started_ms: int = 0
    updated_ms: int = 0
    detail: str = "正在恢复会话状态"
    tools: dict[str, str] = field(default_factory=dict)
    ended_turns: set[str] = field(default_factory=set)

    def apply(self, item):
        kind = item.get("type")
        payload = item.get("payload", {})
        if not isinstance(payload, dict):
            return
        typ = payload.get("type")
        stamp = milliseconds(item.get("timestamp"), self.updated_ms)
        turn = str(payload.get("turn_id") or "")
        if kind == "event_msg":
            if typ == "task_started":
                if turn in self.ended_turns or (stamp < self.updated_ms and turn != self.turn_id):
                    return
                self.turn_id = turn
                self.started_ms = milliseconds(payload.get("started_at"), stamp)
                self.updated_ms = stamp
                self.active = True
                self.state = "thinking"
                self.detail = "Codex 正在处理这段会话"
                self.tools.clear()
            elif typ in {"task_complete", "task_failed", "turn_failed", "turn_aborted", "task_aborted"}:
                if turn and self.turn_id and turn != self.turn_id:
                    return
                if stamp < self.updated_ms:
                    return
                self.turn_id = turn or self.turn_id
                self.ended_turns.add(self.turn_id)
                self.active = False
                self.updated_ms = milliseconds(payload.get("completed_at"), stamp)
                self.tools.clear()
                if typ == "task_complete":
                    self.state, self.detail = "completed", "本轮回复已在电脑上的 Codex 就绪"
                elif typ in {"turn_aborted", "task_aborted"}:
                    self.state, self.detail = "paused", "你已中断本轮，可以在电脑继续"
                else:
                    self.state, self.detail = "error", "请回到 Codex 查看本轮异常"
            elif typ == "item_completed" and self.active:
                if turn and turn != self.turn_id:
                    return
                inner = payload.get("item", {})
                if not isinstance(inner, dict):
                    return
                if inner.get("type") in {"CommandExecution", "FileChange", "McpToolCall", "Extension"}:
                    self.updated_ms = max(stamp, self.updated_ms)
                    self.detail = "步骤遇到问题，Codex 正在继续处理" if inner.get("status") == "failed" else "Codex 正在执行工具" if self.tools else "Codex 正在整理并继续处理"
                    self.state = "working" if self.tools else "thinking"
        elif kind == "response_item" and self.active:
            # A tool item has no transcript turn ID. Arrival order is the active turn's order.
            if stamp < self.started_ms:
                return
            call = str(payload.get("call_id") or payload.get("id") or "")
            if typ in TOOL_CALLS and call:
                name = str(payload.get("name") or "tool")
                self.tools[call] = name
                self.updated_ms = max(stamp, self.updated_ms)
            elif typ in TOOL_OUTPUTS and call:
                self.tools.pop(call, None)
                self.updated_ms = max(stamp, self.updated_ms)
            else:
                return
            waiting = any(any(w in name.lower() for w in WAIT_TOOLS) for name in self.tools.values())
            self.state = "waiting" if waiting else "working" if self.tools else "thinking"
            self.detail = "Codex 正等待你的选择或输入" if waiting else "Codex 正在执行工具处理任务" if self.tools else "Codex 正在处理并整理结果"

    def view(self, now):
        state, detail = self.state, self.detail
        if not self.active and state in {"completed", "paused", "error"} and now - self.updated_ms > (30000 if state == "error" else 10000):
            state, detail = "idle", "现在没有进行中的 Codex 任务"
        return {"session_id": self.session_id, "turn_id": self.turn_id, "title": self.title,
                "platform": "codex", "state": state, "detail": detail,
                "started_ms": self.started_ms, "updated_ms": self.updated_ms}


def decode_record(raw):
    head = raw[:700]
    if b'"event_msg"' not in head and b'"response_item"' not in head:
        return None
    if b'"response_item"' in head and not any(('"' + typ + '"').encode() in head for typ in TOOL_CALLS | TOOL_OUTPUTS):
        return None
    if len(raw) > MAX_LINE:
        # Call IDs and names precede large tool output bodies. Do not retain those bodies.
        def value(key):
            match = re.search(rb'"' + key.encode() + rb'"\s*:\s*"([^"\\]*)"', head)
            return match.group(1).decode("utf-8", "replace") if match else ""
        subtype = next((t for t in TOOL_CALLS | TOOL_OUTPUTS if ('"' + t + '"').encode() in head), "")
        if subtype:
            return {"type": "response_item", "timestamp": value("timestamp"),
                    "payload": {"type": subtype, "call_id": value("call_id"), "name": value("name")}}
        return None
    try:
        return json.loads(raw)
    except (ValueError, UnicodeDecodeError):
        return None


def infer_session_title(path, sid, aliases):
    if isinstance(aliases, dict) and aliases.get(sid):
        return str(aliases[sid])
    try:
        with path.open("rb") as f:
            raw = f.readline(16384)
        cwd = None
        if raw and raw.endswith(b"\n"):
            item = json.loads(raw.decode("utf-8", "replace"))
            if item.get("type") == "session_meta" and isinstance(item.get("payload"), dict):
                cwd = item["payload"].get("cwd")
        elif raw and b'"session_meta"' in raw[:400]:
            match = re.search(rb'"cwd"\s*:\s*"((?:[^"\\]|\\.)*)"', raw)
            if match:
                cwd = json.loads('"' + match.group(1).decode("utf-8", "replace") + '"')
        if isinstance(cwd, str) and cwd.strip():
            cleaned = cwd.strip().rstrip("/\\")
            name = pathlib.PureWindowsPath(cleaned).name or pathlib.PurePosixPath(cleaned).name
            name = re.sub(r"[\x00-\x1f\x7f]", "", name).strip()
            if name and not (len(name) == 2 and name[1] == ":"):
                return name[:28]
    except (OSError, ValueError, UnicodeDecodeError):
        pass
    return "Codex 会话 " + sid[-6:]


def parse_iso_ms(value, fallback=0):
    if isinstance(value, (int, float)):
        return milliseconds(value, fallback)
    if isinstance(value, str) and value.strip():
        text = re.sub(r"\.(\d{6})\d+", r".\1", value.strip().replace(" ", "T"))
        return milliseconds(text, fallback)
    return fallback


def infer_agy_workspace_title(workspace_uris_raw: str, conv_id: str) -> str:
    """从 workspace_uris JSON 数组中 URL 解码提取真实项目文件夹名称。"""
    try:
        uris = json.loads(workspace_uris_raw or "[]")
        if isinstance(uris, list):
            for uri in uris:
                if not isinstance(uri, str) or not uri.strip():
                    continue
                parsed = urllib.parse.urlparse(uri.strip())
                path_text = urllib.parse.unquote(parsed.path or "")
                cleaned = path_text.strip().rstrip("/\\")
                if not cleaned:
                    continue
                name = pathlib.PurePosixPath(cleaned).name or pathlib.PureWindowsPath(cleaned).name
                name = re.sub(r"[\x00-\x1f\x7f]", "", name).strip()
                if name and not (len(name) == 2 and name[1] == ":"):
                    return name[:28]
    except (ValueError, TypeError):
        pass
    return "AGY 对话 " + conv_id[:6]


class AntigravityScanner:
    """只读采集本地 Antigravity 项目活跃状态（仅元数据，绝不读取或传输对话正文）。"""

    def __init__(self, agy_root: Optional[pathlib.Path]):
        self.agy_root = agy_root
        self._active_since: dict[str, int] = {}
        self._was_active: set[str] = set()
        self._completed_at: dict[str, int] = {}

    def _inspect_live_step(self, conv_id: str) -> Tuple[str, str]:
        if self.agy_root is None:
            return ("thinking", "Antigravity 正在处理任务")
        tr_path = self.agy_root / "brain" / conv_id / ".system_generated" / "logs" / "transcript.jsonl"
        if not tr_path.exists():
            return ("thinking", "Antigravity 正在处理任务")
        try:
            size = tr_path.stat().st_size
            with tr_path.open("rb") as f:
                if size > 4096:
                    f.seek(size - 4096)
                    f.readline()
                tail_lines = f.read().splitlines()
            for raw_line in reversed(tail_lines):
                if not raw_line.strip():
                    continue
                step = json.loads(raw_line.decode("utf-8", "replace"))
                tool_calls = step.get("tool_calls") or []
                step_status = str(step.get("status") or "")
                if step_status == "RUNNING" and isinstance(tool_calls, list) and tool_calls:
                    names = [str(tc.get("name") or "").lower() for tc in tool_calls if isinstance(tc, dict)]
                    if any(n in ("ask_question", "enter_plan_mode") for n in names):
                        return ("waiting", "Antigravity 正等待你的决定或确认")
                    return ("working", "Antigravity 正在执行工具处理任务")
                if step.get("type") == "USER_INPUT" or step_status == "RUNNING":
                    return ("thinking", "Antigravity 正在推理并生成方案")
                break
        except (OSError, ValueError, UnicodeDecodeError):
            pass
        return ("thinking", "Antigravity 正在推理规划中")

    def poll(self, now_ms: int, limit: int = 8) -> Tuple[list[dict], int, int]:
        if self.agy_root is None:
            return ([], 0, 0)
        db_path = self.agy_root / "conversation_summaries.db"
        if not db_path.exists():
            return ([], 0, 0)
        rows = []
        conn = None
        try:
            uri = f"file:{db_path.as_posix()}?mode=ro"
            conn = sqlite3.connect(uri, uri=True, timeout=0.5)
            rows = conn.execute(
                "SELECT conversation_id, workspace_uris, status, not_fully_idle, last_modified_time "
                "FROM conversation_summaries "
                "ORDER BY last_modified_time DESC LIMIT ?",
                (limit,),
            ).fetchall()
        except sqlite3.Error:
            return ([], 0, 0)
        finally:
            if conn is not None:
                try:
                    conn.close()
                except sqlite3.Error:
                    pass

        views = []
        active_count = 0
        for cid, ws_raw, status, not_idle, mod_time in rows:
            cid = str(cid or "")
            if not cid:
                continue
            updated_ms = parse_iso_ms(mod_time, now_ms)
            title = infer_agy_workspace_title(str(ws_raw or "[]"), cid)
            is_running = (str(status or "") == "CASCADE_RUN_STATUS_RUNNING") or bool(not_idle)

            if is_running:
                active_count += 1
                self._was_active.add(cid)
                started_ms = self._active_since.setdefault(cid, updated_ms or now_ms)
                state, detail = self._inspect_live_step(cid)
                turn_id = f"agy-{started_ms}"
            else:
                if cid in self._was_active:
                    self._was_active.discard(cid)
                    self._completed_at[cid] = now_ms
                comp_ms = self._completed_at.get(cid, 0)
                if comp_ms and (now_ms - comp_ms <= 12000):
                    state = "completed"
                    detail = "本轮回复已在 Antigravity 就绪"
                else:
                    state = "idle"
                    detail = "现在没有进行中的 Antigravity 任务"
                started_ms = self._active_since.get(cid, 0)
                turn_id = f"agy-idle-{updated_ms}"

            views.append({
                "session_id": cid,
                "turn_id": turn_id,
                "title": title,
                "platform": "antigravity",
                "state": state,
                "detail": detail,
                "started_ms": started_ms,
                "updated_ms": updated_ms,
                "_active": is_running,
            })
        return (views, active_count, len(views))


class Reader:
    def __init__(self, path, title):
        self.path = path
        session_id = path.stem[-36:]
        self.session = Session(session_id, title)
        size = path.stat().st_size
        self.offset = max(0, size - TAIL_BYTES)
        if self.offset:
            with path.open("rb") as f:
                f.seek(self.offset)
                f.readline()
                self.offset = f.tell()

    def poll(self):
        stat = self.path.stat()
        if stat.st_size < self.offset:
            self.offset = 0
            self.session = Session(self.session.session_id, self.session.title)
        with self.path.open("rb") as f:
            f.seek(self.offset)
            while True:
                position = f.tell()
                raw = f.readline(MAX_LINE + 1)
                if not raw:
                    break
                oversized = len(raw) > MAX_LINE and not raw.endswith(b"\n")
                if oversized:
                    head = raw
                    while raw and not raw.endswith(b"\n"):
                        raw = f.readline(65536)
                    raw = head  # decode_record only extracts metadata from this prefix.
                elif not raw.endswith(b"\n"):
                    f.seek(position)
                    break
                record = decode_record(raw)
                if record is not None:
                    self.session.apply(record)
                self.offset = f.tell()
        if self.session.updated_ms == 0 and stat.st_size > 0:
            self.session.updated_ms = int(stat.st_mtime * 1000)
            self.session.state = "idle"
            self.session.detail = "现在没有进行中的 Codex 任务"


class Bridge:
    def __init__(self, config, runtime):
        self.config = config
        self.runtime = runtime
        self.root = pathlib.Path(os.path.expandvars(os.path.expanduser(config.get("codex_home", "~/.codex")))) / "sessions"
        agy_cfg = config.get("antigravity_home")
        if agy_cfg:
            agy_root = pathlib.Path(os.path.expandvars(os.path.expanduser(str(agy_cfg))))
        elif config.get("codex_home", "~/.codex") == "~/.codex":
            agy_root = pathlib.Path.home() / ".gemini" / "antigravity"
        else:
            agy_root = None
        self.agy = AntigravityScanner(agy_root)
        self.readers = {}
        self.stream = str(uuid.uuid4())
        self.sequence = 0
        self.last_scan = 0
        self.last_sent = 0
        self.last_success_ms = 0
        self.latency_ms = 0
        self.last_signature = ""
        self.last_logged = ""
        self.preferred = config.get("preferred_thread", "")
        self.transport = DeviceTransport(config)
        self.retry = RetryPolicy()
        self.recovery = NetworkRecovery(config)
        self.recovery_pool = None
        self.recovery_job = None
        self.last_recovery = -1000.0
        self.last_failure_log = -1000.0
        self.preferred_searched = False
        self.quota = QuotaCollector(config)
        self._last_completed_turn = None
        self.runtime.mkdir(parents=True, exist_ok=True)

    def discover(self):
        scan_time = time.monotonic()
        now = time.time()
        if scan_time - self.last_scan < 8:
            return
        self.last_scan = scan_time
        paths = set()
        if self.preferred and not self.preferred_searched:
            # Resumed desktop chats keep their original rollout date, even weeks later.
            paths.update(self.root.glob("*/*/*/*" + self.preferred + ".jsonl"))
            self.preferred_searched = True
        for delta in range(-2, 2):
            day = dt.datetime.now(dt.timezone.utc) + dt.timedelta(days=delta)
            folder = self.root / day.strftime("%Y/%m/%d")
            if folder.exists():
                paths.update(folder.glob("*.jsonl"))
        for path in paths:
            try:
                if path in self.readers or (now - path.stat().st_mtime > 24 * 3600 and self.preferred not in path.name):
                    continue
                sid = path.stem[-36:]
                title = infer_session_title(path, sid, self.config.get("aliases", {}))
                self.readers[path] = Reader(path, title)
            except OSError:
                continue
        if len(self.readers) < 6 and self.root.is_dir():
            fallback = []
            for path in self.root.rglob("*.jsonl"):
                if path in self.readers:
                    continue
                try:
                    stat = path.stat()
                    if stat.st_size > 0 and now - stat.st_mtime <= 30 * 86400:
                        fallback.append((stat.st_mtime, path))
                except OSError:
                    continue
            fallback.sort(key=lambda item: item[0], reverse=True)
            for _, path in fallback[: 6 - len(self.readers)]:
                try:
                    sid = path.stem[-36:]
                    title = infer_session_title(path, sid, self.config.get("aliases", {}))
                    self.readers[path] = Reader(path, title)
                except OSError:
                    continue

    def snapshot(self):
        self.discover()
        for reader in list(self.readers.values()):
            try:
                reader.poll()
            except FileNotFoundError:
                self.readers.pop(reader.path, None)
            except (OSError, ValueError) as exc:
                print("reader:", type(exc).__name__, flush=True)
        now = int(time.time() * 1000)
        sessions = [reader.session for reader in self.readers.values() if reader.session.updated_ms]
        codex_views = []
        for s in sessions:
            v = s.view(now)
            v["_active"] = s.active
            v["_preferred"] = (s.session_id == self.preferred)
            codex_views.append(v)
        codex_active = sum(1 for s in sessions if s.active)

        agy_views, agy_active, agy_total = self.agy.poll(now)

        def combined_rank(item):
            st = item.get("state", "idle")
            upd = int(item.get("updated_ms", 0))
            if st == "waiting":
                return (0, -upd)
            if item.get("_active"):
                return (1 if not item.get("_preferred") else 1, -upd)
            if st == "completed" and now - upd <= 12000:
                return (2, -upd)
            return (3, -upd)

        merged = sorted(codex_views + agy_views, key=combined_rank)
        picked = []
        seen_ids = set()
        # 优先拿全局最活跃/最靠前项，同时保证双平台都至少留有近期可见会话
        for bucket in (merged[:8], [v for v in agy_views[:4]], [v for v in sorted(codex_views, key=combined_rank)[:4]], merged):
            for item in bucket:
                if len(picked) >= 12:
                    break
                key = (item.get("platform"), item.get("session_id"))
                if key not in seen_ids:
                    seen_ids.add(key)
                    picked.append(item)
        picked.sort(key=combined_rank)
        views = [{k: val for k, val in item.items() if not k.startswith("_")} for item in picked]

        if views:
            out = dict(views[0])
        else:
            scanned = self.last_scan > 0 or agy_total > 0
            out = {"session_id": "", "turn_id": "", "title": "你的 AI 搭子", "platform": "codex",
                   "state": "idle" if scanned else "syncing",
                   "detail": "现在没有进行中的 Codex / Antigravity 任务" if scanned else "等待可确认的会话事件",
                   "started_ms": 0, "updated_ms": now}
        self.sequence += 1
        out.update({"source": "codex-local-events", "stream": self.stream, "sequence": self.sequence,
                    "sent_ms": now, "platform": out.get("platform", "codex"),
                    "agy_active": agy_active, "codex_active": codex_active,
                    "agy_total": agy_total, "codex_total": len(codex_views),
                    "active_count": codex_active + agy_active,
                    "total_count": len(codex_views) + agy_total,
                    "sessions": views, "quota": self.quota.latest()})
        return out

    def send(self, snapshot):
        started = time.monotonic()
        self.transport.send(snapshot)
        self.last_sent = time.monotonic()
        self.latency_ms = round((self.last_sent - started) * 1000)
        self.last_success_ms = snapshot["sent_ms"]

    def connection_status(self, connected, sent_ms=0, error=""):
        target = self.runtime / "connection.json"
        temporary = self.runtime / "connection.next.json"
        temporary.write_text(json.dumps({"pid": os.getpid(), "stream": self.stream,
            "bridge_version": 3, "transport": self.transport.kind, "connected": connected,
            "checked_ms": int(time.time() * 1000), "sent_ms": sent_ms or self.last_success_ms,
            "last_success_ms": self.last_success_ms, "latency_ms": self.latency_ms,
            "connection_count": self.transport.connections, "retry_count": self.retry.failures,
            "next_retry_ms": max(0, round((self.retry.next_attempt-time.monotonic())*1000)),
            "recovery": self.recovery.last_result, "error": error}, indent=2), encoding="utf-8")
        temporary.replace(target)

    def run(self, once=False, dry_run=False):
        if once:
            if isinstance(self.config.get("quota"), dict) and self.config["quota"].get("live_once"):
                self.quota.refresh_live()
        else:
            self.quota.start()
        previous_tick = time.monotonic()
        while True:
            now = time.monotonic()
            _hb_beat("pet", seq=getattr(self, "sequence", None))
            if now - previous_tick > 30:
                # A socket surviving Windows sleep often looks open until a long timeout.
                self.transport.close()
                self.last_sent = 0
                self.retry.next_attempt = 0
            previous_tick = now
            snapshot = self.snapshot()
            # A timestamp alone doesn't trigger extra broadcasts between heartbeats.
            signature = json.dumps({k:v for k,v in snapshot.items() if k not in {"sequence", "sent_ms"}}, sort_keys=True, ensure_ascii=False)
            if (signature != self.last_signature or now - self.last_sent >= 3 or once) and (once or now >= self.retry.next_attempt):
                try:
                    if not dry_run:
                        self.send(snapshot)
                    self.retry.succeeded()
                    self.quota.set_connected(True)
                    if snapshot.get("state") == "completed":
                        turn_key = (snapshot.get("session_id"), snapshot.get("turn_id"))
                        if turn_key != self._last_completed_turn:
                            self._last_completed_turn = turn_key
                            self.quota.request_refresh()
                    self.last_signature = signature
                    target = self.runtime / "current.json"
                    temporary = self.runtime / "current.next.json"
                    temporary.write_text(json.dumps(snapshot, ensure_ascii=False, indent=2), encoding="utf-8")
                    temporary.replace(target)
                    if not dry_run:
                        self.connection_status(True, snapshot["sent_ms"])
                    status = (snapshot["session_id"], snapshot["turn_id"], snapshot["state"], snapshot["active_count"])
                    if status != self.last_logged:
                        print(dt.datetime.now().isoformat(timespec="seconds"), snapshot["state"], "active=" + str(snapshot["active_count"]), flush=True)
                        self.last_logged = status
                except (OSError, subprocess.TimeoutExpired, RuntimeError) as exc:
                    self.retry.failed(time.monotonic())
                    if self.retry.failures >= 3:
                        self.quota.set_connected(False)
                    error = str(exc) if isinstance(exc, RuntimeError) else type(exc).__name__
                    self.connection_status(False, error=error)
                    if self.retry.failures == 1 or now - self.last_failure_log >= 60:
                        print(dt.datetime.now().isoformat(timespec="seconds"), error,
                              "reconnecting " + self.transport.kind.upper(), "attempt=" + str(self.retry.failures), flush=True)
                        self.last_failure_log = now
                    if once:
                        raise
                    if self.transport.kind == "ssh" and self.retry.failures >= 2 and now-self.last_recovery >= 30:
                        if self.recovery_job is None or self.recovery_job.done():
                            if self.recovery_pool is None:
                                self.recovery_pool = concurrent.futures.ThreadPoolExecutor(max_workers=1)
                            self.last_recovery = now
                            self.recovery_job = self.recovery_pool.submit(self.recovery.recover)
            if self.recovery_job is not None and self.recovery_job.done():
                if self.recovery_job.result():
                    self.transport.close()
                    self.retry.next_attempt = 0
                    self.last_sent = 0
                self.recovery_job = None
            if once:
                if dry_run:
                    print(json.dumps(snapshot, ensure_ascii=True, indent=2))
                return
            time.sleep(.6)

    def close(self):
        self.quota.close()
        self.transport.close()
        if self.recovery_pool is not None:
            self.recovery_pool.shutdown(wait=False, cancel_futures=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", type=pathlib.Path, default=pathlib.Path(__file__).with_name("config.json"))
    parser.add_argument("--once", action="store_true")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--recover", action="store_true", help="Find the paired LX04 and restore its SSH over LAN")
    args = parser.parse_args()
    config = json.loads(args.config.read_text(encoding="utf-8-sig"))
    if args.recover:
        recovery = NetworkRecovery(config)
        ok = recovery.recover()
        print(json.dumps({"recovered":ok, "result":recovery.last_result}))
        if not ok:
            raise SystemExit(2)
        return
    runtime = pathlib.Path(__file__).with_name("runtime")
    bridge = Bridge(config, runtime)
    lock_file = None
    try:
        if not args.once and not args.dry_run:
            import msvcrt
            lock_file = (runtime / "bridge.lock").open("a+b")
            if lock_file.tell() == 0:
                lock_file.write(b"0"); lock_file.flush()
            lock_file.seek(0)
            try:
                msvcrt.locking(lock_file.fileno(), msvcrt.LK_NBLCK, 1)
            except OSError:
                print("A Codex pet bridge is already running.", flush=True)
                raise SystemExit(2)
            (runtime / "bridge.pid").write_text(str(os.getpid()), encoding="ascii")
        bridge.run(args.once, args.dry_run)
    finally:
        bridge.close()
        if lock_file is not None:
            lock_file.close()


if __name__ == "__main__":
    main()
