#!/usr/bin/env python3
"""Background Changer launcher icon: a framed evening-sky picture with a hill and a sun.

Usage: make_app_icon.py <res-dir>   writes drawable-{mdpi,hdpi,xhdpi}/ic_launcher.png
"""
import os
import sys

from PIL import Image, ImageDraw, ImageFilter

S = 4 * 96  # draw big, scale down


def icon():
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    # sky gradient inside a rounded square
    sky = Image.new("RGBA", (S, S))
    top, bottom = (54, 120, 190), (150, 190, 225)
    for y in range(S):
        t = y / (S - 1)
        sky.paste(tuple(round(a + (b - a) * t) for a, b in zip(top, bottom)) + (255,), (0, y, S, y + 1))
    d = ImageDraw.Draw(sky)
    d.ellipse((S * 0.60, S * 0.18, S * 0.78, S * 0.36), fill=(255, 236, 190, 255))  # sun
    for cx, cy, r in ((0.30, 0.34, 0.10), (0.40, 0.30, 0.12), (0.50, 0.35, 0.09)):     # cloud
        d.ellipse((S * (cx - r), S * (cy - r), S * (cx + r), S * (cy + r)), fill=(245, 248, 252, 255))
    d.rectangle((S * 0.22, S * 0.34, S * 0.58, S * 0.44), fill=(245, 248, 252, 255))
    d.polygon([(0, S * 0.80), (S * 0.35, S * 0.52), (S * 0.62, S * 0.74), (S * 0.80, S * 0.62), (S, S * 0.78), (S, S), (0, S)],
              fill=(40, 70, 105, 255))
    mask = Image.new("L", (S, S), 0)
    m = S * 0.08
    ImageDraw.Draw(mask).rounded_rectangle((m, m, S - m, S - m), radius=S * 0.12, fill=255)
    img.paste(sky, (0, 0), mask)
    # white frame
    ImageDraw.Draw(img).rounded_rectangle((m, m, S - m, S - m), radius=S * 0.12, outline=(255, 255, 255, 255), width=round(S * 0.045))
    shadow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle((m, m + S * 0.02, S - m, S - m + S * 0.02), radius=S * 0.12, fill=(0, 0, 0, 110))
    shadow = shadow.filter(ImageFilter.GaussianBlur(S * 0.02))
    return Image.alpha_composite(shadow, img)


def main():
    res = sys.argv[1]
    big = icon()
    for folder, px in (("drawable-mdpi", 48), ("drawable-hdpi", 72), ("drawable-xhdpi", 96)):
        os.makedirs(os.path.join(res, folder), exist_ok=True)
        big.resize((px, px), Image.LANCZOS).save(os.path.join(res, folder, "ic_launcher.png"), optimize=True)


if __name__ == "__main__":
    main()
