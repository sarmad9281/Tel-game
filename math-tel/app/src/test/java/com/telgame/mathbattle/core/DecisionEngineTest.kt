package com.telgame.mathbattle.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mirrors tools/harness/vectors.json. The Python harness executes the same
 * sequences; keep both in sync when safety gates change.
 */
class DecisionEngineTest {

    private val checkBtn = ButtonObs(ButtonKind.CHECK, 120f, 800f, 0.9, "color")
    private val crossBtn = ButtonObs(ButtonKind.CROSS, 420f, 800f, 0.9, "color")

    private fun obs(
        ocr: String,
        ts: Long,
        conf: Double = 0.95,
        check: ButtonObs? = checkBtn,
        cross: ButtonObs? = crossBtn,
        telegram: Boolean = true,
        conflict: Boolean = false
    ) = Observation(
        ocrText = ocr,
        ocrConfidence = conf,
        checkButton = check,
        crossButton = cross,
        foregroundTelegram = telegram,
        identityConflict = conflict,
        timestampMs = ts
    )

    private fun armedEngine() = DecisionEngine(EngineConfig(autoTap = true))

    @Test
    fun correctBasicTapsCheckOnlyOnSecondStableFrame() {
        val e = armedEngine()
        val d1 = e.decide(obs("12 + 7 = 19", 0))
        assertNull(d1.action)
        assertEquals(DecisionReason.WAITING_STABLE_FRAMES, d1.reason)
        assertEquals(TapAction.TAP_CHECK, d1.wouldTap)
        val d2 = e.decide(obs("12 + 7 = 19", 300))
        assertEquals(TapAction.TAP_CHECK, d2.action)
        assertEquals(DecisionReason.OK_CONFIRMED, d2.reason)
        assertEquals(checkBtn, d2.button)
    }

    @Test
    fun wrongBasicTapsCross() {
        val e = armedEngine()
        e.decide(obs("15 - 6 = 8", 0))
        val d = e.decide(obs("15 - 6 = 8", 300))
        assertEquals(TapAction.TAP_CROSS, d.action)
        assertEquals(crossBtn, d.button)
    }

    @Test
    fun dryRunIsFactoryDefaultAndNeverTaps() {
        val e = DecisionEngine() // default config: autoTap=false
        e.decide(obs("12 + 7 = 19", 0))
        val d = e.decide(obs("12 + 7 = 19", 300))
        assertNull(d.action)
        assertEquals(DecisionReason.AUTO_TAP_DISABLED_DRY_RUN, d.reason)
        assertEquals(TapAction.TAP_CHECK, d.wouldTap)
    }

    @Test
    fun lowOcrConfidenceAbstains() {
        val e = armedEngine()
        val d = e.decide(obs("12 + 7 = 19", 0, conf = 0.5))
        assertEquals(DecisionReason.LOW_OCR_CONFIDENCE, d.reason)
        assertNull(d.action)
    }

    @Test
    fun missingButtonAndIdentityConflictAbstain() {
        val e = armedEngine()
        assertEquals(
            DecisionReason.BUTTONS_NOT_FOUND,
            e.decide(obs("12 + 7 = 19", 0, cross = null)).reason
        )
        assertEquals(
            DecisionReason.BUTTON_IDENTITY_CONFLICT,
            e.decide(obs("12 + 7 = 19", 300, conflict = true)).reason
        )
    }

    @Test
    fun notTelegramForegroundAbstains() {
        val e = armedEngine()
        val d = e.decide(obs("12 + 7 = 19", 0, telegram = false))
        assertEquals(DecisionReason.FOREGROUND_NOT_TELEGRAM, d.reason)
        assertNull(d.action)
    }

    @Test
    fun alreadyAnsweredLockoutThenScreenChangeClears() {
        val e = armedEngine()
        e.decide(obs("12 + 7 = 19", 0))
        assertEquals(TapAction.TAP_CHECK, e.decide(obs("12 + 7 = 19", 300)).action)
        assertEquals(
            DecisionReason.ALREADY_ANSWERED,
            e.decide(obs("12 + 7 = 19", 2000)).reason
        )
        // next screen (no equation) clears the lockout
        assertEquals(DecisionReason.NO_EQUATION, e.decide(obs("Score 100", 2600)).reason)
        e.decide(obs("3 + 4 = 7", 4200))
        assertEquals(TapAction.TAP_CHECK, e.decide(obs("3 + 4 = 7", 4500)).action)
    }

    @Test
    fun unstableEquationResetsStability() {
        val e = armedEngine()
        e.decide(obs("12 + 7 = 19", 0))
        val d = e.decide(obs("12 + 7 = 18", 300))
        assertNull(d.action)
        assertEquals(DecisionReason.WAITING_STABLE_FRAMES, d.reason)
        assertEquals(TapAction.TAP_CROSS, e.decide(obs("12 + 7 = 18", 600)).action)
    }

    @Test
    fun ambiguousMultipleEqualsAbstains() {
        val e = armedEngine()
        assertEquals(
            DecisionReason.AMBIGUOUS_EQUATION,
            e.decide(obs("2 + 2 = 4   9 - 3 = 6", 0)).reason
        )
        assertEquals(
            DecisionReason.AMBIGUOUS_EQUATION,
            e.decide(obs("2 + 2 = 4 = 4", 300)).reason
        )
    }

    @Test
    fun cooldownAfterTapBlocksImmediateNextQuestion() {
        val e = armedEngine()
        e.decide(obs("12 + 7 = 19", 0))
        e.decide(obs("12 + 7 = 19", 300))
        assertEquals(DecisionReason.COOLDOWN, e.decide(obs("3 + 4 = 7", 600)).reason)
        assertFalse(e.decide(obs("3 + 4 = 7", 2000)).isTap)
        assertEquals(TapAction.TAP_CHECK, e.decide(obs("3 + 4 = 7", 2300)).action)
    }
}
