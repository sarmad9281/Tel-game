# -*- coding: utf-8 -*-
"""
Generate glyph templates (16x24 bitsets) for the lightweight reader.

- REAL templates: glyphs segmented from the user's real screenshot
  (tools/harness/real/sample1.jpg), labelled by reading order.
- GENERIC templates: the remaining digits/symbols rendered with the
  system DejaVu Sans Bold font (offline, no download) and normalised
  the same way. These are only fallbacks; matches against them that
  are not close enough are rejected ('?' -> abstain).

Outputs:
  tools/harness/templates.json
  app/.../capture/GlyphTemplates.kt   (same data, for the Android app)
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from PIL import Image, ImageDraw, ImageFont  # noqa: E402
from template_reader_proto import TW, TH, segment_glyphs, group_lines, glyph_bits  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, "..", ".."))

# Reading-order labels for the real samples (verified visually).
SAMPLE_LABELS = [["2", "+", "5", "0"], ["=", "5", "3"]]
# Second real screenshot: handwritten game font, "88 - 71" / "= 24".
SAMPLE2_LABELS = [["8", "8", "-", "7", "1"], ["=", "2", "4"]]
# Further real screenshots (user-supplied): cover 6, 9, '×' and '/'.
SAMPLE_FILES = [
    ("sample1.jpg", SAMPLE_LABELS),
    ("sample2.jpg", SAMPLE2_LABELS),
    ("sample3.jpg", [["4", "×", "1", "0"], ["=", "4", "3"]]),
    ("sample4.jpg", [["1", "1", "1", "-", "3", "1"], ["=", "6", "9"]]),
    ("sample5.jpg", [["5", "/", "5"], ["=", "0"]]),
    ("sample6.jpg", [["8", "9", "-", "6", "0"], ["=", "3", "7"]]),
    ("sample7.jpg", [["9", "3", "+", "3", "7"], ["=", "1", "3", "0"]]),
    ("sample8.jpg", [["1", "9", "5", "-", "9", "9"], ["=", "8", "5"]]),
]
GENERIC_CHARS = ["0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
                 "+", "-", "=", "*", "/", "%", "(", ")", ".", ":", "×", "÷"]


def bits_to_ints(bits):
    out = []
    for i in range(0, len(bits), 64):
        v = 0
        for j, b in enumerate(bits[i:i + 64]):
            if b:
                v |= (1 << j)
        out.append(v)
    return out


def _segment_labels(filename, labels):
    path = os.path.join(HERE, "real", filename)
    im = Image.open(path).convert("RGB")
    w, h = im.size
    f = 1280 / max(w, h)
    if max(w, h) > 1280:
        im = im.resize((int(w * f), int(h * f)))
    lines = group_lines(segment_glyphs(im))
    assert len(lines) == len(labels), f"{filename}: expected {len(labels)} lines, got {len(lines)}"
    out = {}
    for li, line in enumerate(lines):
        assert len(line) == len(labels[li]), f"{filename} line {li}: {len(line)} glyphs"
        for gi, glyph in enumerate(line):
            ch = labels[li][gi]
            if ch not in out:  # first occurrence wins
                out[ch] = bits_to_ints(glyph_bits(glyph))
    return out


def real_templates():
    merged = {}
    for filename, labels in SAMPLE_FILES:
        for ch, ints in _segment_labels(filename, labels).items():
            merged.setdefault(ch, ints)  # first occurrence wins
    return merged


def _render_norm(ch):
    font_path = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
    font = ImageFont.truetype(font_path, 160)
    canvas = Image.new("L", (320, 320), 255)
    d = ImageDraw.Draw(canvas)
    bbox = d.textbbox((0, 0), ch, font=font)
    tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
    d.text(((320 - tw) / 2 - bbox[0], (320 - th) / 2 - bbox[1]), ch, font=font, fill=0)
    px = canvas.load()
    minx = miny = 10 ** 9
    maxx = maxy = -1
    for yy in range(320):
        for xx in range(320):
            if px[xx, yy] < 128:
                minx = min(minx, xx); maxx = max(maxx, xx)
                miny = min(miny, yy); maxy = max(maxy, yy)
    bw, bh = maxx - minx + 1, maxy - miny + 1
    bits = []
    for ty in range(TH):
        cy = miny + int((ty + 0.5) * bh / TH)
        for tx in range(TW):
            cx = minx + int((tx + 0.5) * bw / TW)
            bits.append(1 if px[cx, cy] < 128 else 0)
    return bits_to_ints(bits)


def generic_templates():
    return {ch: _render_norm(ch) for ch in GENERIC_CHARS}


def main():
    real = real_templates()
    generic = generic_templates()
    data = {"real": real, "generic": generic}
    with open(os.path.join(HERE, "templates.json"), "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
    print("real templates:", sorted(real.keys()))
    print("generic templates:", len(generic))

    def kotlin_map(name, m):
        lines = [f"    val {name}: Map<Char, LongArray> = mapOf("]
        items = sorted(m.items())
        for idx, (ch, ints) in enumerate(items):
            hexes = ", ".join(f"{v - (1 << 64) if v >= (1 << 63) else v}L" for v in ints)
            comma = "," if idx < len(items) - 1 else ""
            lines.append(f"        '{ch}' to longArrayOf({hexes}){comma}")
        lines.append("    )")
        return "\n".join(lines)

    kt = (
        "package com.telgame.mathbattle.capture\n\n"
        "/**\n"
        " * Glyph bitsets (16x24, packed into 6 Longs) for EquationTemplateReader.\n"
        " * REAL: segmented from a real MathBattle screenshot sample.\n"
        " * GENERIC: fallback shapes for glyphs absent from that sample.\n"
        " * Generated by tools/harness/generate_templates.py - do not edit by hand.\n"
        " */\n"
        "object GlyphTemplates {\n"
        + kotlin_map("REAL", real) + "\n\n"
        + kotlin_map("GENERIC", generic) + "\n"
        "}\n"
    )
    out_path = os.path.join(
        ROOT, "app/src/main/java/com/telgame/mathbattle/capture/GlyphTemplates.kt")
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(kt)
    print("wrote", out_path)


if __name__ == "__main__":
    main()
