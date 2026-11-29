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

    # 两圈相位错开的扩散环
    for k in range(2):
        phase = (i / FRAMES + k * 0.5) % 1.0
        r = (6.0 + 13.0 * phase) * SS
        alpha = int(255 * (1.0 - phase) ** 1.1)
        if alpha <= 2:
            continue
        w = max(2, int(2.8 * SS * (1.0 - phase * 0.35)))
        d.ellipse([c - r, c - r, c + r, c + r],
                  outline=(255, 190, 30, alpha), width=w)

    # 中心点（白）+ 黄色光晕
    d.ellipse([c - 7 * SS, c - 7 * SS, c + 7 * SS, c + 7 * SS],
              fill=(255, 208, 64, 60))
    d.ellipse([c - 4.2 * SS, c - 4.2 * SS, c + 4.2 * SS, c + 4.2 * SS],
              fill=(255, 255, 255, 255))
    d.ellipse([c - 2.0 * SS, c - 2.0 * SS, c + 2.0 * SS, c + 2.0 * SS],
              fill=(255, 214, 90, 255))
    return img.resize((SIZE, SIZE), Image.LANCZOS)


def main() -> None:
    sheet = Image.new("RGBA", (SIZE * FRAMES, SIZE), (0, 0, 0, 0))
    for i in range(FRAMES):
        sheet.paste(draw_frame(i), (i * SIZE, 0))
    sheet.save(OUT)
    print("wrote", OUT, sheet.size)


if __name__ == "__main__":
    main()
