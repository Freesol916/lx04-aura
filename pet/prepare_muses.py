#!/usr/bin/env python3
"""从 GitHub saya-ch/model-muses 提取并制作 LX04 拟人立绘角色素材（半身 WebP + 圆形头像 + 版权清单）。"""

from __future__ import annotations

import json
import os
import pathlib
import shutil
import urllib.parse
import urllib.request

import cv2
import numpy as np
from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parent
CACHE_DIR = ROOT / ".cache" / "muses"
ASSETS_MASCOTS = ROOT / "android" / "assets" / "mascots"
_env_scratch = os.environ.get("LX04_MUSES_SCRATCH_DIR", "").strip()
SCRATCH_DIR = pathlib.Path(_env_scratch) if _env_scratch else CACHE_DIR

REPO = "saya-ch/model-muses"
BRANCH = "master"

MUSES = [
    {
        "id": "gpt_muse",
        "name": "GPT 白龙娘",
        "src_name": "gpt-ref.jpg",
        "author": "ZipZipPipe（B站 UID 4168597）",
        "license": "署名 + 非商业再创作（蓝色大肥鱼档案馆收录）",
    },
    {
        "id": "claude_muse",
        "name": "Claude 橘白礼服娘",
        "src_name": "claude-ref.jpg",
        "author": "ZipZipPipe（B站 UID 4168597）",
        "license": "署名 + 非商业再创作（蓝色大肥鱼档案馆收录）",
    },
    {
        "id": "gemini_muse",
        "name": "Gemini 星猫娘",
        "src_name": "gemini-ref.jpg",
        "author": "ZipZipPipe（B站 UID 4168597）",
        "license": "署名 + 非商业再创作（蓝色大肥鱼档案馆收录）",
    },
    {
        "id": "deepseek_muse",
        "name": "DeepSeek 鲸鱼女仆",
        "src_name": "deepseek-ref.jpg",
        "author": "角色原型 @上善无形；二创 ZipZipPipe",
        "license": "CC BY-NC-SA 4.0（蓝色大肥鱼档案馆收录）",
    },
]

# GPT 白龙娘纯白礼服面积大，不挖内部封闭白洞，避免误删裙摆与披肩
REMOVE_HOLES = {
    "gpt_muse": False,
    "claude_muse": True,
    "gemini_muse": True,
    "deepseek_muse": True,
}

# 各角色半身裁切比例（占原画角色总高的比例，约到大腿中部）
CROP = {
    "gpt_muse": 0.60,
    "claude_muse": 0.60,
    "gemini_muse": 0.60,
    "deepseek_muse": 0.60,
}

# 头像框微调: (side_frac, dx_frac, dy_frac)
AVATAR_TUNE = {
    "gpt_muse": (1.06, 0.0, -0.02),
    "claude_muse": (1.02, 0.0, 0.0),
    "gemini_muse": (1.10, 0.0, -0.04),
    "deepseek_muse": (1.06, 0.0, -0.02),
}

BODY_CONTENT_H = 480
BODY_PAD = 16
AVATAR_SIZE = 128


def ensure_source_image(src_name: str) -> pathlib.Path:
    """确保原画 JPG 在本地缓存目录中可用（优先复用已有本地文件，缺失时从 GitHub 下载）。"""
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    target = CACHE_DIR / src_name
    if target.exists() and target.stat().st_size > 0:
        return target

    scratch_candidate = SCRATCH_DIR / src_name
    if scratch_candidate.exists() and scratch_candidate.stat().st_size > 0:
        shutil.copy2(scratch_candidate, target)
        return target

    encoded_path = urllib.parse.quote(f"原画/{src_name}", safe="/")
    urls = [
        f"https://raw.githubusercontent.com/{REPO}/{BRANCH}/{encoded_path}",
        f"https://cdn.jsdelivr.net/gh/{REPO}@{BRANCH}/{encoded_path}",
    ]
    last_err: Exception | None = None
    for url in urls:
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "LX04-Codex-Pet"})
            with urllib.request.urlopen(req, timeout=30) as resp:
                data = resp.read()
            target.write_bytes(data)
            return target
        except Exception as exc:  # noqa: BLE001
            last_err = exc
    raise RuntimeError(f"无法下载 {src_name}: {last_err}")


def segment_foreground(rgb: np.ndarray, remove_holes: bool) -> tuple[np.ndarray, np.ndarray]:
    """使用形态学封口 + 边框连通域泛洪对白底立绘抠图，并做边缘反预乘去白边。"""
    h, w, _ = rgb.shape
    cmin = rgb.min(axis=2)
    cmax = rgb.max(axis=2)
    bgcand = (cmin >= 236) & ((cmax - cmin) <= 14)

    barrier = (~bgcand).astype(np.uint8) * 255
    kernel = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (3, 3))
    barrier_d = cv2.dilate(barrier, kernel, iterations=2)

    fg_free = (barrier_d == 0).astype(np.uint8)
    num_labels, labels = cv2.connectedComponents(fg_free, connectivity=8)

    border_labels = set()
    border_labels.update(np.unique(labels[0, :]).tolist())
    border_labels.update(np.unique(labels[h - 1, :]).tolist())
    border_labels.update(np.unique(labels[:, 0]).tolist())
    border_labels.update(np.unique(labels[:, w - 1]).tolist())
    border_labels.discard(0)

    bg_core = np.isin(labels, list(border_labels))
    background = (cv2.dilate(bg_core.astype(np.uint8), kernel, iterations=2) > 0) & bgcand

    if remove_holes:
        inner_cand = (bgcand & (~background)).astype(np.uint8)
        n_in, l_in, stats, _ = cv2.connectedComponentsWithStats(inner_cand, connectivity=8)
        area_thresh = 0.0012 * w * h
        for lbl in range(1, n_in):
            area = stats[lbl, cv2.CC_STAT_AREA]
            if area > area_thresh:
                mask = l_in == lbl
                if float(cmin[mask].mean()) >= 250.0:
                    background |= mask

    alpha = np.where(background, 0, 255).astype(np.uint8)
    alpha = cv2.GaussianBlur(alpha, (0, 0), sigmaX=1.0, sigmaY=1.0)

    # 对半透明边缘进行白色背景反预乘，消除白边光晕；完全透明处 RGB 置 0
    rgb_out = rgb.astype(np.float32)
    a_f = alpha.astype(np.float32) / 255.0
    semi = (a_f > 0.0) & (a_f < 1.0)
    if np.any(semi):
        a_s = a_f[semi][:, None]
        rgb_out[semi] = np.clip((rgb_out[semi] - (1.0 - a_s) * 255.0) / np.maximum(a_s, 1e-4), 0.0, 255.0)
    rgb_out[a_f <= 0.0] = 0.0

    return rgb_out.astype(np.uint8), alpha


def apply_bottom_smoothstep_fade(rgba: np.ndarray, fade_ratio: float = 0.20) -> np.ndarray:
    """在图像底部一定高度区间内对 Alpha 做 smoothstep(1->0) 渐隐。"""
    out = rgba.copy()
    h = out.shape[0]
    start_y = int(round(h * (1.0 - fade_ratio)))
    span = max(1, h - start_y)
    ys = np.arange(start_y, h, dtype=np.float32)
    u = np.clip((ys - start_y) / float(span), 0.0, 1.0)
    fade = 1.0 - (3.0 * u * u - 2.0 * u * u * u)
    out[start_y:h, :, 3] = np.round(out[start_y:h, :, 3].astype(np.float32) * fade[:, None]).astype(np.uint8)
    return out


def make_circular_avatar(
    rgba_full: np.ndarray,
    top: int,
    hf: int,
    head_cx: float,
    tune: tuple[float, float, float],
) -> Image.Image:
    """裁切 128x128 柔边圆形头像，完整保留脸部与头饰（猫耳/龙角）。"""
    h_img, w_img, _ = rgba_full.shape
    side_frac, dx_frac, dy_frac = tune
    side = int(round(0.20 * hf * side_frac))
    side = max(32, side)

    cx = head_cx + dx_frac * side
    x0 = int(round(cx - side / 2.0))
    y0 = int(round(top - 0.01 * hf + dy_frac * side))

    square = np.zeros((side, side, 4), dtype=np.uint8)
    sx0 = max(0, x0)
    sy0 = max(0, y0)
    sx1 = min(w_img, x0 + side)
    sy1 = min(h_img, y0 + side)
    if sx1 > sx0 and sy1 > sy0:
        dx0 = sx0 - x0
        dy0 = sy0 - y0
        square[dy0 : dy0 + (sy1 - sy0), dx0 : dx0 + (sx1 - sx0)] = rgba_full[sy0:sy1, sx0:sx1]

    pil_av = Image.fromarray(square, "RGBA").resize((AVATAR_SIZE, AVATAR_SIZE), Image.Resampling.LANCZOS)
    av_arr = np.array(pil_av, dtype=np.float32)

    yy, xx = np.mgrid[0:AVATAR_SIZE, 0:AVATAR_SIZE].astype(np.float32)
    center = (AVATAR_SIZE - 1) / 2.0
    dist = np.hypot(xx - center, yy - center)
    r_inner = AVATAR_SIZE * 0.475
    r_outer = AVATAR_SIZE * 0.50
    t = np.clip((dist - r_inner) / max(1e-4, (r_outer - r_inner)), 0.0, 1.0)
    circle_mask = 1.0 - (3.0 * t * t - 2.0 * t * t * t)

    av_arr[:, :, 3] *= circle_mask
    return Image.fromarray(np.clip(av_arr, 0, 255).astype(np.uint8), "RGBA")


def process_muse(entry: dict[str, str]) -> tuple[dict[str, object], Image.Image, Image.Image]:
    """处理单个立绘，返回元数据、半身立绘和圆形头像。"""
    mid = entry["id"]
    src_path = ensure_source_image(entry["src_name"])
    rgb = np.array(Image.open(src_path).convert("RGB"))
    rgb_clean, alpha = segment_foreground(rgb, remove_holes=REMOVE_HOLES[mid])

    rgba_full = np.dstack([rgb_clean, alpha])

    ys, xs = np.where(alpha > 16)
    if len(ys) == 0:
        raise RuntimeError(f"{mid} 未检测到前景像素")
    top = int(ys.min())
    bottom_all = int(ys.max())
    hf = max(1, bottom_all - top + 1)

    # 计算头部质心用于居中锚点及头像截取
    head_y1 = min(rgba_full.shape[0], top + max(1, int(round(0.14 * hf))))
    head_alpha = alpha[top:head_y1, :].astype(np.float64)
    total_head_w = float(head_alpha.sum())
    if total_head_w > 0.0:
        col_weights = head_alpha.sum(axis=0)
        head_cx = float((col_weights * np.arange(rgba_full.shape[1])).sum() / total_head_w)
    else:
        head_cx = float(xs.mean())

    # 半身裁切范围 [top, top + CROP[id] * Hf]
    crop_y0 = top
    crop_y1 = min(rgba_full.shape[0], int(round(top + CROP[mid] * hf)))
    sub_alpha = alpha[crop_y0:crop_y1, :]
    sub_ys, sub_xs = np.where(sub_alpha > 16)
    if len(sub_xs) == 0:
        raise RuntimeError(f"{mid} 半身裁切区域为空")
    crop_x0 = int(sub_xs.min())
    crop_x1 = int(sub_xs.max()) + 1
    crop_h = max(1, crop_y1 - crop_y0)
    crop_w = max(1, crop_x1 - crop_x0)

    half_rgba = rgba_full[crop_y0:crop_y1, crop_x0:crop_x1]
    scale = BODY_CONTENT_H / float(crop_h)
    scaled_w = max(1, int(round(crop_w * scale)))
    pil_body_content = Image.fromarray(half_rgba, "RGBA").resize(
        (scaled_w, BODY_CONTENT_H), Image.Resampling.LANCZOS
    )
    faded_content = apply_bottom_smoothstep_fade(np.array(pil_body_content, dtype=np.uint8), fade_ratio=0.20)

    body_w = scaled_w + BODY_PAD * 2
    body_h = BODY_CONTENT_H + BODY_PAD * 2
    body_canvas = Image.new("RGBA", (body_w, body_h), (0, 0, 0, 0))
    body_canvas.paste(Image.fromarray(faded_content, "RGBA"), (BODY_PAD, BODY_PAD))

    ASSETS_MASCOTS.mkdir(parents=True, exist_ok=True)
    body_path = ASSETS_MASCOTS / f"{mid}_body.webp"
    body_canvas.save(body_path, "WEBP", quality=88, method=6)

    avatar_img = make_circular_avatar(rgba_full, top, hf, head_cx, AVATAR_TUNE[mid])
    avatar_path = ASSETS_MASCOTS / f"{mid}_avatar.png"
    avatar_img.save(avatar_path, "PNG", optimize=True)

    cx_in_body = (head_cx - crop_x0) * scale + BODY_PAD
    anchor_x_norm = round(float(np.clip(cx_in_body / float(body_w), 0.15, 0.85)), 4)
    neck_y_in_body = 0.155 * hf * scale + BODY_PAD
    neck_y_norm = round(float(np.clip(neck_y_in_body / float(body_h), 0.10, 0.50)), 4)

    meta_entry = {
        "name": entry["name"],
        "body_w": body_w,
        "body_h": body_h,
        "anchor_x_norm": anchor_x_norm,
        "neck_y_norm": neck_y_norm,
        "source": f"https://github.com/{REPO}/blob/{BRANCH}/%E5%8E%9F%E7%94%BB/{entry['src_name']}",
        "author": entry["author"],
        "license": entry["license"],
    }
    return meta_entry, body_canvas, avatar_img


def write_credits() -> None:
    """写入 Model Muses 素材来源与非商业署名说明文件。"""
    text = (
        "Model Muses 拟人立绘素材来源与授权说明\n"
        "============================================================\n"
        "来源仓库：https://github.com/saya-ch/model-muses\n"
        "收录整理方：蓝色大肥鱼档案馆（fisharchive.cc / lmy414）\n\n"
        "各角色原画作者与授权：\n"
        "1. GPT 白龙娘（原画/gpt-ref.jpg）\n"
        "   著作权人：ZipZipPipe（B站 UID 4168597）\n"
        "   授权声明：署名 + 非商业再创作\n\n"
        "2. Claude 橘白礼服娘（原画/claude-ref.jpg）\n"
        "   著作权人：ZipZipPipe（B站 UID 4168597）\n"
        "   授权声明：署名 + 非商业再创作\n\n"
        "3. Gemini 星猫娘（原画/gemini-ref.jpg）\n"
        "   著作权人：ZipZipPipe（B站 UID 4168597）\n"
        "   授权声明：署名 + 非商业再创作\n\n"
        "4. DeepSeek 鲸鱼女仆（原画/deepseek-ref.jpg）\n"
        "   角色原型：@上善无形；二创原画：ZipZipPipe\n"
        "   授权协议：CC BY-NC-SA 4.0（署名-非商业性使用-相同方式共享 4.0 国际）\n\n"
        "本项目（LX04 小爱音箱桌面伴侣）改动说明：\n"
        "- 对上述 4 张白底原画进行去背抠图与边缘反预乘处理；\n"
        "- 裁切生成半身立绘（含底部渐隐与 16px 描边边距）及 128×128 圆形头像；\n"
        "- 在设备端通过 6×10 网格形变实现呼吸、摇摆、点头、发丝飘动与角色专属光效。\n\n"
        "注意：上述衍生素材仅限个人学习与非商业展示使用；\n"
        "DeepSeek 鲸鱼女仆相关衍生部分须以 CC BY-NC-SA 4.0 协议共享。\n"
    )
    (ASSETS_MASCOTS / "MUSES_CREDITS.txt").write_text(text, encoding="utf-8")


def build_contact_sheet(items: list[tuple[str, Image.Image, Image.Image]]) -> pathlib.Path:
    """在深色背景 (#0B1622) 上拼接 4 位角色半身图与头像核对图。"""
    bg_color = (11, 22, 34, 255)
    col_w = 420
    pad = 24
    max_body_h = max(body.height for _, body, _ in items)
    total_w = col_w * len(items) + pad * 2
    total_h = max_body_h + AVATAR_SIZE + pad * 3

    sheet = Image.new("RGBA", (total_w, total_h), bg_color)
    for idx, (_mid, body, avatar) in enumerate(items):
        cx = pad + idx * col_w + col_w // 2
        bx = cx - body.width // 2
        sheet.alpha_composite(body, (bx, pad))
        ax = cx - avatar.width // 2
        ay = pad * 2 + max_body_h
        sheet.alpha_composite(avatar, (ax, ay))

    SCRATCH_DIR.mkdir(parents=True, exist_ok=True)
    out_path = SCRATCH_DIR / "contact_dark.png"
    sheet.convert("RGB").save(out_path, "PNG")
    return out_path


def main() -> None:
    characters_meta: dict[str, dict[str, object]] = {}
    rendered: list[tuple[str, Image.Image, Image.Image]] = []

    for entry in MUSES:
        meta_entry, body, avatar = process_muse(entry)
        characters_meta[entry["id"]] = meta_entry
        rendered.append((entry["id"], body, avatar))

    meta = {"version": 1, "characters": characters_meta}
    (ASSETS_MASCOTS / "muses_meta.json").write_text(
        json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    write_credits()
    contact_path = build_contact_sheet(rendered)

    print(f"Contact sheet: {contact_path}")
    for entry in MUSES:
        mid = entry["id"]
        bp = ASSETS_MASCOTS / f"{mid}_body.webp"
        ap = ASSETS_MASCOTS / f"{mid}_avatar.png"
        m = characters_meta[mid]
        print(
            f"{mid}: body={bp.stat().st_size} B ({m['body_w']}x{m['body_h']}), "
            f"avatar={ap.stat().st_size} B, anchor_x={m['anchor_x_norm']}, neck_y={m['neck_y_norm']}"
        )


if __name__ == "__main__":
    main()
