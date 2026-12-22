package com.ludosovereign.room

import com.ludosovereign.session.TurnPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Eight phones, real sockets, and the real server/server.js. Skipped when Node or `ws` is missing. */
class RelayIntegrationTest {
    private val dir = File(System.getProperty("relay.dir"))

    private fun withRelay(block: suspend (url: String) -> Unit) {
        assumeTrue(File(dir, "node_modules/ws").exists(), "run `npm ci` in server/ first")
        val p = ProcessBuilder("node", "server.js").directory(dir).redirectErrorStream(true)
            .apply { environment()["PORT"] = "0"; environment()["HOST_GRACE_MS"] = "500" }.start()
        try {
            val port = p.inputStream.bufferedReader().readLine().substringAfterLast(' ').toInt()
            runBlocking { withTimeout(60_000) { block("ws://127.0.0.1:$port") } }
        } finally { p.destroy() }
    }

    @Test fun eightPhonesPlayTalkAndSurviveTheHostLeaving() = withRelay { url ->
        val voice = FakeVoiceNet()
        val names = List(8) { "Friend$it" }
        val phones = names.map { RoomController(WebSocketTransportFactory(), voice.factory, onUnexpected = { e -> e.printStackTrace() }) }
        phones.forEach { it.hostSpeed = 2f }
        phones.forEachIndexed { i, p ->
            p.join(url, "friends", names[i], RoomIdentity.create(), create = i == 0)
            p.state.first { it.status == RoomStatus.CONNECTED }
        }
        phones.forEach { p -> p.links.first { l -> l.size == 7 && l.values.all { it == LinkState.CONNECTED } } }
        phones.take(4).forEach { p -> p.rollColor(); p.state.first { s -> s.lobby.seatOf(s.selfId)!!.face > 0 } }
        phones[0].startMatch()
        phones.forEach { p -> p.frame.first { it?.ludo != null } }

        coroutineScope {
            val taps = phones.take(4).map { p ->
                launch(Dispatchers.Default) {
                    while (true) {
                        p.ludoMatch()?.let { m -> m.ui.value.let { s ->
                            if (s.awaitingHuman) if (s.turnPhase == TurnPhase.WAITING_FOR_ROLL) m.roll() else m.move(s.legalMoves[0])
                        } }
                        delay(50)
                    }
                }
            }
            val seen = phones[7].frame.first { (it?.ludo?.game?.rollCount ?: 0) >= 4 }!!.ludo!!.game.rollCount
            val old = phones[0].state.value.selfId
            phones[0].leave()
            phones[7].state.first { it.hostId.isNotEmpty() && it.hostId != old }
            val later = assertNotNull(phones[7].frame.first { (it?.ludo?.game?.rollCount ?: 0) >= seen + 4 }!!.ludo)
            assertEquals(1, later.away.size)
            taps.forEach { it.cancel() }
        }
        phones.forEach { it.close() }
        withTimeout(5_000) { while (voice.live.isNotEmpty()) delay(20) }
        assertTrue(voice.opened >= 56)
    }
}
