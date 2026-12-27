#!/usr/bin/env python3
"""Offline harness & replay test for Derakht Tapper (LumberJack @gamebot)."""

from dataclasses import dataclass
from typing import List


@dataclass
class BranchSnapshot:
    lowest_branch: str  # "LEFT", "RIGHT", "NONE"
    player_side: str = "NONE"
    buttons_found: bool = True
    confidence: float = 1.0
    timestamp_ms: int = 0


class DecisionEngine:
    def __init__(self, min_confidence: float = 0.45, min_tap_interval_ms: int = 140):
        self.min_confidence = min_confidence
        self.min_tap_interval_ms = min_tap_interval_ms
        self.last_tap_ms = None
        self.taps = 0
        self.waits = 0

    def decide(self, s: BranchSnapshot) -> str:
        if not s.buttons_found:
            self.waits += 1
            return "WAIT:buttons_not_found"
        if s.confidence < self.min_confidence:
            self.waits += 1
            return "WAIT:low_confidence"
        if self.last_tap_ms is not None and (s.timestamp_ms - self.last_tap_ms) < self.min_tap_interval_ms:
            self.waits += 1
            return "WAIT:cooldown"
        if s.lowest_branch == "LEFT":
            self.last_tap_ms = s.timestamp_ms
            self.taps += 1
            return "TAP:RIGHT"
        if s.lowest_branch == "RIGHT":
            self.last_tap_ms = s.timestamp_ms
            self.taps += 1
            return "TAP:LEFT"
        self.waits += 1
        return "WAIT:no_branch"


def run_replay() -> int:
    # Replay matching the attached LumberJack screenshot stack (bottom -> top):
    # LEFT, RIGHT, LEFT, RIGHT, LEFT
    cases: List[tuple] = [
        (BranchSnapshot("LEFT", "RIGHT", True, 0.95, 1000), "TAP:RIGHT"),
        (BranchSnapshot("RIGHT", "RIGHT", True, 0.92, 1050), "WAIT:cooldown"),
        (BranchSnapshot("RIGHT", "RIGHT", True, 0.92, 1180), "TAP:LEFT"),
        (BranchSnapshot("LEFT", "LEFT", True, 0.90, 1360), "TAP:RIGHT"),
        (BranchSnapshot("RIGHT", "RIGHT", True, 0.89, 1520), "TAP:LEFT"),
        (BranchSnapshot("LEFT", "LEFT", True, 0.88, 1700), "TAP:RIGHT"),
        (BranchSnapshot("LEFT", "LEFT", False, 0.90, 1900), "WAIT:buttons_not_found"),
        (BranchSnapshot("LEFT", "LEFT", True, 0.20, 2100), "WAIT:low_confidence"),
        (BranchSnapshot("NONE", "LEFT", True, 0.90, 2300), "WAIT:no_branch"),
    ]

    engine = DecisionEngine()
    passed = 0
    for idx, (snap, expected) in enumerate(cases, start=1):
        got = engine.decide(snap)
        ok = got == expected
        status = "PASS" if ok else "FAIL"
        print(f"[{status}] case {idx}: branch={snap.lowest_branch} t={snap.timestamp_ms} -> {got} (expected {expected})")
        if ok:
            passed += 1

    print(f"\nSummary: {passed}/{len(cases)} passed | taps={engine.taps}, waits={engine.waits}")
    return 0 if passed == len(cases) else 1


if __name__ == "__main__":
    raise SystemExit(run_replay())
