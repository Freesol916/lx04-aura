"""QQ 音乐桌面窗口探针、QQ 音乐公开接口检索与 Core Audio / WM_APPCOMMAND 直控工具。"""

from __future__ import annotations

import base64
import ctypes
import ctypes.wintypes as wintypes
import json
import os
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

WM_APPCOMMAND = 0x0319
APPCOMMAND_MEDIA_NEXTTRACK = 11
APPCOMMAND_MEDIA_PREVIOUSTRACK = 12
APPCOMMAND_MEDIA_PLAY_PAUSE = 14

_APPCOMMAND_MAP = {
    "next": APPCOMMAND_MEDIA_NEXTTRACK,
    "prev": APPCOMMAND_MEDIA_PREVIOUSTRACK,
    "toggle": APPCOMMAND_MEDIA_PLAY_PAUSE,
}


def parse_qqmusic_window_title(raw_title: str) -> Optional[Tuple[str, str]]:
    """解析 QQ 音乐主窗口标题中的 `(title, artist)`；非播放标题返回 None。"""
    text = (raw_title or "").strip()
    if not text:
        return None
    low = text.lower()
    if low in ("qq音乐", "qqmusic", "qq music"):
        return None
    for suffix in (" - QQ音乐", " - QQMusic", " - QQ Music"):
        if text.endswith(suffix):
            text = text[: -len(suffix)].strip()
            break
    if " - " not in text:
        return None
    title, artist = text.rsplit(" - ", 1)
    title = title.strip()
    artist = artist.strip()
    if not title or title.lower() in ("qq音乐", "qqmusic"):
        return None
    return (title, artist)


def _find_qqmusic_windows_raw() -> List[Tuple[int, str]]:
    """枚举属于 `QQMusic.exe` 的可见顶层窗口 `(hwnd, title)`。"""
    if os.name != "nt":
        return []
    user32 = ctypes.windll.user32
    kernel32 = ctypes.windll.kernel32
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    matches: List[Tuple[int, str]] = []

    enum_proc_type = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)

    def _callback(hwnd: int, _lparam: int) -> bool:
        try:
            length = user32.GetWindowTextLengthW(hwnd)
            if length <= 0 or length > 256:
                return True
            pid = wintypes.DWORD(0)
            user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
            if not pid.value:
                return True
            hproc = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid.value)
            if not hproc:
                return True
            try:
                pbuf = ctypes.create_unicode_buffer(512)
                psize = wintypes.DWORD(512)
                if not kernel32.QueryFullProcessImageNameW(hproc, 0, pbuf, ctypes.byref(psize)):
                    return True
                exe_name = os.path.basename(pbuf.value).lower()
                if exe_name != "qqmusic.exe":
                    return True
            finally:
                kernel32.CloseHandle(hproc)

            tbuf = ctypes.create_unicode_buffer(length + 1)
            user32.GetWindowTextW(hwnd, tbuf, length + 1)
            title = tbuf.value.strip()
            if title:
                matches.append((int(hwnd), title))
        except Exception:
            pass
        return True

    user32.EnumWindows(enum_proc_type(_callback), 0)
    return matches


def query_qqmusic_window() -> Optional[Dict[str, Any]]:
    """探测正在运行的 QQ 音乐主窗口；返回含 hwnd、title、artist 的信息字典。"""
    wins = _find_qqmusic_windows_raw()
    if not wins:
        return None
    first_hwnd = wins[0][0]
    for hwnd, raw_title in wins:
        parsed = parse_qqmusic_window_title(raw_title)
        if parsed is not None:
            return {
                "hwnd": hwnd,
                "title": parsed[0],
                "artist": parsed[1],
                "app_id": "QQMusic.exe",
            }
    return {
        "hwnd": first_hwnd,
        "title": "",
        "artist": "",
        "app_id": "QQMusic.exe",
    }


def send_qqmusic_appcommand(action: str) -> bool:
    """直接向 QQ 音乐窗口投递 WM_APPCOMMAND 媒体指令，无须键盘焦点。"""
    if os.name != "nt" or action not in _APPCOMMAND_MAP:
        return False
    wins = _find_qqmusic_windows_raw()
    if not wins:
        return False
    cmd_code = _APPCOMMAND_MAP[action]
    lparam = (cmd_code & 0xFFFF) << 16
    user32 = ctypes.windll.user32
    SMTO_ABORTIFHUNG = 0x0002
    for hwnd, _ in wins:
        try:
            res = ctypes.c_size_t(0)
            ok = user32.SendMessageTimeoutW(
                wintypes.HWND(hwnd),
                WM_APPCOMMAND,
                wintypes.WPARAM(hwnd),
                wintypes.LPARAM(lparam),
                SMTO_ABORTIFHUNG,
                1000,
                ctypes.byref(res),
            )
            if ok:
                return True
        except Exception:
            continue
    return False


def adjust_system_volume(delta: float) -> bool:
    """通过 Windows Core Audio COM (`IAudioEndpointVolume`) 步进调整系统主音量。"""
    if os.name != "nt":
        return False
    try:
        import comtypes
        from ctypes import HRESULT, POINTER, byref, c_float, c_uint
        from ctypes.wintypes import BOOL, DWORD
        from comtypes import COMMETHOD, GUID, IUnknown

        class IAudioEndpointVolume(IUnknown):
            _iid_ = GUID("{5CDF2C82-841E-4546-9722-0CF74078229A}")
            _methods_ = [
                COMMETHOD([], HRESULT, "RegisterControlChangeNotify", (["in"], ctypes.c_void_p, "pNotify")),
                COMMETHOD([], HRESULT, "UnregisterControlChangeNotify", (["in"], ctypes.c_void_p, "pNotify")),
                COMMETHOD([], HRESULT, "GetChannelCount", (["out"], POINTER(c_uint), "pnChannelCount")),
                COMMETHOD([], HRESULT, "SetMasterVolumeLevel", (["in"], c_float, "fLevelDB"), (["in"], POINTER(GUID), "pguidEventContext")),
                COMMETHOD([], HRESULT, "SetMasterVolumeLevelScalar", (["in"], c_float, "fLevel"), (["in"], POINTER(GUID), "pguidEventContext")),
                COMMETHOD([], HRESULT, "GetMasterVolumeLevel", (["out"], POINTER(c_float), "pfLevelDB")),
                COMMETHOD([], HRESULT, "GetMasterVolumeLevelScalar", (["out"], POINTER(c_float), "pfLevel")),
                COMMETHOD([], HRESULT, "SetChannelVolumeLevel", (["in"], c_uint, "nChannel"), (["in"], c_float, "fLevelDB"), (["in"], POINTER(GUID), "pguidEventContext")),
                COMMETHOD([], HRESULT, "SetChannelVolumeLevelScalar", (["in"], c_uint, "nChannel"), (["in"], c_float, "fLevel"), (["in"], POINTER(GUID), "pguidEventContext")),
                COMMETHOD([], HRESULT, "GetChannelVolumeLevel", (["in"], c_uint, "nChannel"), (["out"], POINTER(c_float), "pfLevelDB")),
                COMMETHOD([], HRESULT, "GetChannelVolumeLevelScalar", (["in"], c_uint, "nChannel"), (["out"], POINTER(c_float), "pfLevel")),
                COMMETHOD([], HRESULT, "SetMute", (["in"], BOOL, "bMute"), (["in"], POINTER(GUID), "pguidEventContext")),
                COMMETHOD([], HRESULT, "GetMute", (["out"], POINTER(BOOL), "pbMute")),
            ]

        class IMMDevice(IUnknown):
            _iid_ = GUID("{D666063F-1587-4E43-81F1-B948E807363F}")
            _methods_ = [
                COMMETHOD([], HRESULT, "Activate", (["in"], POINTER(GUID), "iid"), (["in"], DWORD, "dwClsCtx"), (["in"], ctypes.c_void_p, "pActivationParams"), (["out"], POINTER(POINTER(IUnknown)), "ppInterface")),
            ]

        class IMMDeviceEnumerator(IUnknown):
            _iid_ = GUID("{A95664D2-9614-4F35-A746-DE8DB63617E6}")
            _methods_ = [
                COMMETHOD([], HRESULT, "EnumAudioEndpoints", (["in"], ctypes.c_int, "dataFlow"), (["in"], DWORD, "dwStateMask"), (["out"], POINTER(ctypes.c_void_p), "ppDevices")),
                COMMETHOD([], HRESULT, "GetDefaultAudioEndpoint", (["in"], ctypes.c_int, "dataFlow"), (["in"], ctypes.c_int, "role"), (["out"], POINTER(POINTER(IMMDevice)), "ppEndpoint")),
            ]

        comtypes.CoInitialize()
        enum_clsid = GUID("{BCDE0395-E52F-467C-8E3D-C4579291692E}")
        enumerator = comtypes.CoCreateInstance(enum_clsid, interface=IMMDeviceEnumerator)
        dev = enumerator.GetDefaultAudioEndpoint(0, 1)
        ep = dev.Activate(byref(IAudioEndpointVolume._iid_), 23, None).QueryInterface(IAudioEndpointVolume)
        cur = float(ep.GetMasterVolumeLevelScalar())
        nxt = max(0.0, min(1.0, cur + delta))
        ctx = GUID()
        if delta > 0:
            ep.SetMute(False, byref(ctx))
        ep.SetMasterVolumeLevelScalar(nxt, byref(ctx))
        return True
    except Exception:
        return False


def build_qqmusic_cover_url(album_mid: str) -> str:
    mid = (album_mid or "").strip()
    if not mid:
        return ""
    return f"https://y.gtimg.cn/music/photo_new/T002R300x300M000{mid}.jpg"


def parse_musicu_search_response(data: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    """解析 QQ 音乐 desktop 搜索接口 (`musicu.fcg`) 返回的首个匹配曲目详情。"""
    if not isinstance(data, dict):
        return None
    items = (
        data.get("req_1", {})
        .get("data", {})
        .get("body", {})
        .get("song", {})
        .get("list", [])
    )
    if not isinstance(items, list) or not items:
        return None
    song = items[0]
    if not isinstance(song, dict):
        return None
    name = str(song.get("name") or song.get("title") or "").strip()
    singers = song.get("singer") or []
    singer_names = [str(s.get("name", "")).strip() for s in singers if isinstance(s, dict) and s.get("name")]
    album_obj = song.get("album") if isinstance(song.get("album"), dict) else {}
    album_name = str(album_obj.get("name") or "").strip()
    album_mid = str(album_obj.get("mid") or "").strip()
    interval = song.get("interval") or 0
    try:
        duration_s = float(interval)
    except (TypeError, ValueError):
        duration_s = 0.0
    return {
        "title": name,
        "artist": " / ".join(singer_names),
        "album": album_name,
        "album_mid": album_mid,
        "duration_s": max(0.0, duration_s),
        "cover_url": build_qqmusic_cover_url(album_mid),
    }


def parse_smartbox_response(data: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    """解析 QQ 音乐轻量提示接口 (`smartbox_new.fcg`) 返回的首个曲目与 song_mid。"""
    if not isinstance(data, dict):
        return None
    items = data.get("data", {}).get("song", {}).get("itemlist", [])
    if not isinstance(items, list) or not items:
        return None
    song = items[0]
    if not isinstance(song, dict):
        return None
    return {
        "title": str(song.get("name", "")).strip(),
        "artist": str(song.get("singer", "")).strip(),
        "song_mid": str(song.get("mid", "")).strip(),
        "album": "",
        "album_mid": "",
        "duration_s": 0.0,
        "cover_url": "",
    }


def parse_single_song_response(data: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    """解析 QQ 音乐单曲详情接口 (`fcg_play_single_song.fcg`) 返回的专辑、时长与封面信息。"""
    if not isinstance(data, dict):
        return None
    items = data.get("data")
    if not isinstance(items, list) or not items:
        return None
    song = items[0]
    if not isinstance(song, dict):
        return None
    name = str(song.get("name") or song.get("title") or "").strip()
    singers = song.get("singer") or []
    singer_names = [str(s.get("name", "")).strip() for s in singers if isinstance(s, dict) and s.get("name")]
    album_obj = song.get("album") if isinstance(song.get("album"), dict) else {}
    album_name = str(album_obj.get("name") or album_obj.get("title") or "").strip()
    album_mid = str(album_obj.get("mid") or "").strip()
    interval = song.get("interval") or 0
    try:
        duration_s = float(interval)
    except (TypeError, ValueError):
        duration_s = 0.0
    return {
        "title": name,
        "artist": " / ".join(singer_names),
        "album": album_name,
        "album_mid": album_mid,
        "duration_s": max(0.0, duration_s),
        "cover_url": build_qqmusic_cover_url(album_mid),
    }


class QQMusicApiClient:
    """带内存缓存的 QQ 音乐公开搜索与官方高清专辑封面拉取器。"""

    _SEARCH_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg"
    _SMARTBOX_URL = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg"
    _DETAIL_URL = "https://c.y.qq.com/v8/fcg-bin/fcg_play_single_song.fcg"
    _LYRIC_URL = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg"
    _HEADERS = {
        "Referer": "https://y.qq.com/",
        "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
    }

    def __init__(self, timeout_sec: float = 4.0) -> None:
        self.timeout_sec = timeout_sec
        self._track_cache: Dict[Tuple[str, str], Optional[Dict[str, Any]]] = {}
        self._cover_cache: Dict[str, str] = {}
        self._lyric_cache: Dict[Tuple[str, str], str] = {}

    def fetch_song_detail(self, song_mid: str) -> Optional[Dict[str, Any]]:
        mid = (song_mid or "").strip()
        if not mid:
            return None
        try:
            url = f"{self._DETAIL_URL}?songmid={urllib.parse.quote(mid)}&tpl=yqq_song_detail&format=json"
            req = urllib.request.Request(url, headers=self._HEADERS)
            with urllib.request.urlopen(req, timeout=self.timeout_sec) as resp:
                raw = json.loads(resp.read().decode("utf-8", errors="replace"))
            return parse_single_song_response(raw)
        except Exception:
            return None

    def search_track(self, title: str, artist: str = "") -> Optional[Dict[str, Any]]:
        key = ((title or "").strip().lower(), (artist or "").strip().lower())
        if not key[0]:
            return None
        if key in self._track_cache:
            return self._track_cache[key]

        query_text = f"{title.strip()} {artist.strip()}".strip()
        meta: Optional[Dict[str, Any]] = None
        try:
            body = json.dumps(
                {
                    "req_1": {
                        "method": "DoSearchForQQMusicDesktop",
                        "module": "music.search.SearchCgiService",
                        "param": {
                            "num_per_page": 2,
                            "page_num": 1,
                            "query": query_text,
                            "search_type": 0,
                        },
                    }
                },
                ensure_ascii=False,
            ).encode("utf-8")
            req = urllib.request.Request(
                self._SEARCH_URL,
                data=body,
                headers={**self._HEADERS, "Content-Type": "application/json"},
            )
            with urllib.request.urlopen(req, timeout=self.timeout_sec) as resp:
                raw = json.loads(resp.read().decode("utf-8", errors="replace"))
            meta = parse_musicu_search_response(raw)
        except Exception:
            meta = None

        if meta is None:
            try:
                url = f"{self._SMARTBOX_URL}?is_xml=0&format=json&key={urllib.parse.quote(query_text)}"
                req = urllib.request.Request(url, headers=self._HEADERS)
                with urllib.request.urlopen(req, timeout=self.timeout_sec) as resp:
                    raw = json.loads(resp.read().decode("utf-8", errors="replace"))
                sb = parse_smartbox_response(raw)
                if sb:
                    detail = self.fetch_song_detail(sb.get("song_mid", "")) if sb.get("song_mid") else None
                    meta = detail if detail else sb
            except Exception:
                meta = None

        if len(self._track_cache) >= 128:
            self._track_cache.clear()
        self._track_cache[key] = meta
        return meta

    def download_cover_b64(self, cover_url: str) -> str:
        if not cover_url:
            return ""
        if cover_url in self._cover_cache:
            return self._cover_cache[cover_url]
        try:
            req = urllib.request.Request(cover_url, headers=self._HEADERS)
            with urllib.request.urlopen(req, timeout=self.timeout_sec) as resp:
                raw = resp.read()
            if len(raw) < 256 or len(raw) > 4 * 1024 * 1024:
                return ""
            b64 = base64.b64encode(raw).decode("ascii")
            if len(self._cover_cache) >= 64:
                self._cover_cache.clear()
            self._cover_cache[cover_url] = b64
            return b64
        except Exception:
            return ""

    def fetch_lyrics_lrc(self, title: str, artist: str = "") -> str:
        """按「歌名 + 歌手」匹配 QQ 音乐曲库，拉取该曲目的原始 LRC 文本（副屏歌词用）。"""
        key = ((title or "").strip().lower(), (artist or "").strip().lower())
        if not key[0]:
            return ""
        if key in self._lyric_cache:
            return self._lyric_cache[key]

        lrc = ""
        meta = self.search_track(title, artist)
        mid = (meta or {}).get("song_mid", "") if meta else ""
        if not mid:
            # 搜索接口只回专辑信息，缺 song_mid 时再用轻量提示接口拿曲目 mid
            try:
                query_text = f"{title.strip()} {artist.strip()}".strip()
                url = f"{self._SMARTBOX_URL}?is_xml=0&format=json&key={urllib.parse.quote(query_text)}"
                req = urllib.request.Request(url, headers=self._HEADERS)
                with urllib.request.urlopen(req, timeout=self.timeout_sec) as resp:
                    sb = parse_smartbox_response(json.loads(resp.read().decode("utf-8", errors="replace")))
                mid = (sb or {}).get("song_mid", "")
            except Exception:
                mid = ""
        if mid:
            try:
                url = (
                    f"{self._LYRIC_URL}?songmid={urllib.parse.quote(mid)}&songtype=0&format=json"
                    "&nobase64=1&g_tk=5381&loginUin=0&hostUin=0&inCharset=utf8&outCharset=utf-8"
                    "&notice=0&platform=yqq.json&needNewCode=0"
                )
                req = urllib.request.Request(url, headers=self._HEADERS)
                with urllib.request.urlopen(req, timeout=self.timeout_sec) as resp:
                    data = json.loads(resp.read().decode("utf-8", errors="replace"))
                lrc = str(data.get("lyric", "") or "")
            except Exception:
                lrc = ""

        if lrc and "[00:" not in lrc:
            lrc = ""
        if len(lrc) > 6000:
            lrc = lrc[:6000]

        if len(self._lyric_cache) >= 64:
            self._lyric_cache.clear()
        self._lyric_cache[key] = lrc
        return lrc

