package com.ludosovereign.room

import com.ludosovereign.engine.BoardTopology
import com.ludosovereign.engine.GameEvent
import com.ludosovereign.engine.GameState
import com.ludosovereign.engine.snl.SnlEvent
import com.ludosovereign.engine.snl.SnlLayouts
import com.ludosovereign.engine.snl.SnlState
import com.ludosovereign.session.AnimationTimings
import com.ludosovereign.session.MatchResult
import com.ludosovereign.session.MatchStats
import com.ludosovereign.session.TurnPhase
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Bump when a change would make two app versions misread each other; the relay keeps them apart. */
const val ROOM_PROTOCOL = 1

internal val RoomJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    classDiscriminator = "t"
}

// ---- App <-> relay --------------------------------------------------------------------------------

@Serializable
sealed interface ClientMessage {
    @Serializable @SerialName("join")
    data class Join(
        val room: String, val name: String, val id: String, val token: String, val session: String,
        val create: Boolean, val proto: Int = ROOM_PROTOCOL,
    ) : ClientMessage
    @Serializable @SerialName("send") data class Send(val to: String? = null, val data: JsonElement) : ClientMessage
    @Serializable @SerialName("leave") data object Leave : ClientMessage
}

/** Someone in the room. [session] changes whenever their app restarts, so stale voice links are dropped. */
@Serializable
data class Member(val id: String, val name: String, val session: String, val connected: Boolean = true)

@Serializable
sealed interface ServerMessage {
    @Serializable @SerialName("joined") data class Joined(val id: String, val hostId: String, val members: List<Member>) : ServerMessage
    @Serializable @SerialName("room") data class Room(val hostId: String, val members: List<Member>) : ServerMessage
    @Serializable @SerialName("msg") data class Msg(val from: String, val data: JsonElement) : ServerMessage
    @Serializable @SerialName("error") data class Error(val code: String) : ServerMessage
}

// ---- Phone <-> phone, forwarded by the relay ------------------------------------------------------

@Serializable
sealed interface PeerMessage {
    /** Host -> everyone: the lobby as it now stands. */
    @Serializable @SerialName("lobby") data class Lobby(val lobby: LobbyState) : PeerMessage
    /** Host -> everyone: what the board shows right now. */
    @Serializable @SerialName("frame") data class Frame(val frame: MatchFrame) : PeerMessage
    /** Player -> host. Retried with the same [id] until a [Reply] arrives, so the host can drop repeats. */
    @Serializable @SerialName("req") data class Request(val id: String, val action: RoomAction) : PeerMessage
    @Serializable @SerialName("rep") data class Reply(val id: String, val ok: Boolean) : PeerMessage
    @Serializable @SerialName("voice") data class Voice(val signal: VoiceSignal) : PeerMessage
    /** Anyone -> everyone: my microphone is live / not live. */
    @Serializable @SerialName("mic") data class Mic(val live: Boolean) : PeerMessage
}

/** Everything a player may ask the host to do. [rollCount] pins a request to one exact turn. */
@Serializable
sealed interface RoomAction {
    @Serializable @SerialName("color") data object RollColor : RoomAction
    @Serializable @SerialName("sit") data object Sit : RoomAction
    @Serializable @SerialName("stand") data object Stand : RoomAction
    @Serializable @SerialName("dice") data class RollDice(val matchId: Int, val rollCount: Int) : RoomAction
    @Serializable @SerialName("move") data class Move(val matchId: Int, val rollCount: Int, val tokenId: Int) : RoomAction
}

@Serializable
sealed interface VoiceSignal {
    /** Identifies one connection attempt; signals of an older attempt are ignored. */
    val cid: String
    @Serializable @SerialName("offer") data class Offer(override val cid: String, val sdp: String) : VoiceSignal
    @Serializable @SerialName("answer") data class Answer(override val cid: String, val sdp: String) : VoiceSignal
    @Serializable @SerialName("ice") data class Ice(override val cid: String, val candidate: IceCandidate) : VoiceSignal
}

@Serializable
data class IceCandidate(val mid: String, val line: Int, val sdp: String)

// ---- Replicated state -----------------------------------------------------------------------------

@Serializable enum class RoomGame { LUDO, SNAKES }
@Serializable enum class RoomPhase { LOBBY, PLAYING }

/** An active player's place in the lobby. [face] 1..6 is their colour roll (0 = not rolled yet). */
@Serializable
data class Seat(val memberId: String, val name: String, val face: Int = 0) {
    /** Palette index: 1 red, 2 green, 3 yellow, 4 blue, 5 purple, 6 orange; -1 before the roll. */
    val color: Int get() = face - 1
}

@Serializable
data class LobbyState(
    val game: RoomGame = RoomGame.LUDO,
    val topology: BoardTopology = BoardTopology.CLASSIC_4,
    val layoutId: String = SnlLayouts.CLASSIC_100.id,
    /** Fill empty seats with bots when the match starts. */
    val fillBots: Boolean = false,
    val phase: RoomPhase = RoomPhase.LOBBY,
    val seats: List<Seat> = emptyList(),
    /** Members who chose to watch, so a free seat is not forced on them. */
    val watchers: Set<String> = emptySet(),
    /** Counts matches in this room; a new number means a new board. */
    val matchId: Int = 0,
    /** Member id behind each player of the running match, null for bots. */
    val players: List<String?> = emptyList(),
) {
    val capacity: Int get() = if (game == RoomGame.LUDO) topology.seats else SNAKES_SEATS
    /** Faces that stand for a colour on this board: 1..4 on the classic board, 1..6 with six seats. */
    val faces: IntRange get() = 1..capacity
    fun seatOf(memberId: String): Seat? = seats.firstOrNull { it.memberId == memberId }
    fun playerOf(memberId: String): Int = players.indexOf(memberId)
    val allRolled: Boolean get() = seats.isNotEmpty() && seats.all { it.face > 0 }

    companion object { const val SNAKES_SEATS = 6 }
}

/** One snapshot of the running match, complete enough to draw the board or take the match over. */
@Serializable
data class MatchFrame(val matchId: Int, val ludo: LudoFrame? = null, val snakes: SnlFrame? = null)

@Serializable
data class LudoFrame(
    val game: GameState,
    val events: List<GameEvent>,
    val eventSeq: Long,
    val rollingPlayer: Int,
    val revealingPlayer: Int,
    val awaiting: Boolean,
    val legalMoves: List<Int>,
    val turnPhase: TurnPhase,
    val timings: AnimationTimings,
    val away: Set<Int>,
    /** Milliseconds left on the turn timer when the frame was made (clocks differ between phones). */
    val timerLeftMs: Long? = null,
    val stats: MatchStats,
    val result: MatchResult? = null,
)

@Serializable
data class SnlFrame(
    val game: SnlState,
    val events: List<SnlEvent>,
    val eventSeq: Long,
    val rollingPlayer: Int,
    val awaiting: Boolean,
    val away: Set<Int>,
    val result: MatchResult? = null,
)
