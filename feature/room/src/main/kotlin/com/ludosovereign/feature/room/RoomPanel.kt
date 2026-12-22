package com.ludosovereign.feature.room

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ludosovereign.data.RoomPreferences
import com.ludosovereign.designsystem.CtaButton
import com.ludosovereign.designsystem.LabeledSwitch
import com.ludosovereign.designsystem.LocalBoardTheme
import com.ludosovereign.designsystem.LocalColorblind
import com.ludosovereign.designsystem.PaletteCard
import com.ludosovereign.designsystem.PodDice
import com.ludosovereign.designsystem.darken
import com.ludosovereign.designsystem.tokenColor
import com.ludosovereign.engine.BoardTopology
import com.ludosovereign.engine.snl.SnlLayouts
import com.ludosovereign.room.Lobby
import com.ludosovereign.room.RoomCode
import com.ludosovereign.room.RoomError
import com.ludosovereign.room.RoomGame
import com.ludosovereign.room.RoomPhase
import com.ludosovereign.room.RoomStatus
import com.ludosovereign.room.RoomUiState
import com.ludosovereign.room.Seat
import kotlinx.coroutines.delay

/** Room entry and, once inside, the lobby. Sits at the top of the match setup screen. */
@Composable
fun RoomPanel(vm: RoomViewModel, game: RoomGame, onOpenBoard: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    PaletteCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.inRoom) LobbyContent(vm, s, onOpenBoard) else EntryContent(vm, s, game)
        }
    }
}

@Composable
private fun EntryContent(vm: RoomViewModel, s: RoomUiState, game: RoomGame) {
    val saved by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var code by rememberSaveable(saved.lastCode) { mutableStateOf(saved.lastCode) }
    var pending by remember { mutableStateOf<Boolean?>(null) }
    val connecting = s.status == RoomStatus.CONNECTING
    // Whatever the answer, the player still joins: without the microphone they can listen.
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.permissionAnswered()
        pending?.let { vm.join(code, it, game) }
        pending = null
    }
    fun enter(create: Boolean) {
        if (connecting) return
        if (saved.displayName.isBlank() || context.hasMic()) vm.join(code, create, game)
        else { pending = create; askMic.launch(Manifest.permission.RECORD_AUDIO) }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.room_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
            maxLines = 2, modifier = Modifier.weight(1f))
        if (!connecting) TextButton(onClick = { enter(true) }) { Text(stringResource(R.string.create_share)) }
    }
    if (connecting) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
            Text(stringResource(R.string.connecting), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::leave) { Text(stringResource(R.string.cancel)) }
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            code, { code = it.take(RoomCode.MAX_LENGTH) }, Modifier.weight(1f), singleLine = true,
            placeholder = { Text(stringResource(R.string.room_code_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            isError = s.error == RoomError.BAD_CODE,
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { enter(false) }),
        )
        Button(onClick = { enter(false) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.join_room), maxLines = 1) }
    }
    // The name is asked for only until the player has one; later it is the first row of the player list below.
    var askName by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(s.error) { if (s.error == RoomError.BAD_NAME) askName = true }
    if (askName) SavedField(saved.displayName, R.string.your_name, RoomPreferences.MAX_NAME, vm::setName, KeyboardCapitalization.Words)
    var askServer by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(s.error) { if (s.error == RoomError.NOT_CONFIGURED) askServer = true }
    if (askServer || (!vm.hasBuiltInServer && saved.serverUrl.isNotBlank() && s.error != null))
        SavedField(saved.serverUrl, R.string.server_address, 200, vm::setServer, KeyboardCapitalization.None, KeyboardType.Uri)
    ErrorText(s.error)
}

/** A text field that saves itself on every change. */
@Composable
private fun SavedField(value: String, label: Int, max: Int, onSave: (String) -> Unit, caps: KeyboardCapitalization, type: KeyboardType = KeyboardType.Text) {
    var text by rememberSaveable { mutableStateOf(value) }
    OutlinedTextField(text, { text = it.take(max); onSave(text) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(caps, keyboardType = type, imeAction = ImeAction.Done))
}

@Composable
private fun ErrorText(error: RoomError?) {
    if (error == null) return
    Text(errorText(error), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
internal fun errorText(e: RoomError): String = stringResource(when (e) {
    RoomError.NOT_CONFIGURED -> R.string.err_not_configured
    RoomError.BAD_CODE -> R.string.err_bad_code
    RoomError.BAD_NAME -> R.string.err_bad_name
    RoomError.ROOM_FULL -> R.string.err_room_full
    RoomError.ROOM_EXISTS -> R.string.err_room_exists
    RoomError.VERSION_MISMATCH -> R.string.err_version
    RoomError.SERVER_BUSY -> R.string.err_busy
    RoomError.TIMEOUT -> R.string.err_timeout
    RoomError.NETWORK -> R.string.err_network
    RoomError.CONNECTION_LOST -> R.string.err_lost
    RoomError.REPLACED -> R.string.err_replaced
    RoomError.NOT_CONFIRMED -> R.string.err_not_confirmed
    RoomError.INTERNAL -> R.string.err_internal
})

@Composable
internal fun colorName(index: Int): String = stringResource(when (index) {
    0 -> R.string.color_red
    1 -> R.string.color_green
    2 -> R.string.color_yellow
    3 -> R.string.color_blue
    4 -> R.string.color_purple
    else -> R.string.color_orange
})

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LobbyContent(vm: RoomViewModel, s: RoomUiState, onOpenBoard: () -> Unit) {
    val lobby = s.lobby
    val room = vm.room
    val context = LocalContext.current
    val invite = stringResource(R.string.share_text, s.code)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(s.code, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        IconButton(onClick = { context.share(invite) }) { Icon(Icons.Filled.Share, stringResource(R.string.share)) }
        TextButton(onClick = vm::leave) { Text(stringResource(R.string.leave_room)) }
    }
    if (s.status == RoomStatus.RECONNECTING) Text(stringResource(R.string.reconnecting), color = MaterialTheme.colorScheme.error)
    ErrorText(s.error)

    if (lobby.phase == RoomPhase.PLAYING) {
        CtaButton(stringResource(R.string.open_board), onOpenBoard, Modifier.fillMaxWidth(), icon = Icons.Filled.PlayArrow)
        return
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        @Composable fun option(text: String, selected: Boolean, onClick: () -> Unit) {
            // Guests see what the host picked; only the host can change it.
            if (s.isHost || selected) FilterChip(selected, onClick = { if (s.isHost && !selected) onClick() }, label = { Text(text) })
        }
        option("Ludo", lobby.game == RoomGame.LUDO) { room.configure(game = RoomGame.LUDO) }
        option(stringResource(R.string.snakes_ladders), lobby.game == RoomGame.SNAKES) { room.configure(game = RoomGame.SNAKES) }
        if (lobby.game == RoomGame.LUDO) {
            option("Classic 4", lobby.topology == BoardTopology.CLASSIC_4) { room.configure(topology = BoardTopology.CLASSIC_4) }
            option("Hex 6", lobby.topology == BoardTopology.HEX_6) { room.configure(topology = BoardTopology.HEX_6) }
        } else SnlLayouts.ALL.forEach { l -> option(l.displayName, lobby.layoutId == l.id) { room.configure(layoutId = l.id) } }
    }

    for (seat in lobby.seats) SeatRow(seat, s)
    val mine = lobby.seatOf(s.selfId)
    if (mine != null && mine.face == 0) Button(onClick = room::rollColor, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.roll_for_color), fontWeight = FontWeight.Bold)
    }
    if (s.spectators.isNotEmpty()) Text("${stringResource(R.string.watching)}: ${s.spectators.joinToString { it.name }}",
        style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (mine != null) { if (s.members.size > 1) TextButton(onClick = room::stand) { Text(stringResource(R.string.watch_instead)) } }
    else if (lobby.seats.size < lobby.capacity) FilledTonalButton(onClick = room::sit) { Text(stringResource(R.string.take_seat)) }

    if (s.isHost) {
        LabeledSwitch(stringResource(R.string.fill_bots), lobby.fillBots, room::setFillBots)
        val ready = Lobby.canStart(lobby)
        if (!ready) Text(stringResource(R.string.need_two), style = MaterialTheme.typography.bodySmall)
        CtaButton(stringResource(R.string.start_match), room::startMatch, Modifier.fillMaxWidth(), icon = Icons.Filled.PlayArrow, enabled = ready)
    } else {
        val host = s.members.firstOrNull { it.id == s.hostId }?.name.orEmpty()
        Text(stringResource(R.string.wait_host, host), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One player: their colour die (it tumbles on every phone when they roll), name and colour. */
@Composable
private fun SeatRow(seat: Seat, s: RoomUiState) {
    val theme = LocalBoardTheme.current
    val color = if (seat.face > 0) theme.tokenColor(seat.color, LocalColorblind.current) else null
    var shown by remember { mutableStateOf(seat.face) }
    LaunchedEffect(seat.face) { if (seat.face != 0 && shown == 0) delay(COLOR_ROLL_MS); shown = seat.face }
    val rolling = seat.face != 0 && shown == 0
    val settled = if (rolling) null else color
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(42.dp).background(settled ?: MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .border(2.dp, (settled ?: MaterialTheme.colorScheme.outline).darken(0.2f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            if (seat.face > 0) PodDice(seat.face, rolling, Modifier.size(34.dp), rollMs = COLOR_ROLL_MS, enabled = false, accent = theme.accent,
                contentDescription = "Colour die ${seat.face}")
        }
        Column(Modifier.weight(1f)) {
            Text(tagged(seat.name, seat.memberId, s), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (settled != null) colorName(seat.color) else stringResource(R.string.not_rolled), style = MaterialTheme.typography.bodySmall)
        }
        if (s.members.none { it.id == seat.memberId && it.connected }) Text("…", color = MaterialTheme.colorScheme.error)
    }
}

private const val COLOR_ROLL_MS = 700L

/** "Asha · You · Host" */
@Composable
internal fun tagged(name: String, memberId: String, s: RoomUiState): String =
    listOfNotNull(name, stringResource(R.string.you).takeIf { memberId == s.selfId }, stringResource(R.string.host).takeIf { memberId == s.hostId })
        .joinToString(" · ")

internal fun Context.hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun Context.share(text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(send, null))
}
