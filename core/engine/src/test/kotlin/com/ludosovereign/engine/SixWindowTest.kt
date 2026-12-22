package com.ludosovereign.engine

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SixWindowTest {
    private val players = 4

    /** Round-robin rolls for four players; returns each player's own roll sequence. */
    private fun simulate(rolls: Int, dice: DiceSource): List<List<Int>> {
        var s = SixWindowState()
        val out = List(players) { ArrayList<Int>() }
        repeat(rolls) { i ->
            val o = SixWindow.roll(s, i % players, players, dice.roll())
            s = o.state
            out[i % players] += o.value
        }
        return out
    }

    @Test fun sixthRollIsForcedOnlyAfterFiveMisses() {
        var s = SixWindowState()
        repeat(5) { i ->
            val o = SixWindow.roll(s, 0, players, 1 + i % 5)
            assertFalse(o.forced); assertEquals(1 + i % 5, o.value); assertEquals(i + 1, o.state.of(0))
            s = o.state
        }
        val sixth = SixWindow.roll(s, 0, players, 2)
        assertTrue(sixth.forced); assertEquals(6, sixth.value); assertEquals(0, sixth.state.of(0))
        assertEquals(3, SixWindow.roll(sixth.state, 0, players, 3).value, "the window restarts")
    }

    @Test fun countersAreIndependentAndNaturalSixesReset() {
        var s = SixWindowState()
        repeat(4) { s = SixWindow.roll(s, 0, players, 1).state }
        s = SixWindow.roll(s, 2, players, 6).state
        assertEquals(listOf(4, 0, 0, 0), s.rollsSinceLastSix)
        s = SixWindow.roll(s, 0, players, 6).state
        assertEquals(0, s.of(0))
        val again = SixWindow.roll(s, 0, players, 6)
        assertEquals(6, again.value, "back-to-back natural sixes are allowed")
    }

    @Test fun tenThousandRollsNeverWaitMoreThanSixRolls() {
        for (dice in listOf(FairDice(), SeededDice(42))) {
            for ((p, seq) in simulate(10_000, dice).withIndex()) {
                var gap = 0; var max = 0
                for (v in seq) { gap++; if (v == 6) { max = maxOf(max, gap); gap = 0 } }
                assertTrue(maxOf(max, gap) <= 6, "player $p waited $max rolls")
                assertEquals(6, max, "the guarantee is actually exercised")
            }
        }
    }

    @Test fun openingsAreSpreadOverRollsOneToSix() {
        // 2,500 matches x 4 players = 10,000 openings.
        val dice = SeededDice(7)
        val first = IntArray(7)
        var lockstep = 0
        val matches = 2_500
        repeat(matches) {
            var s = SixWindowState()
            val opened = IntArray(players)
            for (round in 1..6) for (p in 0 until players) {
                val o = SixWindow.roll(s, p, players, dice.roll()); s = o.state
                if (o.value == 6 && opened[p] == 0) opened[p] = round
            }
            opened.forEach { first[it]++ }
            if (opened.all { it == 6 }) lockstep++
        }
        println("First six by roll 1..6 (of ${matches * players}): ${first.drop(1)}; all four on roll 6: $lockstep of $matches")
        assertEquals(0, first[0], "everyone opens within six rolls")
        // Exact law: (5/6)^(k-1)/6 for k = 1..5, and (5/6)^5 = 40.2 % for the guaranteed sixth roll.
        for (k in 1..6) {
            val miss = Math.pow(5.0 / 6, k - 1.0)
            assertEquals(if (k < 6) miss / 6 else miss, first[k] / (matches * players.toDouble()), 0.015, "roll $k")
        }
        assertTrue(first.slice(1..5).sum() > matches * players / 2, "most openings come before the guarantee")
        assertTrue(lockstep < matches * 0.05, "all four opening together on roll 6 is rare")
    }

    @Test fun onesToFivesStayUniform() {
        val all = simulate(10_000, SeededDice(2024)).flatten()
        val counts = (1..5).map { f -> all.count { it == f } }
        val expected = counts.sum() / 5.0
        val chi2 = counts.sumOf { (it - expected) * (it - expected) / expected }
        println("Faces 1..5 in 10,000 rolls: $counts, sixes: ${all.count { it == 6 }}, chi-square(4 df) = ${"%.2f".format(chi2)}")
        assertTrue(chi2 < 13.28, "chi-square $chi2 rejects uniformity at 1 %")
        // The guarantee raises the long-run share of sixes to 1 / (6 * (1 - (5/6)^6)) = 25.1 %.
        assertTrue(abs(all.count { it == 6 } / 10_000.0 - 0.2506) < 0.02)
    }

    @Test fun forcedSixNeverCompletesATripleSix() {
        val dice = SeededDice(3)
        var s = SixWindowState()
        val last = ArrayDeque<Int>()
        repeat(20_000) {
            val o = SixWindow.roll(s, 0, 1, dice.roll()); s = o.state
            if (o.forced) assertTrue(last.none { it == 6 })
            last += o.value; if (last.size > 5) last.removeFirst()
        }
    }
}
