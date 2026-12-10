"""Prepare the original dsh-pet alpha videos for the LX04 native renderer."""
from __future__ import annotations

import hashlib
import json
import pathlib
import subprocess
import time
import urllib.parse
import urllib.request
from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parent
WORKSPACE = ROOT.parent
COMMIT = "c696095c5786e0eeb25fec0f37a9cdcf30059151"
FFMPEG = WORKSPACE / "tools/ffmpeg/ffmpeg-9.0.2-essentials_build/bin/ffmpeg.exe"
ASSETS = ROOT / "android/assets"
SOURCES = ROOT / "source-media"
FPS = 12
WIDTH, HEIGHT = 512, 288
CLIPS = {
    "idle": "待机呼吸休闲",
    "thinking": "工作状态-思考冒泡",
    "working": "工作状态-忙碌点按",
    "organizing": "工作状态-清点归档",
    "waiting": "工作状态-原地踱步张望",
    "completed": "工作状态-雀跃庆祝",
    "error": "工作状态-垂头叹气冒汗",
    "sleep": "原地小憩沉眠",
    "touch": "点击回应-元气挥手",
    "touch_shy": "点击回应-害羞惊讶",
    "touch_happy": "点击回应-开心跃动",
    "touch_tickled": "点击回应-挠痒咯咯笑",
    "touch_angry": "点击回应-傲娇生气",
    "stretch": "超大伸懒腰",
    "yawn": "哈欠连天",
    "hum": "悠闲哼歌",
    "flower": "凭空生花",
    "snack": "大口吃零食",
    "magic": "扑克魔术",
    "cat": "撸猫",
    "dance": "轻快摇摆舞",
    "bubbles": "鲸鱼吐泡泡特效",
    "code": "写代码",
    "ponder": "深度思考碎碎念",
}


def download(relative: str, target: pathlib.Path) -> None:
    if target.exists():
        return
    suffix = urllib.parse.quote(relative)
    urls = ["https://raw.githubusercontent.com/PC2005-cloud/dsh-pet/" + COMMIT + "/" + suffix,
            "https://cdn.jsdelivr.net/gh/PC2005-cloud/dsh-pet@" + COMMIT + "/" + suffix]
    for attempt in range(4):
        try:
            request = urllib.request.Request(urls[attempt % 2], headers={"User-Agent": "LX04-Codex-Pet"})
            with urllib.request.urlopen(request, timeout=20) as response:
                content = response.read()
            break
        except OSError:
            if attempt == 3:
                raise
            time.sleep(1)
    tree = WORKSPACE / "references/dsh-pet/tree.json"
    if tree.exists():
        entry = next((x for x in json.loads(tree.read_text(encoding="utf-8"))["tree"] if x["path"] == relative), None)
        if entry and hashlib.sha1(b"blob " + str(len(content)).encode() + b"\0" + content).hexdigest() != entry["sha"]:
            raise RuntimeError("Asset does not match pinned upstream Git blob: " + relative)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(content)


def main() -> None:
    SOURCES.mkdir(parents=True, exist_ok=True)
    ASSETS.mkdir(parents=True, exist_ok=True)
    manifest_path = ASSETS / "pet-manifest.json"
    old = json.loads(manifest_path.read_text(encoding="utf-8")) if manifest_path.exists() else {}
    animations = dict(old.get("animations", {}))
    for key, original in CLIPS.items():
        source = SOURCES / (key + ".webm")
        download("dsh-pet/assets/webm/" + original + ".webm", source)
        output = ASSETS / "pet" / key
        output.mkdir(parents=True, exist_ok=True)
        previous = old.get("animations", {}).get(key)
        if previous and len(list(output.glob("*.webp"))) == previous["frames"]:
            animations[key] = previous
            print(f"{key}: cached {previous['frames']} frames", flush=True)
            continue
        args = [str(FFMPEG), "-nostdin", "-hide_banner", "-loglevel", "error", "-threads", "2",
                "-c:v", "libvpx-vp9", "-i", str(source), "-an", "-vf",
                f"fps={FPS},scale={WIDTH}:{HEIGHT}:flags=lanczos", "-pix_fmt", "rgba", "-f", "rawvideo", "pipe:1"]
        count = 0
        alpha_verified = False
        with (SOURCES / (key + ".decode.log")).open("wb") as errors:
            process = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=errors)
            assert process.stdout is not None
            frame_bytes = WIDTH * HEIGHT * 4
            while True:
                data = process.stdout.read(frame_bytes)
                if not data:
                    break
                if len(data) != frame_bytes:
                    process.kill()
                    raise RuntimeError("Incomplete RGBA frame: " + key)
                image = Image.frombytes("RGBA", (WIDTH, HEIGHT), data)
                if count == 0:
                    low, high = image.getchannel("A").getextrema()
                    alpha_verified = low == 0 and high > 0
                    if not alpha_verified:
                        process.kill()
                        raise RuntimeError("Original alpha channel was not decoded: " + key)
                image.save(output / f"{count:04d}.webp", "WEBP", lossless=True, method=3, exact=True)
                count += 1
            if process.wait() != 0 or count == 0:
                raise RuntimeError("FFmpeg failed: " + key)
        animations[key] = {"frames": count, "fps": FPS, "width": WIDTH, "height": HEIGHT,
                           "source": original, "alpha_verified": alpha_verified,
                           "source_sha256": hashlib.sha256(source.read_bytes()).hexdigest()}
        manifest_path.write_text(json.dumps({"upstream":"https://github.com/PC2005-cloud/dsh-pet", "commit":COMMIT,
            "animations":animations}, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"{key}: {count} transparent frames", flush=True)
    license_file = ASSETS / "licenses/dsh-pet-MIT.txt"
    download("LICENSE", license_file)
    icon = ROOT / "android/res/drawable/pet_icon.png"
    download("dsh-pet/assets/logo.png", icon)
    manifest = {"upstream": "https://github.com/PC2005-cloud/dsh-pet", "commit": COMMIT,
                "animations": animations}
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    prepare_orbit_mascots()
    prepare_ai_girl_mascots()
    total = sum(p.stat().st_size for p in ASSETS.rglob("*.webp"))
    print(f"Ready: {sum(x['frames'] for x in animations.values())} frames, {total/1048576:.1f} MiB", flush=True)


def _download_github_raw(repo: str, branch: str, path: str, target: pathlib.Path) -> pathlib.Path:
    if target.exists() and target.stat().st_size > 0:
        return target
    urls = [
        f"https://raw.githubusercontent.com/{repo}/{branch}/{path}",
        f"https://cdn.jsdelivr.net/gh/{repo}@{branch}/{path}",
    ]
    for attempt in range(4):
        try:
            req = urllib.request.Request(urls[attempt % 2], headers={"User-Agent": "LX04-Codex-Pet"})
            with urllib.request.urlopen(req, timeout=25) as resp:
                data = resp.read()
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
            return target
        except OSError:
            if attempt == 3:
                raise
            time.sleep(1)
    return target


def prepare_ai_girl_mascots() -> None:
    """下载并预处理 AwesomeHou/openpet-ai-girls 拟人化 GPT/Claude/Gemini 精灵表与头像。"""
    repo = "AwesomeHou/openpet-ai-girls"
    branch = "main"
    src_dir = SOURCES / "ai-girls"
    mascots_dir = ASSETS / "mascots"
    mascots_dir.mkdir(parents=True, exist_ok=True)

    cols, rows = 8, 9
    cell_w, cell_h = 160, 176
    specs = {
        "gpt_girl": ("chatgpt/spritesheet.webp", "gpt_girl_sheet.webp", "gpt_avatar.png"),
        "claude_girl": ("claude/spritesheet.webp", "claude_girl_sheet.webp", "claude_avatar.png"),
        "gemini_girl": ("gemini/spritesheet.webp", "gemini_girl_sheet.webp", "gemini_avatar.png"),
    }
    meta = {
        "upstream": f"https://github.com/{repo}",
        "cols": cols,
        "rows": rows,
        "cell_w": cell_w,
        "cell_h": cell_h,
        "characters": {},
    }

    for char_id, (remote_rel, sheet_name, avatar_name) in specs.items():
        cached_src = _download_github_raw(repo, branch, remote_rel, src_dir / f"{char_id}.webp")
        sheet = Image.open(cached_src).convert("RGBA")
        sw = sheet.width // cols
        sh = sheet.height // rows

        # 扫描每个 8x9 单元格是否有真实非透明内容（连续前缀有效帧数）
        row_counts = []
        for r in range(rows):
            count = 0
            for c in range(cols):
                cell = sheet.crop((c * sw, r * sh, (c + 1) * sw, (r + 1) * sh))
                _, alpha_max = cell.getchannel("A").getextrema()
                if alpha_max > 10:
                    count = c + 1
                else:
                    break
            row_counts.append(max(1, count))
        meta["characters"][char_id] = {"row_frames": row_counts}

        # 生成 160x176 单格尺寸的轻量 WebP 精灵表 (1280x1584)
        scaled = sheet.resize((cols * cell_w, rows * cell_h), Image.Resampling.LANCZOS)
        sheet_out = mascots_dir / sheet_name
        scaled.save(sheet_out, "WEBP", quality=90, method=5)

        # 从 Row 0 Col 0 智能锚定头部+上半身裁切 128x128 居中头像
        frame0 = sheet.crop((0, 0, sw, sh))
        bbox = frame0.getbbox() or (0, 0, sw, sh)
        bx0, by0, bx1, by1 = bbox
        bw, bh = bx1 - bx0, by1 - by0
        side = min(sw, max(int(bw * 1.05), int(bh * 0.56)))
        cx = (bx0 + bx1) // 2
        x0 = max(0, min(sw - side, cx - side // 2))
        y0 = max(0, min(sh - side, by0 - max(4, side // 14)))
        avatar = frame0.crop((x0, y0, x0 + side, y0 + side)).resize((128, 128), Image.Resampling.LANCZOS)
        avatar.save(mascots_dir / avatar_name, "PNG", optimize=True)
        print(f"AI Girl {char_id}: rows={row_counts}, sheet={sheet_out.stat().st_size}B", flush=True)

    (mascots_dir / "girls_meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")


def prepare_orbit_mascots() -> None:
    """Prepare the Codex Space Cat and Clawd pixel mascots when source assets are present."""
    mascots_dir = ASSETS / "mascots"
    mascots_dir.mkdir(parents=True, exist_ok=True)
    env_watch_dir = os.environ.get("LX04_WATCH_ASSETS_DIR", "").strip()
    watch_preview = pathlib.Path(env_watch_dir) if env_watch_dir else (ASSETS / "mascots")
    specs = {
        "codex_cat.png": (watch_preview / "codex.png", None),
        "clawd.png": (watch_preview / "clawd.png", (0, 0, 440, 260)),
    }
    for name, (src, crop_box) in specs.items():
        dst = mascots_dir / name
        if dst.exists() and dst.stat().st_size > 0:
            continue
        if not src.exists():
            continue
        im = Image.open(src).convert("RGBA")
        if crop_box is not None:
            im = im.crop(crop_box)
        alpha_min, alpha_max = im.getchannel("A").getextrema()
        if not (alpha_min == 0 and alpha_max > 0):
            raise RuntimeError("Mascot asset lacks valid transparency: " + name)
        im.save(dst, "PNG", optimize=True)


if __name__ == "__main__":
    main()
