package com.telgame.derakht.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionEngineTest {

    @Test
    fun branchOnLeftTapsRight() {
        val engine = DecisionEngine()
        val action = engine.decide(
            BranchSnapshot(
                lowestBranch = Side.LEFT,
                playerSide = Side.RIGHT,
                confidence = 0.9f,
                timestampMs = 1000L
            )
        )
        assertTrue(action is Action.Tap)
        assertEquals(Side.RIGHT, (action as Action.Tap).side)
    }

    @Test
    fun branchOnRightTapsLeft() {
        val engine = DecisionEngine()
        val action = engine.decide(
            BranchSnapshot(
                lowestBranch = Side.RIGHT,
                playerSide = Side.LEFT,
                confidence = 0.9f,
                timestampMs = 1000L
            )
        )
        assertTrue(action is Action.Tap)
        assertEquals(Side.LEFT, (action as Action.Tap).side)
    }

    @Test
    fun waitsWhenButtonsMissing() {
        val engine = DecisionEngine()
        val action = engine.decide(
            BranchSnapshot(
                lowestBranch = Side.LEFT,
                buttonsFound = false,
                confidence = 0.9f,
                timestampMs = 1000L
            )
        )
        assertEquals(Action.Wait("buttons_not_found"), action)
    }

    @Test
    fun waitsDuringCooldown() {
        val engine = DecisionEngine(DecisionConfig(minTapIntervalMs = 200L))
        val first = engine.decide(
            BranchSnapshot(lowestBranch = Side.LEFT, confidence = 0.9f, timestampMs = 1000L)
        )
        val second = engine.decide(
            BranchSnapshot(lowestBranch = Side.RIGHT, confidence = 0.9f, timestampMs = 1100L)
        )
        val third = engine.decide(
            BranchSnapshot(lowestBranch = Side.RIGHT, confidence = 0.9f, timestampMs = 1250L)
        )
        assertTrue(first is Action.Tap)
        assertEquals(Action.Wait("cooldown"), second)
        assertTrue(third is Action.Tap)
        assertEquals(Side.LEFT, (third as Action.Tap).side)
    }

    @Test
    fun waitsOnLowConfidence() {
        val engine = DecisionEngine(DecisionConfig(minConfidence = 0.6f))
        val action = engine.decide(
            BranchSnapshot(lowestBranch = Side.LEFT, confidence = 0.3f, timestampMs = 1000L)
        )
        assertEquals(Action.Wait("low_confidence"), action)
    }

    @Test
    fun noBranchRespectsConfig() {
        val engineWait = DecisionEngine(DecisionConfig(allowDefaultWhenNoBranch = false))
        assertEquals(
            Action.Wait("no_branch"),
            engineWait.decide(BranchSnapshot(lowestBranch = Side.NONE, playerSide = Side.RIGHT, timestampMs = 1000L))
        )

        val engineAllow = DecisionEngine(DecisionConfig(allowDefaultWhenNoBranch = true))
        val action = engineAllow.decide(
            BranchSnapshot(lowestBranch = Side.NONE, playerSide = Side.RIGHT, timestampMs = 1000L)
        )
        assertEquals(Side.RIGHT, (action as Action.Tap).side)
    }
}
