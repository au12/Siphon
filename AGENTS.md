# Siphon — notes for agents

Siphon downloads movies and shows from a Plex server for offline playback, and plays them, on iPhone,
iPad, Mac and Android. **The one goal: a download that says it's ready always plays, with no signal.**
Everything else (speed, looks, features) comes after that.

Read this before changing anything. `docs/development.md` has the build commands.

## Layout

| Path | What |
|---|---|
| `spec/` | The shared rules as an executable Python reference (`reference.py`) plus JSON fixtures. The Swift and Kotlin cores must reproduce every case exactly. |
| `apps/apple/Packages/SiphonCore` | Swift core: models, playback checks, download plans, size estimates, Plex parsing, formatting. Builds and tests on Linux. |
| `apps/apple/Siphon` | The SwiftUI app shared by iPhone, iPad and Mac (`project.yml`, XcodeGen). |
| `apps/android/core` | Kotlin core: the same as SiphonCore. Plain JVM, tested with `gradle :core:test`. |
| `apps/android/app` | The Jetpack Compose app. |
| `brand/` | Icon sources. `icon.png` at the root is the 512 px export. |
| `mock/` | A fake Plex server for tests and screenshots. |

## Settled decisions

- **Free, MIT, no in-app purchases, no analytics, no accounts of ours.** Every theme is free. Siphon talks only to plex.tv and the user's servers.
- **Plex Pass.** Converting downloads uses Plex's own Downloads queue, which needs Plex Pass (see `docs/plex-pass.md`). The app says so plainly wherever a conversion is offered and falls back to downloading the original. Never use the streaming transcoder to get around the entitlement.
- **Sizes are estimates until the file exists.** The estimate formula lives in `spec/reference.py`. Change it there first, regenerate the expectations (`python3 spec/reference.py --write`), then port the change to Swift and Kotlin until both test suites pass. Never hand-edit `spec/cases.json`.
- **Arithmetic must match bit for bit** across Python, Swift and Kotlin: use the helpers `rnd`, `round100`, `pow075` and integer bytes. No `pow(x, 0.75)`, no `Double.rounded()`.
- **"Original" means a file that plays.** If the original can't play properly on this device, the plan converts (or remuxes) at similar quality. Shown to the user as one sentence (`Format.explanation`).
- **Verification before "Ready".** A download is ready only after its size matches, its container signature is right, and a test decode at 0 %, 50 % and 95 % succeeds on the engine that will play it. A failed check re-downloads the bad range or offers a conversion; it never shows Ready.
- **Two players, chosen per file.** mpv (MPVKit on Apple, libmpv on Android) plays anything; the native player (AVPlayer, ExoPlayer) is used when it can play the file with hardware decoding and the chosen subtitles, because it brings picture-in-picture, AirPlay and lower battery use. Settings can force either.
- **Checks never call a good file broken.** Checks run one at a time. A failed check in the native player runs again after 3 s, then in mpv; if mpv passes, the download is Ready with engine mpv. An mpv check that only timed out or stalled runs once more. Size, signature, missing-track and truncation failures fail straight away (one re-download follows).
- **Sidecar subtitle files on the native player are drawn by Siphon** (AVPlayer can't load them; on ExoPlayer it keeps styling and timing the same as mpv), sized from the picture's height, not the screen's.
- **Artwork and subtitle files** are saved piece by piece as they arrive, a subtitle file is tried three times, and `repairExtras` fetches what's still missing at launch.
- **Keep-downloaded rules** never remove a ready unwatched download, a download the person added, or what's playing.
- **Android 14+ downloads run as user-initiated data transfer jobs** (no daily time cap; the system waits for Wi-Fi or a charger). Older versions use the dataSync foreground service.
- **Android's libmpv stays the GPL-3.0 build** (`dev.jdtech.mpv:libmpv`, built from mpv-android's scripts with `--enable-gpl --enable-version3`); Adam decided against an LGPL rebuild (2026-12-19). Siphon's own code stays MIT. mpv-android itself isn't an option: its `MPVLib` is a single global object, and Siphon runs several mpv instances at once (player, checker, music).
- **mpv on Android** gets a fonts config folder (fonts.conf plus `subfont.ttf`), and starts with `vo=null`, loading the file once the surface exists (or after 3 s), because mpv gives up on the picture for the whole file if the surface isn't there.
- **Streaming never becomes a download.** A stream plays the original (direct play, token in the URL, never logged) or Plex's transcoder as HLS; a seek in a conversion starts a new session at that point (as Plex's apps do), and every session is stopped when it ends. Downloads still convert only through the Downloads queue.
- **Streaming qualities** come from `spec/presets.json` ("streaming"), with one setting each for home (`lan`, including tailnet addresses), away and cellular. A conversion leaves the file's own subtitles out; subtitle files are fetched and drawn by Siphon, offset by the stream's start point.
- **Remembered tracks** are kept per server and show (or movie) in Application Support/track-memory.json, chosen with `TrackPicker` (spec `pick_tracks`), on both players.
- **Plex Home profiles**: switching keeps the signed-in account's token in the Keychain to switch from; a download records the profile (`accountId`) that made it, and watch state syncs only for the current profile's downloads (and older ones without a profile).
- **Open in another app** is for downloaded files only: a stream's address carries the Plex token.
- **Music is built but switched off** (`Features.music`) until 0.4.0: no music libraries, music search rows, audio playlists or now-playing bar in the apps.
- **0.3.0 is Apple only** (Adam, 2026-12-19). The Android v0.3 work in progress lives on the `android-04` branch and ships in 0.4.0 with music.
- **Sign-in** uses Plex's PIN flow and the long-lived account token, kept in the Keychain / EncryptedSharedPreferences. Plex's newer JWT device tokens are on the roadmap; they expire every 7 days and would break watch-state sync on long trips.
- **Network.** Plain http only to home-network and tailnet addresses (`NetworkPolicy.isPrivate`); everything else is https. System certificate authorities only.
- **Bundle ID** `com.au12.siphon` on every platform; iOS and Mac are one universal purchase. Minimum iOS/iPadOS 18, macOS 15, Android 10 (API 29).
- **No Liquid Glass.** Built with Xcode 26 and `UIDesignRequiresCompatibility = YES`; the chrome is our own flat Forest theme.
- **Reorder by dragging** (download queue), never Move up/down buttons.
- **Transfers (Apple).** While the app is open, chunks use an ordinary URLSession; going to the background cancels those and re-queues the missing chunks on the background session (`TransferService.session`). The background daemon refuses unsigned builds and adds delay, which the first simulator run showed. Every retry waits in the app too, never only through `earliestBeginDate`.
- **Storage**: downloads live in Application Support (Apple, excluded from iCloud backup) and app-specific external storage (Android). The offline library is JSON written atomically; the chunk manifest is the source of truth for partial files.

## Testing without devices

- `screens.yml` (by hand) runs the iPhone and iPad apps in the simulator against `mock/server.py`, queues a download in each quality (`-demoQueue YES`), and pushes screenshots plus the app's debug log to the `app-screens` branch. Read the log there: it is the end-to-end check of sign-in, conversions, transfers and the playback check. Clone that branch to read it (`git clone --branch app-screens --depth 1`).
- Demo mode is only on when the environment has `SIPHON_DEMO=<mock url>` (Apple) or a debug build gets `--es demoServer <url>` in its launch intent (Android); it signs in to the mock by itself. See `docs/development.md` for the other switches.
- The Android job of `screens.yml` reads `adb logcat` (tag `Siphon`, plus `AndroidRuntime` for crashes). Network reads must stay off the main thread: `PlexHttp.send` runs on the IO dispatcher for that reason.
- Both core suites start the mock server themselves; the Gradle test task declares `spec/` as an input, or Gradle would skip the tests after a spec change.

## Things to avoid

- Don't add a dependency without a measured reason. Current: MPVKit (LGPL) on Apple; libmpv (`dev.jdtech.mpv:libmpv`, GPL-3.0 build), Media3, OkHttp, kotlinx.serialization, Coil on Android.
- Don't call Plex endpoints from views. Views talk to the app model; the model talks to `PlexClient`.
- Don't mark anything Ready outside the verifier.
- Nothing personal in fixtures or screenshots: the mock server's titles are made up.
- iOS-only SwiftUI modifiers go in a `View` extension with `#if os(iOS)` inside (see `inlineTitle()`); a generic closure is still type-checked on macOS and breaks the Mac build.
- Android libmpv stays on 1.0.0 until the build moves to compile SDK 37 (1.1.0 requires it). 1.0.0's observer has no end-file reason: with `keep-open`, an END_FILE event means an error.
- Android's built-in player draws to the whole SurfaceView: size the surface to the video's aspect ratio (mpv letterboxes by itself). Key the player screen by its player so a new episode gets a new surface.
- Don't call `MediaCodec.flush()` before the codec's first output: it drops the codec-specific data given to `configure()` and the decoder then produces nothing (this made good files fail the Android check at random).

## Releases

A release is one commit on `main` that bumps `VERSION` and adds the `## vX.Y.Z` section to `CHANGELOG.md`;
`build.yml` then tests, builds the APK, unsigned IPA and Mac zip, tags and releases. Each app's workflow can
be started by hand to try a build between releases.

## Open decisions (Adam's call)

- Whether to ship to the App Store and Play Store (needs store records and review notes about Plex Pass).
- Siphon Relay (an optional Unraid companion that pre-converts on a schedule) — roadmap only.
