package com.ludosovereign.room

import com.ludosovereign.session.LudoMatch
import com.ludosovereign.session.LudoUiState
import com.ludosovereign.session.SnlMatch
import com.ludosovereign.session.SnlUiState
import com.ludosovereign.session.TurnPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * The online match as one phone sees it: frames in, this player's taps out. The host's own board uses
 * it too, so everyone runs the same code. Controls are live only on this player's own turn; a
 * spectator ([me] < 0) never gets any.
 */
class MirroredLudo internal constructor(
    first: LudoFrame, val me: Int, private val matchId: Int,
    private val frames: StateFlow<MatchFrame?>, private val clock: () -> Long,
    private val request: (RoomAction) -> Unit,
) : LudoMatch {
    private val _ui = MutableStateFlow(view(first))
    override val ui: StateFlow<LudoUiState> = _ui.asStateFlow()

    override fun start(scope: CoroutineScope): Job = scope.launch {
        frames.filterNotNull().collect { f -> if (f.matchId == matchId) f.ludo?.let { _ui.value = view(it) } }
    }
    override fun stop() = Unit

    override fun roll() {
        val s = _ui.value
        if (s.awaitingHuman && s.turnPhase == TurnPhase.WAITING_FOR_ROLL) request(RoomAction.RollDice(matchId, s.game.rollCount))
    }
    override fun move(tokenId: Int) {
        val s = _ui.value
        if (s.awaitingHuman && s.turnPhase == TurnPhase.SELECTING_TOKEN) request(RoomAction.Move(matchId, s.game.rollCount, tokenId))
    }

    private fun view(f: LudoFrame) = LudoUiState(
        game = f.game, lastEvents = f.events, eventSeq = f.eventSeq, rollingPlayer = f.rollingPlayer, revealingPlayer = f.revealingPlayer,
        awaitingHuman = f.awaiting && f.game.current == me, legalMoves = f.legalMoves.toIntArray(), turnPhase = f.turnPhase,
        timings = f.timings, awayPlayers = f.away, turnDeadlineAtMs = f.timerLeftMs?.let { clock() + it }, stats = f.stats, result = f.result,
    )
}

class MirroredSnakes internal constructor(
    first: SnlFrame, val me: Int, private val matchId: Int,
    private val frames: StateFlow<MatchFrame?>, private val request: (RoomAction) -> Unit,
) : SnlMatch {
    private val _ui = MutableStateFlow(view(first))
    override val ui: StateFlow<SnlUiState> = _ui.asStateFlow()

    override fun start(scope: CoroutineScope): Job = scope.launch {
        frames.filterNotNull().collect { f -> if (f.matchId == matchId) f.snakes?.let { _ui.value = view(it) } }
    }
    override fun stop() = Unit
    override fun roll() { _ui.value.let { if (it.awaitingHuman) request(RoomAction.RollDice(matchId, it.game.rollCount)) } }

    private fun view(f: SnlFrame) = SnlUiState(f.game, f.events, f.eventSeq, f.rollingPlayer,
        awaitingHuman = f.awaiting && f.game.current == me, result = f.result, awayPlayers = f.away)
}
