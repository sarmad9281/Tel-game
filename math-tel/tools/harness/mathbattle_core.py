# -*- coding: utf-8 -*-
"""
Reference (Python mirror) of the pure-Kotlin core used by the Android app.

The Android app ships the SAME logic in Kotlin:
  app/src/main/java/com/telgame/mathbattle/core/*.kt
This file exists so the decision logic can be tested offline (no Android SDK,
no device) with the replay harness in harness.py. Keep the two in sync:
same normalisation, same exact-rational parser, same safety gates, same
reason codes. If behaviour changes here, change the Kotlin port too.
"""
from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass, field
from fractions import Fraction
from typing import List, Optional, Tuple


class ParseError(Exception):
    pass


# --------------------------------------------------------------------------
# 1) Normalisation: Persian/Arabic/fullwidth digits, operator glyphs, commas
# --------------------------------------------------------------------------

_FA_DIGITS = str.maketrans("۰۱۲۳۴۵۶۷۸۹", "0123456789")       # U+06F0..06F9
_AR_DIGITS = str.maketrans("٠١٢٣٤٥٦٧٨٩", "0123456789")       # U+0660..0669

_OP_MAP = {
    "×": "*", "✕": "*", "✖": "*", "✗": "*", "·": "*", "•": "*", "∙": "*",
    "÷": "/", "➗": "/", "∕": "/",
    "−": "-", "–": "-", "—": "-", "‒": "-",
    "٫": ".",          # Arabic decimal separator
    "٬": ",",          # Arabic thousands separator (handled below)
}


def normalize_text(raw: str) -> str:
    """
    Normalise OCR text into an ASCII-ish equation alphabet:
    digits 0-9, '.', '+', '-', '*', '/', '%', '^', '(', ')', '=', ':', spaces.
    Unknown characters are kept (the parser will reject them -> abstain).
    """
    if raw is None:
        return ""
    s = unicodedata.normalize("NFKC", raw)          # fullwidth -> ascii
    s = s.translate(_FA_DIGITS).translate(_AR_DIGITS)
    for k, v in _OP_MAP.items():
        s = s.replace(k, v)
    # 'x'/'X' as multiplication only when flanked by operands:  3 x 4, (2)X3
    s = re.sub(r"(?<=[0-9\)])\s*[xX]\s*(?=[0-9\(])", "*", s)
    s = re.sub(r"(?<=[0-9\)])\s*[xX]\s*(?=-[0-9])", "*", s)
    # ':' as division is handled by the parser (school notation 12 : 3).
    # Thousands separators: 1,250 / 1,250,000 -> 1250000 (only full 3-groups)
    s = re.sub(r"\d{1,3}(?:,\d{3})+(?![\d,])",
               lambda m: m.group(0).replace(",", ""), s)
    # Remaining comma between digits is a decimal comma: 12,5 -> 12.5
    s = re.sub(r"(?<=\d),(?=\d)", ".", s)
    return s


def _try_decimal_to_fraction(token: str) -> Fraction:
    token = token.strip()
    neg = token.startswith("-")
    if token[:1] in "+-":
        token = token[1:]
    if token.startswith("."):
        token = "0" + token
    if token.endswith("."):
        token = token + "0"
    if "." in token:
        ip, fp = token.split(".")
        num = int((ip or "0") + fp)
        den = 10 ** len(fp)
        f = Fraction(num, den)
    else:
        f = Fraction(int(token), 1)
    return -f if neg else f


# --------------------------------------------------------------------------
# 2) Exact-rational LHS evaluator (recursive descent, no float anywhere)
#    expr   := term (('+'|'-') term)*
#    term   := factor (('*'|'/'|'%') factor)*
#    factor := unary ('^' factor)?          (right-associative, small exp only)
#    unary  := ('-'|'+') unary | atom
#    atom   := NUMBER | '(' expr ')'
# --------------------------------------------------------------------------

_TOKEN_RE = re.compile(r"\s*(?:(\d+(?:\.\d*)?|\.\d+)|(.))", re.DOTALL)


def _tokenize(lhs: str) -> List[Tuple[str, str]]:
    toks: List[Tuple[str, str]] = []
    pos = 0
    text = lhs.strip()
    while pos < len(text):
        m = _TOKEN_RE.match(text, pos)
        if not m:
            raise ParseError("tokenize failed")
        pos = m.end()
        num, ch = m.group(1), m.group(2)
        if num is not None:
            if len(num.replace(".", "")) > 12:
                raise ParseError("number too long")
            toks.append(("NUM", num))
        elif ch in "+-*/%^()":
            toks.append((ch, ch))
        elif ch == ":":
            toks.append(("/", "/"))
        elif ch.isspace():
            continue
        else:
            raise ParseError(f"unexpected char {ch!r}")
    return toks


class _Parser:
    def __init__(self, toks: List[Tuple[str, str]]):
        self.toks = toks
        self.i = 0

    def peek(self) -> Optional[str]:
        return self.toks[self.i][0] if self.i < len(self.toks) else None

    def next(self) -> Tuple[str, str]:
        t = self.toks[self.i]
        self.i += 1
        return t

    def expr(self) -> Fraction:
        v = self.term()
        while self.peek() in ("+", "-"):
            op = self.next()[0]
            rhs = self.term()
            v = v + rhs if op == "+" else v - rhs
        return v

    def term(self) -> Fraction:
        v = self.factor()
        while self.peek() in ("*", "/", "%"):
            op = self.next()[0]
            rhs = self.factor()
            if op == "*":
                v = v * rhs
            elif op == "/":
                if rhs == 0:
                    raise ParseError("division by zero")
                v = v / rhs
            else:  # '%': integers only, non-negative school remainder
                if v.denominator != 1 or rhs.denominator != 1:
                    raise ParseError("modulo needs integers")
                if rhs == 0 or v < 0 or rhs < 0:
                    raise ParseError("modulo operand out of supported range")
                v = Fraction(v.numerator % rhs.numerator, 1)
        return v

    def factor(self) -> Fraction:
        base = self.unary()
        if self.peek() == "^":
            self.next()
            exp = self.factor()  # right-associative
            if exp.denominator != 1 or abs(exp.numerator) > 12:
                raise ParseError("unsupported exponent")
            e = exp.numerator
            if base == 0 and e < 0:
                raise ParseError("zero to negative power")
            if abs(base.numerator) > 10**6 or base.denominator > 10**6:
                raise ParseError("power operand too large")
            return base ** e
        return base

    def unary(self) -> Fraction:
        if self.peek() == "-":
            self.next()
            return -self.unary()
        if self.peek() == "+":
            self.next()
            return self.unary()
        return self.atom()

    def atom(self) -> Fraction:
        t = self.peek()
        if t == "NUM":
            return _try_decimal_to_fraction(self.next()[1])
        if t == "(":
            self.next()
            v = self.expr()
            if self.peek() != ")":
                raise ParseError("missing ')'")
            self.next()
            return v
        raise ParseError("expected number or '('")


def evaluate(lhs: str) -> Fraction:
    """Evaluate LHS expression exactly. Raises ParseError on anything odd."""
    toks = _tokenize(lhs)
    if not toks:
        raise ParseError("empty expression")
    p = _Parser(toks)
    v = p.expr()
    if p.i != len(toks):
        raise ParseError("trailing tokens")
    # sanity magnitude guard (avoid absurd OCR numbers causing giant ints)
    if abs(v.numerator) > 10**18 or v.denominator > 10**12:
        raise ParseError("result magnitude out of supported range")
    return v


# --------------------------------------------------------------------------
# 3) Equation extraction from OCR text
# --------------------------------------------------------------------------

@dataclass
class Candidate:
    raw_lhs: str
    normalized_lhs: str
    rhs_token: str
    computed: Fraction
    shown: Fraction
    corrected: bool = False

    @property
    def is_correct(self) -> bool:
        return self.computed == self.shown

    @property
    def key(self) -> str:
        lhs = re.sub(r"\s+", "", self.normalized_lhs)
        return f"{lhs}={frac_str(self.shown)}"

    @property
    def display(self) -> str:
        lhs = re.sub(r"\s+", " ", self.raw_lhs).strip()
        return f"{lhs} = {self.rhs_token}"


def frac_str(f: Fraction) -> str:
    if f.denominator == 1:
        return str(f.numerator)
    # exact decimal if denominator only has 2/5 factors, else fraction text
    den, d = f.denominator, 2
    twos = fives = 0
    x = den
    while x % 2 == 0 and x > 1:
        x //= 2; twos += 1
    while x % 5 == 0 and x > 1:
        x //= 5; fives += 1
    if x != 1:
        return f"{f.numerator}/{f.denominator}"
    places = max(twos, fives)
    scaled = f.numerator * (10 ** places) // f.denominator
    sign = "-" if scaled < 0 else ""
    digits = str(abs(scaled)).rjust(places + 1, "0")
    return f"{sign}{digits[:-places]}.{digits[-places:]}" if places else sign + digits


_OPERATOR_CHARS = set("+-*/%^:")
_LHS_ALLOWED = re.compile(r"^[0-9\.\+\-\*/\%\^\(\)\:\sOoQlISB|]+$")


def _confusable_variants(lhs: str) -> List[Tuple[str, str]]:
    """Limited OCR confusable substitutions, tried only after strict parse fails."""
    variants: List[Tuple[str, str]] = []
    v = lhs.translate(str.maketrans({"O": "0", "o": "0", "Q": "0"}))
    if v != lhs:
        variants.append((v, "O->0"))
    v2 = lhs.translate(str.maketrans({"l": "1", "I": "1", "|": "1", "!": "1"}))
    if v2 != lhs:
        variants.append((v2, "l/I->1"))
    v3 = re.sub(r"(?<=[0-9\+\-\*/\(])S(?=[0-9\+\-\*/\)])", "5", lhs)
    v3 = re.sub(r"(?<=[0-9\+\-\*/\(])B(?=[0-9\+\-\*/\)])", "8", v3)
    if v3 != lhs:
        variants.append((v3, "S/B->5/8"))
    both = v.translate(str.maketrans({"l": "1", "I": "1", "|": "1", "!": "1"}))
    if both != lhs and all(both != x for x, _ in variants):
        variants.append((both, "O->0 + l/I->1"))
    return variants


def _lhs_candidates_around(text: str, eq_index: int):
    """Yield (lhs_text) maximal allowed-char suffix ending right before '='."""
    start = eq_index
    while start > 0 and (text[start - 1] in "0123456789.+-*/%^(): \tOoQlISB|"):
        # stop at a '(' imbalance barrier is unnecessary; parser validates.
        start -= 1
    return text[start:eq_index].strip()


_RHS_NUM_RE = re.compile(r"\s*([+-]?(?:[\dOoQlI|]+(?:\.[\dOoQlI|]*)?|\.\d+))")
_RHS_CONFUSABLE = str.maketrans({"O": "0", "o": "0", "Q": "0",
                                 "l": "1", "I": "1", "|": "1"})


def extract_candidates(raw_text: str) -> List[Candidate]:
    """Find all unique parseable `LHS = NUMBER` equations in OCR text."""
    text = normalize_text(raw_text).replace("\n", " ")
    out: List[Candidate] = []
    seen = set()
    i = 0
    while True:
        eq = text.find("=", i)
        if eq < 0:
            break
        i = eq + 1
        lhs = _lhs_candidates_around(text, eq)
        lhs = lhs.lstrip(" \t:*/%^")  # drop OCR junk glued to the left
        if not lhs or not _LHS_ALLOWED.match(lhs):
            continue
        if len(re.findall(r"\d+(?:\.\d*)?|\.\d+", lhs)) < 2:
            continue
        if not any(c in _OPERATOR_CHARS for c in lhs):
            continue
        rest = text[eq + 1:]
        m = _RHS_NUM_RE.match(rest)
        if not m:
            continue
        rhs_token_raw = m.group(1)
        rhs_token = rhs_token_raw.translate(_RHS_CONFUSABLE)
        rhs_was_corrected = rhs_token != rhs_token_raw
        if len(rhs_token.replace(".", "").lstrip("+-")) > 12:
            continue
        # After RHS number only separators / score / punctuation may follow.
        tail = rest[m.end():].strip()
        tail = re.sub(r"[✓✔✗✘✕✖\?\.!,،؛\s]", "", tail)
        # A following '=' means chained equation -> ambiguous, skip this one
        # (the loop will still consider later '=' signs; >1 candidate -> abstain).
        if tail and tail[0] not in "=+*/%^-0123456789":
            # Unknown trailing word: could be button label text from OCR.
            # Only reject if it contains digits/another full equation start.
            if re.search(r"\d", tail):
                continue
        if tail.startswith("="):
            continue
        try:
            shown = _try_decimal_to_fraction(rhs_token)
        except Exception:
            continue
        computed: Optional[Fraction] = None
        corrected = False
        # Try the maximal LHS first, then suffixes at whitespace boundaries.
        # This drops glued junk such as the score in "SCORE:0 2 + 50 = 53"
        # (real MathBattle screenshot) while every suffix must still be a
        # standalone equation with >= 2 numbers and an operator.
        lhs_attempts = [lhs]
        for idx, ch in enumerate(lhs):
            if ch.isspace():
                suffix = lhs[idx:].strip(" \t:*/%^")
                if suffix and suffix != lhs:
                    lhs_attempts.append(suffix)
        for attempt in lhs_attempts:
            if len(re.findall(r"\d+(?:\.\d*)?|\.\d+", attempt)) < 2:
                continue
            if not any(c in _OPERATOR_CHARS for c in attempt):
                continue
            try:
                computed = evaluate(attempt)
                lhs = attempt
                break
            except ParseError:
                for variant, _desc in _confusable_variants(attempt):
                    try:
                        computed = evaluate(variant)
                        lhs = variant
                        corrected = True
                        break
                    except ParseError:
                        continue
                if computed is not None:
                    break
        if computed is None:
            continue
        cand = Candidate(raw_lhs=lhs, normalized_lhs=lhs, rhs_token=rhs_token,
                         computed=computed, shown=shown,
                         corrected=corrected or rhs_was_corrected)
        if cand.key not in seen:
            seen.add(cand.key)
            out.append(cand)
    return out


# --------------------------------------------------------------------------
# 4) Decision engine: every gate must pass before a tap is emitted.
#    Mirrors Kotlin DecisionEngine.kt gate-for-gate, same reason codes.
# --------------------------------------------------------------------------

@dataclass
class ButtonObs:
    kind: str                      # "CHECK" or "CROSS"
    x: float
    y: float
    confidence: float = 1.0        # identity confidence (glyph/color)
    source: str = "color"          # "glyph" | "color" | "glyph+color"


@dataclass
class Observation:
    ocr_text: str
    ocr_confidence: float          # proxy: strict parse .95 / corrected .80 ...
    check_button: Optional[ButtonObs] = None
    cross_button: Optional[ButtonObs] = None
    foreground_telegram: bool = False
    identity_conflict: bool = False
    timestamp_ms: int = 0


@dataclass
class EngineConfig:
    auto_tap: bool = False         # default DRY-RUN: never tap
    min_ocr_confidence: float = 0.80
    min_button_confidence: float = 0.60
    stable_required: int = 2
    stable_max_gap_ms: int = 1500
    cooldown_ms: int = 1500


@dataclass
class Decision:
    action: str                    # "TAP_CHECK" | "TAP_CROSS" | "ABSTAIN"
    reason: str
    would_tap: Optional[str] = None   # in dry-run: what WOULD be tapped
    equation: str = ""
    computed: str = ""
    shown: str = ""
    button: Optional[ButtonObs] = None
    stable_count: int = 0


class DecisionEngine:
    def __init__(self, cfg: Optional[EngineConfig] = None):
        self.cfg = cfg or EngineConfig()
        self._pending_key: Optional[str] = None
        self._pending_count: int = 0
        self._pending_last_ms: int = -10**12
        self._lockout_eq_key: Optional[str] = None
        self._last_tap_ms: int = -10**12

    # -- helpers -----------------------------------------------------------
    def _reset_pending(self):
        self._pending_key = None
        self._pending_count = 0

    @staticmethod
    def _grid(v: float) -> int:
        return int(round(v / 20.0))

    def _frame_key(self, cand: Candidate, chk: ButtonObs, crs: ButtonObs) -> str:
        return (f"{cand.key}|c{self._grid(chk.x)},{self._grid(chk.y)}"
                f"|x{self._grid(crs.x)},{self._grid(crs.y)}")

    # -- main --------------------------------------------------------------
    def decide(self, obs: Observation) -> Decision:
        cfg = self.cfg
        stable_needed = max(2, cfg.stable_required)  # never tap on 1 frame

        def abstain(reason, cand=None, would=None, btn=None, sc=0):
            return Decision(
                action="ABSTAIN", reason=reason,
                would_tap=would,
                equation=cand.display if cand else "",
                computed=frac_str(cand.computed) if cand else "",
                shown=frac_str(cand.shown) if cand else "",
                button=btn, stable_count=sc)

        # Gate 0: foreground must be Telegram (set by AccessibilityService)
        if not obs.foreground_telegram:
            self._reset_pending()
            return abstain("FOREGROUND_NOT_TELEGRAM")

        # More than one '=' on screen (chained / two questions / duplicated
        # OCR blocks): ambiguous by definition -> never tap.
        if normalize_text(obs.ocr_text).count("=") > 1:
            self._reset_pending()
            return abstain("AMBIGUOUS_EQUATION")

        candidates = extract_candidates(obs.ocr_text)
        if len(candidates) > 1:
            self._reset_pending()
            return abstain("AMBIGUOUS_EQUATION")
        if not candidates:
            # Screen changed / no equation: clear pending + lockout so the
            # next question can be answered.
            self._reset_pending()
            self._lockout_eq_key = None
            return abstain("NO_EQUATION")
        cand = candidates[0]

        # A different equation clears a previous lockout.
        if self._lockout_eq_key is not None and self._lockout_eq_key != cand.key:
            self._lockout_eq_key = None
        if self._lockout_eq_key == cand.key:
            return abstain("ALREADY_ANSWERED", cand)

        if obs.ocr_confidence < cfg.min_ocr_confidence:
            self._reset_pending()
            return abstain("LOW_OCR_CONFIDENCE", cand)

        if obs.check_button is None or obs.cross_button is None:
            self._reset_pending()
            return abstain("BUTTONS_NOT_FOUND", cand)

        if obs.identity_conflict:
            self._reset_pending()
            return abstain("BUTTON_IDENTITY_CONFLICT", cand)

        if (obs.check_button.confidence < cfg.min_button_confidence
                or obs.cross_button.confidence < cfg.min_button_confidence):
            self._reset_pending()
            return abstain("LOW_BUTTON_CONFIDENCE", cand)

        dx = obs.check_button.x - obs.cross_button.x
        dy = obs.check_button.y - obs.cross_button.y
        if (dx * dx + dy * dy) ** 0.5 < 40:
            self._reset_pending()
            return abstain("BUTTONS_TOO_CLOSE", cand)

        # Cooldown after a real tap: the tap animation / next-question frame
        # must not be acted on immediately.
        if obs.timestamp_ms - self._last_tap_ms < cfg.cooldown_ms:
            self._reset_pending()
            return abstain("COOLDOWN", cand)

        # Stability: same equation + same button layout in consecutive frames
        fkey = self._frame_key(cand, obs.check_button, obs.cross_button)
        if (self._pending_key != fkey
                or obs.timestamp_ms - self._pending_last_ms > cfg.stable_max_gap_ms):
            self._pending_key = fkey
            self._pending_count = 1
            self._pending_last_ms = obs.timestamp_ms
        else:
            self._pending_count += 1
            self._pending_last_ms = obs.timestamp_ms

        if self._pending_count < stable_needed:
            would = "TAP_CHECK" if cand.is_correct else "TAP_CROSS"
            return abstain("WAITING_STABLE_FRAMES", cand, would=would,
                           sc=self._pending_count)

        tap = "TAP_CHECK" if cand.is_correct else "TAP_CROSS"
        button = obs.check_button if cand.is_correct else obs.cross_button

        if not cfg.auto_tap:
            # Dry-run: report what would happen, never lock out, never tap.
            return abstain("AUTO_TAP_DISABLED_DRY_RUN", cand, would=tap,
                           btn=button, sc=self._pending_count)

        self._lockout_eq_key = cand.key
        self._last_tap_ms = obs.timestamp_ms
        self._reset_pending()
        return Decision(action=tap, reason="OK_CONFIRMED",
                        equation=cand.display, computed=frac_str(cand.computed),
                        shown=frac_str(cand.shown), button=button,
                        stable_count=stable_needed)
