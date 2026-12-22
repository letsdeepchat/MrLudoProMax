# MrLudoProMax — Ludo Ultra

An Android board game: Ludo (4-player cross and 6-player hex boards) plus Snakes & Ladders, offline
against bots and friends on one phone, or online in rooms with a voice call. No ads, no purchases, every
mode and theme unlocked. Offline games never use the network; it is used only after you join a room.

## Modules

| Module | Type | What it does |
|---|---|---|
| `:core:engine` | pure Kotlin | Rules reducer for Ludo (Classic, Quick, Rush, Team Up) with the Double-Token **Fortress** rule, Snakes & Ladders (7 layouts), board geometry, JSON codec, replayable match log |
| `:core:ai` | pure Kotlin | Paranoid Expectimax with alpha-beta + Star1 pruning, additive Zobrist transposition table, iterative deepening under an 80 ms budget. Tiers: Casual, Grandmaster (fair dice), Unbeatable (fair rolls plus an exact-number strike on cuttable human pawns, max two sixes in a row: **not fair dice**). Auto-Bot: Casual, capture-first, single use per player per match |
| `:core:session` | pure Kotlin | Match orchestration: bot turns hidden behind the dice animation, auto-move, undo, Rush turn timer, per-action auto-save checkpoints, stats, offline XP/ranks |
| `:core:audio` | pure Kotlin | Procedural synthesiser: 5 sound effect profiles (own recipes per cue) + 6 legacy packs × 19 events, rendered on device (no audio assets) |
| `:core:room` | pure Kotlin | Online rooms: relay protocol, reconnect with jittered backoff, colour rolls, host-run match mirrored to every phone, host handover, voice mesh signalling |
| `:core:voice` | Android | WebRTC audio, microphone, speaker/earpiece and audio focus for the room call |
| `server/` | Node | The relay that room codes connect to ([set-up guide](server/README.md)) |
| Android modules | Android | Room/DataStore, SoundPool + haptics, Compose UI: home, setup, Ludo + hex + Snakes & Ladders boards, audio studio, stats/replay, settings, 9 themes, 12 languages |

## Build & test

```bash
./gradlew test                    # engine, AI, session, synth tests (JDK 17+, no Android SDK needed)
./gradlew :core:ai:benchmark      # AI latency percentiles and head-to-head strength
```

Android modules are included automatically when `ANDROID_HOME` or `local.properties` `sdk.dir` is present
(needs `platforms;android-35`, `platforms;android-36` and `build-tools;35.0.0`).

```bash
./gradlew :app:assembleRelease        # R8-minified APK (~12 MB, mostly WebRTC), debug-signed so it installs for testing
./gradlew :app:testDebugUnitTest      # Robolectric smoke test: walks every screen, lets bots play,
                                      # writes screenshots to app/build/screens/; ShowcaseTest renders
                                      # set-piece boards and the home screen in every theme there too
```

## Online rooms

The relay runs on Render, from the `server/` folder: see [server/README.md](server/README.md). The app takes these
settings from Gradle properties (`-PNAME=value` or `gradle.properties`) or environment variables; CI reads
them from the repository's Actions variables, and the TURN login from Actions secrets.

| Setting | Example | Needed |
|---|---|---|
| `LUDO_ROOM_SERVER_URL` | `wss://mrludopromax.onrender.com` (default) | Only to use another server |
| `LUDO_STUN_URLS` | `stun:stun.l.google.com:19302` (default) | No |
| `LUDO_TURN_URLS` | `turn:turn.example.com:3478,turns:turn.example.com:5349` | For voice on many mobile networks |
| `LUDO_TURN_USERNAME`, `LUDO_TURN_PASSWORD` | fixed login from your TURN provider | With TURN |

Anything built into an APK can be read out of it, so use a TURN login with a usage cap. Without TURN the
game itself still works everywhere; voice may stay silent between two phones that cannot reach each other
directly. Debug builds also accept `ws://` for a relay on your own network.

Each theme carries a `UiPalette` (backdrop gradient, cards, pills, call-to-action) separate from its
board colours; `ThemeContrastTest` fails the build if any theme's menu text or buttons lose contrast.

By default the release build is debug-signed and uses the ID `com.ludoultra`, for testing. For Google Play,
build a bundle with your own upload key, which stays outside this public repository:

```bash
export LUDO_APPLICATION_ID=com.ultraludo.game
export LUDO_KEYSTORE=/path/to/ludo-ultra-upload.p12 LUDO_KEYSTORE_PASSWORD=...   # alias: upload
./gradlew :app:bundleRelease        # app/build/outputs/bundle/release/app-release.aab
```

Raise `versionCode` in `app/build.gradle.kts` for every upload.

CI (`.github/workflows/android.yml`) runs every test and builds the APK on pull requests and `main`.
Every push to `main` (a merged PR) publishes the APK as the GitHub Release `v<versionName>` (notes in `.github/release-notes.md`).
