package com.ludosovereign.room

import com.ludosovereign.ai.BotFactory
import com.ludosovereign.engine.DiceSource
import com.ludosovereign.engine.GameState
import com.ludosovereign.engine.MatchLog
import com.ludosovereign.engine.PlayerKind
import com.ludosovereign.engine.snl.SnlState
import com.ludosovereign.session.LudoUiState
import com.ludosovereign.session.MatchResult
import com.ludosovereign.session.MatchSession
import com.ludosovereign.session.MatchStats
import com.ludosovereign.session.SessionSettings
import com.ludosovereign.session.SnlSession
import com.ludosovereign.session.SnlUiState
import com.ludosovereign.session.TurnPhase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The authoritative match, running on the host's phone. Its rules are the offline sessions' rules. */
internal sealed interface HostedMatch {
    /** Starts the match and reports a frame for every visible change. */
    fun start(scope: CoroutineScope, onFrame: (MatchFrame) -> Unit): Job
    fun setAway(player: Int, away: Boolean)
    /** Applies [player]'s request if it is exactly what the match is waiting for. */
    fun roll(player: Int, rollCount: Int): Boolean
    fun move(player: Int, rollCount: Int, tokenId: Int): Boolean
}

internal class HostedLudo(
    private val matchId: Int, initial: GameState, stats: MatchStats?, seq: Long, dice: DiceSource,
    aiDispatcher: CoroutineDispatcher, speed: Float, private val clock: () -> Long,
) : HostedMatch {
    private val session = MatchSession(
        initial, MatchLog(initial.config), stats ?: MatchStats.empty(initial.config),
        bots = initial.config.players.withIndex().filter { it.value.kind == PlayerKind.BOT }
            .associate { (i, p) -> i to BotFactory.create(requireNotNull(p.botTier)) },
        dice = dice, settings = SessionSettings(guaranteedSixes = true, animationSpeed = speed),
        aiDispatcher = aiDispatcher, clock = clock, initialSeq = seq,
    )

    override fun start(scope: CoroutineScope, onFrame: (MatchFrame) -> Unit): Job = scope.launch {
        session.start(this)
        session.ui.collect { onFrame(MatchFrame(matchId, ludo = frame(it))) }
    }

    override fun setAway(player: Int, away: Boolean) = session.setAway(player, away)

    override fun roll(player: Int, rollCount: Int): Boolean {
        if (!expects(player, rollCount, TurnPhase.WAITING_FOR_ROLL)) return false
        session.roll(); return true
    }

    override fun move(player: Int, rollCount: Int, tokenId: Int): Boolean {
        if (!expects(player, rollCount, TurnPhase.SELECTING_TOKEN)) return false
        session.move(tokenId); return true
    }

    private fun expects(player: Int, rollCount: Int, phase: TurnPhase): Boolean = session.ui.value.let {
        it.awaitingHuman && it.turnPhase == phase && it.game.current == player && it.game.rollCount == rollCount
    }

    private fun frame(s: LudoUiState) = LudoFrame(
        s.game, s.lastEvents, s.eventSeq, s.rollingPlayer, s.revealingPlayer, s.awaitingHuman, s.legalMoves.toList(), s.turnPhase,
        s.timings, s.awayPlayers, s.turnDeadlineAtMs?.let { (it - clock()).coerceAtLeast(0) }, s.stats, s.result?.withoutLog(),
    )
}

internal class HostedSnakes(
    private val matchId: Int, initial: SnlState, seq: Long, dice: DiceSource, clock: () -> Long,
) : HostedMatch {
    private val session = SnlSession(initial, dice, clock = clock, initialSeq = seq, turnTimerMs = Lobby.TURN_SECONDS * 1000L)

    override fun start(scope: CoroutineScope, onFrame: (MatchFrame) -> Unit): Job = scope.launch {
        session.start(this)
        session.ui.collect { onFrame(MatchFrame(matchId, snakes = frame(it))) }
    }

    override fun setAway(player: Int, away: Boolean) = session.setAway(player, away)

    override fun roll(player: Int, rollCount: Int): Boolean {
        val s = session.ui.value
        if (!s.awaitingHuman || s.game.current != player || s.game.rollCount != rollCount) return false
        session.roll(); return true
    }

    override fun move(player: Int, rollCount: Int, tokenId: Int) = false

    private fun frame(s: SnlUiState) = SnlFrame(s.game, s.lastEvents, s.eventSeq, s.rollingPlayer, s.awaitingHuman, s.awayPlayers, s.result)
}

/** The move log is only complete on a phone that hosted from the first roll, and it is large: keep it out. */
private fun MatchResult.withoutLog() = copy(log = null)
