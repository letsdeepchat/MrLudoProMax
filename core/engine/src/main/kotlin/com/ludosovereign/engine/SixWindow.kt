package com.ludosovereign.engine

import kotlinx.serialization.Serializable

/** `rollsSinceLastSix` for every player, each counted independently and starting at 0. */
@Serializable
data class SixWindowState(val rollsSinceLastSix: List<Int> = emptyList()) {
    fun of(player: Int): Int = rollsSinceLastSix.getOrElse(player) { 0 }
}

/**
 * Per-player sliding-window ("pity timer") dice rule, applied on top of a uniform [DiceSource]:
 * - after [MAX_MISSES] consecutive rolls without a six the next roll is forced to six;
 * - any other roll keeps the source's value, so a six can come on any roll, and several can come
 *   inside one window.
 *
 * Invariant: no player ever waits more than [WINDOW] rolls for a six. A forced six always follows
 * five non-sixes, so it can never be the third six of a turn and never triggers the forfeit rule.
 *
 * Pure function of its inputs: the caller supplies the raw roll.
 */
object SixWindow {
    const val WINDOW = 6
    const val MAX_MISSES = WINDOW - 1

    data class Outcome(val value: Int, val state: SixWindowState, val forced: Boolean)

    fun roll(state: SixWindowState, player: Int, playerCount: Int, raw: Int): Outcome {
        require(raw in 1..6) { "dice value $raw" }
        require(player in 0 until playerCount) { "player $player of $playerCount" }
        val misses = state.of(player)
        val forced = misses >= MAX_MISSES
        val value = if (forced) 6 else raw
        val counters = List(playerCount) { i ->
            when {
                i != player -> state.of(i)
                value == 6 -> 0
                else -> misses + 1
            }
        }
        return Outcome(value, SixWindowState(counters), forced)
    }
}
