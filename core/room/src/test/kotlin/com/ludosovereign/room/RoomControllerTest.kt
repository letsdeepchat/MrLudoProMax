package com.ludosovereign.room

import com.ludosovereign.engine.BoardTopology
import com.ludosovereign.engine.DiceSource
import com.ludosovereign.engine.PlayerKind
import com.ludosovereign.engine.SeatColors
import com.ludosovereign.engine.SeededDice
import com.ludosovereign.session.TurnPhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RoomControllerTest {

    private class Room(val t: TestScope, maxMembers: Int = 10) {
        val relay = FakeRelay(t.backgroundScope, maxMembers)
        val voice = FakeVoiceNet()
        val errors = ArrayList<Throwable>()
        private val phones = ArrayList<RoomController>()

        fun phone(seed: Int, dice: DiceSource = SeededDice(seed.toLong())): RoomController {
            val d = StandardTestDispatcher(t.testScheduler)
            return RoomController(relay, voice.factory, d, d, Random(seed), dice, { t.testScheduler.currentTime }, onUnexpected = { errors += it }).also { phones += it }
        }

        fun join(p: RoomController, name: String, create: Boolean = false, code: String = "Friends ") {
            p.join("ws://relay", code, name, RoomIdentity("id-$name", "token-$name"), create); settle()
        }

        fun party(vararg names: String): List<RoomController> = names.mapIndexed { i, n -> phone(i + 1).also { join(it, n) } }
        fun settle(ms: Long = 1_000) { t.advanceTimeBy(ms); t.runCurrent() }
        fun close() { phones.forEach { it.close() }; settle(); assertEquals(emptyList(), errors); assertTrue(voice.live.isEmpty(), "every voice link is closed") }

        /** Plays whoever's turn it is by tapping on their own phone. Returns the number of taps. */
        fun play(ms: Long, who: List<RoomController>): Int {
            var taps = 0
            val end = t.testScheduler.currentTime + ms
            while (t.testScheduler.currentTime < end) {
                for (p in who) {
                    p.ludoMatch()?.let { m ->
                        val s = m.ui.value
                        if (s.awaitingHuman) { taps++; if (s.turnPhase == TurnPhase.WAITING_FOR_ROLL) m.roll() else m.move(s.legalMoves[0]) }
                    }
                    p.snakesMatch()?.let { m -> if (m.ui.value.awaitingHuman) { taps++; m.roll() } }
                }
                settle(200)
            }
            return taps
        }
    }

    private fun room(maxMembers: Int = 10, block: suspend Room.() -> Unit) = runTest { Room(this, maxMembers).let { it.block(); it.close() } }

    @Test fun eightFriendsShareOneCallFourPlayAndFourWatch() = room {
        val names = listOf("Shubham", "Deepak", "Asha", "Ravi", "Meera", "Kabir", "Zoya", "Om")
        val all = party(*names.toTypedArray())
        for (p in all) {
            val s = p.state.value
            assertEquals(RoomStatus.CONNECTED, s.status)
            assertEquals("friends", s.code)
            assertEquals(names, s.members.map { it.name })
            assertEquals(names.take(4), s.lobby.seats.map { it.name })
            assertEquals(names.drop(4), s.spectators.map { it.name })
            assertEquals(7, p.links.value.count { it.value == LinkState.CONNECTED }, "everyone hears everyone")
        }
        assertEquals(8 * 7, voice.live.size)

        // Colours: rolled one by one on each player's own phone, unique, and the same on every phone.
        all.take(4).forEach { it.rollColor(); settle() }
        all[5].rollColor(); settle() // a spectator has nothing to roll for
        val seats = all[7].state.value.lobby.seats
        assertEquals(setOf(1, 2, 3, 4), seats.map { it.face }.toSet())
        all.forEach { assertEquals(seats, it.state.value.lobby.seats) }

        all[2].startMatch(); settle()
        assertNull(all[2].ludoMatch(), "only the host starts")
        all[0].startMatch(); settle()
        for (p in all) {
            val g = assertNotNull(p.ludoMatch()).ui.value.game
            // Name and colour stay together and sit in the corner of that colour, in clockwise turn order.
            assertEquals(seats.associate { it.name to it.color }, g.config.players.associate { it.name to it.colorIndex })
            assertEquals(g.config.players.map { it.colorIndex }, g.config.seats.map(SeatColors::colorOf))
            assertEquals(g.config.seats.sorted(), g.config.seats.toList())
        }
        all.drop(4).forEach { assertEquals(-1, it.ludoMatch()!!.me) }

        assertTrue(play(60_000, all) > 20)
        val host = all[0].frame.value!!.ludo!!
        for (p in all) assertEquals(host, p.frame.value!!.ludo, "every phone shows the same board")
        all.drop(4).forEach { assertFalse(it.ludoMatch()!!.ui.value.awaitingHuman) }
        assertTrue(host.game.rollCount > 10)
    }

    @Test fun aWholeMatchFinishesAndTheRoomPlaysAgain() = room {
        val (a, b) = party("A", "B")
        a.startMatch(); settle()
        while (a.frame.value?.ludo?.result == null) play(20_000, listOf(a, b))
        assertEquals(a.frame.value!!.ludo!!.result, b.frame.value!!.ludo!!.result)
        a.backToLobby(); settle()
        assertEquals(RoomPhase.LOBBY, b.state.value.lobby.phase)
        assertNull(b.frame.value)
        assertTrue(b.state.value.lobby.seats.all { it.face == 0 }, "colours are rolled again")
        a.startMatch(); settle()
        assertEquals(2, b.frame.value!!.matchId)
    }

    @Test fun snakesAndLaddersUsesTheSameRoomFlow() = room {
        val all = party("A", "B", "C", "D", "E", "F", "G")
        all[0].configure(game = RoomGame.SNAKES, layoutId = "speed_64"); settle()
        assertEquals(6, all[6].state.value.lobby.seats.size, "six seats, the seventh friend watches")
        all.take(6).forEach { it.rollColor(); settle() }
        assertEquals((0..5).toSet(), all[6].state.value.lobby.seats.map { it.color }.toSet())
        all[0].startMatch(); settle()
        assertTrue(all.all { it.snakesMatch() != null && it.ludoMatch() == null })
        var guard = 0
        while (all[0].frame.value?.snakes?.result == null && guard++ < 200) play(5_000, all)
        assertEquals(6, assertNotNull(all[6].frame.value!!.snakes!!.result).finishOrder.size)
    }

    @Test fun sixSeatBoardAndBots() = room {
        val (a, b) = party("A", "B")
        a.rollColor(); settle()
        a.configure(topology = BoardTopology.HEX_6); a.setFillBots(true); settle()
        assertTrue(b.state.value.lobby.seats.all { it.face == 0 }, "a new board means new colours")
        a.startMatch(); settle()
        val players = b.ludoMatch()!!.ui.value.game.config.players
        assertEquals(6, players.size)
        assertEquals(setOf("Bot 1", "Bot 2", "Bot 3", "Bot 4"), players.filter { it.kind == PlayerKind.BOT }.map { it.name }.toSet())
        assertEquals(6, players.map { it.colorIndex }.toSet().size)
    }

    @Test fun hostDropsAndAnotherPhoneCarriesOnTheSameMatch() = room {
        val all = party("A", "B", "C")
        val (a, b, c) = all
        a.startMatch(); settle()
        play(30_000, all)
        val before = c.frame.value!!.ludo!!
        relay.socketOf("id-A").cut(); relay.down = false
        a.leave(); settle(12_000) // A never comes back
        assertEquals("id-B", c.state.value.hostId)
        assertTrue(b.state.value.isHost)
        play(30_000, listOf(b, c))
        val after = c.frame.value!!.ludo!!
        assertTrue(after.game.rollCount > before.game.rollCount + 3, "the match went on, a bot playing for A")
        assertTrue(after.eventSeq > before.eventSeq)
        assertEquals(setOf(b.state.value.lobby.players.indexOf("id-A")), after.away)
        assertEquals(b.frame.value, c.frame.value)
    }

    @Test fun guestReconnectsAndGetsTheirSeatBack() = room {
        val (a, b) = party("A", "B")
        a.startMatch(); settle()
        relay.down = true
        relay.socketOf("id-B").cut(); settle(50)
        assertEquals(RoomStatus.RECONNECTING, b.state.value.status)
        relay.down = false; settle(10_000)
        assertEquals(RoomStatus.CONNECTED, b.state.value.status)
        play(20_000, listOf(a, b))
        assertEquals(emptySet(), a.frame.value!!.ludo!!.away)
        assertEquals(a.frame.value, b.frame.value)
        assertTrue(b.ludoMatch()!!.me >= 0)
    }

    @Test fun aRestartedRelayLosesNothing() = room {
        val all = party("A", "B", "C")
        all[0].startMatch(); settle()
        play(20_000, all)
        val rolls = all[1].frame.value!!.ludo!!.game.rollCount
        relay.restart(); settle(20_000)
        assertTrue(all.all { it.state.value.status == RoomStatus.CONNECTED })
        assertEquals(1, all.count { it.state.value.isHost })
        play(20_000, all)
        assertTrue(all[1].frame.value!!.ludo!!.game.rollCount > rolls)
        assertEquals(1, all.map { it.frame.value }.toSet().size)
    }

    @Test fun lostTapsAreRetriedAndAppliedOnce() = room {
        val (a, b) = party("A", "B")
        relay.loseSends = 1
        b.rollColor(); settle(500)
        assertEquals(0, a.state.value.lobby.seatOf("id-B")!!.face)
        settle(5_000)
        assertTrue(a.state.value.lobby.seatOf("id-B")!!.face > 0)
        a.startMatch(); settle()
        // Rapid taps on one turn roll the dice once.
        while (b.ludoMatch()!!.ui.value.let { !it.awaitingHuman }) play(200, listOf(a))
        val rolls = b.frame.value!!.ludo!!.game.rollCount
        val m = b.ludoMatch()!!
        repeat(8) { m.roll() }; settle(1_200)
        assertEquals(rolls + 1, b.frame.value!!.ludo!!.game.rollCount)
    }

    @Test fun idlePlayersAreCoveredByTheTurnTimer() = room {
        val (a, b) = party("A", "B")
        a.startMatch(); settle(200_000) // nobody taps anything
        assertTrue(b.frame.value!!.ludo!!.game.rollCount >= 3)
    }

    @Test fun typedErrors() = room(maxMembers = 2) {
        val (a, _) = party("A", "B")
        val c = phone(9)
        join(c, "C"); assertEquals(RoomError.ROOM_FULL, c.state.value.error); assertEquals(RoomStatus.IDLE, c.state.value.status)
        join(c, "C", create = true); assertEquals(RoomError.ROOM_EXISTS, c.state.value.error)
        join(c, "C", code = "a!"); assertEquals(RoomError.BAD_CODE, c.state.value.error)
        join(c, " "); assertEquals(RoomError.BAD_NAME, c.state.value.error)
        c.join("", "friends", "C", RoomIdentity.create(), false); settle(); assertEquals(RoomError.NOT_CONFIGURED, c.state.value.error)
        relay.down = true
        join(c, "C", code = "other"); assertEquals(RoomStatus.CONNECTING, c.state.value.status)
        settle(100_000); assertEquals(RoomError.NETWORK, c.state.value.error); assertEquals(RoomStatus.IDLE, c.state.value.status)
        relay.socketOf("id-A").cut(); settle(150_000)
        assertEquals(RoomError.CONNECTION_LOST, a.state.value.error); assertNull(a.frame.value)
    }

    @Test fun voiceRecoversWhenALinkFails() = room {
        val (a, b) = party("A", "B")
        voice.live.forEach { it.state.value = LinkState.INTERRUPTED }
        settle(2_000); voice.live.forEach { it.state.value = LinkState.CONNECTED }; settle()
        val opened = voice.opened
        settle(10_000); assertEquals(opened, voice.opened, "a short interruption heals by itself")
        voice.blocked = true
        voice.live.toList().forEach { it.state.value = LinkState.FAILED }; settle(60_000)
        assertTrue(voice.opened in opened + 4..opened + 20, "retries are paced: ${voice.opened - opened} links")
        assertFalse(LinkState.CONNECTED in a.links.value.values)
        voice.blocked = false; settle(30_000)
        assertEquals(LinkState.CONNECTED, a.links.value["id-B"]); assertEquals(LinkState.CONNECTED, b.links.value["id-A"])
        assertEquals(2, voice.live.size, "old links are released")
        b.leave(); settle()
        assertTrue(voice.live.isEmpty()); assertTrue(a.links.value.isEmpty())
    }

    @Test fun micStateReachesLateJoiners() = room {
        val (a, b) = party("A", "B")
        a.setMicLive(true); settle()
        assertEquals(setOf("id-A"), b.state.value.liveMics)
        val c = phone(5); join(c, "C")
        assertEquals(setOf("id-A"), c.state.value.liveMics)
        a.setMicLive(false); settle()
        assertEquals(emptySet(), c.state.value.liveMics)
    }

    @Test fun watchingAndSittingBackDown() = room {
        val all = party("A", "B", "C", "D", "E")
        all[1].stand(); settle()
        assertEquals(listOf("A", "C", "D", "E"), all[4].state.value.lobby.seats.map { it.name }, "the first friend waiting gets the free seat")
        all[1].sit(); settle()
        assertNull(all[1].state.value.lobby.seatOf("id-B"), "full table")
        all[4].stand(); settle(); all[1].sit(); settle()
        assertNotNull(all[0].state.value.lobby.seatOf("id-B"))
    }

    @Test fun colourRollsAreFairAcrossFreeColours() {
        val counts = IntArray(5)
        val r = Random(1)
        repeat(8_000) {
            val l = LobbyState(seats = listOf(Seat("x", "X", face = 2), Seat("y", "Y")))
            counts[Lobby.rollColor(l, "y", r)!!.seatOf("y")!!.face]++
        }
        assertEquals(0, counts[2], "taken colours never repeat")
        for (f in listOf(1, 3, 4)) assertEquals(8_000 / 3.0, counts[f].toDouble(), 200.0)
    }

    @Test fun backoffGrowsWithJitterAndIsCapped() {
        val b = Backoff(500, 15_000, Random(4))
        repeat(200) { assertTrue(b.delayMs(0) in 250..500); assertTrue(b.delayMs(3) in 2_000..4_000); assertTrue(b.delayMs(60) in 7_500..15_000) }
        assertTrue((1..20).map { b.delayMs(4) }.toSet().size > 5)
    }
}
