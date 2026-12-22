package com.ludosovereign.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.ludosovereign.room.IceCandidate
import com.ludosovereign.room.LinkState
import com.ludosovereign.room.PeerLink
import com.ludosovereign.room.PeerLinkFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.Executors

/** STUN finds a direct path between phones; TURN relays audio when a mobile network blocks one. */
data class IceConfig(val stunUrls: List<String>, val turnUrls: List<String> = emptyList(), val turnUser: String = "", val turnPassword: String = "")

data class VoiceState(
    val active: Boolean = false,
    val micPermitted: Boolean = false,
    val muted: Boolean = false,
    val speakerOn: Boolean = true,
    /** Another app holds the audio, or this app is in the background: nothing is sent or played. */
    val interrupted: Boolean = false,
    /** Members talking right now; [SELF] stands for this phone. */
    val speaking: Set<String> = emptySet(),
) {
    /** The microphone is recording and being sent. */
    val micLive: Boolean get() = active && micPermitted && !muted && !interrupted

    companion object { const val SELF = "self" }
}

/** The room's voice call as the UI drives it. [WebRtcVoice] is the real one. */
interface VoiceCall : PeerLinkFactory {
    val state: StateFlow<VoiceState>
    fun start(muted: Boolean, speakerOn: Boolean)
    /** Ends the call: closes every connection, the microphone, audio focus and the audio device. */
    fun stop()
    /** [stop], then frees the voice thread. The object cannot be used again. */
    fun close()
    fun setMuted(muted: Boolean)
    fun setSpeaker(on: Boolean)
    /** Call after a permission prompt was answered. */
    fun refreshPermission()
    fun setForeground(value: Boolean)
}

/**
 * WebRTC audio for the room's voice mesh. All WebRTC and audio-focus work runs on one private
 * thread, never on the main thread. The microphone is opened only while [VoiceState.micLive]:
 * muting, losing audio focus or leaving the app detaches it, so Android's mic indicator goes out.
 */
class WebRtcVoice(context: Context, private val ice: IceConfig) : VoiceCall {
    private val app = context.applicationContext
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "ludo-voice") }
    private val dispatcher = thread.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> Log.e(TAG, "voice failure", e) })
    private val audio = CallAudio(app) { focus -> scope.launch { focused = focus; applyMic() } }

    private val _state = MutableStateFlow(VoiceState())
    override val state: StateFlow<VoiceState> = _state.asStateFlow()

    // Everything below is touched on the voice thread only.
    private var device: JavaAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var source: AudioSource? = null
    private var mic: AudioTrack? = null
    private val links = LinkedHashSet<Link>()
    private var meter: Job? = null
    private var focused = false
    private var foreground = true

    override fun start(muted: Boolean, speakerOn: Boolean) { scope.launch {
        _state.update { it.copy(active = true, muted = muted, speakerOn = speakerOn) }
        engine()
        focused = foreground && audio.acquire(speakerOn)
        applyMic()
        meter?.cancel()
        meter = launch { while (isActive) { delay(METER_MS); measure() } }
    } }

    override fun stop() { scope.launch { release() } }

    override fun close() { scope.launch { release() }.invokeOnCompletion { scope.cancel(); thread.shutdown() } }

    override fun setMuted(muted: Boolean) { scope.launch {
        _state.update { it.copy(muted = muted) }
        // Unmuting is also how a player takes audio back after a phone call ended.
        if (!muted && !focused && foreground && _state.value.active) focused = audio.acquire(_state.value.speakerOn)
        applyMic()
    } }

    override fun setSpeaker(on: Boolean) { scope.launch { _state.update { it.copy(speakerOn = on) }; audio.setSpeaker(on) } }

    override fun refreshPermission() { scope.launch { applyMic() } }

    override fun setForeground(value: Boolean) { scope.launch {
        if (foreground == value) return@launch
        foreground = value
        if (!_state.value.active) return@launch
        focused = if (value) audio.acquire(_state.value.speakerOn) else { audio.release(); false }
        applyMic()
    } }

    private fun release() {
        meter?.cancel(); meter = null
        links.toList().forEach { it.dispose() }
        mic?.dispose(); mic = null
        source?.dispose(); source = null
        factory?.dispose(); factory = null
        device?.release(); device = null
        audio.release(); focused = false
        _state.update { VoiceState(muted = it.muted, speakerOn = it.speakerOn) }
    }

    /** Makes the real microphone and speaker match the state. */
    private fun applyMic() {
        val permitted = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        _state.update { it.copy(micPermitted = permitted, interrupted = it.active && !(focused && foreground)) }
        val s = _state.value
        device?.setSpeakerMute(s.interrupted)
        if (s.micLive && mic == null) {
            val f = engine()
            source = f.createAudioSource(MediaConstraints())
            mic = f.createAudioTrack("mic", source).apply { setEnabled(true) }
        }
        val track = if (s.micLive) mic else null
        links.forEach { it.attach(track) }
    }

    private fun engine(): PeerConnectionFactory = factory ?: run {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app).createInitializationOptions())
        val adm = JavaAudioDeviceModule.builder(app)
            .setUseHardwareAcousticEchoCanceler(JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported())
            .setUseHardwareNoiseSuppressor(JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported())
            .createAudioDeviceModule()
        device = adm
        PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory().also { factory = it }
    }

    // ---- Active speaker --------------------------------------------------------------------------

    private val lastLoud = HashMap<String, Long>()

    private suspend fun measure() {
        val now = System.nanoTime() / 1_000_000
        var self = 0.0
        for (l in links.toList()) {
            val levels = l.levels()
            if (levels.remote > SPEAKING_LEVEL) lastLoud[l.peerId] = now
            self = maxOf(self, levels.local)
        }
        if (_state.value.micLive && self > SPEAKING_LEVEL) lastLoud[VoiceState.SELF] = now
        lastLoud.values.removeAll { now - it > SPEAKING_HOLD_MS }
        val speaking = lastLoud.keys.toSet()
        if (speaking != _state.value.speaking) _state.update { it.copy(speaking = speaking) }
    }

    private class Levels(val remote: Double, val local: Double)

    // ---- Connections -----------------------------------------------------------------------------

    override fun create(peerId: String, onIce: (IceCandidate) -> Unit): PeerLink = Link(peerId, onIce)

    private inner class Link(val peerId: String, private val onIce: (IceCandidate) -> Unit) : PeerLink {
        private val _link = MutableStateFlow(LinkState.CONNECTING)
        override val state: StateFlow<LinkState> = _link.asStateFlow()
        private var pc: PeerConnection? = null
        private var transceiver: RtpTransceiver? = null
        private var closed = false

        private fun open(): PeerConnection {
            check(!closed && _state.value.active) { "call ended" } // a late signal must not reopen the audio device
            pc?.let { return it }
            val servers = buildList {
                if (ice.stunUrls.isNotEmpty()) add(PeerConnection.IceServer.builder(ice.stunUrls).createIceServer())
                if (ice.turnUrls.isNotEmpty()) add(PeerConnection.IceServer.builder(ice.turnUrls)
                    .setUsername(ice.turnUser).setPassword(ice.turnPassword).createIceServer())
            }
            val config = PeerConnection.RTCConfiguration(servers).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            }
            return checkNotNull(engine().createPeerConnection(config, Observer())) { "no peer connection" }.also { pc = it; links += this }
        }

        override suspend fun createOffer(): String = withContext(dispatcher) {
            val c = open()
            // Two-way from the start: the microphone can come and go later without renegotiating.
            transceiver = c.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV))
            attachCurrent()
            val offer = describe { c.createOffer(it, MediaConstraints()) }
            setDescription { c.setLocalDescription(it, offer) }
            offer.description
        }

        override suspend fun createAnswer(offer: String): String = withContext(dispatcher) {
            val c = open()
            setDescription { c.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, offer)) }
            transceiver = c.transceivers.first().also { it.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV }
            attachCurrent()
            val answer = describe { c.createAnswer(it, MediaConstraints()) }
            setDescription { c.setLocalDescription(it, answer) }
            answer.description
        }

        override suspend fun setAnswer(answer: String): Unit = withContext(dispatcher) {
            val c = open()
            setDescription { c.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answer)) }
        }

        override suspend fun addIce(candidate: IceCandidate): Unit = withContext(dispatcher) {
            if (!closed) pc?.addIceCandidate(org.webrtc.IceCandidate(candidate.mid, candidate.line, candidate.sdp))
            Unit
        }

        override fun close() { if (scope.isActive) scope.launch { dispose() } }

        fun dispose() {
            if (closed) return
            closed = true
            links -= this
            transceiver?.sender?.setTrack(null, false); transceiver = null
            pc?.dispose(); pc = null
        }

        private fun attachCurrent() = attach(if (_state.value.micLive) mic else null)
        fun attach(track: AudioTrack?) {
            val sender = transceiver?.sender ?: return
            if (sender.track()?.id() != track?.id()) sender.setTrack(track, false)
        }

        suspend fun levels(): Levels {
            val c = pc ?: return Levels(0.0, 0.0)
            val report = CompletableDeferred<Levels>()
            c.getStats { r ->
                var remote = 0.0; var local = 0.0
                for (s in r.statsMap.values) {
                    val level = (s.members["audioLevel"] as? Number)?.toDouble() ?: continue
                    if (s.type == "inbound-rtp") remote = maxOf(remote, level) else if (s.type == "media-source") local = maxOf(local, level)
                }
                report.complete(Levels(remote, local))
            }
            return kotlinx.coroutines.withTimeoutOrNull(METER_MS) { report.await() } ?: Levels(0.0, 0.0)
        }

        private suspend fun describe(call: (SdpObserver) -> Unit): SessionDescription {
            val done = CompletableDeferred<SessionDescription>()
            call(object : Sdp() {
                override fun onCreateSuccess(sdp: SessionDescription) { done.complete(sdp) }
                override fun onCreateFailure(error: String?) { done.completeExceptionally(IllegalStateException("SDP: $error")) }
            })
            return done.await()
        }

        private suspend fun setDescription(call: (SdpObserver) -> Unit) {
            val done = CompletableDeferred<Unit>()
            call(object : Sdp() {
                override fun onSetSuccess() { done.complete(Unit) }
                override fun onSetFailure(error: String?) { done.completeExceptionally(IllegalStateException("SDP: $error")) }
            })
            done.await()
        }

        private inner class Observer : PeerConnection.Observer {
            override fun onIceCandidate(c: org.webrtc.IceCandidate) = onIce(IceCandidate(c.sdpMid ?: "0", c.sdpMLineIndex, c.sdp))
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
                _link.value = when (s) {
                    PeerConnection.PeerConnectionState.CONNECTED -> LinkState.CONNECTED
                    PeerConnection.PeerConnectionState.DISCONNECTED -> LinkState.INTERRUPTED
                    PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> LinkState.FAILED
                    else -> LinkState.CONNECTING
                }
            }
            override fun onSignalingChange(s: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<out org.webrtc.IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(channel: DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
        }
    }

    private open class Sdp : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetSuccess() = Unit
        override fun onSetFailure(error: String?) = Unit
    }

    private companion object {
        const val TAG = "LudoVoice"
        const val METER_MS = 250L
        const val SPEAKING_LEVEL = 0.02
        const val SPEAKING_HOLD_MS = 700L
    }
}
