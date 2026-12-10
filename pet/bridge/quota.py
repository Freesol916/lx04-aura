"""Read-only Codex and Antigravity remaining-quota collector for the LX04 pet bridge."""
from __future__ import annotations

import copy
import datetime as dt
import glob
import json
import os
import pathlib
import queue
import re
import shutil
import subprocess
import tempfile
import threading
import time

NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)
MAX_RESET_EPOCH = 253_402_300_799
TAIL_BYTES = 262_144
APP_SERVER_TIMEOUT = 12
AGY_CLI_TIMEOUT = 25
MIN_REFRESH_GAP = 15.0
BUCKET_ID_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")
PERCENT_RE = re.compile(r"([0-9]+(?:\.[0-9]+)?)\s*%")

CODEX_WINDOWS = {300: "five_hour", 10080: "weekly"}
CODEX_LABELS = {
    "5h": "five_hour",
    "5hours": "five_hour",
    "5小时": "five_hour",
    "7d": "weekly",
    "7days": "weekly",
    "1week": "weekly",
    "1周": "weekly",
    "weekly": "weekly",
}
ANTIGRAVITY_BUCKETS = {
    "gemini": {"five_hour": "gemini-5h", "weekly": "gemini-weekly"},
    "claude_gpt": {"five_hour": "3p-5h", "weekly": "3p-weekly"},
}
DEFAULT_CACHE_REL = pathlib.Path("CodexControl") / "antigravity-quota.json"


def _clamp_int_percent(value):
    if value is None or isinstance(value, bool):
        return None
    try:
        num = float(value)
    except (TypeError, ValueError):
        return None
    if num != num:
        return None
    return max(0, min(100, int(round(num))))


def _parse_epoch(value):
    if isinstance(value, bool) or value is None:
        return None
    if isinstance(value, (int, float)):
        epoch = int(value / 1000) if value > 100_000_000_000 else int(value)
        return epoch if 0 < epoch <= MAX_RESET_EPOCH else None
    if isinstance(value, str):
        text = value.strip()
        if not text:
            return None
        if text.endswith("Z"):
            text = text[:-1] + "+00:00"
        try:
            parsed = dt.datetime.fromisoformat(text)
            if parsed.tzinfo is None:
                parsed = parsed.replace(tzinfo=dt.timezone.utc)
            epoch = int(parsed.timestamp())
            return epoch if 0 < epoch <= MAX_RESET_EPOCH else None
        except (ValueError, OverflowError, OSError):
            return None
    return None


def _empty_codex():
    return {
        "observed_at": None,
        "source": "",
        "five_hour": None,
        "weekly": None,
        "five_hour_reset": None,
        "weekly_reset": None,
    }


def _empty_antigravity():
    return {
        "observed_at": None,
        "source": "",
        "gemini": {
            "five_hour": None,
            "weekly": None,
            "five_hour_reset": None,
            "weekly_reset": None,
        },
        "claude_gpt": {
            "five_hour": None,
            "weekly": None,
            "five_hour_reset": None,
            "weekly_reset": None,
        },
    }


def empty_quota():
    return {"schema": 1, "codex": _empty_codex(), "antigravity": _empty_antigravity()}


def _has_codex_values(codex):
    return isinstance(codex, dict) and (
        codex.get("five_hour") is not None or codex.get("weekly") is not None
    )


def _has_antigravity_values(agy):
    if not isinstance(agy, dict):
        return False
    for group in ("gemini", "claude_gpt"):
        item = agy.get(group)
        if isinstance(item, dict) and (
            item.get("five_hour") is not None or item.get("weekly") is not None
        ):
            return True
    return False


def _codex_window_key(window, fallback_key=""):
    duration = window.get("window_minutes")
    if duration is None:
        duration = window.get("windowDurationMins")
    if isinstance(duration, int):
        return CODEX_WINDOWS.get(duration)
    label = window.get("label") or window.get("window") or window.get("window_label") or window.get("period")
    if isinstance(label, str) and label.strip():
        mapped = CODEX_LABELS.get("".join(label.casefold().split()))
        if mapped:
            return mapped
    key = str(window.get("key") or fallback_key or "").strip().lower()
    if key == "primary":
        return "five_hour"
    if key == "secondary":
        return "weekly"
    return key if key in CODEX_WINDOWS.values() else None


def _remaining_from_window(window):
    for key in ("remaining_percent", "percent_remaining", "remaining_pct", "remaining", "left_percent"):
        val = _clamp_int_percent(window.get(key))
        if val is not None:
            return val
    for key in ("used_percent", "usedPercent", "usage_percent", "used_pct", "used"):
        used = _clamp_int_percent(window.get(key))
        if used is not None:
            return max(0, min(100, 100 - used))
    return None


def _app_server_env():
    blocked = ("MIWATCH", "NTFY", "PUSHCUT", "COMPANION_TOKEN", "REPLY_TOPIC", "WATCH_TOPIC")
    return {k: v for k, v in os.environ.items() if not any(b in k.upper() for b in blocked)}


def find_codex_cli(config=None):
    quota_cfg = (config or {}).get("quota", {}) if isinstance(config, dict) else {}
    candidates = [
        quota_cfg.get("codex_cli", ""),
        os.environ.get("CODEX_CLI_PATH", ""),
        os.environ.get("MIWATCH_CODEX_CLI", ""),
        shutil.which("codex") or "",
        shutil.which("codex.cmd") or "",
        shutil.which("codex.exe") or "",
    ]
    local_app = os.environ.get("LOCALAPPDATA", "")
    if local_app:
        candidates.extend(sorted(glob.glob(os.path.join(local_app, "OpenAI", "Codex", "bin", "*", "codex.exe")), reverse=True))
    for candidate in candidates:
        if not candidate:
            continue
        try:
            resolved = pathlib.Path(os.path.expandvars(os.path.expanduser(str(candidate)))).resolve()
            if resolved.is_file():
                return str(resolved)
        except OSError:
            continue
    return ""


def parse_app_server_rate_limits(result, observed_at=None):
    if not isinstance(result, dict):
        return None
    observed = int(observed_at or time.time())
    by_id = result.get("rateLimitsByLimitId")
    snapshot = None
    if isinstance(by_id, dict):
        snapshot = by_id.get("codex")
        if not isinstance(snapshot, dict):
            snapshot = next((item for item in by_id.values() if isinstance(item, dict)), None)
    if not isinstance(snapshot, dict):
        snapshot = result.get("rateLimits")
    if not isinstance(snapshot, dict):
        return None
    limit_id = snapshot.get("limitId")
    if limit_id not in (None, "", "codex"):
        return None

    out = _empty_codex()
    out["observed_at"] = observed
    out["source"] = "app-server"
    found = False
    for raw_key in ("primary", "secondary"):
        raw = snapshot.get(raw_key)
        if not isinstance(raw, dict):
            continue
        key = _codex_window_key(raw, raw_key)
        remaining = _remaining_from_window(raw)
        if key is None or remaining is None:
            continue
        out[key] = remaining
        out[f"{key}_reset"] = _parse_epoch(raw.get("resetsAt") or raw.get("resets_at"))
        found = True
    return out if found else None


def discover_codex_app_server_quota(cli, timeout=APP_SERVER_TIMEOUT):
    if not cli:
        return None
    process = None
    reader = None
    try:
        process = subprocess.Popen(
            [cli, "app-server", "--listen", "stdio://"],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
            env=_app_server_env(),
            creationflags=NO_WINDOW,
        )
        output = queue.Queue()

        def read_lines():
            try:
                for line in iter(process.stdout.readline, ""):
                    try:
                        output.put(json.loads(line))
                    except ValueError:
                        continue
            finally:
                output.put(None)

        reader = threading.Thread(target=read_lines, daemon=True)
        reader.start()

        def send_rpc(method, req_id=None, params=None):
            msg = {"method": method}
            if req_id is not None:
                msg["id"] = req_id
            if params is not None:
                msg["params"] = params
            process.stdin.write(json.dumps(msg, separators=(",", ":")) + "\n")
            process.stdin.flush()

        def wait_rpc(req_id):
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline:
                try:
                    msg = output.get(timeout=min(0.5, max(0.05, deadline - time.monotonic())))
                except queue.Empty:
                    continue
                if msg is None:
                    return None
                if isinstance(msg, dict) and msg.get("id") == req_id:
                    return msg
            return None

        send_rpc(
            "initialize",
            1,
            {
                "clientInfo": {
                    "name": "lx04_codexpet_quota",
                    "title": "LX04 Codex Pet",
                    "version": "1.2.0",
                },
                "capabilities": {"experimentalApi": True},
            },
        )
        init_res = wait_rpc(1)
        if not init_res or init_res.get("error"):
            return None
        send_rpc("initialized", params={})
        send_rpc("account/rateLimits/read", 2, {})
        resp = wait_rpc(2)
        if not resp or resp.get("error"):
            return None
        return parse_app_server_rate_limits(resp.get("result"))
    except (OSError, ValueError, subprocess.SubprocessError):
        return None
    finally:
        if process is not None:
            try:
                process.terminate()
                process.wait(timeout=2)
            except Exception:
                try:
                    process.kill()
                    process.wait(timeout=2)
                except Exception:
                    pass
            for stream in (process.stdin, process.stdout):
                try:
                    if stream is not None:
                        stream.close()
                except OSError:
                    pass
        if reader is not None:
            reader.join(timeout=1)


def parse_session_rate_limits(transcript_path):
    try:
        path = pathlib.Path(transcript_path)
        size = path.stat().st_size
        with path.open("rb") as stream:
            stream.seek(max(0, size - TAIL_BYTES))
            tail = stream.read().decode("utf-8", "replace")
    except OSError:
        return None

    for line in reversed(tail.splitlines()):
        if '"rate_limits"' not in line:
            continue
        try:
            obj = json.loads(line)
        except ValueError:
            continue
        payload = obj.get("payload")
        if not isinstance(payload, dict):
            continue
        limits = payload.get("rate_limits")
        if not isinstance(limits, dict):
            continue
        limit_id = limits.get("limit_id") or payload.get("limit_id")
        if limit_id not in (None, "", "codex"):
            continue
        observed = _parse_epoch(obj.get("timestamp") or obj.get("time")) or int(path.stat().st_mtime)
        out = _empty_codex()
        out["observed_at"] = observed
        out["source"] = "sessions"
        found = False
        for raw_key in ("primary", "secondary", "weekly"):
            raw = limits.get(raw_key)
            if not isinstance(raw, dict):
                continue
            key = _codex_window_key(raw, raw_key)
            remaining = _remaining_from_window(raw)
            if key is None or remaining is None:
                continue
            out[key] = remaining
            out[f"{key}_reset"] = _parse_epoch(raw.get("resets_at") or raw.get("reset_at") or raw.get("reset"))
            found = True
        if found:
            return out
    return None


def discover_codex_sessions_quota(codex_home, limit=24):
    root = pathlib.Path(os.path.expandvars(os.path.expanduser(str(codex_home or "~/.codex")))) / "sessions"
    if not root.is_dir():
        return None
    files = []
    for base, dirs, names in os.walk(root):
        dirs[:] = [d for d in dirs if not d.startswith(".")]
        for name in names:
            if not name.endswith((".jsonl", ".json")):
                continue
            fp = pathlib.Path(base) / name
            try:
                files.append((fp.stat().st_mtime, fp))
            except OSError:
                continue
    files.sort(key=lambda item: item[0], reverse=True)

    best = None
    best_time = -1
    for mtime, fp in files[:limit]:
        if best is not None and mtime < best_time:
            break
        quota = parse_session_rate_limits(fp)
        if not quota:
            continue
        obs = quota.get("observed_at") or int(mtime)
        if best is None or obs > best_time:
            best = quota
            best_time = obs
    return best


def read_codex_quota(config=None, allow_live=True):
    cfg = config or {}
    if allow_live:
        cli = find_codex_cli(cfg)
        if cli:
            live = discover_codex_app_server_quota(cli)
            if _has_codex_values(live):
                return live
    sessions = discover_codex_sessions_quota(cfg.get("codex_home", "~/.codex"))
    if _has_codex_values(sessions):
        return sessions
    return None


def default_antigravity_cache(config=None):
    quota_cfg = (config or {}).get("quota", {}) if isinstance(config, dict) else {}
    explicit = quota_cfg.get("antigravity_cache") or os.environ.get("AGY_QUOTA_CACHE", "")
    if explicit:
        return pathlib.Path(os.path.expandvars(os.path.expanduser(str(explicit))))
    local_app = os.environ.get("LOCALAPPDATA", "")
    if local_app:
        return pathlib.Path(local_app) / DEFAULT_CACHE_REL
    return None


def find_agy_cli(config=None):
    quota_cfg = (config or {}).get("quota", {}) if isinstance(config, dict) else {}
    candidates = []
    if quota_cfg.get("agy_cli"):
        candidates.append(pathlib.Path(os.path.expandvars(os.path.expanduser(str(quota_cfg["agy_cli"])))))
    env_cli = os.environ.get("AGY_CLI_PATH", "").strip()
    if env_cli:
        candidates.append(pathlib.Path(os.path.expandvars(os.path.expanduser(env_cli))))
    for binary in ("agy.exe", "agy"):
        found = shutil.which(binary)
        if found:
            candidates.append(pathlib.Path(found))

    env_cli_dir = os.environ.get("ANTIGRAVITY_CLI_DIR", "").strip()
    if env_cli_dir:
        cli_root = pathlib.Path(os.path.expandvars(os.path.expanduser(env_cli_dir)))
        if cli_root.is_dir():
            for exe in sorted(cli_root.glob("*/agy.exe"), key=lambda item: item.parent.name, reverse=True):
                candidates.append(exe)

    for candidate in candidates:
        try:
            if candidate.is_file():
                return str(candidate)
        except OSError:
            continue
    return ""


def _reset_epoch_from_bucket(bucket, observed_at):
    reset_time = bucket.get("reset_time")
    parsed = _parse_epoch(reset_time)
    if parsed is not None:
        return parsed
    seconds = bucket.get("reset_in_seconds")
    if type(seconds) in (int, float) and 0 <= seconds <= MAX_RESET_EPOCH - observed_at:
        return observed_at + int(seconds)
    return None


def normalize_antigravity_payload(payload, observed_at):
    quota = payload.get("quota") if isinstance(payload, dict) else None
    if not isinstance(quota, dict):
        return None
    buckets = {}
    for bucket_id, bucket in quota.items():
        if not BUCKET_ID_RE.fullmatch(str(bucket_id)) or not isinstance(bucket, dict):
            continue
        fraction = bucket.get("remaining_fraction")
        remaining = None
        if type(fraction) in (int, float) and 0 <= fraction <= 1:
            remaining = int(fraction * 100 + 0.5)
        elif bucket.get("remaining_percent") is not None:
            remaining = _clamp_int_percent(bucket.get("remaining_percent"))
        buckets[bucket_id] = {
            "remaining_percent": remaining,
            "reset_at": _reset_epoch_from_bucket(bucket, observed_at),
            "disabled": bucket.get("disabled") is True,
        }
    if not buckets:
        return None
    return {"schema": 1, "observed_at": observed_at, "buckets": buckets}


def _parse_usage_tsv(text, observed_at):
    quota_map = {}
    for line in text.splitlines():
        parts = [part.strip() for part in line.split("\t")]
        if len(parts) < 3:
            continue
        group_name, window_name, pct_text = parts[0].casefold(), parts[1].casefold(), parts[2]
        if "gemini" in group_name:
            prefix = "gemini"
        elif "claude" in group_name or "gpt" in group_name or "3p" in group_name:
            prefix = "3p"
        else:
            continue

        if "five hour" in window_name or "5-hour" in window_name or "5 hour" in window_name or "5h" in window_name:
            suffix = "5h"
        elif "weekly" in window_name or "7d" in window_name or "week" in window_name:
            suffix = "weekly"
        else:
            continue

        match = PERCENT_RE.search(pct_text)
        if not match:
            continue
        fraction = max(0.0, min(1.0, float(match.group(1)) / 100.0))
        bucket = {"remaining_fraction": fraction}
        if len(parts) >= 4 and parts[3]:
            bucket["reset_time"] = parts[3]
        quota_map[f"{prefix}-{suffix}"] = bucket
    return normalize_antigravity_payload({"quota": quota_map}, observed_at) if quota_map else None


def _decode_json_object(raw_text):
    stripped = (raw_text or "").strip()
    if not stripped:
        return None
    try:
        val = json.loads(stripped)
        if isinstance(val, dict):
            return val
    except ValueError:
        pass
    for line in reversed(stripped.splitlines()):
        text = line.strip()
        if not text.startswith("{"):
            continue
        try:
            val = json.loads(text)
            if isinstance(val, dict):
                return val
        except ValueError:
            continue
    return None


def parse_agy_usage_output(raw_text, observed_at=None):
    if not isinstance(raw_text, str) or not raw_text.strip():
        return None
    now_sec = int(observed_at or time.time())
    payload = _decode_json_object(raw_text)
    if isinstance(payload, dict):
        if payload.get("status") != "SUCCESS":
            return None
        command = payload.get("command")
        data = command.get("data") if isinstance(command, dict) else None
        groups = data.get("groups") if isinstance(data, dict) else None
        if isinstance(groups, list):
            quota_map = {}
            for group in groups:
                if not isinstance(group, dict):
                    continue
                for bucket in group.get("buckets") or []:
                    if not isinstance(bucket, dict):
                        continue
                    bucket_id = bucket.get("id")
                    if not isinstance(bucket_id, str) or not bucket_id:
                        continue
                    entry = {k: bucket[k] for k in ("remaining_fraction", "reset_time", "reset_in_seconds", "disabled") if k in bucket}
                    quota_map[bucket_id] = entry
            if quota_map:
                snapshot = normalize_antigravity_payload({"quota": quota_map}, now_sec)
                if snapshot is not None:
                    return snapshot
        response_text = payload.get("response")
        if isinstance(response_text, str):
            return _parse_usage_tsv(response_text, now_sec)
        return None
    return _parse_usage_tsv(raw_text, now_sec)


def project_antigravity(cache, source="cache"):
    out = _empty_antigravity()
    if not isinstance(cache, dict) or cache.get("schema") != 1:
        return out
    observed = cache.get("observed_at")
    if type(observed) is not int or observed <= 0:
        return out
    buckets = cache.get("buckets")
    if not isinstance(buckets, dict):
        return out

    has_any = False
    for group, windows in ANTIGRAVITY_BUCKETS.items():
        for name, bucket_id in windows.items():
            bucket = buckets.get(bucket_id)
            if not isinstance(bucket, dict) or bucket.get("disabled") is True:
                continue
            rem = _clamp_int_percent(bucket.get("remaining_percent"))
            if rem is not None:
                out[group][name] = rem
                out[group][f"{name}_reset"] = _parse_epoch(bucket.get("reset_at"))
                has_any = True
    if has_any:
        out["observed_at"] = observed
        out["source"] = source
    return out


def _write_json_atomic(path, payload):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w", encoding="utf-8", dir=path.parent, prefix=".agy-", suffix=".tmp", delete=False
        ) as stream:
            tmp = pathlib.Path(stream.name)
            json.dump(payload, stream, separators=(",", ":"))
            stream.write("\n")
        tmp.replace(path)
    finally:
        if tmp is not None:
            tmp.unlink(missing_ok=True)


def read_antigravity_cache(cache_path):
    if cache_path is None:
        return _empty_antigravity()
    try:
        raw = pathlib.Path(cache_path).read_bytes()
        if len(raw) > 1024 * 1024:
            return _empty_antigravity()
        data = json.loads(raw)
        return project_antigravity(data, source="cache")
    except (OSError, ValueError):
        return _empty_antigravity()


def discover_antigravity_live_quota(cli, cache_path=None, timeout=AGY_CLI_TIMEOUT):
    if not cli:
        return None
    try:
        result = subprocess.run(
            [cli, "-p", "/usage", "--output-format", "json", "--print-timeout", "15s"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            creationflags=NO_WINDOW,
        )
    except (OSError, subprocess.SubprocessError):
        return None
    if result.returncode != 0:
        return None
    snapshot = parse_agy_usage_output(result.stdout, int(time.time()))
    if snapshot is None:
        return None
    if cache_path is not None:
        try:
            _write_json_atomic(pathlib.Path(cache_path), snapshot)
        except OSError:
            pass
    return project_antigravity(snapshot, source="agy-cli")


def read_antigravity_quota(config=None, allow_live=True):
    cfg = config or {}
    quota_cfg = cfg.get("quota", {}) if isinstance(cfg, dict) else {}
    cache_max_age = int(quota_cfg.get("cache_max_age", 45))
    cache_path = default_antigravity_cache(cfg)
    cached = read_antigravity_cache(cache_path)
    now = int(time.time())
    if _has_antigravity_values(cached):
        obs = cached.get("observed_at") or 0
        if not allow_live or (0 <= now - obs <= cache_max_age):
            return cached
    if allow_live:
        cli = find_agy_cli(cfg)
        if cli:
            live = discover_antigravity_live_quota(cli, cache_path=cache_path)
            if _has_antigravity_values(live):
                return live
    return cached if _has_antigravity_values(cached) else None


class QuotaCollector:
    """Asynchronous background collector for Codex and Antigravity remaining quotas."""

    def __init__(self, config, load_local=True):
        self.config = config if isinstance(config, dict) else {}
        quota_cfg = self.config.get("quota", {})
        if not isinstance(quota_cfg, dict):
            quota_cfg = {}
        self.enabled = bool(quota_cfg.get("enabled", True))
        self.refresh_seconds = max(15, int(quota_cfg.get("refresh_seconds", 60)))
        self._lock = threading.Lock()
        self._stop = threading.Event()
        self._wake = threading.Event()
        self._thread = None
        self._connected = True
        self._last_refresh_mono = 0.0
        self._quota = empty_quota()
        if self.enabled and load_local:
            self.refresh_local()

    def refresh_local(self):
        if not self.enabled:
            return
        codex = read_codex_quota(self.config, allow_live=False)
        agy = read_antigravity_quota(self.config, allow_live=False)
        self._merge(codex, agy)

    def refresh_live(self):
        if not self.enabled:
            return
        codex = read_codex_quota(self.config, allow_live=True)
        agy = read_antigravity_quota(self.config, allow_live=True)
        self._merge(codex, agy)

    def _merge(self, codex, agy):
        with self._lock:
            if _has_codex_values(codex):
                cur = self._quota.get("codex", {})
                cur_obs = cur.get("observed_at") or 0
                new_obs = codex.get("observed_at") or 0
                if not _has_codex_values(cur) or codex.get("source") == "app-server" or new_obs >= cur_obs:
                    self._quota["codex"] = codex
            if _has_antigravity_values(agy):
                cur = self._quota.get("antigravity", {})
                cur_obs = cur.get("observed_at") or 0
                new_obs = agy.get("observed_at") or 0
                if not _has_antigravity_values(cur) or agy.get("source") == "agy-cli" or new_obs >= cur_obs:
                    self._quota["antigravity"] = agy

    def latest(self):
        with self._lock:
            return copy.deepcopy(self._quota)

    def set_connected(self, connected):
        was_connected = self._connected
        self._connected = bool(connected)
        if not was_connected and self._connected:
            self._wake.set()

    def request_refresh(self):
        if not self.enabled:
            return
        if time.monotonic() - self._last_refresh_mono >= MIN_REFRESH_GAP:
            self._wake.set()

    def start(self):
        if not self.enabled or (self._thread is not None and self._thread.is_alive()):
            return
        self._stop.clear()
        self._wake.set()
        self._thread = threading.Thread(target=self._loop, name="lx04-quota-collector", daemon=True)
        self._thread.start()

    def _loop(self):
        while not self._stop.is_set():
            if self._connected:
                try:
                    self.refresh_live()
                except Exception:
                    pass
                self._last_refresh_mono = time.monotonic()
            else:
                try:
                    self.refresh_local()
                except Exception:
                    pass
            self._wake.wait(timeout=self.refresh_seconds)
            self._wake.clear()

    def close(self):
        self._stop.set()
        self._wake.set()
        if self._thread is not None and self._thread.is_alive():
            self._thread.join(timeout=1.5)
        self._thread = None
