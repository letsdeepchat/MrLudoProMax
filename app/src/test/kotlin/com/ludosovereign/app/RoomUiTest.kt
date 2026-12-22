package com.ludosovereign.app

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.ludosovereign.designsystem.BoardThemes
import com.ludosovereign.engine.SeatColors
import com.ludosovereign.room.IceCandidate
import com.ludosovereign.room.LinkState
import com.ludosovereign.room.PeerLink
import com.ludosovereign.room.PeerLinkFactory
import com.ludosovereign.room.RoomController
import com.ludosovereign.room.RoomGame
import com.ludosovereign.room.RoomIdentity
import com.ludosovereign.room.RoomStatus
import com.ludosovereign.room.WebSocketTransportFactory
import com.ludosovereign.session.TurnPhase
import com.ludosovereign.voice.VoiceCall
import com.ludosovereign.voice.VoiceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** WebRTC is native code that cannot load on a desktop JVM; this stands in for the audio only. */
private class SilentLink : PeerLink {
    override val state = MutableStateFlow(LinkState.CONNECTING)
    override suspend fun createOffer() = "offer"
    override suspend fun createAnswer(offer: String): String { state.value = LinkState.CONNECTED; return "answer" }
    override suspend fun setAnswer(answer: String) { state.value = LinkState.CONNECTED }
    override suspend fun addIce(candidate: IceCandidate) = Unit
    override fun close() = Unit
}

private class SilentCall : VoiceCall {
    override val state = MutableStateFlow(VoiceState())
    override fun start(muted: Boolean, speakerOn: Boolean) = state.update { it.copy(active = true, micPermitted = true, muted = muted, speakerOn = speakerOn) }
    override fun stop() { state.value = VoiceState() }
    override fun close() = stop()
    override fun setMuted(muted: Boolean) = state.update { it.copy(muted = muted) }
    override fun setSpeaker(on: Boolean) = state.update { it.copy(speakerOn = on) }
    override fun refreshPermission() = Unit
    override fun setForeground(value: Boolean) = Unit
    override fun create(peerId: String, onIce: (IceCandidate) -> Unit): PeerLink = SilentLink()
}

/**
 * The real app and the real relay (server/server.js), with friends' phones run by the same room code.
 * Needs Node and `npm ci` in server/, as in CI; skipped otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class RoomUiTest {
    private val call = SilentCall()
    private var url = ""
    private val friends = ArrayList<RoomController>()
    private val rule = createAndroidComposeRule<MainActivity>()

    private val relay = object : ExternalResource() {
        private var process: Process? = null
        override fun before() {
            val dir = File("../server")
            assumeTrue("run `npm ci` in server/ first", File(dir, "node_modules/ws").exists())
            process = ProcessBuilder("node", "server.js").directory(dir).redirectErrorStream(true)
                .apply { environment()["PORT"] = "0" }.start()
            url = "ws://127.0.0.1:" + process!!.inputStream.bufferedReader().readLine().substringAfterLast(' ')
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            app.container.roomServer = url
            app.container.voiceCall = { call }
        }
        override fun after() { friends.forEach { it.close() }; process?.destroy() }
    }
    @get:Rule val chain: RuleChain = RuleChain.outerRule(relay).around(rule)

    private val out = File("build/screens").apply { mkdirs() }

    private fun shot(name: String) {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(android.graphics.Canvas(bmp)) }
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun settle(ms: Long) = repeat((ms / 25).toInt()) {
        rule.mainClock.advanceTimeBy(25)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(25, java.util.concurrent.TimeUnit.MILLISECONDS)
        Thread.sleep(25)
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) { shot("failure"); throw AssertionError("timed out waiting for: $what") }
            settle(100)
        }
    }

    private fun sees(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun friend(name: String, create: Boolean = false, game: RoomGame = RoomGame.LUDO) =
        RoomController(WebSocketTransportFactory(), { _, _ -> SilentLink() }).also { f ->
            friends += f
            f.join(url, "friends", name, RoomIdentity.create(), create, game)
            until("$name connected") { f.state.value.status == RoomStatus.CONNECTED && f.state.value.lobby.seats.isNotEmpty() }
        }

    private fun enterRoom(button: String, name: String) {
        settle(300)
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("friends")
        // The username comes from the first row of the player list.
        rule.onAllNodes(hasSetTextAction())[1].performTextReplacement(name)
        settle(300)
        rule.onNodeWithText(button).performClick()
        until("in the room") { sees("$name · You") }
    }

    /** Takes this phone's turns on the board. */
    private fun tapTurn() {
        runCatching { rule.onNodeWithContentDescription("Dice", substring = true).performClick() }
        val pawns = rule.onAllNodes(hasContentDescription("Movable pawn", substring = true))
        if (pawns.fetchSemanticsNodes().isNotEmpty()) runCatching { pawns.onFirst().performClick() }
    }

    private fun friendsPlay() = friends.forEach { f ->
        f.ludoMatch()?.let { m -> m.ui.value.let { s -> if (s.awaitingHuman) { if (s.turnPhase == TurnPhase.WAITING_FOR_ROLL) m.roll() else m.move(s.legalMoves[0]) } } }
        f.snakesMatch()?.let { m -> if (m.ui.value.awaitingHuman) m.roll() }
    }

    @Test fun askForANameAndAServerWhenMissing() {
        settle(500)
        rule.onNodeWithText("Play Ludo").performClick(); settle(300)
        rule.onAllNodes(hasSetTextAction())[1].performTextReplacement("")
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("friends")
        settle(300)
        rule.onNodeWithText("Join").performClick()
        until("name request") { sees("Enter your name first.") }
        shot("20_room_needs_name")
        // Playing offline is still one tap away.
        rule.onNodeWithText("Play").assertIsDisplayed()
        assertFalse(call.state.value.active)
    }

    @Test fun hostsLudoForEightWithSpectators() {
        settle(500)
        rule.onNodeWithText("Play Ludo").performClick()
        enterRoom("Create / share", "Shubham")
        assertTrue(call.state.value.active)
        listOf("Bhavya", "Venkataraghavan S", "Meenakshisundaram", "Ravi", "Asha", "Kiran", "Zoya").forEach { friend(it) }
        until("eight people") { sees("Watching: Ravi, Asha, Kiran, Zoya") }
        friends.take(3).forEach { it.rollColor() }
        rule.onNodeWithText("Roll for color").performScrollTo().performClick()
        until("all colours rolled") { friends[0].state.value.lobby.seats.all { it.face > 0 } }
        settle(1_200)
        assertEquals(4, friends[0].state.value.lobby.seats.map { it.color }.toSet().size)
        shot("21_room_lobby_ludo")
        rule.onNodeWithText("Start match").performScrollTo().performClick()
        until("board") { rule.onAllNodes(hasContentDescription("Ludo board", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        settle(400)
        for (n in listOf("Shubham", "Bhavya", "Venkataraghavan S", "Meenakshisundaram")) assertTrue(n, sees(n))
        val talker = friends[1].state.value.selfId
        call.state.update { it.copy(speaking = setOf(talker)) }
        settle(400)
        shot("22_room_board_speaking")
        val start = friends[6].frame.value!!.ludo!!.game.rollCount
        until("eight rolls") { tapTurn(); friendsPlay(); friends[6].frame.value!!.ludo!!.game.rollCount >= start + 8 }
        shot("23_room_board_later")

        rule.onNodeWithContentDescription("On the call (8)").performClick()
        settle(600)
        assertTrue(sees("Venkataraghavan S"))
        rule.onNodeWithContentDescription("Menu").performClick() // ignored if the sheet covers it
        settle(200)
        friends[6].leave()
        until("seven people") { sees("On the call (7)") }
        rule.onNodeWithText("Leave room").performScrollTo().performClick()
        until("home") { sees("Play Ludo") || sees("Join") }
        assertFalse("the call ended with the room", call.state.value.active)
        until("a friend became host") { friends[0].state.value.isHost }
    }

    @Test fun joinsSnakesAndLaddersAsAGuest() {
        settle(500)
        val host = friend("Bhavya", create = true, game = RoomGame.SNAKES)
        friend("Venkataraghavan S")
        // Joining from the Ludo setup still lands in the room's own game.
        rule.onNodeWithText("Snakes & Ladders").performClick()
        enterRoom("Join", "Shubham")
        host.rollColor()
        rule.onNodeWithText("Roll for color").performScrollTo().performClick()
        until("rolled") { host.state.value.lobby.seats.count { it.face > 0 } == 2 }
        settle(1_200)
        shot("24_room_lobby_snakes")
        host.startMatch()
        until("board") { host.frame.value?.snakes != null && !sees("Roll for color") && !sees("Waiting for") }
        settle(500)
        shot("25_room_snakes_board")
        until("everyone rolled") {
            tapTurn(); friendsPlay()
            host.frame.value!!.snakes!!.game.let { g -> g.positions.count { it > 0 } == g.players.size }
        }
        shot("26_room_snakes_later")
        host.backToLobby()
        until("lobby again") { sees("Waiting for Bhavya") }
    }

    /** The online game and the board artwork must agree on which corner owns which colour. */
    @Test fun seatColoursMatchTheBoard() {
        for (seat in 0 until 6) assertEquals(BoardThemes.seatColorIndex(seat), SeatColors.colorOf(seat))
    }
}
