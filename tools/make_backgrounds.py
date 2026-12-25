#!/usr/bin/env python3
"""Turn one landscape image into the Gen5W home screen backgrounds.

  home_bg.png                       1920x630  pages 2-3 (icon grid), under the 90 px status bar
                                              (the car draws framework-res's copy; the
                                              launcher's own copy is replaced too)
  home_bg_weather.png               1920x720  page 1, older launcher builds
  home_bg_weather_map.webp          1920x720  page 1 (clock, weather, map), what IKFL V015 shows
  home_bg_weather_map_default.webp   837x720  page 1's map panel when no map is drawn:
                                              the right-hand 837 columns

Both are cut from the same scaled image so the sky lines up between pages:
page 1 covers rows [top, top+720) and the grid pages the lower 630 of them.
The image is darkened so the car's light-grey labels and icons stay readable.

Usage: make_backgrounds.py <image> <out-dir> [--brightness 0.38] [--focus 0.45]
"""
import argparse
import os

from PIL import Image, ImageEnhance

W, H_FULL, H_GRID, STATUS, MAP_W = 1920, 720, 630, 90, 837


def darken(img, brightness):
    """Uniform darkening plus a soft vignette at the top and bottom edges."""
    img = ImageEnhance.Contrast(img).enhance(0.8)  # soften bright cloud highlights behind labels
    img = ImageEnhance.Brightness(img).enhance(brightness)
    img = ImageEnhance.Color(img).enhance(0.85)  # tone down saturation slightly
    w, h = img.size
    shade = Image.new("L", (1, h))
    for y in range(h):
        t = y / (h - 1)
        edge = min(t, 1 - t)  # 0 at the edges, 0.5 in the middle
        shade.putpixel((0, y), int(255 * (0.72 + 0.28 * min(1.0, edge / 0.25))))
    shade = shade.resize((w, h))
    black = Image.new("RGB", (w, h), (0, 0, 0))
    return Image.composite(img, black, shade)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("image")
    ap.add_argument("out")
    ap.add_argument("--brightness", type=float, default=0.38)
    ap.add_argument("--focus", type=float, default=0.45,
                    help="vertical centre of the crop, 0 = top of the image, 1 = bottom")
    a = ap.parse_args()

    src = Image.open(a.image).convert("RGB")
    scale = max(W / src.width, H_FULL / src.height)
    big = src.resize((round(src.width * scale), round(src.height * scale)), Image.LANCZOS)
    left = (big.width - W) // 2
    top = round((big.height - H_FULL) * a.focus)
    full = darken(big.crop((left, top, left + W, top + H_FULL)), a.brightness)

    os.makedirs(a.out, exist_ok=True)
    full.save(os.path.join(a.out, "home_bg_weather.png"), optimize=True)
    full.crop((0, STATUS, W, H_FULL)).save(os.path.join(a.out, "home_bg.png"), optimize=True)
    # Lossless WebP like the stock files (plain VP8L: no alpha, no metadata chunks).
    full.save(os.path.join(a.out, "home_bg_weather_map.webp"), lossless=True, quality=100, method=6)
    full.crop((W - MAP_W, 0, W, H_FULL)).save(
        os.path.join(a.out, "home_bg_weather_map_default.webp"), lossless=True, quality=100, method=6)


if __name__ == "__main__":
    main()
