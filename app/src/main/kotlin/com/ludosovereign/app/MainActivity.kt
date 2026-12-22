package com.ludosovereign.app

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.ludosovereign.data.AppSettings
import com.ludosovereign.data.LanguageStore
import com.ludosovereign.designsystem.BoardThemes
import com.ludosovereign.designsystem.LudoSovereignTheme
import com.ludosovereign.feature.audiostudio.AudioStudioScreen
import com.ludosovereign.feature.board.LudoBoardScreen
import com.ludosovereign.feature.board.LudoBoardViewModel
import com.ludosovereign.feature.board.LudoLaunch
import com.ludosovereign.feature.board.SnlBoardScreen
import com.ludosovereign.feature.board.SnlOnline
import com.ludosovereign.feature.board.SnlViewModel
import com.ludosovereign.feature.home.HomeScreen
import com.ludosovereign.feature.home.SettingsScreen
import com.ludosovereign.feature.room.RoomBar
import com.ludosovereign.feature.room.RoomPanel
import com.ludosovereign.feature.room.RoomViewModel
import com.ludosovereign.feature.room.speakingMembers
import com.ludosovereign.feature.setup.GameType
import com.ludosovereign.feature.setup.SetupResult
import com.ludosovereign.feature.setup.SetupScreen
import com.ludosovereign.feature.stats.ReplayScreen
import com.ludosovereign.feature.stats.StatsScreen
import com.ludosovereign.room.RoomGame
import com.ludosovereign.room.RoomPhase
import com.ludosovereign.session.GameKind
import com.ludosovereign.session.MatchResult
import com.ludosovereign.session.Progression
import com.ludosovereign.session.SessionSettings
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        val tag = LanguageStore.get(newBase)
        if (tag.isEmpty()) return super.attachBaseContext(newBase)
        val config = Configuration(newBase.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val c = container
        setContent {
            val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
            LudoSovereignTheme(BoardThemes.byId(settings.themeId), settings.colorblindPalette) {
                AppNav(settings, onLanguage = { tag -> LanguageStore.set(this, tag); recreate() })
            }
        }
    }

    @Composable
    private fun AppNav(settings: AppSettings, onLanguage: (String) -> Unit) {
        val c = container
        val nav = rememberNavController()
        val scope = rememberCoroutineScope()
        val update: ((AppSettings) -> AppSettings) -> Unit = { f -> scope.launch { c.settings.update(f) } }
        val defaultName = stringResource(R.string.default_profile)
        val profiles by c.profiles.observeProfiles().collectAsStateWithLifecycle(emptyList())
        LaunchedEffect(Unit) {
            val p = c.profiles.ensureDefaultProfile(defaultName)
            if (settings.activeProfileId < 0) c.settings.update { it.copy(activeProfileId = p.id) }
        }
        val activeProfile = profiles.firstOrNull { it.id == settings.activeProfileId } ?: profiles.firstOrNull()
        val sessionSettings = { fast: Boolean, undo: Boolean ->
            SessionSettings(
                autoMove = settings.autoMove,
                undoEnabled = undo,
                rollAnimationMs = (380 / settings.animationSpeed).toLong(),
                moveAnimationMs = (350 / settings.animationSpeed).toLong(),
                fastAnimations = fast,
                animationSpeed = settings.animationSpeed,
                guaranteedSixes = true,
            )
        }
        var undoForMatch by remember { mutableStateOf(false) }
        var fastForMatch by remember { mutableStateOf(false) }

        val roomVm: RoomViewModel = viewModel(factory = RoomViewModel.Factory(c.roomPrefs, c.roomServer, c.roomTransports, c.voiceCall,
            onUnexpected = { Log.e("LudoRoom", "unexpected room failure", it) }))
        val room by roomVm.state.collectAsStateWithLifecycle()
        val roomFrame by roomVm.room.frame.collectAsStateWithLifecycle()
        val voice by roomVm.voiceState.collectAsStateWithLifecycle()
        val roomSettings by roomVm.settings.collectAsStateWithLifecycle()
        // The typed username, else a profile the player renamed; the stock "Player" is not a name.
        val username = roomSettings.displayName.ifBlank { activeProfile?.name?.takeIf { it != defaultName }.orEmpty() }
        LaunchedEffect(username) { if (username.isNotBlank() && roomSettings.displayName.isBlank()) roomVm.setName(username) }
        LaunchedEffect(settings.animationSpeed) { roomVm.room.hostSpeed = settings.animationSpeed }
        // Out of the app means out of earshot: microphone, playback and audio focus all stop.
        LifecycleStartEffect(roomVm) { roomVm.setForeground(true); onStopOrDispose { roomVm.setForeground(false) } }

        // Every phone in the room moves to the board when a match starts and back when the host ends it.
        val onlineMatch = roomFrame?.matchId?.takeIf { room.lobby.phase == RoomPhase.PLAYING && it == room.lobby.matchId }
        fun openBoard() {
            val route = if (room.lobby.game == RoomGame.LUDO) "room/ludo" else "room/snl"
            nav.navigate("$route/$onlineMatch") { popUpTo("home"); launchSingleTop = true }
        }
        fun backToRoom() {
            if (nav.currentDestination?.route?.startsWith("room/") != true) return
            nav.navigate("setup/" + if (room.lobby.game == RoomGame.LUDO) "LUDO" else "SNAKES") { popUpTo("home") }
        }
        var openedMatch by rememberSaveable { mutableStateOf<Int?>(null) }
        LaunchedEffect(onlineMatch, room.inRoom) {
            if (onlineMatch != null && onlineMatch != openedMatch) { openedMatch = onlineMatch; openBoard() }
            else if (onlineMatch == null) { openedMatch = null; backToRoom() }
        }
        val speaking = speakingMembers(room, voice).mapTo(HashSet()) { room.lobby.playerOf(it) } - -1

        Column(Modifier.fillMaxSize()) {
        if (room.inRoom) RoomBar(roomVm, Modifier.statusBarsPadding())
        NavHost(nav, startDestination = "home", modifier = Modifier.weight(1f)
            .then(if (room.inRoom) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier)) {
            composable("home") {
                val slots by c.saves.observeSlots().collectAsStateWithLifecycle(emptyList())
                HomeScreen(
                    slots = slots,
                    profileName = username.ifBlank { defaultName },
                    rankName = Progression.rankFor(activeProfile?.xp ?: 0).title,
                    onResume = { slot ->
                        scope.launch {
                            val cp = c.saves.load(slot) ?: return@launch
                            if (slot != 0) c.saves.save(0, cp) // resumed slot becomes the live auto-save
                            if (cp.kind == GameKind.LUDO) {
                                c.pendingLudo = LudoLaunch.Resume(cp); undoForMatch = false; nav.navigate("ludo")
                            } else {
                                c.pendingSnl = SnlViewModel.resume(cp); nav.navigate("snl")
                            }
                        }
                    },
                    onDeleteSlot = { slot -> scope.launch { c.saves.clear(slot) } },
                    onPlayLudo = { nav.navigate("setup/LUDO") },
                    onPlaySnakes = { nav.navigate("setup/SNAKES") },
                    onStats = { nav.navigate("stats") },
                    onAudio = { nav.navigate("audio") },
                    onSettings = { nav.navigate("settings") },
                )
            }
            composable("setup/{type}") { entry ->
                val type = GameType.valueOf(entry.arguments?.getString("type") ?: "LUDO")
                SetupScreen(
                    initialType = type,
                    profileName = username,
                    onProfileName = { name ->
                        roomVm.setName(name)
                        activeProfile?.let { p -> scope.launch { c.profiles.rename(p.id, name.ifBlank { defaultName }, p.colorIndex) } }
                    },
                    roomPanel = { t -> RoomPanel(roomVm, if (t == GameType.LUDO) RoomGame.LUDO else RoomGame.SNAKES, onOpenBoard = ::openBoard) },
                    inRoom = room.inRoom,
                    profileId = activeProfile?.id,
                    themeId = settings.themeId,
                    onThemeChange = { id -> update { it.copy(themeId = id) } },
                    undoDefault = settings.undoInPassAndPlay,
                    onBack = { nav.popBackStack() },
                    onStart = { r ->
                        when (r) {
                            is SetupResult.Ludo -> {
                                c.pendingLudo = LudoLaunch.New(r.config); undoForMatch = r.undo
                                fastForMatch = r.fast
                                nav.navigate("ludo") { popUpTo("home") }
                            }
                            is SetupResult.Snakes -> { c.pendingSnl = r.state; nav.navigate("snl") { popUpTo("home") } }
                        }
                    },
                )
            }
            composable("ludo") {
                val launch = remember { c.pendingLudo } ?: run { nav.popBackStack(); return@composable }
                val vm: LudoBoardViewModel = viewModel(
                    factory = LudoBoardViewModel.Factory(launch, sessionSettings(fastForMatch, undoForMatch), c.saves, c.history, c.feedback),
                )
                // The Settings slider applies live, even mid-match (Settings opens on top of the board).
                LaunchedEffect(settings.animationSpeed) { vm.setAnimationSpeed(settings.animationSpeed) }
                LudoBoardScreen(vm, undoForMatch, onExit = { nav.popBackStack("home", inclusive = false) },
                    onAudio = { nav.navigate("audio") }, onSettings = { nav.navigate("settings") })
            }
            composable("room/ludo/{match}") { entry ->
                val launch = remember(entry) { roomVm.room.ludoMatch()?.let { LudoLaunch.Online(it, it.me, activeProfile?.id) } }
                    ?: run { LaunchedEffect(Unit) { nav.popBackStack("home", inclusive = false) }; return@composable }
                val vm: LudoBoardViewModel = viewModel(factory = LudoBoardViewModel.Factory(launch, sessionSettings(false, false), c.saves, c.history, c.feedback))
                val over = vm.ui.collectAsStateWithLifecycle().value.result != null
                LudoBoardScreen(vm, undoAllowed = false, online = true, speaking = speaking,
                    // After the match the host reopens the lobby for everyone; leaving mid-match leaves the room.
                    onExit = { if (!over) { roomVm.leave(); nav.popBackStack("home", inclusive = false) } else { roomVm.room.backToLobby(); backToRoom() } },
                    onAudio = { nav.navigate("audio") }, onSettings = { nav.navigate("settings") })
            }
            composable("room/snl/{match}") { entry ->
                val online = remember(entry) { roomVm.room.snakesMatch()?.let { SnlOnline(it, it.me, activeProfile?.id) } }
                    ?: run { LaunchedEffect(Unit) { nav.popBackStack("home", inclusive = false) }; return@composable }
                val vm: SnlViewModel = viewModel(factory = SnlViewModel.Factory(null, sessionSettings(false, false), c.saves, c.history, c.feedback, online))
                val over = vm.ui.collectAsStateWithLifecycle().value.result != null
                SnlBoardScreen(vm, online = true, speaking = speaking,
                    onExit = { if (!over) { roomVm.leave(); nav.popBackStack("home", inclusive = false) } else { roomVm.room.backToLobby(); backToRoom() } })
            }
            composable("snl") {
                val initial = remember { c.pendingSnl } ?: run { nav.popBackStack(); return@composable }
                val vm: SnlViewModel = viewModel(factory = SnlViewModel.Factory(initial, sessionSettings(false, false), c.saves, c.history, c.feedback))
                SnlBoardScreen(vm, onExit = { nav.popBackStack("home", inclusive = false) })
            }
            composable("stats") {
                val history by c.history.observeHistory().collectAsStateWithLifecycle(emptyList())
                val pid = activeProfile?.id ?: -1L
                val stats by remember(pid) { if (pid >= 0) c.profiles.observeStats(pid) else flowOf(null) }.collectAsStateWithLifecycle(null)
                StatsScreen(
                    profiles = profiles, activeProfileId = pid, stats = stats, history = history,
                    onSelectProfile = { id -> update { it.copy(activeProfileId = id) } },
                    onCreateProfile = { name -> scope.launch { val id = c.profiles.create(name, profiles.size % 6); c.settings.update { it.copy(activeProfileId = id) } } },
                    onOpenReplay = { id -> nav.navigate("replay/$id") },
                    onBack = { nav.popBackStack() },
                )
            }
            composable("replay/{id}") { entry ->
                val id = entry.arguments?.getString("id")?.toLongOrNull() ?: -1L
                var result by remember { mutableStateOf<MatchResult?>(null) }
                LaunchedEffect(id) { result = c.history.result(id) }
                result?.log?.let { ReplayScreen(it, onBack = { nav.popBackStack() }) }
            }
            composable("audio") {
                AudioStudioScreen(settings, update, onPreview = { pack, e ->
                    if (pack != c.sound.packId) c.sound.selectPack(pack)
                    c.sound.play(e, pack); c.haptics.perform(e)
                }, onBack = { nav.popBackStack() })
            }
            composable("settings") {
                SettingsScreen(
                    themeId = settings.themeId, colorblind = settings.colorblindPalette, autoMove = settings.autoMove,
                    animationSpeed = settings.animationSpeed, language = LanguageStore.get(this@MainActivity),
                    onTheme = { id -> update { it.copy(themeId = id) } },
                    onColorblind = { v -> update { it.copy(colorblindPalette = v) } },
                    onAutoMove = { v -> update { it.copy(autoMove = v) } },
                    onAnimationSpeed = { v -> update { it.copy(animationSpeed = v) } },
                    onLanguage = onLanguage,
                    onBack = { nav.popBackStack() },
                )
            }
        }
        }
    }
}
