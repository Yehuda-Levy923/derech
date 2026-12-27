#!/usr/bin/env python3
"""Draws the launcher icon in every density: icon.py <res folder>. Needs Pillow."""

import sys
from pathlib import Path

from PIL import Image, ImageDraw

BLUE = (11, 77, 162, 255)
AMBER = (255, 178, 44, 255)
WHITE = (255, 255, 255, 255)

# Adaptive icon layers are 108 dp wide, of which the launcher shows the middle 72.
LAYER_DP = 108
MARGIN_DP = 18
SCALE = 16
SIZE = LAYER_DP * SCALE
DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}

ROUTE = [(34, 70), (34, 50), (56, 50), (56, 38), (74, 38)]
STOPS = [((34, 70), BLUE), ((45, 50), BLUE), ((74, 38), AMBER)]


def draw_foreground():
    image = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    points = [(x * SCALE, y * SCALE) for x, y in ROUTE]
    draw.line(points, fill=WHITE, width=6 * SCALE, joint="curve")
    for (x, y), color in STOPS:
        for radius, fill in ((7, WHITE), (4, color)):
            box = [(x - radius) * SCALE, (y - radius) * SCALE, (x + radius) * SCALE, (y + radius) * SCALE]
            draw.ellipse(box, fill=fill)
    return image


def main():
    res = Path(sys.argv[1])
    background = Image.new("RGBA", (SIZE, SIZE), BLUE)
    foreground = draw_foreground()
    margin = MARGIN_DP * SCALE
    whole = Image.alpha_composite(background, foreground).crop((margin, margin, SIZE - margin, SIZE - margin))
    for name, pixels in DENSITIES.items():
        folder = res / f"mipmap-{name}"
        folder.mkdir(parents=True, exist_ok=True)
        layer = pixels * LAYER_DP // 48
        background.resize((layer, layer), Image.LANCZOS).save(folder / "ic_launcher_bg.png")
        foreground.resize((layer, layer), Image.LANCZOS).save(folder / "ic_launcher_fg.png")
        whole.resize((pixels, pixels), Image.LANCZOS).save(folder / "ic_launcher.png")


if __name__ == "__main__":
    main()
