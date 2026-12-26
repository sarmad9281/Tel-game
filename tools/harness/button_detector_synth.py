# -*- coding: utf-8 -*-
"""
Synthetic-frame button detector (pure Pillow, no OpenCV).

Mirrors the Android ButtonDetector.kt algorithm:
  1. classify sampled pixels as green-dominant / red-dominant,
  2. bucket them into a coarse grid (cell = 24 px),
  3. take the largest 4-connected cluster per colour,
  4. report its pixel-weighted centroid; identity comes from COLOUR
     (green -> CHECK, red -> CROSS), never from left/right position.
Identity confidence follows the shared area heuristic in detect_buttons().

This validates the colour-segmentation approach on synthetic frames only.
On a real device the Kotlin version additionally cross-checks any OCR
glyph (✓/✗) found near a colour blob and abstains on conflict.
"""
from collections import deque

from PIL import Image

CELL = 24


def _classify(r, g, b):
    if g > r + 30 and g > b + 20 and g > 80:
        return "CHECK"     # green button
    if r > g + 40 and r > b + 30 and r > 80:
        return "CROSS"     # red button
    return None


def _largest_cluster(cells):
    """cells: dict (cx,cy) -> [count, sum_x, sum_y]. Return best cluster stats."""
    visited = set()
    best = None
    for seed in cells:
        if seed in visited:
            continue
        # BFS one connected component
        queue = deque([seed])
        visited.add(seed)
        comp = []
        while queue:
            cx, cy = queue.popleft()
            comp.append((cx, cy))
            for nb in ((cx + 1, cy), (cx - 1, cy), (cx, cy + 1), (cx, cy - 1)):
                if nb in cells and nb not in visited:
                    visited.add(nb)
                    queue.append(nb)
        count = sum(cells[c][0] for c in comp)
        if best is None or count > best[0]:
            sx = sum(cells[c][1] for c in comp)
            sy = sum(cells[c][2] for c in comp)
            xs = [c[0] for c in comp]
            ys = [c[1] for c in comp]
            best = (count, sx / count, sy / count,
                    (min(xs) * CELL, min(ys) * CELL,
                     (max(xs) + 1) * CELL, (max(ys) + 1) * CELL))
    return best


def _area_confidence(area_frac):
    if area_frac >= 0.01:
        return 0.90
    if area_frac >= 0.003:
        return 0.80
    if area_frac >= 0.0008:
        return 0.65
    return 0.50


def detect_buttons(image_path):
    """Return {'CHECK': ButtonObs|None, 'CROSS': ButtonObs|None}."""
    from mathbattle_core import ButtonObs

    im = Image.open(image_path).convert("RGB")
    w, h = im.size
    px = im.load()
    step = max(1, min(w, h) // 480)
    grids = {"CHECK": {}, "CROSS": {}}
    for y in range(0, h, step):
        for x in range(0, w, step):
            r, g, b = px[x, y]
            kind = _classify(r, g, b)
            if kind is None:
                continue
            cell = (x // CELL, y // CELL)
            slot = grids[kind].get(cell)
            if slot is None:
                grids[kind][cell] = [1, x, y]
            else:
                slot[0] += 1
                slot[1] += x
                slot[2] += y
    frame_area = float(w * h)
    min_area = frame_area * 0.0005      # reject tiny decoy dots
    max_area = frame_area * 0.25        # reject dominant background colour
    out = {}
    for kind in ("CHECK", "CROSS"):
        # only cells with a meaningful number of sampled colour pixels
        cells = {c: v for c, v in grids[kind].items() if v[0] >= 3}
        best = _largest_cluster(cells) if cells else None
        if best is None:
            out[kind] = None
            continue
        count, cx, cy, _bbox = best
        area = count * step * step
        if area < min_area or area > max_area:
            out[kind] = None
            continue
        out[kind] = ButtonObs(kind=kind, x=cx, y=cy,
                              confidence=_area_confidence(area / frame_area),
                              source="color")
    return out
