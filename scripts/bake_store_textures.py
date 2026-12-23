#!/usr/bin/env python3
"""Bake the four periodic @3x material tiles from spec A.2 (NumPy and Pillow)."""
from pathlib import Path
import random

import numpy as np
from PIL import Image, ImageDraw

OUT = Path(__file__).resolve().parents[1] / "shared/data/Storefront"
SCALE = 3


def noise(width, height, fx, fy, octaves, seed):
    # Periodic gradients, with the lattice wrapped in each axis. Pixel centres
    # sample the same logical coordinates at all three pixels per point.
    rng = np.random.default_rng(seed)
    image = np.zeros((height * SCALE, width * SCALE))
    weight = 0
    def ease(t):
        return t * t * t * (10 + t * (6 * t - 15))
    for octave in range(octaves):
        step = 2 ** octave
        nx, ny = max(1, round(width * fx * step)), max(1, round(height * fy * step))
        angle = rng.random((ny, nx)) * np.pi * 2
        dx, dy = np.cos(angle), np.sin(angle)
        x = (np.arange(image.shape[1]) + .5) * nx / image.shape[1]
        y = (np.arange(image.shape[0])[:, None] + .5) * ny / image.shape[0]
        ix, iy = x.astype(int), y.astype(int)
        u, v = x - ix, y - iy
        for a in (0, 1):
            for b in (0, 1):
                index = ((iy + b) % ny, (ix + a) % nx)
                dot = dx[index] * (u - a) + dy[index] * (v - b)
                image += dot * ease(1 - abs(u - a)) * ease(1 - abs(v - b)) / step
        weight += 1 / step
    return np.clip(.5 + image / weight, 0, 1)


def bake(name, size, frequency, octaves, seed, rgb, gain, bias, opacity):
    value = noise(*size, *frequency, octaves, seed)
    alpha = (255 * opacity * np.clip(value * gain - bias, 0, 1)).round().astype("uint8")
    image = Image.new("RGBA", tuple(n * SCALE for n in size), rgb)
    image.putalpha(Image.fromarray(alpha))
    image.save(OUT / (name + ".png"))


def fibres():
    rng = random.Random(8)
    side = 480 * SCALE
    image = Image.new("RGBA", (side, side))
    draw = ImageDraw.Draw(image)
    for _ in range(48):
        x, y = rng.randrange(side), rng.randrange(side)
        dx, dy = rng.randrange(-96, 97), rng.randrange(-88, 89)
        points = [(x, y), (x + dx / 2 + rng.randrange(-12, 13), y + dy / 2 + rng.randrange(-12, 13)),
                  (x + dx, y + dy)]
        for ox in (-side, 0, side):
            for oy in (-side, 0, side):
                draw.line([(px + ox, py + oy) for px, py in points], fill=(138, 122, 180, 26), width=2)
    image.save(OUT / "fibres.png")


if __name__ == "__main__":
    OUT.mkdir(exist_ok=True)
    bake("cloth", (90, 90), (1.1, .7), 2, 3, (0, 0, 0), 1.3, .52, .30)
    bake("paper", (160, 160), (.5, .8), 3, 8, (89, 69, 36), 1.1, .50, .18)
    bake("wood", (420, 120), (.006, .42), 3, 5, (36, 15, 5), 2.4, 1.15, .75)
    fibres()
