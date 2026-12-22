package com.ludosovereign.room

import com.ludosovereign.engine.BoardTopology
import com.ludosovereign.engine.BotTier
import com.ludosovereign.engine.GameState
import com.ludosovereign.engine.LudoEngine
import com.ludosovereign.engine.MatchConfig
import com.ludosovereign.engine.PlayerKind
import com.ludosovereign.engine.PlayerSpec
import com.ludosovereign.engine.RuleSet
import com.ludosovereign.engine.SeatColors
import com.ludosovereign.engine.snl.SnakesAndLaddersEngine
import com.ludosovereign.engine.snl.SnlLayouts
import com.ludosovereign.engine.snl.SnlState
import kotlin.random.Random

/** Pure lobby rules. Only the host applies them; everyone else receives the result. */
object Lobby {
    /** Turn timer in online matches, so one idle phone cannot hold up the room. */
    const val TURN_SECONDS = 30

    /** Seats newcomers in join order while there is room; frees the seats of people who left. */
    fun reconcile(lobby: LobbyState, members: List<Member>): LobbyState {
        if (lobby.phase != RoomPhase.LOBBY) return lobby
        val byId = members.associateBy { it.id }
        val watchers = lobby.watchers.filterTo(LinkedHashSet()) { it in byId }
        val seats = lobby.seats.filter { it.memberId in byId }.map { it.copy(name = byId.getValue(it.memberId).name) }.toMutableList()
        for (m in members) {
            if (seats.size >= lobby.capacity) break
            if (m.id !in watchers && seats.none { it.memberId == m.id }) seats += Seat(m.id, m.name)
        }
        return lobby.copy(seats = seats, watchers = watchers)
    }

    /** Changing the game or board changes the colours in play, so everyone rolls again. */
    fun configure(lobby: LobbyState, members: List<Member>, game: RoomGame = lobby.game,
                  topology: BoardTopology = lobby.topology, layoutId: String = lobby.layoutId): LobbyState {
        if (lobby.phase != RoomPhase.LOBBY) return lobby
        val next = lobby.copy(game = game, topology = topology, layoutId = layoutId)
        if (next.capacity == lobby.capacity && next.game == lobby.game) return next
        return reconcile(next.copy(seats = lobby.seats.take(next.capacity).map { it.copy(face = 0) }), members)
    }

    fun sit(lobby: LobbyState, member: Member): LobbyState? = when {
        lobby.phase != RoomPhase.LOBBY || lobby.seatOf(member.id) != null || lobby.seats.size >= lobby.capacity -> null
        else -> lobby.copy(seats = lobby.seats + Seat(member.id, member.name), watchers = lobby.watchers - member.id)
    }

    fun stand(lobby: LobbyState, memberId: String): LobbyState? = when {
        lobby.phase != RoomPhase.LOBBY || lobby.seatOf(memberId) == null -> null
        else -> lobby.copy(seats = lobby.seats.filter { it.memberId != memberId }, watchers = lobby.watchers + memberId)
    }

    /**
     * Rolls a die for [memberId]'s colour. A face that is taken (or has no colour on this board) is
     * rolled again, so every free colour is equally likely and no two players can share one.
     */
    fun rollColor(lobby: LobbyState, memberId: String, random: Random): LobbyState? {
        val seat = lobby.seatOf(memberId) ?: return null
        if (lobby.phase != RoomPhase.LOBBY || seat.face != 0) return null
        val taken = lobby.seats.mapTo(HashSet()) { it.face }
        var face: Int
        do face = random.nextInt(1, 7) while (face !in lobby.faces || face in taken)
        return lobby.copy(seats = lobby.seats.map { if (it.memberId == memberId) it.copy(face = face) else it })
    }

    fun canStart(lobby: LobbyState): Boolean =
        lobby.phase == RoomPhase.LOBBY && lobby.seats.isNotEmpty() && (lobby.seats.size >= 2 || lobby.fillBots)

    class Started(val lobby: LobbyState, val ludo: GameState?, val snakes: SnlState?)

    /** Rolls colours for anyone who has not, adds bots if asked, and fixes colours, corners and turn order. */
    fun start(lobby: LobbyState, random: Random): Started? {
        if (!canStart(lobby)) return null
        var l = lobby
        for (s in lobby.seats) if (s.face == 0) l = checkNotNull(rollColor(l, s.memberId, random))
        class Slot(val face: Int, val memberId: String?, val name: String)
        val slots = l.seats.mapTo(ArrayList()) { Slot(it.face, it.memberId, it.name) }
        if (l.fillBots) {
            val free = l.faces.filter { f -> slots.none { it.face == f } }.shuffled(random)
            free.forEachIndexed { i, f -> slots += Slot(f, null, "Bot ${i + 1}") }
        }
        fun spec(s: Slot) = PlayerSpec(s.name, if (s.memberId == null) PlayerKind.BOT else PlayerKind.HUMAN,
            if (s.memberId == null) BotTier.CASUAL else null, colorIndex = s.face - 1)
        val ludo: GameState?
        val snakes: SnlState?
        if (l.game == RoomGame.LUDO) {
            // The colour decides the corner; play goes clockwise round the board from the top left.
            slots.sortBy { SeatColors.seatOf(it.face - 1) }
            val rules = RuleSet.classic().copy(autoOpen = true, playForAllPlacements = true, turnTimerSeconds = TURN_SECONDS)
            ludo = LudoEngine.newGame(MatchConfig(l.topology, rules, slots.map(::spec),
                IntArray(slots.size) { SeatColors.seatOf(slots[it].face - 1) }, IntArray(slots.size) { it }))
            snakes = null
        } else {
            slots.sortBy { it.face }
            snakes = SnakesAndLaddersEngine.newGame(SnlLayouts.byId(l.layoutId), slots.map(::spec))
            ludo = null
        }
        l = l.copy(phase = RoomPhase.PLAYING, matchId = l.matchId + 1, players = slots.map { it.memberId })
        return Started(l, ludo, snakes)
    }

    fun backToLobby(lobby: LobbyState, members: List<Member>): LobbyState =
        reconcile(lobby.copy(phase = RoomPhase.LOBBY, players = emptyList(), seats = lobby.seats.map { it.copy(face = 0) }), members)
}
