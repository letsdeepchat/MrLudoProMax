package com.ludosovereign.room

import com.ludosovereign.engine.BoardTopology
import com.ludosovereign.engine.DiceSource
import com.ludosovereign.engine.FairDice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import java.util.UUID
import kotlin.random.Random

/** Why a room action or connection failed. Every one has its own message on screen. */
enum class RoomError {
    NOT_CONFIGURED, BAD_CODE, BAD_NAME, ROOM_FULL, ROOM_EXISTS, VERSION_MISMATCH, SERVER_BUSY,
    /** The relay never answered in time. */
    TIMEOUT,
    /** The relay could not be reached at all. */
    NETWORK,
    /** We were in the room, and reconnecting did not work. */
    CONNECTION_LOST,
    /** The same player joined from another device. */
    REPLACED,
    /** The host did not confirm a tap. */
    NOT_CONFIRMED,
    INTERNAL;

    companion object {
        fun ofRelay(code: String): RoomError = when (code) {
            "BAD_CODE" -> BAD_CODE
            "BAD_NAME" -> BAD_NAME
            "ROOM_FULL" -> ROOM_FULL
            "ROOM_EXISTS" -> ROOM_EXISTS
            "VERSION_MISMATCH" -> VERSION_MISMATCH
            "SERVER_BUSY" -> SERVER_BUSY
            "REPLACED" -> REPLACED
            else -> INTERNAL
        }
    }
}

enum class RoomStatus { IDLE, CONNECTING, CONNECTED, RECONNECTING }

data class RoomUiState(
    val status: RoomStatus = RoomStatus.IDLE,
    val code: String = "",
    val selfId: String = "",
    val hostId: String = "",
    val members: List<Member> = emptyList(),
    val lobby: LobbyState = LobbyState(),
    /** Members whose microphone is live right now. */
    val liveMics: Set<String> = emptySet(),
    val error: RoomError? = null,
) {
    val inRoom: Boolean get() = status == RoomStatus.CONNECTED || status == RoomStatus.RECONNECTING
    val isHost: Boolean get() = inRoom && selfId == hostId
    val spectators: List<Member> get() = members.filter { m ->
        if (lobby.phase == RoomPhase.PLAYING) lobby.playerOf(m.id) < 0 else lobby.seatOf(m.id) == null
    }
}

/** This install's identity in rooms. The token proves it is the same player after a reconnect. */
data class RoomIdentity(val memberId: String, val token: String) {
    companion object { fun create() = RoomIdentity(UUID.randomUUID().toString(), UUID.randomUUID().toString()) }
}

data class RoomTimeouts(
    /** One connection attempt, from dialling to the relay's welcome. */
    val attemptMs: Long = 20_000,
    /** The whole first join. Generous because free hosting can take most of a minute to wake up. */
    val joinMs: Long = 70_000,
    /** How long to keep trying to get back into a room after losing it. */
    val reconnectMs: Long = 90_000,
    val replyMs: Long = 2_000,
)

/**
 * One phone's side of an online room: connection, membership, lobby, and the match.
 *
 * The host's phone is the only one that applies rules and rolls dice; it sends a [MatchFrame] for
 * every change and everyone (host included) draws from frames. Because each phone always holds the
 * latest lobby and frame, any of them can carry on as host when the relay names a new one.
 *
 * All state lives on one single-threaded dispatcher off the main thread; public methods only post to
 * it, so they are safe to call from anywhere and never block.
 */
class RoomController(
    private val transports: RoomTransportFactory,
    private val peerLinks: PeerLinkFactory?,
    dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val aiDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val random: Random = Random.Default,
    private val dice: DiceSource = FairDice(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeouts: RoomTimeouts = RoomTimeouts(),
    private val onUnexpected: (Throwable) -> Unit = {},
) {
    private val scope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher +
        kotlinx.coroutines.CoroutineExceptionHandler { _, e -> onUnexpected(e); _state.update { it.copy(error = RoomError.INTERNAL) } })
    private val backoff = Backoff(random = random)
    private val debouncer = Debouncer(clock = clock)

    private val _state = MutableStateFlow(RoomUiState())
    val state: StateFlow<RoomUiState> = _state.asStateFlow()
    private val _frame = MutableStateFlow<MatchFrame?>(null)
    val frame: StateFlow<MatchFrame?> = _frame.asStateFlow()
    private val _links = MutableStateFlow<Map<String, LinkState>>(emptyMap())
    /** Voice link per other member. */
    val links: StateFlow<Map<String, LinkState>> = _links.asStateFlow()

    private class Params(val url: String, val code: String, val name: String, val identity: RoomIdentity, val create: Boolean) {
        val session: String = UUID.randomUUID().toString()
    }

    private var connection: Job? = null
    private var transport: RoomTransport? = null
    private var mesh: VoiceMesh? = null
    private var meshJob: Job? = null
    private var hosted: HostedMatch? = null
    private var hostedJob: Job? = null
    private var hosting = false
    private var micLive = false
    /** Animation speed for matches this phone hosts. */
    @Volatile var hostSpeed: Float = 1f
    private val replies = HashMap<String, CompletableDeferred<Boolean>>()
    private val inFlight = HashSet<RoomAction>()
    /** Requests already handled, so a retry is answered but not applied twice. */
    private val handled = object : LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Boolean>) = size > 256
    }

    // ---- Public surface --------------------------------------------------------------------------

    /** [game] is what the room starts with if this phone turns out to be its first member. */
    fun join(url: String, code: String, name: String, identity: RoomIdentity, create: Boolean, game: RoomGame = RoomGame.LUDO) {
        if (!debouncer.allow("join")) return
        scope.launch {
            if (_state.value.status != RoomStatus.IDLE) return@launch
            val normalized = RoomCode.normalize(code)
            val problem = when {
                url.isBlank() -> RoomError.NOT_CONFIGURED
                !RoomCode.isValid(normalized) -> RoomError.BAD_CODE
                name.isBlank() -> RoomError.BAD_NAME
                else -> null
            }
            if (problem != null) { _state.update { it.copy(error = problem) }; return@launch }
            _state.value = RoomUiState(RoomStatus.CONNECTING, code = normalized, selfId = identity.memberId, lobby = LobbyState(game = game))
            connection = scope.launch { connect(Params(url, normalized, name.trim(), identity, create)) }
        }
    }

    fun leave() { scope.launch { end(null) } }

    /** Leaves the room and stops everything for good; the controller cannot be used afterwards. */
    fun close() { scope.launch { end(null) }.invokeOnCompletion { scope.cancel() } }

    fun dismissError() = _state.update { it.copy(error = null) }

    fun rollColor() { if (debouncer.allow("color")) request(RoomAction.RollColor) }
    fun sit() { if (debouncer.allow("seat")) request(RoomAction.Sit) }
    fun stand() { if (debouncer.allow("seat")) request(RoomAction.Stand) }

    fun configure(game: RoomGame? = null, topology: BoardTopology? = null, layoutId: String? = null) = asHost {
        val l = _state.value.lobby
        setLobby(Lobby.configure(l, _state.value.members, game ?: l.game, topology ?: l.topology, layoutId ?: l.layoutId))
    }
    fun setFillBots(on: Boolean) = asHost { if (_state.value.lobby.phase == RoomPhase.LOBBY) setLobby(_state.value.lobby.copy(fillBots = on)) }

    fun startMatch() {
        if (!debouncer.allow("start")) return
        asHost {
            val started = Lobby.start(_state.value.lobby, random) ?: return@asHost
            setLobby(started.lobby)
            host(if (started.ludo != null) HostedLudo(started.lobby.matchId, started.ludo, null, 0, dice, aiDispatcher, hostSpeed, clock)
                else HostedSnakes(started.lobby.matchId, checkNotNull(started.snakes), 0, dice, clock))
        }
    }

    fun backToLobby() = asHost {
        if (_state.value.lobby.phase != RoomPhase.PLAYING) return@asHost
        stopHosted()
        setLobby(Lobby.backToLobby(_state.value.lobby, _state.value.members))
    }

    /** Tells the room whether this phone's microphone is live (the audio itself goes phone to phone). */
    fun setMicLive(live: Boolean) { scope.launch { micLive = live; publishMic() } }

    /** The running Ludo match as this phone sees it, or null if none is running. */
    fun ludoMatch(): MirroredLudo? {
        val f = _frame.value ?: return null
        val s = _state.value
        return f.ludo?.let { MirroredLudo(it, s.lobby.playerOf(s.selfId), f.matchId, _frame, clock, ::request) }
    }

    fun snakesMatch(): MirroredSnakes? {
        val f = _frame.value ?: return null
        val s = _state.value
        return f.snakes?.let { MirroredSnakes(it, s.lobby.playerOf(s.selfId), f.matchId, _frame, ::request) }
    }

    // ---- Connection ------------------------------------------------------------------------------

    private class Fatal(val error: RoomError) : Exception()

    /** Dials, stays in the room, and redials with jittered backoff until told to stop or out of time. */
    private suspend fun connect(p: Params) {
        var joined = false
        var attempt = 0
        var since = clock()
        var last = RoomError.NETWORK
        while (true) {
            var welcomed = false
            val t = transports.create(p.url)
            try {
                transport = t
                try { t.open() } catch (e: IllegalArgumentException) { throw Fatal(RoomError.NOT_CONFIGURED) } // not a URL
                t.sendMessage(ClientMessage.Join(p.code, p.name, p.identity.memberId, p.identity.token, p.session, p.create && !joined))
                val hello = withTimeoutOrNull(timeouts.attemptMs) { t.incoming.receiveCatching() }
                when {
                    hello == null -> last = RoomError.TIMEOUT
                    hello.isFailure -> last = RoomError.NETWORK
                    else -> {
                        // The relay answers a join with either a welcome or a typed error.
                        val m = decode(hello.getOrThrow())
                        if (m is ServerMessage.Error) throw Fatal(RoomError.ofRelay(m.code))
                        if (m !is ServerMessage.Joined) throw Fatal(RoomError.INTERNAL)
                        welcomed = true; joined = true; attempt = 0
                        onWelcome(m, p)
                        for (text in t.incoming) onServer(decode(text) ?: continue)
                    }
                }
            } catch (e: Fatal) {
                end(e.error); return
            } catch (e: java.io.IOException) {
                last = RoomError.NETWORK // the socket died mid-room; redial below
            } finally {
                if (transport === t) transport = null
                t.close()
            }
            if (welcomed) {
                since = clock()
                _state.update { it.copy(status = RoomStatus.RECONNECTING) }
            }
            val limit = if (joined) timeouts.reconnectMs else timeouts.joinMs
            if (clock() - since >= limit) { end(if (joined) RoomError.CONNECTION_LOST else last); return }
            delay(backoff.delayMs(attempt++))
        }
    }

    private fun decode(text: String): ServerMessage? = try {
        RoomJson.decodeFromString(ServerMessage.serializer(), text)
    } catch (e: SerializationException) { onUnexpected(e); null }

    private fun RoomTransport.sendMessage(m: ClientMessage) = send(RoomJson.encodeToString(ClientMessage.serializer(), m))

    /** Drops the message when offline: lobby and frame are resent on reconnect, requests retry. */
    private fun sendPeer(m: PeerMessage, to: String? = null): Boolean =
        transport?.sendMessage(ClientMessage.Send(to, RoomJson.encodeToJsonElement(PeerMessage.serializer(), m))) ?: false

    private fun onWelcome(m: ServerMessage.Joined, p: Params) {
        _state.update { it.copy(status = RoomStatus.CONNECTED, selfId = m.id, error = null) }
        if (mesh == null && peerLinks != null) {
            val v = VoiceMesh(m.id, scope, peerLinks, { to, s -> sendPeer(PeerMessage.Voice(s), to) }, Backoff(1_000, 8_000, random))
            mesh = v
            meshJob = scope.launch { v.states.collect { _links.value = it } }
        }
        onRoom(m.hostId, m.members)
        publishMic()
    }

    private fun onServer(m: ServerMessage) {
        when (m) {
            is ServerMessage.Room -> onRoom(m.hostId, m.members)
            is ServerMessage.Joined -> onRoom(m.hostId, m.members)
            is ServerMessage.Error -> throw Fatal(RoomError.ofRelay(m.code))
            is ServerMessage.Msg -> {
                val peer = try { RoomJson.decodeFromJsonElement(PeerMessage.serializer(), m.data) }
                    catch (e: IllegalArgumentException) { onUnexpected(e); return } // malformed or from a newer app
                onPeer(m.from, peer)
            }
        }
    }

    private fun onRoom(hostId: String, members: List<Member>) {
        val before = _state.value
        val arrived = members.any { m -> m.connected && before.members.none { it.id == m.id && it.connected && it.session == m.session } }
        val present = members.mapTo(HashSet()) { it.id }
        _state.update { it.copy(hostId = hostId, members = members, liveMics = it.liveMics intersect present) }
        mesh?.setPeers(members.filter { it.id != before.selfId }.associate { it.id to it.session })
        if (hostId == _state.value.selfId) {
            if (!hosting) becomeHost()
            setLobby(Lobby.reconcile(_state.value.lobby, members))
            syncAway()
            if (arrived) _frame.value?.let { sendPeer(PeerMessage.Frame(it)) }
        } else if (hosting) {
            hosting = false
            stopHosted(keepFrame = true)
        }
        if (arrived) publishMic()
    }

    private fun onPeer(from: String, m: PeerMessage) {
        val s = _state.value
        when (m) {
            is PeerMessage.Lobby -> if (from == s.hostId && !hosting) {
                if (m.lobby.phase == RoomPhase.LOBBY || m.lobby.matchId != _frame.value?.matchId) _frame.value = null
                _state.update { it.copy(lobby = m.lobby) }
            }
            is PeerMessage.Frame -> if (from == s.hostId && !hosting && m.frame.matchId == s.lobby.matchId) _frame.value = m.frame
            is PeerMessage.Request -> if (hosting && s.members.any { it.id == from }) {
                val key = "$from/${m.id}"
                val ok = handled.getOrPut(key) { perform(from, m.action) }
                sendPeer(PeerMessage.Reply(m.id, ok), from)
            }
            is PeerMessage.Reply -> if (from == s.hostId) replies.remove(m.id)?.complete(m.ok)
            is PeerMessage.Voice -> mesh?.onSignal(from, m.signal)
            is PeerMessage.Mic -> _state.update { it.copy(liveMics = if (m.live) it.liveMics + from else it.liveMics - from) }
        }
    }

    private fun publishMic() {
        val self = _state.value.selfId
        if (!_state.value.inRoom) return
        _state.update { it.copy(liveMics = if (micLive) it.liveMics + self else it.liveMics - self) }
        sendPeer(PeerMessage.Mic(micLive))
    }

    private fun end(error: RoomError?) {
        val t = transport
        transport = null
        if (t != null && _state.value.inRoom) t.sendMessage(ClientMessage.Leave)
        t?.close()
        mesh?.close(); mesh = null
        meshJob?.cancel(); meshJob = null
        _links.value = emptyMap()
        stopHosted()
        hosting = false
        replies.values.forEach { it.cancel() }; replies.clear(); inFlight.clear(); handled.clear()
        _state.value = RoomUiState(error = error)
        connection?.cancel(); connection = null
    }

    // ---- Hosting ---------------------------------------------------------------------------------

    private fun asHost(block: () -> Unit) { scope.launch { if (hosting) block() } }

    /** The relay made this phone the host: carry on from the latest lobby and frame it has seen. */
    private fun becomeHost() {
        hosting = true
        val s = _state.value
        if (s.lobby.phase != RoomPhase.PLAYING) return
        val f = _frame.value?.takeIf { it.matchId == s.lobby.matchId }
        val ludo = f?.ludo
        val snakes = f?.snakes
        when {
            ludo != null -> if (ludo.result == null)
                host(HostedLudo(f.matchId, ludo.game, ludo.stats, ludo.eventSeq, dice, aiDispatcher, hostSpeed, clock))
            snakes != null -> if (snakes.result == null) host(HostedSnakes(f.matchId, snakes.game, snakes.eventSeq, dice, clock))
            else -> _state.update { it.copy(lobby = Lobby.backToLobby(it.lobby, it.members)) }
        }
    }

    private fun host(match: HostedMatch) {
        hostedJob?.cancel()
        hosted = match
        syncAway()
        hostedJob = match.start(scope) { f -> if (hosted === match) { _frame.value = f; sendPeer(PeerMessage.Frame(f)) } }
    }

    private fun stopHosted(keepFrame: Boolean = false) {
        hostedJob?.cancel(); hostedJob = null; hosted = null
        if (!keepFrame) _frame.value = null
    }

    private fun setLobby(l: LobbyState) {
        _state.update { it.copy(lobby = l) }
        sendPeer(PeerMessage.Lobby(l))
    }

    /** A bot covers every player who is not connected right now. */
    private fun syncAway() {
        val s = _state.value
        val here = s.members.filter { it.connected || it.id == s.selfId }.mapTo(HashSet()) { it.id }
        s.lobby.players.forEachIndexed { i, id -> if (id != null) hosted?.setAway(i, id !in here) }
    }

    private fun perform(from: String, a: RoomAction): Boolean {
        val s = _state.value
        val lobby = s.lobby
        fun update(next: LobbyState?): Boolean { setLobby(next ?: return false); return true }
        return when (a) {
            RoomAction.RollColor -> update(Lobby.rollColor(lobby, from, random))
            RoomAction.Sit -> update(s.members.firstOrNull { it.id == from }?.let { Lobby.sit(lobby, it) })
            RoomAction.Stand -> update(Lobby.stand(lobby, from)?.let { Lobby.reconcile(it, s.members) })
            is RoomAction.RollDice -> a.matchId == lobby.matchId && lobby.playerOf(from).let { it >= 0 && hosted?.roll(it, a.rollCount) == true }
            is RoomAction.Move -> a.matchId == lobby.matchId && lobby.playerOf(from).let { it >= 0 && hosted?.move(it, a.rollCount, a.tokenId) == true }
        }
    }

    // ---- Requests --------------------------------------------------------------------------------

    /** Sends a tap to the host and retries with backoff until it is acknowledged. */
    private fun request(action: RoomAction) {
        scope.launch {
            val s = _state.value
            if (!s.inRoom) return@launch
            if (hosting) { perform(s.selfId, action); return@launch }
            if (!inFlight.add(action)) return@launch // same tap still on its way
            val id = UUID.randomUUID().toString()
            val reply = CompletableDeferred<Boolean>()
            replies[id] = reply
            try {
                repeat(REQUEST_ATTEMPTS) { n ->
                    sendPeer(PeerMessage.Request(id, action), _state.value.hostId)
                    // false = the host had already moved on; the next frame shows the truth.
                    if (withTimeoutOrNull(timeouts.replyMs) { reply.await() } != null) return@launch
                    delay(backoff.delayMs(n))
                    if (hosting) { perform(_state.value.selfId, action); return@launch }
                }
                _state.update { it.copy(error = RoomError.NOT_CONFIRMED) }
            } finally {
                replies.remove(id); inFlight.remove(action)
            }
        }
    }

    private companion object { const val REQUEST_ATTEMPTS = 5 }
}
