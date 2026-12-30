#!/usr/bin/env python3
"""Generates the PWA icons in public/icons (SAAS-P2C-12) without image libraries: a blue tile (#1f6feb, the theme's
colorPrimary) with a white "Y". `any` icons have rounded corners; the maskable one is full-bleed with the mark inside
the 80 % safe zone. Run: python3 dev/make-pwa-icons.py (from frontend/)."""
import math
import os
import struct
import zlib

BLUE = (0x1F, 0x6F, 0xEB)
WHITE = (0xFF, 0xFF, 0xFF)


def seg_dist(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)))
    return math.hypot(px - (ax + t * dx), py - (ay + t * dy))


def render(size, maskable):
    scale = 0.62 if maskable else 0.8  # mark size relative to the tile
    radius = 0 if maskable else size * 0.2
    c = size / 2
    h = size * scale / 2
    stroke = size * scale * 0.13
    # the "Y": two arms meeting at the centre, a stem down
    segs = [(c - h * 0.75, c - h * 0.8, c, c), (c + h * 0.75, c - h * 0.8, c, c), (c, c, c, c + h * 0.85)]
    rows = []
    for y in range(size):
        row = bytearray([0])
        for x in range(size):
            px, py = x + 0.5, y + 0.5
            # rounded-corner tile (transparent outside)
            inside = True
            if radius:
                cx = min(max(px, radius), size - radius)
                cy = min(max(py, radius), size - radius)
                inside = math.hypot(px - cx, py - cy) <= radius
            if not inside:
                row += bytes((0, 0, 0, 0))
                continue
            d = min(seg_dist(px, py, *s) for s in segs)
            a = max(0.0, min(1.0, stroke / 2 - d + 0.5))  # anti-aliased edge
            col = tuple(round(BLUE[i] * (1 - a) + WHITE[i] * a) for i in range(3))
            row += bytes(col + (255,))
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


if __name__ == "__main__":
    out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "public", "icons")
    os.makedirs(out, exist_ok=True)
    for name, size, maskable in [("icon-192.png", 192, False), ("icon-512.png", 512, False),
                                 ("maskable-512.png", 512, True), ("apple-touch-icon.png", 180, True)]:
        with open(os.path.join(out, name), "wb") as f:
            f.write(render(size, maskable))
        print(name)
