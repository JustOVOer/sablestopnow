"""生成上边栏「功能触发点」的动图图标：24 帧 × 36px 横条（864x36）。

图标内容：中心白点 + 两圈向外扩散、逐渐变淡的黄色圆环。
与其它 feature 图标同样的格式（Button.sheet(..., 36, 36, 24, 12)）。
"""
from PIL import Image, ImageDraw

SS = 4          # 超采样倍数
SIZE = 36
FRAMES = 24
OUT = r"src/main/resources/assets/sablestopnow/textures/gui/feature/trigger.png"


def draw_frame(i: int) -> Image.Image:
    img = Image.new("RGBA", (SIZE * SS, SIZE * SS), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    c = SIZE * SS / 2.0

    # 一个白色圆环：先快后慢地向外扩展（缓动 = phase^0.45），同时逐渐变淡
    phase = i / FRAMES
    ease = phase ** 0.45
    r = (3.0 + 13.5 * ease) * SS
    alpha = int(245 * (1.0 - phase) ** 0.9)
    if alpha > 2:
        w = max(2, int(2.6 * SS * (1.0 - phase * 0.45)))
        d.ellipse([c - r, c - r, c + r, c + r],
                  outline=(255, 255, 255, alpha), width=w)
    return img.resize((SIZE, SIZE), Image.LANCZOS)


def main() -> None:
    sheet = Image.new("RGBA", (SIZE * FRAMES, SIZE), (0, 0, 0, 0))
    for i in range(FRAMES):
        sheet.paste(draw_frame(i), (i * SIZE, 0))
    sheet.save(OUT)
    print("wrote", OUT, sheet.size)


if __name__ == "__main__":
    main()
