package com.ludosovereign.feature.room

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ludosovereign.data.RoomPreferences
import com.ludosovereign.data.RoomSettings
import com.ludosovereign.room.LinkState
import com.ludosovereign.room.RoomCode
import com.ludosovereign.room.RoomController
import com.ludosovereign.room.RoomGame
import com.ludosovereign.room.RoomIdentity
import com.ludosovereign.room.RoomStatus
import com.ludosovereign.room.RoomTransportFactory
import com.ludosovereign.room.RoomUiState
import com.ludosovereign.voice.VoiceCall
import com.ludosovereign.voice.VoiceState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Ties the room, the voice call and the saved choices together. Scoped to the activity, so a room
 * survives moving between setup and board, and [onCleared] ends it when the app is really closed.
 */
class RoomViewModel(
    private val prefs: RoomPreferences,
    private val defaultServer: String,
    transports: RoomTransportFactory,
    private val voice: VoiceCall,
    onUnexpected: (Throwable) -> Unit,
) : ViewModel() {
    val room = RoomController(transports, voice, onUnexpected = onUnexpected)
    val state: StateFlow<RoomUiState> = room.state
    val voiceState: StateFlow<VoiceState> = voice.state
    val links: StateFlow<Map<String, LinkState>> = room.links
    val settings: StateFlow<RoomSettings> = prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, RoomSettings())
    val hasBuiltInServer: Boolean get() = defaultServer.isNotBlank()

    init {
        viewModelScope.launch {
            room.state.map { it.status }.distinctUntilChanged().collect { if (it == RoomStatus.IDLE) voice.stop() }
        }
        viewModelScope.launch {
            voice.state.map { it.micLive }.distinctUntilChanged().collect(room::setMicLive)
        }
    }

    fun join(code: String, create: Boolean, game: RoomGame) {
        viewModelScope.launch {
            prefs.update { it } // edits run in order, so a name typed a moment ago is stored before we read it
            val s = prefs.settings.first()
            // "Create" without a code makes one up; a typed code is used as it is.
            val wanted = if (create && code.isBlank()) RoomCode.random(Random.Default) else RoomCode.normalize(code)
            if (RoomCode.isValid(wanted)) prefs.update { it.copy(lastCode = wanted) }
            val (id, token) = prefs.identity()
            // The call takes the audio only once the request is one that can succeed.
            val server = s.serverUrl.ifBlank { defaultServer }
            if (server.isNotBlank() && s.displayName.isNotBlank() && RoomCode.isValid(wanted)) voice.start(s.startMuted, s.speakerOn)
            room.join(server, wanted, s.displayName, RoomIdentity(id, token), create, game)
        }
    }

    fun leave() = room.leave()
    fun setName(name: String) { viewModelScope.launch { prefs.update { it.copy(displayName = name) } } }
    fun setServer(url: String) { viewModelScope.launch { prefs.update { it.copy(serverUrl = url) } } }
    fun setMuted(muted: Boolean) { voice.setMuted(muted); viewModelScope.launch { prefs.update { it.copy(startMuted = muted) } } }
    fun setSpeaker(on: Boolean) { voice.setSpeaker(on); viewModelScope.launch { prefs.update { it.copy(speakerOn = on) } } }
    fun permissionAnswered() = voice.refreshPermission()
    fun setForeground(value: Boolean) = voice.setForeground(value)

    override fun onCleared() {
        room.close() // says goodbye to the relay and drops every voice link
        voice.close() // releases the microphone, audio focus and the audio thread
    }

    class Factory(
        private val prefs: RoomPreferences, private val defaultServer: String,
        private val transports: RoomTransportFactory, private val voice: () -> VoiceCall, private val onUnexpected: (Throwable) -> Unit,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = RoomViewModel(prefs, defaultServer, transports, voice(), onUnexpected) as T
    }
}
