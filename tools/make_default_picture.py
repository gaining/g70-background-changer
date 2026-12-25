#!/usr/bin/env python3
"""Draw the default background used when source/background.jpg does not exist:
a dusk sky over three rows of hills. Drawn here, so it is free to redistribute.

Usage: make_default_picture.py <out.jpg>
"""
import math
import sys

from PIL import Image, ImageDraw

W, H = 1920, 1080
SKY = [(0.0, (22, 38, 84)), (0.45, (92, 82, 146)), (0.7, (232, 134, 122)), (1.0, (255, 204, 140))]
HILLS = [(700, 70, 0.0032, 0.4, (104, 78, 122)), (800, 60, 0.0045, 2.1, (62, 54, 96)), (900, 48, 0.006, 4.0, (28, 30, 60))]


def sky(t):
    for (t0, c0), (t1, c1) in zip(SKY, SKY[1:]):
        if t <= t1:
            k = (t - t0) / (t1 - t0)
            return tuple(round(a + (b - a) * k) for a, b in zip(c0, c1))
    return SKY[-1][1]


img = Image.new("RGB", (W, H))
d = ImageDraw.Draw(img)
for y in range(H):
    d.line([(0, y), (W, y)], fill=sky(min(1.0, y / 800)))
for base, height, freq, phase, colour in HILLS:
    top = [(x, base - height * (math.sin(x * freq + phase) + 0.4 * math.sin(x * freq * 2.3 + phase * 2)))
           for x in range(0, W + 8, 8)]
    d.polygon([(0, H)] + top + [(W, H)], fill=colour)
img.save(sys.argv[1], quality=92)
