"""
Draws The Gate's event horizon texture: a shimmering, watery blue surface with a bright middle, as a
looping animation strip.

    python make_event_horizon.py

Writes "Aetherius core resourse pack/texture/block/the_gate/event_horizon.png" and
event_horizon_kawoosh.png (the burst of water when a gate opens), each with a .mcmeta, then run
build_pack.py. Change the settings below and run it again to tweak the look. No extra Python packages needed.
"""
import json
import math
from pathlib import Path

from build_pack import BLOCK, write_png

SIZE = 128          # pixels per frame (square)
FRAMES = 32         # frames in the loop
FRAMETIME = 2       # ticks per frame (20 ticks = 1 second): 32 frames x 2 = a 3.2 second loop

# colours, dark to bright (r, g, b)
DEEP = (6, 22, 70)
BLUE = (30, 95, 205)
LIGHT = (120, 190, 255)
WHITE = (235, 248, 255)

# ripple waves: (direction in degrees, wave number, speed). Speeds are whole numbers so the loop is seamless.
WAVES_A = [(0, 9, 1), (60, 10, 1), (120, 9, -1), (200, 11, 2)]
WAVES_B = [(30, 12, -1), (95, 11, 2), (150, 13, 1), (250, 12, -2)]
# fine crinkles on top (the small, shimmering ripples)
WAVES_C = [(15, 24, 2), (75, 26, -2), (135, 23, 3), (195, 25, -3), (300, 27, 2)]

OUT = BLOCK / "the_gate" / "event_horizon.png"
# the kawoosh (the burst of water when a gate opens): a seamless, brighter, icier water texture
KAWOOSH_OUT = BLOCK / "the_gate" / "event_horizon_kawoosh.png"
KAWOOSH_SIZE = 64
KAWOOSH_FRAMES = 16
KAWOOSH_FRAMETIME = 1
# (x waves, y waves, speed) across the tile: whole numbers so it tiles and loops seamlessly
KAWOOSH_WAVES_A = [(3, 1, 1), (-1, 3, -1), (2, -3, 2), (4, 2, -1)]
KAWOOSH_WAVES_B = [(5, 2, 2), (-2, 5, -2), (6, -1, 1), (1, -6, -3), (-5, -4, 2)]
# the horizon forming from the edge inward: one ring of churning water per step, the last one a full disc.
# How far in from the edge the water reaches at each step (0 = the middle).
FORM_HOLES = [0.78, 0.58, 0.4, 0.2, 0.0]
FORM_SIZE = 96


def mix(a, b, t):
    return tuple(a[i] + (b[i] - a[i]) * t for i in range(3))


def colour(v):
    """0..1 brightness -> colour along DEEP -> BLUE -> LIGHT -> WHITE."""
    v = max(0.0, min(1.0, v))
    if v < 0.4:
        return mix(DEEP, BLUE, v / 0.4)
    if v < 0.75:
        return mix(BLUE, LIGHT, (v - 0.4) / 0.35)
    return mix(LIGHT, WHITE, (v - 0.75) / 0.25)


def field(waves, x, y, phase):
    s = 0.0
    for deg, k, speed in waves:
        a = math.radians(deg)
        s += math.sin(k * (x * math.cos(a) + y * math.sin(a)) + speed * phase)
    return s / len(waves)


def main():
    pixels = bytearray()
    half = SIZE / 2
    for f in range(FRAMES):
        phase = 2 * math.pi * f / FRAMES
        for py in range(SIZE):
            for px in range(SIZE):
                x = (px + 0.5 - half) / half
                y = (py + 0.5 - half) / half
                r = math.hypot(x, y)
                if r > 1.0:
                    pixels += b"\x00\x00\x00\x00"
                    continue
                # a slow wobble that bends the water, stronger towards the middle
                wob = 0.06 * math.sin(7 * r - phase) * (1.0 - r)
                wx, wy = x * (1 + wob), y * (1 + wob)
                # caustics: bright thin lines where the ripple waves cross zero
                ca = math.exp(-abs(field(WAVES_A, wx, wy, phase)) * 6.0)
                cb = math.exp(-abs(field(WAVES_B, wx, wy, phase)) * 6.0)
                cc = math.exp(-abs(field(WAVES_C, wx + 0.15 * ca, wy + 0.15 * cb, phase)) * 5.0)
                caustic = 0.4 * ca + 0.4 * cb + 0.55 * cc
                # rings running outwards, a glowing middle, a darker edge with a thin bright rim
                rings = 0.5 + 0.5 * math.sin(18 * r - 2 * phase)
                glow = math.exp(-(r * r) * 3.0)
                core = math.exp(-(r * r) * 14.0) * (0.6 + 0.4 * cc)  # the white-hot, sparkling middle
                edge = max(0.0, (r - 0.7) / 0.3)
                rim = math.exp(-((1.0 - r) * 30.0) ** 2)
                v = (0.2 + 0.42 * caustic * (0.6 + 0.4 * rings) + 0.4 * glow + 0.45 * core
                     - 0.22 * edge + 0.3 * rim)
                c = colour(v)
                alpha = 245 * min(1.0, (1.0 - r) / 0.025)
                pixels += bytes((int(c[0]), int(c[1]), int(c[2]), int(alpha)))
    write_png(OUT, SIZE, SIZE * FRAMES, bytes(pixels))
    OUT.with_name(OUT.name + ".mcmeta").write_text(
        json.dumps({"animation": {"frametime": FRAMETIME, "interpolate": True}}, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {OUT} ({SIZE}x{SIZE * FRAMES}, {FRAMES} frames). Now run build_pack.py")


def tile_field(waves, x, y, phase):
    s = 0.0
    for kx, ky, speed in waves:
        s += math.sin(2 * math.pi * (kx * x + ky * y) + speed * phase)
    return s / len(waves)


def kawoosh():
    """Seamless (tiles in every direction) churning water, mostly light blue and white, opaque."""
    pixels = bytearray()
    n = KAWOOSH_SIZE
    for f in range(KAWOOSH_FRAMES):
        phase = 2 * math.pi * f / KAWOOSH_FRAMES
        for py in range(n):
            for px in range(n):
                x, y = px / n, py / n
                ca = math.exp(-abs(tile_field(KAWOOSH_WAVES_A, x, y, phase)) * 5.0)
                cb = math.exp(-abs(tile_field(KAWOOSH_WAVES_B, x + 0.05 * ca, y + 0.05 * ca, phase)) * 6.0)
                v = 0.42 + 0.35 * ca + 0.4 * cb
                c = colour(v)
                pixels += bytes((int(c[0]), int(c[1]), int(c[2]), 255))
    write_png(KAWOOSH_OUT, n, n * KAWOOSH_FRAMES, bytes(pixels))
    KAWOOSH_OUT.with_name(KAWOOSH_OUT.name + ".mcmeta").write_text(
        json.dumps({"animation": {"frametime": KAWOOSH_FRAMETIME, "interpolate": True}}, indent=2) + "\n",
        encoding="utf-8")
    print(f"Wrote {KAWOOSH_OUT} ({n}x{n * KAWOOSH_FRAMES}, {KAWOOSH_FRAMES} frames)")


def water(x, y, phase):
    """The churning kawoosh water at tile position x, y (0..1): brightness 0..1."""
    ca = math.exp(-abs(tile_field(KAWOOSH_WAVES_A, x, y, phase)) * 5.0)
    cb = math.exp(-abs(tile_field(KAWOOSH_WAVES_B, x + 0.05 * ca, y + 0.05 * ca, phase)) * 6.0)
    return 0.42 + 0.35 * ca + 0.4 * cb


def forming():
    """event_horizon_form_1..5.png: a ring of water that closes in towards the middle, with a wavy inner edge."""
    n = FORM_SIZE
    half = n / 2
    for step, hole in enumerate(FORM_HOLES, start=1):
        pixels = bytearray()
        for f in range(KAWOOSH_FRAMES):
            phase = 2 * math.pi * f / KAWOOSH_FRAMES
            for py in range(n):
                for px in range(n):
                    x = (px + 0.5 - half) / half
                    y = (py + 0.5 - half) / half
                    r = math.hypot(x, y)
                    a = math.atan2(y, x)
                    wobble = (0.05 * math.sin(7 * a + phase) + 0.035 * math.sin(13 * a - 2 * phase)
                              + 0.03 * math.sin(5 * a - phase + 1.3))
                    edge = hole + wobble * hole / 0.78 if hole > 0 else 0.0  # gentler as the hole closes
                    if r > 1.0 or r < edge:
                        pixels += b"\x00\x00\x00\x00"
                        continue
                    # the water itself is the kawoosh water, 1.5 tiles across the disc
                    v = water((x + 1) * 0.75 % 1.0, (y + 1) * 0.75 % 1.0, phase)
                    if hole > 0:  # white foam where the water is still rushing in
                        v += 0.45 * math.exp(-((r - edge) * 14.0) ** 2)
                    c = colour(v)
                    alpha = 255 * min(1.0, (1.0 - r) / 0.025)
                    pixels += bytes((int(c[0]), int(c[1]), int(c[2]), int(alpha)))
        out = BLOCK / "the_gate" / f"event_horizon_form_{step}.png"
        write_png(out, n, n * KAWOOSH_FRAMES, bytes(pixels))
        out.with_name(out.name + ".mcmeta").write_text(
            json.dumps({"animation": {"frametime": KAWOOSH_FRAMETIME, "interpolate": True}}, indent=2) + "\n",
            encoding="utf-8")
        print(f"Wrote {out}")


if __name__ == "__main__":
    main()
    kawoosh()
    forming()
