"""桥接心跳：证明「进程活着」之外还活着。

控制中心只能看到 python 进程在不在（PEB 里的命令行），看不出这个进程是不是卡在
某次 SSH 阻塞里。每个桥接在自己的主循环里调一次 beat("deck")，控制中心读
%LOCALAPPDATA%\\LX04Center\\hb\\<key>.json，超过阈值没有心跳就标「无响应」。

设计取舍：
- 自己写时间戳而不是让控制中心去探端口：桥接本来就忙，多开一个端口没必要；
- 文件原子替换（先写 .tmp 再 os.replace），避免控制中心读到半截 JSON；
- 默认 1 秒最多写一次，主循环 0.25 秒转一圈也不会把磁盘写爆；
- 任何异常都吞掉：心跳失败绝不能影响桥接本体的工作。
"""

from __future__ import annotations

import atexit
import json
import os
import tempfile
import time

# 控制中心读这个目录；LOCALAPPDATA 不存在时退回临时目录（非 Windows 上跑测试用）
HB_DIR = os.path.join(
    os.environ.get("LOCALAPPDATA") or tempfile.gettempdir(),
    "LX04Center",
    "hb",
)

_last_write = 0.0
_MIN_INTERVAL = 1.0        # 同一进程最多每秒落一次盘
_atexit_hooked = False     # 只挂一次退出清理，避免每次 beat 都注册回调


def hb_path(tag: str) -> str:
    return os.path.join(HB_DIR, f"{tag}.json")


def beat(tag: str, min_interval: float = _MIN_INTERVAL, **extra) -> bool:
    """写一次心跳。返回是否真的写了（被节流或出错时返回 False）。

    tag 用控制中心那边的模块 key：deck / board / monitor / pet / music / voice。
    extra 里的短字段会一起写进文件，方便排障（比如 loop 计数、设备连接状态）。
    """
    global _last_write, _atexit_hooked
    now = time.time()
    if now - _last_write < min_interval:
        return False
    if not _atexit_hooked:
        # 正常退出就把自己的心跳撤掉，否则「已停止」会被读成「无响应」
        try:
            atexit.register(clear, tag)
            _atexit_hooked = True
        except Exception:
            pass
    try:
        os.makedirs(HB_DIR, exist_ok=True)
        payload = {"tag": tag, "pid": os.getpid(), "at": round(now, 3)}
        for k, v in extra.items():
            if isinstance(v, (str, int, float, bool)) or v is None:
                payload[k] = v
        dst = hb_path(tag)
        tmp = dst + f".{os.getpid()}.tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False)
        os.replace(tmp, dst)      # 原子替换，读方永远看不到半截文件
        _last_write = now
        return True
    except Exception:
        return False


def clear(tag: str) -> None:
    """正常退出时抹掉自己的心跳，免得控制中心把「已停止」误读成「无响应」。"""
    try:
        os.remove(hb_path(tag))
    except Exception:
        pass


def read(tag: str):
    """调试用：返回 (age_seconds, payload)；文件不存在返回 (None, None)。"""
    try:
        with open(hb_path(tag), "r", encoding="utf-8") as f:
            d = json.load(f)
        return time.time() - float(d.get("at", 0)), d
    except Exception:
        return None, None


if __name__ == "__main__":
    import sys
    if len(sys.argv) > 1:
        for t in sys.argv[1:]:
            age, d = read(t)
            print(f"{t:8s} " + ("无心跳" if age is None else f"{age:6.1f}s 前  pid={d.get('pid')}  {d}"))
    else:
        # 自测：连写三次应只落一次，读回 pid 与间隔
        print("beat#1", beat("_selftest", min_interval=0))
        print("beat#2", beat("_selftest", min_interval=0))
        age, d = read("_selftest")
        print("read", round(age, 3), d)
        clear("_selftest")
        print("cleared", read("_selftest"))