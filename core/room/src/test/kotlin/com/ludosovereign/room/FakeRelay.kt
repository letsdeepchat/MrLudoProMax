package com.ludosovereign.room

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** In-memory stand-in for server/server.js with the same join, host-election and forwarding rules. */
class FakeRelay(private val scope: CoroutineScope, private val maxMembers: Int = 10, private val hostGraceMs: Long = 10_000,
                private val memberGraceMs: Long = 60_000) : RoomTransportFactory {
    private class M(val join: ClientMessage.Join, var socket: Socket?)
    private class R(var host: String) { val members = LinkedHashMap<String, M>() }
    private val rooms = HashMap<String, R>()
    /** Connection attempts fail while true. */
    var down = false
    /** Drops this many upcoming messages from phones to the relay, to exercise retries. */
    var loseSends = 0
    val sockets = ArrayList<Socket>()

    inner class Socket : RoomTransport {
        private val inbox = Channel<String>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<String> = inbox
        private var room: Pair<String, R>? = null
        var id: String? = null; private set
        var open = true; private set
        override fun open() { if (down) inbox.close(IOException("relay down")) }
        fun push(m: ServerMessage) { inbox.trySend(RoomJson.encodeToString(ServerMessage.serializer(), m)) }

        override fun send(text: String): Boolean {
            if (!open || down) return false
            when (val m = RoomJson.decodeFromString(ClientMessage.serializer(), text)) {
                is ClientMessage.Join -> join(m)
                is ClientMessage.Send -> {
                    if (loseSends > 0) { loseSends--; return true }
                    val r = room?.second ?: return false
                    r.members.values.filter { if (m.to != null) it.join.id == m.to else it.join.id != id }
                        .forEach { it.socket?.push(ServerMessage.Msg(id!!, m.data)) }
                }
                ClientMessage.Leave -> room?.let { (c, r) -> room = null; remove(c, r, id!!) }
            }
            return true
        }

        private fun join(m: ClientMessage.Join) {
            val r = rooms[m.room]
            val known = r?.members?.get(m.id)
            val error = when {
                r != null && m.create && known == null -> "ROOM_EXISTS"
                r != null && known == null && r.members.size >= maxMembers -> "ROOM_FULL"
                else -> null
            }
            if (error != null) { push(ServerMessage.Error(error)); inbox.close(); return }
            val target = r ?: R(m.id).also { rooms[m.room] = it }
            if (known != null) target.members[m.id] = known.also { it.socket = this } else target.members[m.id] = M(m, this)
            room = m.room to target; id = m.id
            push(ServerMessage.Joined(m.id, target.host, view(target)))
            announce(target)
        }

        override fun close() { if (open) { open = false; inbox.close(); lost() } }

        /** The network dies under this phone. */
        fun cut() { if (open) { open = false; inbox.close(IOException("connection reset")); lost() } }

        private fun lost() {
            val (code, r) = room ?: return
            val me = r.members[id] ?: return
            if (me.socket !== this) return
            me.socket = null
            announce(r)
            scope.launch {
                delay(hostGraceMs)
                if (r.host == id && r.members[id]?.socket == null) { r.host = r.members.values.firstOrNull { it.socket != null }?.join?.id ?: r.host; announce(r) }
                delay(memberGraceMs - hostGraceMs)
                if (r.members[id]?.socket == null) remove(code, r, id!!)
            }
        }
    }

    private fun view(r: R) = r.members.values.map { Member(it.join.id, it.join.name, it.join.session, it.socket != null) }
    private fun announce(r: R) = r.members.values.forEach { it.socket?.push(ServerMessage.Room(r.host, view(r))) }
    private fun remove(code: String, r: R, id: String) {
        if (r.members.remove(id) == null) return
        if (r.members.isEmpty()) { rooms.remove(code); return }
        if (r.host == id) r.host = (r.members.values.firstOrNull { it.socket != null } ?: r.members.values.first()).join.id
        announce(r)
    }

    fun restart() { rooms.clear(); sockets.filter { it.open }.forEach { it.cut() } }
    override fun create(url: String): RoomTransport = Socket().also { sockets += it }
    fun socketOf(id: String) = sockets.last { it.id == id && it.open }
}

/** Fake WebRTC: a link is up once each side has the other's description, unless [blocked]. */
class FakeVoiceNet {
    var blocked = false
    var opened = 0; private set
    var closed = 0; private set
    private val bySdp = HashMap<String, Link>()
    val live = LinkedHashSet<Link>()

    inner class Link(private val onIce: (IceCandidate) -> Unit) : PeerLink {
        override val state = MutableStateFlow(LinkState.CONNECTING)
        private val sdp = "sdp-${++opened}"
        var ice = 0; private set
        private var described = false
        init { bySdp[sdp] = this; live += this }
        override suspend fun createOffer(): String { onIce(IceCandidate("0", 0, "early")); return sdp }
        override suspend fun createAnswer(offer: String): String { check(offer in bySdp); described = true; onIce(IceCandidate("0", 0, "a")); return sdp }
        override suspend fun setAnswer(answer: String) {
            check(!described); described = true
            if (blocked) return
            state.value = LinkState.CONNECTED; bySdp.getValue(answer).state.value = LinkState.CONNECTED
        }
        override suspend fun addIce(candidate: IceCandidate) { check(described) { "ICE before the description" }; ice++ }
        override fun close() { if (live.remove(this)) closed++ }
    }
    val factory = PeerLinkFactory { _, onIce -> Link(onIce) }
}
