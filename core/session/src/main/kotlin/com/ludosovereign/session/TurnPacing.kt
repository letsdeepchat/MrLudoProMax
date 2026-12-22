package com.ludosovereign.session

import kotlin.math.roundToLong

/**
 * Every pause between "something happened" and "the next thing may happen", in one place.
 * [TURN_PACE_MULTIPLIER] scales them all together. Movement animations (dice tumble, hops, capture
 * retreat, home burst) are not pauses: they keep their own lengths in [AnimationTimings], and the
 * session still waits for each animation to finish, so a faster cadence can never overlap them.
 */
object TurnPacing {
    /** 0.70 = every turn pause is 30 % shorter than its base length. */
    const val TURN_PACE_MULTIPLIER = 0.70f

    /** Unscaled base lengths in milliseconds. */
    const val BASE_DICE_REVEAL_MS = 1200L
    const val BASE_SETTLE_MS = 140L
    const val BASE_AUTO_MOVE_PAUSE_MS = 180L
    const val BASE_TURN_GAP_MS = 120L
    const val BASE_BOT_THINK_MS = 320L
    const val BASE_FORFEIT_PAUSE_MS = 420L
    const val BASE_SNL_TURN_PAUSE_MS = 350L

    fun paced(baseMs: Long): Long = (baseMs * TURN_PACE_MULTIPLIER.toDouble()).roundToLong()

    /** Hold on the settled dice face after every roll, at every animation speed (840 ms). */
    val DICE_REVEAL_MS = paced(BASE_DICE_REVEAL_MS)
    /** Highlight pulse on the settled face; only matters when it outlasts [DICE_REVEAL_MS] (98 ms). */
    val SETTLE_MS = paced(BASE_SETTLE_MS)
    /** Extra beat before the only legal move plays itself (126 ms). */
    val AUTO_MOVE_PAUSE_MS = paced(BASE_AUTO_MOVE_PAUSE_MS)
    /** Gap before the turn indicator moves on (84 ms). */
    val TURN_GAP_MS = paced(BASE_TURN_GAP_MS)
    /** A bot's beat before it picks up the dice (224 ms). */
    val BOT_THINK_MS = paced(BASE_BOT_THINK_MS)
    /** Extra pause after three sixes forfeit a turn (294 ms). */
    val FORFEIT_PAUSE_MS = paced(BASE_FORFEIT_PAUSE_MS)
    /** Snakes & Ladders pause after a move has finished (245 ms). */
    val SNL_TURN_PAUSE_MS = paced(BASE_SNL_TURN_PAUSE_MS)
}
