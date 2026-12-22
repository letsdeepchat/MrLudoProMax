package com.ludosovereign.session

import com.ludosovereign.engine.DiceSource
import com.ludosovereign.engine.PlayerKind
import com.ludosovereign.engine.StateCodec
import com.ludosovereign.engine.snl.SnakesAndLaddersEngine
import com.ludosovereign.engine.snl.SnlEvent
import com.ludosovereign.engine.snl.SnlState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class SnlUiState(
    val game: SnlState,
    val lastEvents: List<SnlEvent> = emptyList(),
    val eventSeq: Long = 0,
    val rollingPlayer: Int = -1,
    val awaitingHuman: Boolean = false,
    val result: MatchResult? = null,
    /** Online players who are disconnected; their dice roll automatically. */
    val awayPlayers: Set<Int> = emptySet(),
)

/** What a Snakes & Ladders board needs from a match: a local [SnlSession] or an online mirror of one. */
interface SnlMatch {
    val ui: StateFlow<SnlUiState>
    fun start(scope: CoroutineScope): Job?
    fun stop()
    fun roll()
}

/** Snakes & Ladders has no decisions, so bots simply roll fair dice on their turn. */
class SnlSession(
    initial: SnlState,
    private val dice: DiceSource,
    private val settings: SessionSettings = SessionSettings(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val onCheckpoint: suspend (Checkpoint) -> Unit = {},
    private val onFinished: suspend (MatchResult) -> Unit = {},
    initialSeq: Long = 0,
    /** Rolls for a human who has not tapped within this time; 0 = wait forever. */
    private val turnTimerMs: Long = 0,
) : SnlMatch {
    private var game = initial
    private var seq = initialSeq
    private val startedAt = clock()
    private val rolls = Channel<Unit>(Channel.CONFLATED)
    private val _ui = MutableStateFlow(SnlUiState(initial, eventSeq = initialSeq))
    override val ui: StateFlow<SnlUiState> = _ui.asStateFlow()
    private var job: Job? = null

    override fun start(scope: CoroutineScope): Job = scope.launch { loop() }.also { job = it }
    override fun stop() { job?.cancel() }
    override fun roll() { if (_ui.value.awaitingHuman) rolls.trySend(Unit) }

    private val awayPlayers = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /** While an online player is [away] their dice roll by themselves, so the match never stalls. */
    fun setAway(player: Int, away: Boolean) {
        if (!(if (away) awayPlayers.add(player) else awayPlayers.remove(player))) return
        _ui.update { it.copy(awayPlayers = awayPlayers.toSet()) }
        if (away && game.current == player) roll()
    }

    private suspend fun loop() {
        while (!game.gameOver) {
            val p = game.current
            if (game.players[p].kind == PlayerKind.BOT || p in awayPlayers) {
                _ui.update { it.copy(rollingPlayer = p, awaitingHuman = false) }
                delay(settings.rollMs)
            } else {
                while (rolls.tryReceive().isSuccess) Unit // a late tap must not roll for the next player
                _ui.update { it.copy(awaitingHuman = true, rollingPlayer = -1) }
                if (turnTimerMs > 0) withTimeoutOrNull(turnTimerMs) { rolls.receive() } else rolls.receive()
                _ui.update { it.copy(rollingPlayer = p, awaitingHuman = false) }
            }
            val events = ArrayList<SnlEvent>()
            game = SnakesAndLaddersEngine.roll(game, dice.roll(), events)
            _ui.update { it.copy(game = game, lastEvents = events, eventSeq = ++seq, rollingPlayer = -1) }
            onCheckpoint(Checkpoint(GameKind.SNAKES_AND_LADDERS, StateCodec.encode(game), null, null,
                "${game.layout.displayName} · ${game.players.size}P", game.gameOver))
            val travelled = events.sumOf { e ->
                when (e) {
                    is SnlEvent.Moved -> e.to - e.from
                    is SnlEvent.LadderClimb, is SnlEvent.SnakeSlide -> 4
                    else -> 0
                }
            }
            // Never shorter than the pawn's real animation, so the next dice cannot start mid-climb.
            delay(maxOf(animationMs(events), settings.moveMs / 4 * travelled.coerceAtMost(12) + settings.turnPauseMs))
        }
        val result = MatchResult(
            GameKind.SNAKES_AND_LADDERS, "SNAKES_AND_LADDERS", game.layoutId,
            game.players.map { it.name }, game.players.map { it.kind == PlayerKind.HUMAN },
            game.players.map { it.profileId }, game.finishOrder.toList(), game.finishOrder.first(),
            null, null, clock() - startedAt,
        )
        _ui.update { it.copy(result = result, awaitingHuman = false) }
        onFinished(result)
    }

    companion object {
        /** Lengths the board uses for its pawn tweens. */
        const val HOP_MS = 110L
        const val LADDER_MS = 650L
        const val SNAKE_MS = 850L

        fun animationMs(events: List<SnlEvent>): Long = events.sumOf { e ->
            when (e) {
                is SnlEvent.Moved -> (e.to - e.from).coerceAtLeast(0) * (HOP_MS + AnimationTimings.FRAME_SLACK_MS)
                is SnlEvent.LadderClimb -> LADDER_MS + AnimationTimings.FRAME_SLACK_MS
                is SnlEvent.SnakeSlide -> SNAKE_MS + AnimationTimings.FRAME_SLACK_MS
                else -> 0L
            }
        }
    }
}
