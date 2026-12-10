"""生成 LX04 控制中心图标（多尺寸 ICO + PNG 预览）。

设计：深色玻璃圆角底 + 蓝青紫渐变描边的「音箱屏幕」轮廓 + 屏幕内均衡器条，
与 App 内部配色（#3B82F6 / #22D3EE / #8B5CF6）保持一致；1024 超采样后降采样，
保证 16px 下依然干净。
"""

from __future__ import annotations

import math
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

SS = 1024  # 超采样画布
OUT_DIR = Path(__file__).resolve().parent

BG_TOP = (26, 33, 48)
BG_BOTTOM = (9, 11, 16)
ACCENT = (59, 130, 246)
ACCENT2 = (34, 211, 238)
VIOLET = (139, 92, 246)
OK = (52, 211, 153)


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(3))


def vertical_gradient(w, h, top, bottom):
    img = Image.new("RGB", (1, h))
    px = img.load()
    for y in range(h):
        px[0, y] = lerp(top, bottom, y / max(1, h - 1))
    return img.resize((w, h), Image.BILINEAR)


def rounded_mask(w, h, radius):
    m = Image.new("L", (w, h), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, w - 1, h - 1], radius=radius, fill=255)
    return m


def radial_glow(w, h, center, radius, color, alpha):
    layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    cx, cy = center
    steps = 26
    for i in range(steps, 0, -1):
        r = radius * i / steps
        a = int(alpha * (1 - i / steps) ** 1.6)
        d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=color + (a,))
    return layer.filter(ImageFilter.GaussianBlur(radius * 0.06))


def gradient_bar(width, height, c1, c2):
    """返回竖直渐变的条，用于均衡器。"""
    bar = Image.new("RGBA", (width, height), (0, 0, 0, 0))
    grad = Image.new("RGB", (1, height))
    px = grad.load()
    for y in range(height):
        px[0, y] = lerp(c1, c2, y / max(1, height - 1))
    grad = grad.resize((width, height), Image.BILINEAR).convert("RGBA")
    mask = Image.new("L", (width, height), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, width - 1, height - 1], radius=width // 2, fill=255)
    bar.paste(grad, (0, 0), mask)
    return bar


def build() -> Image.Image:
    S = SS
    base = Image.new("RGBA", (S, S), (0, 0, 0, 0))

    # 1) 圆角深色底（更黑更沉，让霓虹更跳）
    bg = vertical_gradient(S, S, (18, 23, 34), (6, 8, 12)).convert("RGBA")
    mask = rounded_mask(S, S, int(S * 0.225))
    base.paste(bg, (0, 0), mask)

    # 2) 氛围光：左上蓝、右下紫（径向、柔化）
    base.alpha_composite(radial_glow(S, S, (S * 0.20, S * 0.14), S * 0.66, ACCENT, 92))
    base.alpha_composite(radial_glow(S, S, (S * 0.86, S * 0.94), S * 0.60, VIOLET, 84))
    base.putalpha(Image.composite(base.getchannel("A"), Image.new("L", (S, S), 0), mask))

    # 3) 屏幕外框：渐变描边（蓝→青→紫）
    pad = int(S * 0.255)
    box = [pad, int(S * 0.305), S - pad, int(S * 0.695)]
    stroke = int(S * 0.034)
    radius = int(S * 0.075)

    outline_mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(outline_mask).rounded_rectangle(
        [box[0] - stroke // 2, box[1] - stroke // 2, box[2] + stroke // 2, box[3] + stroke // 2],
        radius=radius, outline=255, width=stroke,
    )
    grad_line = Image.new("RGB", (S, 1))
    gp = grad_line.load()
    for x in range(S):
        t = x / max(1, S - 1)
        gp[x, 0] = lerp(ACCENT, ACCENT2, t / 0.55) if t < 0.55 else lerp(ACCENT2, VIOLET, (t - 0.55) / 0.45)
    grad_line = grad_line.resize((S, S), Image.BILINEAR).convert("RGBA")
    ring = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ring.paste(grad_line, (0, 0), outline_mask)
    base.alpha_composite(ring.filter(ImageFilter.GaussianBlur(S * 0.010)))  # 霓虹外发光
    base.alpha_composite(ring)

    # 屏幕内部：比底色更暗，形成"玻璃窗"
    inner = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(inner).rounded_rectangle(
        [box[0] + stroke * 0.55, box[1] + stroke * 0.55, box[2] - stroke * 0.55, box[3] - stroke * 0.55],
        radius=int(radius * 0.72), fill=(10, 13, 20, 244),
    )
    base.alpha_composite(inner)

    # 4) 均衡器条（4 根，同基线，蓝→紫）
    heights = [0.34, 0.60, 0.84, 0.46]
    bar_w = int(S * 0.072)
    gap = int(S * 0.048)
    total = len(heights) * bar_w + (len(heights) - 1) * gap
    bx = (S - total) // 2
    inner_top = box[1] + stroke
    inner_bot = box[3] - stroke
    inner_h = inner_bot - inner_top
    baseline = inner_bot - int(inner_h * 0.14)
    for i, hf in enumerate(heights):
        h = int(inner_h * hf)
        bar = gradient_bar(bar_w, h, ACCENT2, VIOLET)
        base.alpha_composite(bar, (bx + i * (bar_w + gap), baseline - h))

    # 5) 玻璃边缘高光（极细，贴着圆角走，不再是生硬的亮块）
    edge = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(edge).rounded_rectangle(
        [int(S * 0.012), int(S * 0.012), S - 1 - int(S * 0.012), S - 1 - int(S * 0.012)],
        radius=int(S * 0.215), outline=(255, 255, 255, 46), width=max(2, int(S * 0.006)),
    )
    base.alpha_composite(edge.filter(ImageFilter.GaussianBlur(S * 0.004)))
    base.putalpha(Image.composite(base.getchannel("A"), Image.new("L", (S, S), 0), mask))
    return base


def build_small() -> Image.Image:
    """小尺寸专用（≤32px）：去掉发光和细边缘，条更粗、框更薄，保证 16px 也认得出。"""
    S = 256
    base = vertical_gradient(S, S, (20, 26, 38), (7, 9, 13)).convert("RGBA")
    mask = rounded_mask(S, S, int(S * 0.225))
    base.paste(base.copy(), (0, 0), mask)

    box = [int(S * 0.155), int(S * 0.255), int(S * 0.845), int(S * 0.745)]
    stroke = max(3, int(S * 0.045))
    radius = int(S * 0.070)

    grad_line = Image.new("RGB", (S, 1))
    gp = grad_line.load()
    for x in range(S):
        t = x / max(1, S - 1)
        gp[x, 0] = lerp(ACCENT, ACCENT2, t / 0.5) if t < 0.5 else lerp(ACCENT2, VIOLET, (t - 0.5) / 0.5)
    grad_line = grad_line.resize((S, S), Image.BILINEAR).convert("RGBA")

    outline_mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(outline_mask).rounded_rectangle(
        [box[0] - stroke // 2, box[1] - stroke // 2, box[2] + stroke // 2, box[3] + stroke // 2],
        radius=radius, outline=255, width=stroke,
    )
    ring = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ring.paste(grad_line, (0, 0), outline_mask)
    base.alpha_composite(ring)

    inner = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(inner).rounded_rectangle(
        [box[0] + stroke, box[1] + stroke, box[2] - stroke, box[3] - stroke],
        radius=int(radius * 0.55), fill=(10, 13, 20, 255),
    )
    base.alpha_composite(inner)

    heights = [0.42, 0.78, 0.56]
    bar_w = int(S * 0.105)
    gap = int(S * 0.075)
    total = len(heights) * bar_w + (len(heights) - 1) * gap
    bx = (S - total) // 2
    bottom = box[3] - stroke - int(S * 0.045)
    inner_h = bottom - (box[1] + stroke)
    for i, hf in enumerate(heights):
        h = int(inner_h * hf)
        bar = gradient_bar(bar_w, h, ACCENT2, VIOLET)
        base.alpha_composite(bar, (bx + i * (bar_w + gap), bottom - h))

    base.putalpha(Image.composite(base.getchannel("A"), Image.new("L", (S, S), 0), mask))
    return base


def main() -> int:
    art = build()
    small = build_small()
    sizes = [256, 128, 64, 48, 40, 32, 24, 20, 16]
    frames = [(small if s <= 32 else art).resize((s, s), Image.LANCZOS) for s in sizes]
    ico_path = OUT_DIR / "app.ico"
    frames[0].save(ico_path, format="ICO", sizes=[(s, s) for s in sizes], append_images=frames[1:])
    art.resize((512, 512), Image.LANCZOS).save(OUT_DIR / "icon-preview.png")
    print(f"wrote {ico_path} ({ico_path.stat().st_size} bytes) and icon-preview.png")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
