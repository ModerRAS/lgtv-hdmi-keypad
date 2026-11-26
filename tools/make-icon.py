# -*- coding: utf-8 -*-
"""用 Pillow 画一个"简笔画"风格的 App 图标 / Android TV banner。

思路：所有线条都先在 2048 画布上按点采样生成路径，再给路径加低频抖动，
最后缩小到目标尺寸——看起来像手绘，缩放后也不会糊。
"""
import math
import os
import random

from PIL import Image, ImageDraw, ImageFont

OUT_DIR = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(OUT_DIR, ".."))
RES_DIR = os.path.join(ROOT, "app", "src", "main", "res")
ART_DIR = os.path.join(ROOT, "docs")

S = 2048              # 绘制画布（最终 1024 的 2 倍，抗锯齿）
K = S / 1024.0        # 以 1024 为设计坐标
BG = (18, 22, 29, 255)
INK = (243, 246, 251, 255)
ACCENT = (215, 0, 58, 255)
STROKE = int(22 * K)


def P(x, y):
    return (x * K, y * K)


def wobble(points, amp=2.2, seed=7):
    """给折线加低频抖动，模拟手绘。"""
    rnd = random.Random(seed)
    n = len(points)
    offs = [0.0] * n
    v = 0.0
    for i in range(n):
        v = v * 0.82 + rnd.uniform(-1, 1) * amp
        offs[i] = v
    out = []
    for i, (x, y) in enumerate(points):
        # 沿着法线方向偏移
        j = min(i + 1, n - 1)
        k = max(i - 1, 0)
        dx, dy = points[j][0] - points[k][0], points[j][1] - points[k][1]
        ln = math.hypot(dx, dy) or 1.0
        nx, ny = -dy / ln, dx / ln
        o = offs[i] * K
        out.append((x + nx * o, y + ny * o))
    return out


def stroke(draw, points, width=STROKE, color=INK, amp=2.2, seed=7):
    pts = wobble(points, amp=amp, seed=seed)
    if len(pts) > 2 and math.dist(pts[0], pts[-1]) < 4 * K:
        pts[-1] = pts[0]
    draw.line(pts, fill=color, width=width, joint="curve")
    r = width / 2
    for (x, y) in (pts[0], pts[-1]):
        draw.ellipse([x - r, y - r, x + r, y + r], fill=color)


def rounded_rect_points(x0, y0, x1, y1, r, step=6):
    pts = []

    def arc(cx, cy, a0, a1, skip_first=False):
        length = abs(a1 - a0)
        n = max(1, int(length / step))
        for i in range(1 if skip_first else 0, n + 1):
            a = math.radians(a0 + (a1 - a0) * i / n)
            pts.append(P(cx + r * math.cos(a), cy + r * math.sin(a)))

    arc(x0 + r, y0 + r, 180, 270)
    arc(x1 - r, y0 + r, 270, 360, True)
    arc(x1 - r, y1 - r, 0, 90, True)
    arc(x0 + r, y1 - r, 90, 180, True)
    pts.append(pts[0])
    return pts


def line_points(x0, y0, x1, y1, step=8):
    length = math.hypot(x1 - x0, y1 - y0)
    n = max(2, int(length / step))
    return [P(x0 + (x1 - x0) * i / n, y0 + (y1 - y0) * i / n) for i in range(n + 1)]


def font(size, bold=True, cjk=False):
    if cjk:
        for name in ("msyhbd.ttc", "msyh.ttc", "simhei.ttf"):
            path = os.path.join("C:\\Windows\\Fonts", name)
            if os.path.exists(path):
                return ImageFont.truetype(path, size)
    for name in (("segoeuib.ttf", "arialbd.ttf") if bold else ("segoeui.ttf", "arial.ttf")):
        path = os.path.join("C:\\Windows\\Fonts", name)
        if os.path.exists(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default()


def digit_tile(ch, color, size, angle):
    tile = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(tile)
    f = font(int(size * 0.62))
    box = d.textbbox((0, 0), ch, font=f)
    w, h = box[2] - box[0], box[3] - box[1]
    d.text(((size - w) / 2 - box[0], (size - h) / 2 - box[1]), ch, font=f, fill=color)
    return tile.rotate(angle, resample=Image.BICUBIC)


def draw_tv(img, ox=0, oy=0, scale=1.0):
    d = ImageDraw.Draw(img)
    # 电视机身
    body = rounded_rect_points(180 + ox, 300 + oy, 844 + ox, 686 + oy, 44)
    stroke(d, body, seed=11, amp=1.5)
    # 底座：细颈 + 横板
    stroke(d, line_points(512 + ox, 686 + oy, 512 + ox, 754 + oy), seed=12, amp=1.2,
           width=int(STROKE * 0.7))
    stroke(d, line_points(438 + ox, 756 + oy, 586 + ox, 756 + oy), seed=13, amp=1.3,
           width=int(STROKE * 0.95))

    # 屏幕里的 4 个按钮
    centers = [312, 444, 576, 708]
    for i, cx in enumerate(centers):
        x0, y0, x1, y1 = cx - 54 + ox, 446 + oy, cx + 54 + ox, 554 + oy
        if i == 2:  # 第 3 个高亮
            box = rounded_rect_points(x0, y0, x1, y1, 18)
            d.polygon(wobble(box, amp=1.6, seed=21 + i), fill=ACCENT)
        else:
            stroke(d, rounded_rect_points(x0, y0, x1, y1, 18), width=int(STROKE * 0.72),
                   seed=21 + i, amp=1.8)
        tile = digit_tile(str(i + 1), (255, 255, 255, 255) if i == 2 else INK,
                          int(150 * K), (i - 1.5) * 2.0)
        img.alpha_composite(tile, (int((cx - 75 + ox) * K), int((500 - 75 + oy) * K)))


def make_icon(size):
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    plate = rounded_rect_points(32, 32, 992, 992, 224)
    d.polygon(wobble(plate, amp=1.0, seed=3), fill=BG)
    draw_tv(img)
    return img.resize((size, size), Image.LANCZOS)


def make_banner(w, h):
    F = 4
    W, H = w * F, h * F
    img = Image.new("RGBA", (W, H), BG)

    # 左边的小电视：直接复用图标里的画法，裁掉空白再缩放
    tv = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    draw_tv(tv)
    box = tv.getbbox()
    tv = tv.crop(box)
    target_h = int(H * 0.56)
    target_w = int(tv.width * target_h / tv.height)
    tv = tv.resize((target_w, target_h), Image.LANCZOS)
    img.alpha_composite(tv, (int(W * 0.04), int((H - target_h) / 2)))

    d = ImageDraw.Draw(img)
    x = int(W * 0.50)
    f_big = font(int(H * 0.155))
    f_mid = font(int(H * 0.105), cjk=True)
    f_num = font(int(H * 0.085))

    y1 = int(H * 0.30)
    d.text((x, y1), "HDMI", font=f_big, fill=INK)
    hw = d.textlength("HDMI", font=f_big)
    d.text((x + hw + int(H * 0.02), y1 + int(H * 0.045)), "切换", font=f_mid,
           fill=(150, 160, 176, 255))
    d.text((x, int(H * 0.56)), "1  2  3  4", font=f_num, fill=ACCENT)
    return img.resize((w, h), Image.LANCZOS)


def save(img, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, "PNG")
    print("wrote", path, img.size)


def main():
    icon = make_icon(S)
    big = icon.resize((1024, 1024), Image.LANCZOS)
    save(big, os.path.join(ART_DIR, "icon.png"))
    save(icon.resize((192, 192), Image.LANCZOS), os.path.join(ART_DIR, "icon-192.png"))

    for folder, px in (("mipmap-mdpi", 48), ("mipmap-hdpi", 72), ("mipmap-xhdpi", 96),
                       ("mipmap-xxhdpi", 144), ("mipmap-xxxhdpi", 192)):
        save(icon.resize((px, px), Image.LANCZOS),
             os.path.abspath(os.path.join(RES_DIR, folder, "ic_launcher.png")))

    banner = make_banner(320, 180)
    save(banner, os.path.join(ART_DIR, "banner.png"))
    save(banner, os.path.abspath(os.path.join(RES_DIR, "drawable-xhdpi", "banner.png")))


if __name__ == "__main__":
    main()
