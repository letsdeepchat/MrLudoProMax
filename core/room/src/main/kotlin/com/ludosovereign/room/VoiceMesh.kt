package com.ludosovereign.room

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

enum class LinkState { CONNECTING, CONNECTED, INTERRUPTED, FAILED }

/** One audio connection to one other phone. Implemented with WebRTC on Android and faked in tests. */
interface PeerLink {
    val state: StateFlow<LinkState>
    suspend fun createOffer(): String
    /** Applies the remote offer and returns the answer. */
    suspend fun createAnswer(offer: String): String
    suspend fun setAnswer(answer: String)
    suspend fun addIce(candidate: IceCandidate)
    fun close()
}

fun interface PeerLinkFactory {
    /** [onIce] may be called on any thread. */
    fun create(peerId: String, onIce: (IceCandidate) -> Unit): PeerLink
}

/**
 * Full-mesh voice conference: one [PeerLink] per other member, any number of members. For each pair
 * the phone with the smaller id offers and also owns recovery: when a link fails, stays interrupted,
 * or never connects, it builds a fresh one after a jittered backoff. An SFU could replace this class
 * behind the same [setPeers]/[onSignal] surface.
 *
 * Not thread-safe: call everything from [scope]'s (single-threaded) dispatcher.
 */
class VoiceMesh(
    private val selfId: String,
    private val scope: CoroutineScope,
    private val factory: PeerLinkFactory,
    private val send: (to: String, signal: VoiceSignal) -> Unit,
    private val backoff: Backoff = Backoff(baseMs = 1_000, maxMs = 8_000),
    private val connectTimeoutMs: Long = 15_000,
    private val interruptedGraceMs: Long = 5_000,
) {
    private class Peer(val session: String) {
        val signals = Channel<VoiceSignal>(capacity = 128)
        lateinit var job: Job
    }

    private val peers = HashMap<String, Peer>()
    private val _states = MutableStateFlow<Map<String, LinkState>>(emptyMap())
    val states: StateFlow<Map<String, LinkState>> = _states.asStateFlow()

    /** Member id -> session of everyone who should be on the call, except this phone. */
    fun setPeers(wanted: Map<String, String>) {
        for ((id, peer) in peers.toMap()) if (wanted[id] != peer.session) drop(id)
        for ((id, session) in wanted) {
            if (id == selfId || id in peers) continue
            val peer = Peer(session)
            peers[id] = peer
            _states.update { it + (id to LinkState.CONNECTING) }
            peer.job = scope.launch { if (selfId < id) offerLoop(id, peer) else answerLoop(id, peer) }
        }
    }

    fun onSignal(from: String, signal: VoiceSignal) { peers[from]?.signals?.trySend(signal) }

    fun close() { peers.keys.toList().forEach(::drop) }

    private fun drop(id: String) {
        peers.remove(id)?.job?.cancel()
        _states.update { it - id }
    }

    private suspend fun offerLoop(id: String, peer: Peer) {
        var failures = 0
        while (true) {
            val cid = UUID.randomUUID().toString()
            val connected = attempt(id, cid) { link, out ->
                val offer = timed { link.createOffer() }
                send(id, VoiceSignal.Offer(cid, offer)); out.release()
                coroutineScope {
                    val pump = launch { pump(peer, cid, link) }
                    val up = withTimeoutOrNull(connectTimeoutMs) { link.state.first { it == LinkState.CONNECTED || it == LinkState.FAILED } }
                    if (up == LinkState.CONNECTED) awaitLoss(link)
                    pump.cancel()
                    up == LinkState.CONNECTED
                }
            }
            failures = if (connected) 0 else failures + 1
            delay(backoff.delayMs(failures))
        }
    }

    /** Feeds the answer and ICE of attempt [cid] into [link]; ICE that beats the answer waits for it. */
    private suspend fun pump(peer: Peer, cid: String, link: PeerLink) {
        val early = ArrayList<IceCandidate>()
        var answered = false
        for (s in peer.signals) {
            if (s.cid != cid) continue
            when (s) {
                is VoiceSignal.Answer -> if (!answered) {
                    timed { link.setAnswer(s.sdp) }; answered = true
                    early.forEach { link.addIce(it) }; early.clear()
                }
                is VoiceSignal.Ice -> if (answered) link.addIce(s.candidate) else early += s.candidate
                is VoiceSignal.Offer -> Unit
            }
        }
    }

    private suspend fun answerLoop(id: String, peer: Peer) = coroutineScope {
        var current: Job? = null
        var inbox: Channel<IceCandidate>? = null
        var cid: String? = null
        for (s in peer.signals) when (s) {
            is VoiceSignal.Offer -> if (s.cid != cid) {
                current?.cancel()
                cid = s.cid
                val ice = Channel<IceCandidate>(capacity = 128).also { inbox = it }
                current = launch {
                    attempt(id, s.cid) { link, out ->
                        val answer = timed { link.createAnswer(s.sdp) }
                        send(id, VoiceSignal.Answer(s.cid, answer)); out.release()
                        for (c in ice) link.addIce(c)
                        true
                    }
                }
            }
            is VoiceSignal.Ice -> if (s.cid == cid) inbox?.trySend(s.candidate)
            is VoiceSignal.Answer -> Unit
        }
    }

    /** Holds local ICE back until the description it belongs to has been sent. */
    private inner class OutgoingIce(private val to: String, private val cid: String) {
        private var held: ArrayList<IceCandidate>? = ArrayList()
        fun add(c: IceCandidate) { held?.add(c) ?: send(to, VoiceSignal.Ice(cid, c)) }
        fun release() { val h = held; held = null; h?.forEach { send(to, VoiceSignal.Ice(cid, it)) } }
    }

    /** Runs one connection attempt and always closes its link, also on cancellation. */
    private suspend fun attempt(id: String, cid: String, block: suspend (PeerLink, OutgoingIce) -> Boolean): Boolean {
        val out = OutgoingIce(id, cid)
        _states.update { if (id in peers) it + (id to LinkState.CONNECTING) else it }
        var link: PeerLink? = null
        var watcher: Job? = null
        return try {
            val l = factory.create(id) { c -> scope.launch { out.add(c) } }.also { link = it }
            watcher = scope.launch { l.state.collect { s -> if (id in peers) _states.update { it + (id to s) } } }
            block(l, out)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Any WebRTC error fails this attempt only; the offering side retries it.
            if (id in peers) _states.update { it + (id to LinkState.FAILED) }
            false
        } finally {
            watcher?.cancel()
            link?.close()
        }
    }

    /** A timeout here is an ordinary failure of the attempt, not a cancellation of the whole peer. */
    private suspend fun <T : Any> timed(block: suspend () -> T): T =
        withTimeoutOrNull(connectTimeoutMs) { block() } ?: throw IllegalStateException("WebRTC negotiation timed out")

    /** Returns once an established link is lost for good (failed, or interrupted for too long). */
    private suspend fun awaitLoss(link: PeerLink) {
        while (true) {
            if (link.state.first { it != LinkState.CONNECTED } == LinkState.FAILED) return
            withTimeoutOrNull(interruptedGraceMs) { link.state.first { it == LinkState.CONNECTED } } ?: return
        }
    }
}
