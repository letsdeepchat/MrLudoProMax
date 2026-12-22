package com.ludosovereign.feature.room

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ludosovereign.designsystem.EarpieceIcon
import com.ludosovereign.designsystem.LocalBoardTheme
import com.ludosovereign.designsystem.MicIcon
import com.ludosovereign.designsystem.MicOffIcon
import com.ludosovereign.designsystem.SpeakerIcon
import com.ludosovereign.room.LinkState
import com.ludosovereign.room.RoomStatus
import com.ludosovereign.room.RoomUiState
import com.ludosovereign.voice.VoiceState

private val TALKING = Color(0xFF2ECC71)

/** Ids of everyone talking right now, with this phone under its own member id. */
fun speakingMembers(room: RoomUiState, voice: VoiceState): Set<String> =
    voice.speaking.mapTo(HashSet()) { if (it == VoiceState.SELF) room.selfId else it }

/** Slim call strip shown on every screen while in a room: mic, speaker, who is talking, and the people list. */
@Composable
fun RoomBar(vm: RoomViewModel, modifier: Modifier = Modifier) {
    val s by vm.state.collectAsStateWithLifecycle()
    val v by vm.voiceState.collectAsStateWithLifecycle()
    val ui = LocalBoardTheme.current.ui
    val activity = LocalContext.current as? Activity
    var people by rememberSaveable { mutableStateOf(false) }
    var blocked by rememberSaveable { mutableStateOf(false) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.permissionAnswered()
        // Android stops showing the prompt after repeated refusals; only Settings can undo that.
        blocked = !granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
        if (granted) vm.setMuted(false)
    }
    val speaking = speakingMembers(s, v)

    Column(modifier.background(ui.pill)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (!v.micPermitted) askMic.launch(Manifest.permission.RECORD_AUDIO) else vm.setMuted(v.micLive) }) {
                Icon(if (v.micLive) MicIcon else MicOffIcon, stringResource(if (v.micLive) R.string.mute else R.string.unmute),
                    tint = if (v.micLive) (if (s.selfId in speaking) TALKING else ui.onPill) else MaterialTheme.colorScheme.error)
            }
            IconButton(onClick = { vm.setSpeaker(!v.speakerOn) }) {
                Icon(if (v.speakerOn) SpeakerIcon else EarpieceIcon, stringResource(if (v.speakerOn) R.string.speaker_off else R.string.speaker_on), tint = ui.onPill)
            }
            val talkers = s.members.filter { it.id in speaking && it.id != s.selfId }.joinToString { it.name }
            val status = when {
                s.status == RoomStatus.RECONNECTING -> stringResource(R.string.reconnecting)
                v.interrupted -> stringResource(R.string.audio_busy)
                else -> talkers.ifEmpty { s.code }
            }
            Text(status, Modifier.weight(1f).padding(horizontal = 6.dp), color = if (talkers.isNotEmpty() && !v.interrupted) TALKING else ui.onPill,
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val label = stringResource(R.string.people_on_call, s.members.size)
            Row(Modifier.heightIn(min = 48.dp).clickable { people = true }.padding(horizontal = 12.dp).semantics { contentDescription = label },
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Person, null, tint = ui.onPill)
                Text("${s.members.size}", color = ui.onPill, fontWeight = FontWeight.Bold)
            }
        }
        if (blocked && !v.micPermitted) Row(Modifier.padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mic_blocked), Modifier.weight(1f), color = ui.onPill, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { activity?.openAppSettings() }) { Text(stringResource(R.string.allow)) }
        }
    }
    if (people) PeopleSheet(vm, s, speaking, onClose = { people = false })
}

private fun Activity.openAppSettings() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeopleSheet(vm: RoomViewModel, s: RoomUiState, speaking: Set<String>, onClose: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { PeopleList(vm, s, speaking, onClose) }
}

@Composable
private fun PeopleList(vm: RoomViewModel, s: RoomUiState, speaking: Set<String>, onClose: () -> Unit) {
    val links by vm.links.collectAsStateWithLifecycle()
    val watching = s.spectators.mapTo(HashSet()) { it.id }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.people_on_call, s.members.size), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        for (m in s.members) {
            val talking = m.id in speaking
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                    .border(if (talking) 3.dp else 1.dp, if (talking) TALKING else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Text(m.name.take(1).uppercase(), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Column(Modifier.weight(1f)) {
                    Text(tagged(m.name, m.id, s), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    val note = when {
                        !m.connected -> stringResource(R.string.reconnecting)
                        m.id != s.selfId && links[m.id] != LinkState.CONNECTED -> stringResource(R.string.connecting_voice)
                        m.id in watching -> stringResource(R.string.watching)
                        else -> null
                    }
                    if (note != null) Text(note, style = MaterialTheme.typography.bodySmall)
                }
                val live = m.id in s.liveMics
                Icon(if (live) MicIcon else MicOffIcon, null, tint = if (talking) TALKING else MaterialTheme.colorScheme.onSurface.copy(alpha = if (live) 0.9f else 0.4f))
            }
        }
        TextButton(onClick = { onClose(); vm.leave() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.leave_room), color = MaterialTheme.colorScheme.error) }
    }
}
