import argparse
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

SIZE = 1024
GRAPHITE = (18, 24, 27, 255)
GRAPHITE_EDGE = (34, 46, 50, 255)
MASK = (14, 104, 74, 255)
MASK_EDGE = (24, 140, 100, 255)
GOLD = (222, 184, 92, 255)
RIB = (236, 240, 242, 255)
CLEAR = (88, 220, 150, 255)


def background():
    img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.ellipse((8, 8, SIZE - 8, SIZE - 8), fill=GRAPHITE)
    d.ellipse((40, 40, SIZE - 40, SIZE - 40), outline=GRAPHITE_EDGE, width=10)
    return img


def foreground():
    img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    board = (250, 300, 774, 724)
    d.rounded_rectangle(board, radius=48, fill=MASK, outline=MASK_EDGE, width=10)
    traces = [
        [(320, 640), (420, 540), (560, 540)],
        [(320, 400), (420, 400), (500, 480), (700, 480)],
        [(560, 640), (700, 640)],
    ]
    for t in traces:
        d.line(t, fill=GOLD, width=26, joint="curve")
        for x, y in (t[0], t[-1]):
            d.ellipse((x - 28, y - 28, x + 28, y + 28), fill=GOLD)
    d.ellipse((600, 360, 700, 460), fill=(190, 196, 200, 255), outline=(120, 126, 130, 255), width=8)
    d.rounded_rectangle((210, 222, 814, 262), radius=14, fill=RIB)
    d.line([(640, 250), (640, 330)], fill=CLEAR, width=14)
    d.polygon([(620, 320), (660, 320), (640, 350)], fill=CLEAR)
    return img


def sdf(layer):
    alpha = layer.split()[3].point(lambda a: 255 if a > 8 else 0)
    blurred = alpha.filter(ImageFilter.GaussianBlur(12))
    out = Image.new("RGBA", (SIZE, SIZE), (255, 255, 255, 0))
    out.putalpha(blurred)
    return out


def main():
    p = argparse.ArgumentParser(description="Draws the TRACELAB launcher and 3D icon layers.")
    p.add_argument("res_dir")
    res = Path(p.parse_args().res_dir)
    back, front = background(), foreground()
    (res / "drawable").mkdir(parents=True, exist_ok=True)
    (res / "mipmap-xxxhdpi").mkdir(parents=True, exist_ok=True)
    back.save(res / "drawable" / "icon_3d_layer_0.png")
    front.save(res / "drawable" / "icon_3d_layer_1.png")
    sdf(back).save(res / "drawable" / "icon_3d_sdf_0.png")
    sdf(front).save(res / "drawable" / "icon_3d_sdf_1.png")
    Image.alpha_composite(back, front).save(res / "mipmap-xxxhdpi" / "ic_spatial_launcher.png")


if __name__ == "__main__":
    main()
