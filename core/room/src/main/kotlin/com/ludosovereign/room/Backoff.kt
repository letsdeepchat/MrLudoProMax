package com.ludosovereign.room

import kotlin.random.Random

/** Exponential backoff with equal jitter: half the delay is fixed, half is random. */
class Backoff(
    private val baseMs: Long = 500,
    private val maxMs: Long = 15_000,
    private val random: Random = Random.Default,
) {
    fun delayMs(attempt: Int): Long {
        val cap = (baseMs shl attempt.coerceIn(0, 20)).coerceAtMost(maxMs)
        return cap / 2 + random.nextLong(cap / 2 + 1)
    }
}

/** Swallows repeats of the same action that arrive within [windowMs]. */
class Debouncer(private val windowMs: Long = 400, private val clock: () -> Long) {
    private val last = HashMap<String, Long>()
    @Synchronized fun allow(key: String): Boolean {
        val now = clock()
        val previous = last[key]
        if (previous != null && now - previous < windowMs) return false
        last[key] = now
        return true
    }
}
