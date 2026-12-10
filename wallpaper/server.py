"""Local-only LX04 wallpaper library, crop/transcode and ADB delivery. Python stdlib only."""
from __future__ import annotations

import argparse
import concurrent.futures
import ctypes
import hashlib
import json
import math
import mimetypes
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, unquote, urlsplit

ROOT = Path(__file__).resolve().parent
WORKSPACE = ROOT.parent
DATA = ROOT / "data"
WEB = ROOT / "web"
PACKAGE = "io.lx04.wallpaper"
REMOTE = f"/sdcard/Android/data/{PACKAGE}/files"
SERIAL = os.environ.get("LX04_SERIAL", "")
MEDIA_EXT = {".mp4", ".webm", ".mkv", ".mov", ".avi", ".m4v", ".gif", ".jpg", ".jpeg", ".png", ".webp", ".bmp"}
STILL_EXT = {".jpg", ".jpeg", ".png", ".webp", ".bmp"}
SOURCE_LOCK = threading.RLock()
DEVICE_LOCK = threading.RLock()
STATE_LOCK = threading.RLock()
JOBS_LOCK = threading.RLock()
SOURCES: dict[str, dict] = {}
JOBS: dict[str, dict] = {}
EXECUTOR = concurrent.futures.ThreadPoolExecutor(max_workers=1, thread_name_prefix="wallpaper")
STOP = threading.Event()
NO_WINDOW = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0


def run(args, *, timeout=30, check=True, text=True):
    result = subprocess.run([str(a) for a in args], capture_output=True, text=text,
                            encoding="utf-8" if text else None, errors="replace" if text else None,
                            timeout=timeout, creationflags=NO_WINDOW)
    if check and result.returncode:
        error = result.stderr if text else result.stderr.decode("utf-8", "replace")
        output = result.stdout if text else result.stdout.decode("utf-8", "replace")
        raise RuntimeError((error or output or "外部工具执行失败")[-1800:])
    return result


def find_tool(name):
    env = os.environ.get("LX04_" + name.upper())
    if env and Path(env).is_file():
        return Path(env)
    candidates = []
    if name in ("ffmpeg", "ffprobe"):
        candidates.extend((WORKSPACE / "tools" / "ffmpeg").glob(f"*/bin/{name}.exe"))
    if name == "adb":
        candidates.extend((WORKSPACE / "tools" / "scrcpy").glob("*/adb.exe"))
    if candidates:
        return sorted(candidates)[-1]
    found = shutil.which(name)
    if found:
        return Path(found)
    raise RuntimeError(f"找不到 {name}，请配置 LX04_{name.upper()} 或安装到 tools 目录")


def adb(*args, timeout=30, check=True, binary=False):
    return run([find_tool("adb"), "-s", SERIAL, *args], timeout=timeout, check=check, text=not binary)


def write_json(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")
    os.replace(temporary, path)


def load_state():
    path = DATA / "library.json"
    if path.is_file():
        return json.loads(path.read_text("utf-8"))
    return {"version": 1, "items": []}


def steam_roots():
    roots = []
    if os.name == "nt":
        import winreg
        for key_path, name in ((r"Software\Valve\Steam", "SteamPath"),):
            try:
                with winreg.OpenKey(winreg.HKEY_CURRENT_USER, key_path) as key:
                    roots.append(Path(winreg.QueryValueEx(key, name)[0]))
            except OSError:
                pass
    extra = os.environ.get("LX04_STEAM_PATH")
    if extra:
        roots.insert(0, Path(extra))
    for root in list(roots):
        vdf = root / "steamapps" / "libraryfolders.vdf"
        if vdf.is_file():
            for value in re.findall(r'"path"\s+"([^"]+)"', vdf.read_text("utf-8", errors="replace")):
                roots.append(Path(value.replace("\\\\", "\\")))
    return list(dict.fromkeys(p.resolve() for p in roots if p.is_dir()))


def wallpaper_exe():
    for root in steam_roots():
        folder = root / "steamapps" / "common" / "wallpaper_engine"
        for name in ("wallpaper32.exe", "wallpaper64.exe"):
            if (folder / name).is_file():
                return folder / name
    raise RuntimeError("未找到 Wallpaper Engine，请先在 Steam 启动它")


def safe_child(folder, name):
    path = (folder / str(name)).resolve()
    if not path.is_relative_to(folder.resolve()):
        raise ValueError("壁纸项目包含越界路径")
    return path


def register_source(path, *, project=None):
    path = Path(path).resolve()
    sid = hashlib.sha256(str(path).lower().encode("utf-8")).hexdigest()[:20]
    if project:
        metadata = json.loads(path.read_text("utf-8-sig"))
        kind = str(metadata.get("type", "unknown")).lower()
        folder = path.parent
        media = safe_child(folder, metadata.get("file", ""))
        preview = safe_child(folder, metadata.get("preview", "preview.jpg"))
        title = str(metadata.get("title") or folder.name)
        if kind not in {"video", "scene", "web"}:
            return None
        source = {"id": sid, "title": title, "type": kind, "project": str(path),
                  "path": str(media) if kind == "video" and media.is_file() else None,
                  "preview": str(preview) if preview.is_file() else None, "origin": "Wallpaper Engine"}
    else:
        if not path.is_file() or path.suffix.lower() not in MEDIA_EXT:
            raise ValueError("请选择视频、GIF 或图片文件")
        source = {"id": sid, "title": path.stem, "type": "image" if path.suffix.lower() in STILL_EXT else "video",
                  "project": None, "path": str(path), "preview": str(path) if path.suffix.lower() in STILL_EXT else None,
                  "origin": "本地文件"}
    capture = DATA / "captures" / f"{sid}.mp4"
    if capture.is_file() and source["type"] in {"scene", "web"}:
        source["path"] = str(capture)
        source["preview"] = str(DATA / "captures" / f"{sid}.jpg") if (DATA / "captures" / f"{sid}.jpg").is_file() else source["preview"]
    with SOURCE_LOCK:
        SOURCES[sid] = source
    return source


def scan_library():
    roots = []
    for root in steam_roots():
        roots.extend([root / "steamapps" / "workshop" / "content" / "431960",
                      root / "steamapps" / "common" / "wallpaper_engine" / "projects" / "myprojects"])
    errors = 0
    for folder in roots:
        if folder.is_dir():
            for path in folder.glob("*/project.json"):
                try:
                    register_source(path, project=True)
                except (ValueError, OSError, KeyError):
                    errors += 1
    # Remember manually added files and export settings between runs.
    remembered = DATA / "local-sources.json"
    if remembered.is_file():
        for path in json.loads(remembered.read_text("utf-8")):
            try:
                register_source(path)
            except (ValueError, OSError):
                pass
    return errors


def public_source(source):
    return {k: source[k] for k in ("id", "title", "type", "origin")} | {
        "available": bool(source.get("path")), "captured": source["type"] in {"scene", "web"} and bool(source.get("path")),
        "preview": f"/source/{source['id']}/preview" if source.get("preview") else None}


def get_source(sid):
    with SOURCE_LOCK:
        if sid not in SOURCES:
            raise ValueError("壁纸不存在，请重新扫描")
        return dict(SOURCES[sid])


def probe(path):
    result = run([find_tool("ffprobe"), "-v", "error", "-show_streams", "-show_format", "-of", "json", path])
    data = json.loads(result.stdout)
    video = next((s for s in data["streams"] if s["codec_type"] == "video"), None)
    if not video:
        raise ValueError("文件中没有可读取的画面")
    width, height = int(video["width"]), int(video["height"])
    rotation = float(video.get("tags", {}).get("rotate", 0))
    for side in video.get("side_data_list", []):
        rotation = float(side.get("rotation", rotation))
    sar = video.get("sample_aspect_ratio", "1:1")
    if ":" in sar:
        n, d = sar.split(":")
        if float(d or 0) and float(n or 0):
            # The crop preview and output use display pixels, including anamorphic input.
            width = round(width * float(n) / float(d))
    if int(abs(rotation)) % 180 == 90:
        width, height = height, width
    duration = float(data.get("format", {}).get("duration") or video.get("duration") or 0)
    return {"width": width, "height": height, "duration": duration,
            "audio": any(s["codec_type"] == "audio" for s in data["streams"]), "codec": video.get("codec_name", "")}


def finite(value, low, high, name):
    number = float(value)
    if not math.isfinite(number) or number < low or number > high:
        raise ValueError(f"{name} 应在 {low}～{high} 之间")
    return number


def validated_options(body, info):
    fit = body.get("fit", "cover")
    if fit not in {"cover", "contain", "stretch"}:
        raise ValueError("未知画面适配方式")
    fps = int(body.get("fps", 24))
    if fps not in {15, 24, 30}:
        raise ValueError("帧率仅支持 15、24、30")
    start = finite(body.get("start", 0), 0, max(0, info["duration"] - .05), "起始时间") if info["duration"] else 0
    duration = finite(body.get("duration", 0), 0, 3600, "片段时长")
    if duration and info["duration"]:
        duration = min(duration, info["duration"] - start)
    return {"fit": fit, "zoom": finite(body.get("zoom", 1), 1, 4, "缩放"),
            "x": finite(body.get("x", .5), 0, 1, "横向取景"),
            "y": finite(body.get("y", .5), 0, 1, "纵向取景"),
            "fps": fps, "audio": body.get("audio") is True, "start": start, "duration": duration,
            "quality": "eco" if body.get("quality") == "eco" else "balanced"}


def crop_filter(info, options):
    w, h = info["width"], info["height"]
    fit = options["fit"]
    if fit == "stretch":
        return "scale=800:480,setsar=1"
    factor = (max if fit == "cover" else min)(800 / w, 480 / h)
    if fit == "cover":
        factor *= options["zoom"]
    sw = max(2, math.ceil(w * factor / 2) * 2)
    sh = max(2, math.ceil(h * factor / 2) * 2)
    if fit == "contain":
        # Do not round past the viewport for exact-ratio inputs.
        sw, sh = min(sw, 800), min(sh, 480)
        return f"scale={sw}:{sh},setsar=1,pad=800:480:(ow-iw)/2:(oh-ih)/2:black"
    x = round((sw - 800) * options["x"] / 2) * 2
    y = round((sh - 480) * options["y"] / 2) * 2
    return f"scale={sw}:{sh},setsar=1,crop=800:480:{x}:{y}"


def update_job(jid, **changes):
    with JOBS_LOCK:
        JOBS[jid].update(changes)


def transcode(args, output, jid, duration, begin=5, span=75):
    log = DATA / "jobs" / f"{jid}.log"
    log.parent.mkdir(parents=True, exist_ok=True)
    command = [find_tool("ffmpeg"), "-hide_banner", "-nostdin", "-y", "-progress", "pipe:1", *args, output]
    with log.open("wb") as errors:
        process = subprocess.Popen([str(a) for a in command], stdout=subprocess.PIPE, stderr=errors,
                                   text=True, encoding="utf-8", errors="replace", creationflags=NO_WINDOW)
        try:
            for line in process.stdout:
                if STOP.is_set():
                    process.terminate()
                    raise RuntimeError("操作已停止")
                if line.startswith("out_time_us=") and duration > 0:
                    try:
                        seconds = int(line.split("=", 1)[1]) / 1_000_000
                        update_job(jid, progress=min(begin + span, begin + span * seconds / duration))
                    except ValueError:
                        pass
            code = process.wait(timeout=30)
            if code:
                raise RuntimeError(log.read_text("utf-8", errors="replace")[-1800:])
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()
            process.stdout.close()


def new_job(kind, task, *args):
    jid = secrets.token_hex(8)
    with JOBS_LOCK:
        JOBS[jid] = {"id": jid, "kind": kind, "status": "queued", "progress": 0, "message": "排队中"}

    def worker():
        try:
            update_job(jid, status="running", message="开始处理")
            result = task(jid, *args)
            update_job(jid, status="done", progress=100, message="已完成", result=result)
        except Exception as exc:
            update_job(jid, status="error", message=str(exc))
    EXECUTOR.submit(worker)
    return {"job": jid}


def ensure_installed():
    apk = ROOT / "build" / "lx04-wallpaper.apk"
    if not apk.is_file():
        raise RuntimeError("缺少播放器 APK，请先运行 wallpaper/Build-Player.ps1")
    marker = DATA / "installed-apk.sha256"
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    package_path = adb("shell", "pm", "path", PACKAGE).stdout
    if not package_path.strip() or not marker.is_file() or marker.read_text() != digest:
        result = adb("install", "-r", str(apk), timeout=90)
        if "Success" not in result.stdout:
            raise RuntimeError("播放器安装失败：" + result.stdout)
        marker.write_text(digest)
    adb("shell", "mkdir", "-p", REMOTE)


def player_command(command, **kwargs):
    valid = {"play", "pause", "resume", "next", "previous", "reload", "settings", "home"}
    if command not in valid:
        raise ValueError("未知播放器操作")
    if command == "play" and kwargs.get("id"):
        with STATE_LOCK:
            if not any(i["id"] == kwargs["id"] for i in load_state()["items"]):
                raise ValueError("壁纸不存在")
    args = ["shell", "am", "start", "-n", PACKAGE + "/.MainActivity", "--es", "command", command]
    for key, value in kwargs.items():
        if key == "id" and re.fullmatch(r"[a-f0-9]{16}", str(value)):
            args += ["--es", "id", value]
        elif key in {"muted", "clock"}:
            args += ["--ez", key, "true" if value is True else "false"]
        elif key == "mode" and value in {"single", "order", "random"}:
            args += ["--es", key, value]
        elif key == "interval":
            args += ["--ei", key, str(int(finite(value, 0, 86400, "轮播间隔"))) ]
    result = adb(*args)
    if "Error" in result.stdout:
        raise RuntimeError(result.stdout)
    return {"ok": True}


def device_status():
    try:
        state = adb("get-state", timeout=5)
        if state.stdout.strip() != "device":
            return {"connected": False}
        space = adb("shell", "df", "-k", "/data", timeout=5).stdout.strip().splitlines()[-1].split()
        available = int(space[3]) * 1024
        player = None
        try:
            snapshot = adb("shell", "cat", REMOTE + "/player-state.json", timeout=5, check=False)
            player = json.loads(snapshot.stdout)
        except (ValueError, RuntimeError):
            pass
        return {"connected": True, "model": "LX04", "width": 800, "height": 480,
                "available": available, "serial": SERIAL, "player": player}
    except (RuntimeError, subprocess.TimeoutExpired, ValueError, IndexError, OSError):
        return {"connected": False, "message": "USB 未连接，或 ADB 尚未授权"}


def sync_manifest(state):
    # Publish a complete manifest with an atomic rename after every media file exists.
    manifest = DATA / "device-library.json"
    device_state = {"version": 1, "items": [{k: i[k] for k in ("id", "title", "file", "kind")} for i in state["items"]]}
    write_json(manifest, device_state)
    adb("push", str(manifest), REMOTE + "/library.json.tmp")
    adb("shell", "mv", REMOTE + "/library.json.tmp", REMOTE + "/library.json")


def import_wallpaper(jid, sid, body):
    source = get_source(sid)
    if not source.get("path"):
        raise ValueError("请先录制场景壁纸，再调整裁切")
    path = Path(source["path"])
    info = probe(path)
    options = validated_options(body, info)
    still = path.suffix.lower() in STILL_EXT
    iid = secrets.token_hex(8)
    exports = DATA / "exports"
    exports.mkdir(parents=True, exist_ok=True)
    filename = iid + (".jpg" if still else ".mp4")
    output = exports / filename
    title = str(body.get("title") or source["title"])[:100]
    if still:
        arguments = ["-i", path, "-vf", crop_filter(info, options), "-frames:v", "1", "-q:v", "2"]
        duration = 0
    else:
        duration = options["duration"] or max(.1, info["duration"] - options["start"])
        arguments = ["-ss", str(options["start"]), "-i", path]
        if duration:
            arguments += ["-t", str(duration)]
        arguments += ["-map", "0:v:0", "-vf", crop_filter(info, options) + f",fps={options['fps']}",
                      "-c:v", "libx264", "-preset", "veryfast", "-crf", "26" if options["quality"] == "eco" else "23",
                      "-profile:v", "baseline", "-level:v", "3.0", "-pix_fmt", "yuv420p", "-threads", "2",
                      "-maxrate", "900k" if options["quality"] == "eco" else "1800k", "-bufsize", "3600k",
                      "-g", str(options["fps"] * 2), "-movflags", "+faststart"]
        if options["audio"] and info["audio"]:
            arguments += ["-map", "0:a:0?", "-c:a", "aac", "-b:a", "96k", "-ac", "2"]
        else:
            arguments += ["-an"]
    update_job(jid, message="电脑正在裁切和压缩", progress=5)
    committed = False
    try:
        transcode(arguments, output, jid, duration)
        if not output.is_file() or output.stat().st_size == 0:
            raise RuntimeError("转换结果为空")
        thumbnail = exports / f"{iid}-thumb.jpg"
        run([find_tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-i", output,
             "-frames:v", "1", "-vf", "scale=320:192", "-update", "1", thumbnail])
        update_job(jid, message="正在传入音箱", progress=83)
        with DEVICE_LOCK, STATE_LOCK:
            if not device_status().get("connected"):
                raise RuntimeError("音箱已断开。转换结果保留在电脑，可重新连接后再导入")
            ensure_installed()
            status = device_status()
            if output.stat().st_size + 40 * 1024 * 1024 > status.get("available", 0):
                raise RuntimeError("音箱空间不足，需要保留至少 40MB 空闲空间")
            state = load_state()
            # Include previous imported files if this is a fresh manager data directory.
            if not state["items"]:
                existing = adb("shell", "cat", REMOTE + "/library.json", check=False)
                try:
                    previous = json.loads(existing.stdout)
                    if previous.get("version") == 1 and isinstance(previous.get("items"), list):
                        for item in previous["items"]:
                            if re.fullmatch(r"[a-f0-9]{16}\.(mp4|jpg)", item.get("file", "")):
                                state["items"].append(item)
                except (ValueError, TypeError):
                    pass
            adb("push", str(output), REMOTE + "/" + filename + ".tmp", timeout=180)
            adb("shell", "mv", REMOTE + "/" + filename + ".tmp", REMOTE + "/" + filename)
            item = {"id": iid, "title": title, "file": filename, "kind": "image" if still else "video",
                    "size": output.stat().st_size, "source": sid, "options": options,
                    "created": int(time.time()), "duration": duration}
            state["items"].append(item)
            sync_manifest(state)
            write_json(DATA / "library.json", state)
            committed = True
            player_command("play", id=iid)
        return item
    finally:
        if not committed:
            # Keep the converted output for diagnosis/recovery, but never list a partial import as installed.
            update_job(jid, local_file=str(output))


def capture_scene(jid, sid, body):
    if os.name != "nt":
        raise RuntimeError("场景录制目前仅支持 Windows")
    source = get_source(sid)
    if source["type"] not in {"scene", "web"}:
        raise ValueError("这张壁纸可直接导入，不需要录制")
    seconds = finite(body.get("seconds", 12), 3, 120, "录制时长")
    width, height = 1280, 720
    if source.get("preview"):
        try:
            p = probe(source["preview"])
            ratio = p["width"] / p["height"]
            if ratio < width / height:
                width = max(160, round(height * ratio / 2) * 2)
            else:
                height = max(160, round(width / ratio / 2) * 2)
        except (ValueError, RuntimeError):
            pass
    captures = DATA / "captures"
    captures.mkdir(parents=True, exist_ok=True)
    output = captures / f"{sid}.mp4"
    temporary = captures / f"{sid}-recording.mp4"
    title = "LX04-Capture-" + jid
    exe = wallpaper_exe()
    update_job(jid, message="等待 Wallpaper Engine 预览窗口", progress=3)
    # Scope every open/close to our uniquely named pop-out window, never the desktop wallpaper.
    run([exe, "-control", "openWallpaper", "-file", source["project"], "-playInWindow", title,
         "-width", str(width), "-height", str(height), "-x", "32", "-y", "32", "-borderless", "-activate"], timeout=15)
    try:
        user32 = ctypes.windll.user32
        user32.SetProcessDPIAware()
        user32.FindWindowW.argtypes = [ctypes.c_wchar_p, ctypes.c_wchar_p]
        user32.FindWindowW.restype = ctypes.c_void_p
        deadline = time.monotonic() + 18
        while not user32.FindWindowW(None, title):
            if STOP.wait(.2):
                raise RuntimeError("操作已停止")
            if time.monotonic() > deadline:
                raise RuntimeError("未找到场景预览窗口，请先启动 Wallpaper Engine 后重试")
        # Capturing a hardware-accelerated window via GDI's title= path can return black.
        # Keep only our pop-out visible, then capture its exact client rectangle from DWM.
        # DPI awareness and a physical resize prevent high-DPI scaling from exceeding the screen.
        hwnd = user32.FindWindowW(None, title)
        user32.SetWindowPos.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_uint]
        user32.ShowWindow.argtypes = [ctypes.c_void_p, ctypes.c_int]
        user32.SetForegroundWindow.argtypes = [ctypes.c_void_p]
        user32.ShowWindow(hwnd, 9)
        user32.SetWindowPos(hwnd, ctypes.c_void_p(-1), 32, 32, width, height, 0x0040)
        user32.SetForegroundWindow(hwnd)
        if STOP.wait(4):
            raise RuntimeError("操作已停止")
        from ctypes import wintypes
        rect, point = wintypes.RECT(), wintypes.POINT(0, 0)
        user32.GetClientRect.argtypes = [ctypes.c_void_p, ctypes.POINTER(wintypes.RECT)]
        user32.ClientToScreen.argtypes = [ctypes.c_void_p, ctypes.POINTER(wintypes.POINT)]
        if not user32.GetClientRect(hwnd, ctypes.byref(rect)) or not user32.ClientToScreen(hwnd, ctypes.byref(point)):
            raise RuntimeError("无法定位壁纸预览窗口")
        capture_width, capture_height = rect.right - rect.left, rect.bottom - rect.top
        if capture_width < 16 or capture_height < 16:
            raise RuntimeError("壁纸预览窗口大小无效")
        update_job(jid, message=f"正在录制专用壁纸窗口 · {seconds:g} 秒，请保持窗口可见", progress=8)
        transcode(["-f", "gdigrab", "-framerate", "24", "-draw_mouse", "0", "-offset_x", str(point.x),
                   "-offset_y", str(point.y), "-video_size", f"{capture_width}x{capture_height}", "-i", "desktop",
                   "-t", str(seconds), "-an", "-c:v", "libx264", "-preset", "veryfast", "-crf", "18",
                   "-pix_fmt", "yuv420p", "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2", "-threads", "2",
                   "-movflags", "+faststart"], temporary, jid, seconds, 8, 85)
        check = run([find_tool("ffmpeg"), "-hide_banner", "-i", temporary,
                     "-vf", "blackdetect=d=0.5:pix_th=0.02:pic_th=0.99", "-an", "-f", "null", "-"], timeout=60)
        black_seconds = sum(float(value) for value in re.findall(r"black_duration:([0-9.]+)", check.stderr))
        if black_seconds >= seconds * .95:
            raise RuntimeError("场景录制几乎全黑。请检查专用预览窗口是否正常播放，再重试")
        os.replace(temporary, output)
        preview = captures / f"{sid}.jpg"
        run([find_tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-i", output,
             "-frames:v", "1", "-update", "1", preview])
        with SOURCE_LOCK:
            SOURCES[sid]["path"] = str(output)
            SOURCES[sid]["preview"] = str(preview)
        return public_source(get_source(sid))
    finally:
        run([exe, "-control", "closeWallpaper", "-location", title], check=False)
        temporary.unlink(missing_ok=True)


def delete_item(iid):
    if not re.fullmatch(r"[a-f0-9]{16}", iid):
        raise ValueError("壁纸编号无效")
    with DEVICE_LOCK, STATE_LOCK:
        state = load_state()
        target = next((i for i in state["items"] if i["id"] == iid), None)
        if not target:
            raise ValueError("壁纸不存在")
        state["items"] = [i for i in state["items"] if i["id"] != iid]
        sync_manifest(state)
        player_command("reload")
        adb("shell", "rm", "-f", REMOTE + "/" + target["file"])
        write_json(DATA / "library.json", state)
        (DATA / "exports" / target["file"]).unlink(missing_ok=True)
        (DATA / "exports" / f"{iid}-thumb.jpg").unlink(missing_ok=True)
    return {"ok": True}


class Handler(BaseHTTPRequestHandler):
    server_version = "LX04Wallpaper/1.0"

    def log_message(self, fmt, *args):
        # Do not log local media paths or URL queries.
        if args and str(args[1] if len(args) > 1 else "") in {"400", "403", "404", "500"}:
            print(fmt % args, flush=True)

    def valid_host(self):
        return self.headers.get("Host", "") in {f"127.0.0.1:{self.server.server_port}", f"localhost:{self.server.server_port}"}

    def headers_common(self):
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Content-Security-Policy", "default-src 'self'; img-src 'self' blob:; media-src 'self' blob:; style-src 'self'; script-src 'self'; frame-ancestors 'none'; connect-src 'self'")

    def send_json(self, value, code=200):
        payload = json.dumps(value, ensure_ascii=False).encode("utf-8")
        self.send_response(code); self.headers_common()
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(payload))); self.end_headers()
        self.wfile.write(payload)

    def send_file(self, path, *, mime=None):
        path = Path(path)
        if not path.is_file():
            self.send_error(404); return
        total = path.stat().st_size
        start, end = 0, total - 1
        range_header = self.headers.get("Range")
        partial = False
        if range_header:
            match = re.fullmatch(r"bytes=(\d*)-(\d*)", range_header)
            if not match or not any(match.groups()):
                self.send_error(416); return
            a, b = match.groups()
            if a:
                start = int(a); end = min(total - 1, int(b)) if b else total - 1
            else:
                start = max(0, total - int(b))
            if start > end or start >= total:
                self.send_response(416); self.send_header("Content-Range", f"bytes */{total}"); self.send_header("Content-Length", "0"); self.end_headers(); return
            partial = True
        self.send_response(206 if partial else 200); self.headers_common()
        self.send_header("Content-Type", mime or mimetypes.guess_type(str(path))[0] or "application/octet-stream")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        self.send_header("Cache-Control", "no-cache")
        if partial:
            self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
        self.end_headers()
        with path.open("rb") as file:
            file.seek(start); remaining = end - start + 1
            while remaining:
                block = file.read(min(256 * 1024, remaining))
                if not block: break
                self.wfile.write(block); remaining -= len(block)

    def do_GET(self):
        if not self.valid_host():
            self.send_error(403); return
        parsed = urlsplit(self.path)
        path = unquote(parsed.path)
        try:
            if path == "/api/health":
                return self.send_json({"app": "lx04-wallpaper", "version": 1})
            if path == "/api/sources":
                with SOURCE_LOCK:
                    sources = [public_source(s) for s in SOURCES.values()]
                return self.send_json({"sources": sorted(sources, key=lambda s: s["title"].lower())})
            if path == "/api/device":
                return self.send_json(device_status())
            if path == "/api/library":
                with STATE_LOCK:
                    return self.send_json(load_state())
            if path.startswith("/api/jobs/"):
                with JOBS_LOCK:
                    return self.send_json(JOBS[path.rsplit("/", 1)[-1]])
            if path.startswith("/api/probe/"):
                source = get_source(path.rsplit("/", 1)[-1])
                if not source.get("path"):
                    return self.send_json({"capture_required": True})
                return self.send_json(probe(source["path"]))
            match = re.fullmatch(r"/source/([a-f0-9]{20})/(media|preview)", path)
            if match:
                source = get_source(match[1]); target = source["path"] if match[2] == "media" else source["preview"]
                if not target:
                    self.send_error(404); return
                return self.send_file(target)
            match = re.fullmatch(r"/export/([a-f0-9]{16})/(media|preview)", path)
            if match:
                with STATE_LOCK:
                    item = next(i for i in load_state()["items"] if i["id"] == match[1])
                name = item["file"] if match[2] == "media" else match[1] + "-thumb.jpg"
                return self.send_file(DATA / "exports" / name)
            static = {"/": "index.html", "/app.js": "app.js", "/style.css": "style.css", "/favicon.svg": "favicon.svg"}
            if path in static:
                return self.send_file(WEB / static[path])
            self.send_error(404)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass
        except (ValueError, KeyError, StopIteration) as exc:
            self.send_json({"error": str(exc) or "条目不存在"}, 400)
        except Exception as exc:
            self.send_json({"error": str(exc)}, 500)

    def do_POST(self):
        if not self.valid_host():
            self.send_error(403); return
        origin = self.headers.get("Origin")
        allowed = {f"http://127.0.0.1:{self.server.server_port}", f"http://localhost:{self.server.server_port}"}
        # Reject cross-site requests before reading bodies or invoking any local action.
        if origin not in allowed or self.headers.get("Sec-Fetch-Site") == "cross-site":
            self.send_error(403); return
        try:
            length = int(self.headers.get("Content-Length", 0))
            if not 0 <= length <= 16384:
                raise ValueError("请求过大")
            if "application/json" not in self.headers.get("Content-Type", ""):
                raise ValueError("请求应为 JSON")
            body = json.loads(self.rfile.read(length) or b"{}")
            if not isinstance(body, dict):
                raise ValueError("请求格式无效")
            path = urlsplit(self.path).path
            if path == "/api/scan":
                return self.send_json({"ok": True, "skipped": scan_library()})
            if path == "/api/local":
                source = register_source(body.get("path", ""))
                with SOURCE_LOCK:
                    write_json(DATA / "local-sources.json", [s["path"] for s in SOURCES.values() if s["origin"] == "本地文件"])
                return self.send_json(public_source(source))
            if path == "/api/pick":
                picked = json.loads(run([sys.executable, ROOT / "picker.py"], timeout=300).stdout)
                if not picked.get("path"):
                    return self.send_json({"cancelled": True})
                source = register_source(picked["path"])
                with SOURCE_LOCK:
                    write_json(DATA / "local-sources.json", [s["path"] for s in SOURCES.values() if s["origin"] == "本地文件"])
                return self.send_json(public_source(source))
            if path == "/api/import":
                source = get_source(body["source"])
                if not source.get("path"):
                    raise ValueError("请先录制这张场景壁纸")
                return self.send_json(new_job("import", import_wallpaper, body["source"], body))
            if path == "/api/capture":
                get_source(body["source"])
                return self.send_json(new_job("capture", capture_scene, body["source"], body))
            if path == "/api/control":
                with DEVICE_LOCK:
                    return self.send_json(player_command(body.pop("command"), **body))
            if path == "/api/delete":
                return self.send_json(delete_item(body["id"]))
            if path == "/api/shutdown":
                with JOBS_LOCK:
                    if any(j["status"] in {"running", "queued"} for j in JOBS.values()):
                        raise ValueError("请等待当前导入或录制完成后再关闭")
                self.send_json({"ok": True})
                threading.Thread(target=self.server.shutdown, daemon=True).start(); return
            self.send_error(404)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass
        except (ValueError, KeyError, TypeError) as exc:
            self.send_json({"error": str(exc)}, 400)
        except Exception as exc:
            self.send_json({"error": str(exc)}, 500)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=18704)
    args = parser.parse_args()
    DATA.mkdir(parents=True, exist_ok=True)
    scan_library()
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    print(f"LX04 wallpaper manager: http://127.0.0.1:{args.port}/", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        STOP.set(); EXECUTOR.shutdown(wait=True, cancel_futures=True); server.server_close()


if __name__ == "__main__":
    main()
