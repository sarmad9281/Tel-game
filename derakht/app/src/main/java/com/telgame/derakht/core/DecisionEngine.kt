package com.telgame.derakht.core

data class BranchSnapshot(
    val lowestBranch: Side,
    val branchStack: List<Side> = emptyList(),
    val playerSide: Side = Side.NONE,
    val buttonsFound: Boolean = true,
    val confidence: Float = 1.0f,
    val timestampMs: Long = 0L
)

sealed class Action {
    data class Tap(val side: Side, val reason: String) : Action()
    data class Wait(val reason: String) : Action()
}

data class DecisionConfig(
    val minConfidence: Float = 0.25f,
    val minTapIntervalMs: Long = 135L,
    val allowDefaultWhenNoBranch: Boolean = true
)

/**
 * Pure JVM decision engine for Telegram's LumberJack (@gamebot).
 *
 * Game rule:
 * Each tap chops one segment off the bottom of the trunk and moves the
 * lumberjack to the tapped side. Every branch shifts down by one slot.
 * If the lumberjack is on the same side as a branch, the game ends.
 *
 * Therefore:
 * - Lowest branch on LEFT  -> tap RIGHT
 * - Lowest branch on RIGHT -> tap LEFT
 * - No branch detected     -> wait (or tap safe side if explicitly enabled)
 */
class DecisionEngine(
    private val config: DecisionConfig = DecisionConfig()
) {
    private var lastTapTimeMs: Long = Long.MIN_VALUE
    private var lastTappedSide: Side = Side.RIGHT
    var totalTaps: Int = 0
        private set
    var totalWaits: Int = 0
        private set

    fun decide(snapshot: BranchSnapshot): Action {
        if (!snapshot.buttonsFound) {
            totalWaits++
            return Action.Wait("buttons_not_found")
        }
        if (snapshot.confidence < config.minConfidence) {
            totalWaits++
            return Action.Wait("low_confidence")
        }
        if (lastTapTimeMs != Long.MIN_VALUE &&
            snapshot.timestampMs - lastTapTimeMs < config.minTapIntervalMs
        ) {
            totalWaits++
            return Action.Wait("cooldown")
        }

        val targetSide = when (snapshot.lowestBranch) {
            Side.LEFT -> Side.RIGHT
            Side.RIGHT -> Side.LEFT
            Side.NONE -> {
                if (config.allowDefaultWhenNoBranch) {
                    if (snapshot.playerSide != Side.NONE) snapshot.playerSide else lastTappedSide
                } else {
                    totalWaits++
                    return Action.Wait("no_branch")
                }
            }
        }

        lastTapTimeMs = snapshot.timestampMs
        lastTappedSide = targetSide
        totalTaps++
        val reason = if (snapshot.lowestBranch == Side.NONE) {
            "clear_trunk_keep_${targetSide.name.lowercase()}"
        } else {
            "branch_${snapshot.lowestBranch.name.lowercase()}_tap_${targetSide.name.lowercase()}"
        }
        return Action.Tap(targetSide, reason)
    }

    fun reset() {
        lastTapTimeMs = Long.MIN_VALUE
        lastTappedSide = Side.RIGHT
        totalTaps = 0
        totalWaits = 0
    }
}
