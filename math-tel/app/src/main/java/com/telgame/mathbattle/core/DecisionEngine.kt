package com.telgame.mathbattle.core

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Safety-first decision engine. Mirrors the Python harness
 * (tools/harness/mathbattle_core.py) gate-for-gate with identical reason
 * codes. Pure Kotlin (no Android imports) so it is JVM-unit-testable.
 *
 * A tap is emitted ONLY when every gate passes:
 *  Telegram in foreground -> single unambiguous equation -> OCR confidence
 *  -> both buttons found with trustworthy identity -> stable layout for
 *  at least 2 consecutive frames -> not already answered -> cooldown over
 *  -> auto-tap explicitly armed by the user (factory default: dry-run).
 * Any doubt at any gate means ABSTAIN (no tap).
 */

enum class ButtonKind { CHECK, CROSS }

data class ButtonObs(
    val kind: ButtonKind,
    val x: Float,
    val y: Float,
    val confidence: Double = 1.0,
    /** "glyph" | "color" | "glyph+color" — how the identity was determined. */
    val source: String = "color"
)

data class Observation(
    val ocrText: String,
    /** Proxy confidence (ML Kit v2 exposes no per-element confidence):
     *  strict parse 0.95, confusable-corrected parse 0.85, else low. */
    val ocrConfidence: Double,
    val checkButton: ButtonObs? = null,
    val crossButton: ButtonObs? = null,
    /** Set by the AccessibilityService from window events. */
    val foregroundTelegram: Boolean = false,
    /** True when OCR glyph identity and colour identity disagree. */
    val identityConflict: Boolean = false,
    val timestampMs: Long = 0L
)

data class EngineConfig(
    val autoTap: Boolean = false,          // factory default: DRY-RUN
    val minOcrConfidence: Double = 0.80,
    val minButtonConfidence: Double = 0.60,
    val stableRequired: Int = 2,
    val stableMaxGapMs: Long = 1500L,
    val cooldownMs: Long = 1500L
)

enum class TapAction { TAP_CHECK, TAP_CROSS }

enum class DecisionReason {
    OK_CONFIRMED,
    FOREGROUND_NOT_TELEGRAM,
    AMBIGUOUS_EQUATION,
    NO_EQUATION,
    ALREADY_ANSWERED,
    LOW_OCR_CONFIDENCE,
    BUTTONS_NOT_FOUND,
    BUTTON_IDENTITY_CONFLICT,
    LOW_BUTTON_CONFIDENCE,
    BUTTONS_TOO_CLOSE,
    COOLDOWN,
    WAITING_STABLE_FRAMES,
    AUTO_TAP_DISABLED_DRY_RUN
}

data class Decision(
    /** Non-null only when a tap must really be dispatched. */
    val action: TapAction? = null,
    val reason: DecisionReason,
    /** In dry-run: what WOULD be tapped once armed. For logging only. */
    val wouldTap: TapAction? = null,
    val equation: String = "",
    val computed: String = "",
    val shown: String = "",
    val button: ButtonObs? = null,
    val stableCount: Int = 0
) {
    val isTap: Boolean get() = action != null
}

class DecisionEngine(private val cfg: EngineConfig = EngineConfig()) {

    private var pendingKey: String? = null
    private var pendingCount: Int = 0
    private var pendingLastMs: Long = -1_000_000_000_000L
    private var lockoutEqKey: String? = null
    private var lastTapMs: Long = -1_000_000_000_000L

    fun resetPending() {
        pendingKey = null
        pendingCount = 0
    }

    private fun grid(v: Float): Int = (v / 20f).roundToInt()

    private fun frameKey(cand: Candidate, chk: ButtonObs, crs: ButtonObs): String {
        return "${cand.key}|c${grid(chk.x)},${grid(chk.y)}|x${grid(crs.x)},${grid(crs.y)}"
    }

    fun decide(obs: Observation): Decision {
        val stableNeeded = maxOf(2, cfg.stableRequired) // never tap on 1 frame

        fun abstain(
            reason: DecisionReason,
            cand: Candidate? = null,
            would: TapAction? = null,
            btn: ButtonObs? = null,
            sc: Int = 0
        ): Decision = Decision(
            action = null,
            reason = reason,
            wouldTap = would,
            equation = cand?.display ?: "",
            computed = cand?.computed?.toDisplayString() ?: "",
            shown = cand?.shown?.toDisplayString() ?: "",
            button = btn,
            stableCount = sc
        )

        // Gate 0: foreground must be Telegram (from AccessibilityService)
        if (!obs.foregroundTelegram) {
            resetPending()
            return abstain(DecisionReason.FOREGROUND_NOT_TELEGRAM)
        }

        // More than one '=' on screen: chained / two questions -> ambiguous.
        if (TextNormalizer.normalize(obs.ocrText).count { it == '=' } > 1) {
            resetPending()
            return abstain(DecisionReason.AMBIGUOUS_EQUATION)
        }

        val candidates = EquationParser.extractCandidates(obs.ocrText)
        if (candidates.size > 1) {
            resetPending()
            return abstain(DecisionReason.AMBIGUOUS_EQUATION)
        }
        if (candidates.isEmpty()) {
            // Screen changed / no equation: clear pending + lockout so the
            // next question can be answered.
            resetPending()
            lockoutEqKey = null
            return abstain(DecisionReason.NO_EQUATION)
        }
        val cand = candidates[0]

        if (lockoutEqKey != null && lockoutEqKey != cand.key) lockoutEqKey = null
        if (lockoutEqKey == cand.key) {
            return abstain(DecisionReason.ALREADY_ANSWERED, cand)
        }

        if (obs.ocrConfidence < cfg.minOcrConfidence) {
            resetPending()
            return abstain(DecisionReason.LOW_OCR_CONFIDENCE, cand)
        }

        val chk = obs.checkButton
        val crs = obs.crossButton
        if (chk == null || crs == null) {
            resetPending()
            return abstain(DecisionReason.BUTTONS_NOT_FOUND, cand)
        }

        if (obs.identityConflict) {
            resetPending()
            return abstain(DecisionReason.BUTTON_IDENTITY_CONFLICT, cand)
        }

        if (chk.confidence < cfg.minButtonConfidence ||
            crs.confidence < cfg.minButtonConfidence
        ) {
            resetPending()
            return abstain(DecisionReason.LOW_BUTTON_CONFIDENCE, cand)
        }

        if (hypot((chk.x - crs.x).toDouble(), (chk.y - crs.y).toDouble()) < 40.0) {
            resetPending()
            return abstain(DecisionReason.BUTTONS_TOO_CLOSE, cand)
        }

        if (obs.timestampMs - lastTapMs < cfg.cooldownMs) {
            resetPending()
            return abstain(DecisionReason.COOLDOWN, cand)
        }

        // Stability: same equation + same button layout, consecutive frames.
        val fkey = frameKey(cand, chk, crs)
        if (pendingKey != fkey || obs.timestampMs - pendingLastMs > cfg.stableMaxGapMs) {
            pendingKey = fkey
            pendingCount = 1
            pendingLastMs = obs.timestampMs
        } else {
            pendingCount += 1
            pendingLastMs = obs.timestampMs
        }

        if (pendingCount < stableNeeded) {
            val would = if (cand.isCorrect) TapAction.TAP_CHECK else TapAction.TAP_CROSS
            return abstain(DecisionReason.WAITING_STABLE_FRAMES, cand, would, sc = pendingCount)
        }

        val tap = if (cand.isCorrect) TapAction.TAP_CHECK else TapAction.TAP_CROSS
        val button = if (cand.isCorrect) chk else crs

        if (!cfg.autoTap) {
            // Dry-run (factory default): report only, never tap, no lockout.
            return abstain(
                DecisionReason.AUTO_TAP_DISABLED_DRY_RUN, cand, tap,
                btn = button, sc = pendingCount
            )
        }

        lockoutEqKey = cand.key
        lastTapMs = obs.timestampMs
        resetPending()
        return Decision(
            action = tap,
            reason = DecisionReason.OK_CONFIRMED,
            equation = cand.display,
            computed = cand.computed.toDisplayString(),
            shown = cand.shown.toDisplayString(),
            button = button,
            stableCount = stableNeeded
        )
    }
}
