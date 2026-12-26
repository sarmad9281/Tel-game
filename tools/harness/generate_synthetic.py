# -*- coding: utf-8 -*-
"""
Generate synthetic MathBattle-like screenshots (540x960) + ground truth.

These frames mimic the *layout idea* of the Telegram HTML5 game (equation
text on top, big green ✓ / red ✗ buttons below) so the offline harness can
exercise the colour button-detector and the full decision pipeline without
a device. They are NOT screenshots of the real game and prove nothing
about real-device OCR — see docs/REAL_DEVICE_TEST_FA.md.
"""
import json
import os

from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "synthetic")
os.makedirs(OUT, exist_ok=True)

FONT_EQ = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
FONT_BIG = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"

W, H = 540, 960
BG = (24, 32, 48)
GREEN = (46, 160, 80)
RED = (215, 60, 50)
WHITE = (245, 245, 245)
YELLOW = (240, 200, 60)

CHECK_LEFT = (135, 760)
CROSS_RIGHT = (405, 760)


def _font(path, size):
    try:
        return ImageFont.truetype(path, size)
    except Exception:
        return ImageFont.load_default()


def _centered(draw, xy, text, font, fill):
    x, y = xy
    bbox = draw.textbbox((0, 0), text, font=font)
    tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
    draw.text((x - tw / 2 - bbox[0], y - th / 2 - bbox[1]), text,
              font=font, fill=fill)


def render(image_name, equation, buttons, decoys=False):
    """buttons: dict kind->(x,y) or None values to skip drawing that button."""
    im = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(im)
    _centered(d, (W // 2, 70), "MathBattle", _font(FONT_BIG, 40), YELLOW)
    d.rectangle([20, 130, 520, 134], fill=(90, 110, 140))
    if decoys:
        # tiny colour dots that must NOT be detected as buttons
        d.ellipse([30, 160, 42, 172], fill=RED)
        d.ellipse([498, 160, 510, 172], fill=GREEN)
    _centered(d, (W // 2, 400), equation, _font(FONT_EQ, 46), WHITE)
    _centered(d, (W // 2, 470), "correct?", _font(FONT_EQ, 26), (170, 190, 215))
    for kind, center in (buttons or {}).items():
        if center is None:
            continue
        x, y = center
        r = 72
        color = GREEN if kind == "CHECK" else RED
        glyph = "✓" if kind == "CHECK" else "✗"
        d.ellipse([x - r, y - r, x + r, y + r], fill=color,
                  outline=(255, 255, 255), width=3)
        _centered(d, (x, y), glyph, _font(FONT_BIG, 80), WHITE)
    path = os.path.join(OUT, image_name)
    im.save(path)
    return path


CASES = [
    {"id": "syn_correct_add", "image": "correct_add.png",
     "ocr_text": "12 + 7 = 19", "rendered": "12 + 7 = 19",
     "buttons": {"CHECK": CHECK_LEFT, "CROSS": CROSS_RIGHT},
     "expected_action": "TAP_CHECK"},
    {"id": "syn_wrong_sub", "image": "wrong_sub.png",
     "ocr_text": "15 - 6 = 8", "rendered": "15 - 6 = 8",
     "buttons": {"CHECK": CHECK_LEFT, "CROSS": CROSS_RIGHT},
     "expected_action": "TAP_CROSS"},
    {"id": "syn_division_multidigit", "image": "division_multidigit.png",
     "ocr_text": "144 ÷ 12 = 12", "rendered": "144 ÷ 12 = 12",
     "buttons": {"CHECK": CHECK_LEFT, "CROSS": CROSS_RIGHT},
     "expected_action": "TAP_CHECK", "decoys": True},
    {"id": "syn_wrong_times", "image": "wrong_times.png",
     "ocr_text": "6 x 3 = 21", "rendered": "6 x 3 = 21",
     "buttons": {"CHECK": CHECK_LEFT, "CROSS": CROSS_RIGHT},
     "expected_action": "TAP_CROSS"},
    {"id": "syn_swapped_layout", "image": "swapped_layout.png",
     "ocr_text": "8 × 3 = 24", "rendered": "8 × 3 = 24",
     "buttons": {"CHECK": CROSS_RIGHT, "CROSS": CHECK_LEFT},
     "expected_action": "TAP_CHECK"},
    {"id": "syn_parentheses_wrong", "image": "parentheses_wrong.png",
     "ocr_text": "(8 + 2) × 4 = 30", "rendered": "(8 + 2) × 4 = 30",
     "buttons": {"CHECK": CHECK_LEFT, "CROSS": CROSS_RIGHT},
     "expected_action": "TAP_CROSS", "decoys": True},
    {"id": "syn_no_buttons", "image": "no_buttons.png",
     "ocr_text": "9 + 9 = 18", "rendered": "9 + 9 = 18",
     "buttons": {"CHECK": None, "CROSS": None},
     "expected_action": "ABSTAIN", "buttons_visible": False, "decoys": True},
    {"id": "syn_low_ocr_confidence", "image": "low_ocr_confidence.png",
     "ocr_text": "20 - 5 = 15", "rendered": "20 - 5 = 15",
     "buttons": {"CHECK": CHECK_LEFT, "CROSS": CROSS_RIGHT},
     "expected_action": "ABSTAIN", "ocr_confidence": 0.5},
]


def main():
    gt_cases = []
    for c in CASES:
        render(c["image"], c["rendered"], c.get("buttons"),
               decoys=c.get("decoys", False))
        gt = dict(c)
        gt.pop("rendered", None)
        gt.pop("decoys", None)
        # normalise button centres to lists for JSON
        gt["buttons"] = {k: (list(v) if v else None)
                         for k, v in (c.get("buttons") or {}).items()}
        gt_cases.append(gt)
        print("wrote", c["image"], "->", c["expected_action"])
    with open(os.path.join(OUT, "ground_truth.json"), "w", encoding="utf-8") as f:
        json.dump({"cases": gt_cases}, f, ensure_ascii=False, indent=2)
    print("wrote ground_truth.json")


if __name__ == "__main__":
    main()
