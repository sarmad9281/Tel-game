# -*- coding: utf-8 -*-
"""
Offline replay harness for the MathBattle auto-tap decision logic.

Modes:
  python3 harness.py vectors     # replay vectors.json through DecisionEngine
  python3 harness.py synthetic   # run the colour button-detector on the
                                 # generated synthetic screenshots and feed
                                 # ground-truth OCR text into the engine
  python3 harness.py all         # both (default)

Exit code 0 = all pass, 1 = at least one failure.
This harness tests the pure logic + the synthetic-frame button detector.
It does NOT prove anything about real-device OCR (ML Kit on a real Telegram
game screen) — that still requires the real-device checklist in
docs/REAL_DEVICE_TEST_FA.md.
"""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from mathbattle_core import (  # noqa: E402
    ButtonObs, DecisionEngine, EngineConfig, Observation, extract_candidates,
)

DEFAULT_CHECK = {"x": 120, "y": 800, "confidence": 0.9, "source": "color"}
DEFAULT_CROSS = {"x": 420, "y": 800, "confidence": 0.9, "source": "color"}


def _button(spec, kind, default):
    if spec is None:
        return None
    d = dict(default)
    if isinstance(spec, dict):
        d.update(spec)
    return ButtonObs(kind=kind, x=float(d["x"]), y=float(d["y"]),
                     confidence=float(d.get("confidence", 0.9)),
                     source=d.get("source", "color"))


def run_vectors(path=None):
    path = path or os.path.join(HERE, "vectors.json")
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    failures = []
    passed = 0
    for case in data["cases"]:
        # Vectors assume an armed engine (auto_tap=true) unless the case
        # overrides it (dry-run case). The app/engine factory default stays
        # auto_tap=false — see EngineConfig.
        cfg = EngineConfig(auto_tap=True)
        for k, v in (case.get("config") or {}).items():
            setattr(cfg, k, v)
        engine = DecisionEngine(cfg)
        case_ok = True
        for idx, (frame, exp) in enumerate(zip(case["frames"], case["expected"])):
            # absent key -> default button; explicit null -> button not found
            chk = _button(frame["check"], "CHECK", DEFAULT_CHECK) \
                if "check" in frame and frame["check"] is not None else (
                None if "check" in frame else _button({}, "CHECK", DEFAULT_CHECK))
            crs = _button(frame["cross"], "CROSS", DEFAULT_CROSS) \
                if "cross" in frame and frame["cross"] is not None else (
                None if "cross" in frame else _button({}, "CROSS", DEFAULT_CROSS))
            obs = Observation(
                ocr_text=frame.get("ocr", ""),
                ocr_confidence=float(frame.get("conf", 0.95)),
                check_button=chk,
                cross_button=crs,
                foreground_telegram=bool(frame.get("telegram", True)),
                identity_conflict=bool(frame.get("identity_conflict", False)),
                timestamp_ms=int(frame.get("ts", 0)),
            )
            dec = engine.decide(obs)
            problems = []
            if dec.action != exp["action"]:
                problems.append(f"action={dec.action} expected={exp['action']}")
            if "reason" in exp and dec.reason != exp["reason"]:
                problems.append(f"reason={dec.reason} expected={exp['reason']}")
            if "would_tap" in exp and dec.would_tap != exp["would_tap"]:
                problems.append(f"would_tap={dec.would_tap} expected={exp['would_tap']}")
            if problems:
                case_ok = False
                failures.append(
                    f"[{case['id']} frame {idx}] ocr={frame.get('ocr')!r} "
                    + "; ".join(problems)
                    + f" (got eq={dec.equation!r} computed={dec.computed} shown={dec.shown})")
        if case_ok:
            passed += 1
            print(f"  PASS {case['id']}")
        else:
            print(f"  FAIL {case['id']}")
    total = len(data["cases"])
    print(f"vectors: {passed}/{total} cases passed")
    return failures


def run_synthetic():
    from button_detector_synth import detect_buttons  # local, uses Pillow

    synth_dir = os.path.join(HERE, "synthetic")
    gt_path = os.path.join(synth_dir, "ground_truth.json")
    if not os.path.exists(gt_path):
        return ["synthetic/ground_truth.json missing — run generate_synthetic.py first"]
    with open(gt_path, encoding="utf-8") as f:
        cases = [(synth_dir, c) for c in json.load(f)["cases"]]
    # Real-device screenshot sample(s), if present (calibration fixtures).
    real_dir = os.path.join(HERE, "real")
    real_gt = os.path.join(real_dir, "ground_truth.json")
    if os.path.exists(real_gt):
        with open(real_gt, encoding="utf-8") as f:
            cases += [(real_dir, c) for c in json.load(f)["cases"]]
    failures = []
    passed = 0
    for base_dir, case in cases:
        img = os.path.join(base_dir, case["image"])
        detected = detect_buttons(img)  # {"CHECK": ButtonObs|None, "CROSS": ...}
        engine = DecisionEngine(EngineConfig(auto_tap=True))
        decisions = []
        for ts in (0, 300):
            obs = Observation(
                ocr_text=case["ocr_text"],
                ocr_confidence=float(case.get("ocr_confidence", 0.95)),
                check_button=detected.get("CHECK"),
                cross_button=detected.get("CROSS"),
                foreground_telegram=True,
                identity_conflict=False,
                timestamp_ms=ts,
            )
            decisions.append(engine.decide(obs))
        final = decisions[-1]
        exp_action = case["expected_action"]  # TAP_CHECK | TAP_CROSS | ABSTAIN
        ok = final.action == exp_action
        # also verify detector centroids are near ground-truth button centres
        for kind in ("CHECK", "CROSS"):
            det = detected.get(kind)
            gt = (case.get("buttons") or {}).get(kind)
            if gt and case.get("buttons_visible", True):
                if det is None:
                    ok = False
                elif abs(det.x - gt[0]) > 60 or abs(det.y - gt[1]) > 60:
                    ok = False
        if ok:
            passed += 1
            print(f"  PASS {case['id']} -> {final.action} ({final.reason}) eq={final.equation!r}")
        else:
            print(f"  FAIL {case['id']} -> got {final.action} ({final.reason}) "
                  f"expected {exp_action}; detected={detected}")
            failures.append(f"[synthetic {case['id']}] got {final.action}/{final.reason}, "
                            f"expected {exp_action}, detected={detected}")
        # lightweight template reader must read the real frame's equation
        if case.get("expected_ocr_compact"):
            import re as _re
            from template_reader_proto import read_equation as _read_eq
            _txt, _conf, _dbg = _read_eq(img)
            _compact = _re.sub(r"\s+", "", _txt)
            if _compact != case["expected_ocr_compact"] or _conf < 0.8:
                failures.append(
                    f"[real {case['id']}] template reader got {_txt!r} "
                    f"(conf={_conf}), expected compact={case['expected_ocr_compact']!r}")
        # sanity: extraction agrees with ground-truth correctness
        cands = extract_candidates(case["ocr_text"])
        if case.get("buttons_visible", True) and exp_action != "ABSTAIN" and cands:
            want_correct = exp_action == "TAP_CHECK"
            if cands[0].is_correct != want_correct:
                failures.append(f"[synthetic {case['id']}] extractor correctness mismatch")
    print(f"synthetic: {passed}/{len(cases)} cases passed")
    return failures


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else "all"
    failures = []
    if mode in ("vectors", "all"):
        print("== replay: vectors.json ==")
        failures += run_vectors()
    if mode in ("synthetic", "all"):
        print("== replay: synthetic screenshots (colour button detector) ==")
        failures += run_synthetic()
    if failures:
        print("\nFAILURES:")
        for f in failures:
            print(" -", f)
        print(f"\nRESULT: FAIL ({len(failures)} problem(s))")
        return 1
    print("\nRESULT: PASS (offline logic harness — real-device test still required)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
