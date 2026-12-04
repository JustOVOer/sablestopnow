"""生成上边栏「模型动画」的 3D 风格动图图标：24 帧 × 36px（864x36）。

内容：一个等轴小立方体绕竖轴旋转 + 一条青色运动弧。
与其它 feature 图标同一格式（Button.sheet(..., 36, 36, 24, 12)）。
"""
import math

from PIL import Image, ImageDraw

SS = 4              # 超采样
SIZE = 36
FRAMES = 24
OUT = r"src/main/resources/assets/sablestopnow/textures/gui/feature/animation.png"

CUBE = [(-1, -1, -1), (1, -1, -1), (1, 1, -1), (-1, 1, -1),
        (-1, -1, 1), (1, -1, 1), (1, 1, 1), (-1, 1, 1)]
EDGES = [(0, 1), (1, 2), (2, 3), (3, 0),
         (4, 5), (5, 6), (6, 7), (7, 4),
         (0, 4), (1, 5), (2, 6), (3, 7)]


def project(p, angle, tilt=math.radians(20.0), scale=9.2):
    x, y, z = p
    ca, sa = math.cos(angle), math.sin(angle)
    xr = x * ca + z * sa
    zr = -x * sa + z * ca
    ct, st = math.cos(tilt), math.sin(tilt)
    yr = y * ct - zr * st
    zr2 = y * st + zr * ct
    # 正交投影；屏幕 y 向下
    return (SIZE * SS / 2.0 + xr * scale * SS,
            SIZE * SS / 2.0 - yr * scale * SS), zr2


def draw_frame(index: int) -> Image.Image:
    img = Image.new("RGBA", (SIZE * SS, SIZE * SS), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    angle = 2.0 * math.pi * index / FRAMES

    # 运动弧：立方体下方 3/4 个椭圆，逐帧旋转起点，制造“在转”的感觉
    arc = []
    for k in range(37):
        t = 2.0 * math.pi * (k / 36.0) + angle * 0.35
        p = (1.15 * math.cos(t), -1.0, 1.15 * math.sin(t))
        sp, depth = project(p, 0.0)
        if depth > -0.25:
            arc.append((sp, depth))
    if len(arc) > 2:
        d.line([p[0] for p in arc], fill=(120, 210, 255, 90), width=max(1, int(1.2 * SS)))

    # 立方体：按深度排序，背面更淡
    faces = []
    for a, b in EDGES:
        pa, da = project(CUBE[a], angle)
        pb, db = project(CUBE[b], angle)
        faces.append((da + db, pa, pb))
    faces.sort(key=lambda item: item[0])
    n = max(1, len(faces))
    for i, (depth, pa, pb) in enumerate(faces):
        # depth 越小越靠后
        k = i / (n - 1.0) if n > 1 else 1.0
        alpha = int(70 + 175 * k)
        width = max(1, int((1.4 + 0.9 * k) * SS))
        d.line([pa, pb], fill=(255, 255, 255, alpha), width=width)

    # 中心一个小亮点（旋转轴）
    c = SIZE * SS / 2.0
    d.ellipse([c - 1.1 * SS, c - 1.1 * SS, c + 1.1 * SS, c + 1.1 * SS],
              fill=(255, 255, 255, 210))
    return img.resize((SIZE, SIZE), Image.LANCZOS)


def main() -> None:
    sheet = Image.new("RGBA", (SIZE * FRAMES, SIZE), (0, 0, 0, 0))
    for i in range(FRAMES):
        sheet.paste(draw_frame(i), (i * SIZE, 0))
    sheet.save(OUT)
    print("wrote", OUT, sheet.size)


if __name__ == "__main__":
    main()
