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
| `apps/android/tour` | The tapped-through tour of the Android app (`TourTest`), an app of its own that `screens.yml` runs. |
| `mock/` | A fake Plex server for tests and screenshots. `/mock/offline`, `/mock/online` and `/mock/latency?seconds=` change how it answers. |

## Settled decisions

- **The look is "Forest, rebuilt"** (Adam's choice, 2026-12-22; `Theme.forest` / `SiphonColors.forest`), with Marquee and Daylight as options. Flat colours, one accent, no brass gradients on controls. Adam's brief for v1: clean and intuitive first, nothing hidden, fewest taps only where it costs no function. Main actions are labelled buttons on the page; a long-press menu only repeats them.
- **Places.** Phones: Home, Library, Search, Downloads, Queue as tabs, profile (Settings) and Watch Together at the top. iPad, Mac and Android from 720 dp: a permanent sidebar with every library, Collections, Playlists, Queue, Downloads, Watch Together, Settings, storage and server. Queue and Downloads carry counts.
- **Offline looks like online.** Every screen reads `library`, a client that answers from the server when online and from the saved copy when not; `client` exists only online and is for writes, streams and downloads. Never gate a screen on `client`. What isn't on the device is greyed out, never left out. `LibraryModel` keeps every list and every show whole (`ShowPack`), refreshed in the background; `LibraryIndex` in the cores sorts, filters and searches.
- **The session owns its own work.** Signing in, connecting and refreshing run in the session's scope, never a view's task, because closing the sign-in screen cancelled them (the v0.5 sign-in bug). A refused token sets `needsSignIn`, which asks to sign in again and keeps the library and downloads.
- **Cells watch `DeviceMarks`** (ready, working, failed per title), not download progress, so a transfer doesn't redraw every poster.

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
- **mpv's canvas on Apple never changes size while playing** (2026-12-20). MPVKit's MoltenVK context reads its size only when a video is set up and never reports a resize, and MoltenVK sizes the swapchain from the layer's bounds × scale, not `drawableSize`. So `MPVHostView` gives the metal layer fixed bounds in the picture's own shape (`VideoScaling.canvas`, at the screen's longer side) and fits, fills or stretches it into the view with a scale transform. Never resize the metal layer's bounds mid-play; if the real shape (`video-params/aspect`) differs from the guess, the canvas is remade once and mpv's video is reselected. Fit/Fill/Stretch is `VideoScaling` (Apple: layer transform for mpv, `videoGravity` for AVPlayer) and `scaling` on Android (`panscan`/`keepaspect` for mpv, surface size for ExoPlayer), remembered as `videoScaling`.
- **The screen stays on only while a video plays or loads** (`DisplayAwake` on Apple, `KeepScreenOn` in Android's `PlayerActivity`). AVPlayer does this by itself; mpv doesn't.
- **mpv is called on its own queue** (`MPVHandle.perform`, `onMpv` on Android), never the main thread, and is destroyed there. The surface or layer outlives it. The Android surface callback waits at most 3 s.
- **One player model per opened title.** Changing player, quality or address makes a new one that takes over position, speed, tracks and timing (`PlayerCarry`). Work a player starts must end with it: tie it to the view's or the model's task, and check for `closed` after each wait.
- **Keyboard keys in the player** are button shortcuts nobody sees on iPhone and iPad (`KeyboardCommands`), never `.focusable()` with `onKeyPress` or a first responder of our own: with either, the on-screen keyboard came up over the picture when a menu opened (found 2026-12-25). The app delegate's `keyCommands` never got a key. Each button also needs an empty `accessibilityRepresentation`: `accessibilityHidden` leaves a button with a shortcut in the tree, for VoiceOver to land on. The Mac keeps `onKeyPress`.
- **`playingId`** is the download in the player now, which moves on with the queue; nothing may remove its file.
- **Preview pictures** are Plex's BIF file (`Bif` in the cores), saved as `previews.bif` beside a download. **Skipping by itself** happens once per marker (`shouldSkipByItself`) and never for a Watch Together guest.
- **Stopping a download's transfers (Apple)** goes through `stopTransfers`, which only cancels tasks made before the call: listing tasks takes a moment, and cancelling the new ones left a resumed download stuck.
- **mpv on Android** gets a fonts config folder (fonts.conf plus `subfont.ttf`), and starts with `vo=null`, loading the file once the surface exists (or after 3 s), because mpv gives up on the picture for the whole file if the surface isn't there.
- **Streaming never becomes a download.** A stream plays the original (direct play, token in the URL, never logged) or Plex's transcoder as HLS; a seek in a conversion starts a new session at that point (as Plex's apps do), and every session is stopped when it ends. Downloads still convert only through the Downloads queue.
- **Streaming qualities** come from `spec/presets.json` ("streaming"), with one setting each for home (`lan`, including tailnet addresses), away and cellular. A conversion leaves the file's own subtitles out; subtitle files are fetched and drawn by Siphon, offset by the stream's start point.
- **Remembered tracks** are kept per server and show (or movie) in Application Support/track-memory.json, chosen with `TrackPicker` (spec `pick_tracks`), on both players.
- **Plex Home profiles**: switching keeps the signed-in account's token in the Keychain to switch from; a download records the profile (`accountId`) that made it, and watch state syncs only for the current profile's downloads (and older ones without a profile).
- **Open in another app** is for downloaded files only: a stream's address carries the Plex token.
- **Music** is on (`Features.music`) from 0.4.0 on both platforms, played by its own mpv instance (gapless, prefetching the next track). Up next reorders by dragging, moving mpv's playlist with it.
- **0.3.0 was Apple only** (Adam, 2026-12-19); Android caught up in 0.4.0.
- **Play queue** (Adam, 2026-12-20): rules in the cores (`PlaybackQueue`: add/play next without duplicates, episode order, SplitMix64 shuffle that matches across Swift and Kotlin, move). Stored in play-queue.json. It comes before the next downloaded episode, but after a stream's own list (Play all on a playlist or collection). Items play from their download if ready, otherwise stream.
- **Watch Together**: newline-delimited JSON over TCP port 47300, advertised as `_siphon-wt._tcp` (Bonjour/NSD), or joined by address for tailnets. The host is the source of truth. Guests send `cmd` and follow `state`, seeking only when more than 1 s off (`Together.adjust`). Each device plays its own copy. Nothing goes through a server of ours.
- **Trackers** (Trakt, Simkl, MyAnimeList, AniList): watched at 90 % or when marked, queued on the device (tracker-queue.json) and sent when online. Trakt and Simkl match by external IDs (`includeGuids=1`); the anime trackers match by title and skip rather than guess. Client IDs come from the build environment (repo secrets). A missing one shows "Not set up in this build".
- **Widgets (iOS)** read a snapshot and small posters that the app writes to the App Group `group.com.au12.siphon` (`WidgetPublisher`). The App Group needs App Groups enabled for `com.au12.siphon` and `com.au12.siphon.widgets` in the developer portal. The Mac has Shortcuts actions but no widgets. Android has static launcher shortcuts and a RemoteViews widget (no Glance dependency).
- **Android's PlayerActivity is single-task** and takes a new title in `onNewIntent` (queue, Watch Together, shortcuts). Never assume a second `start` opens a second player.
- **Live TV and DVR are deferred** (2026-12-20): undocumented tuner APIs and no tuner to test with (see ROADMAP).
- **Sign-in is native** (Adam, 2026-12-20: no browser pop-ups): email or username and password posted to plex.tv's `/api/v2/users/signin` (`PlexTV.signIn` / `PlexTv.signIn`), with a second step for the authenticator code when Plex answers that one is needed. Accounts without a Plex password (Google, Apple, Facebook) use the plex.tv/link PIN with polling; "Open plex.tv/link" uses the system browser, never a web view or Custom Tab. Never log or store the password. The long-lived account token is kept in the Keychain / EncryptedSharedPreferences. Plex's newer JWT device tokens are on the roadmap; they expire every 7 days and would break watch-state sync on long trips. `-demoSignInForm YES` (Apple) starts demo mode signed out for the sign-in UI test; the mock accepts `demo`/`siphon-demo`, and `twostep` with code `123456`.
- **Network.** Plain http only to home-network and tailnet addresses (`NetworkPolicy.isPrivate`); everything else is https. System certificate authorities only.
- **Bundle ID** `com.au12.siphon` on every platform; iOS and Mac are one universal purchase. Minimum iOS/iPadOS 18, macOS 15, Android 10 (API 29).
- **Type** (Adam, 2026-12-20): Fraunces (SOFT 100, WONK 1, opsz 36) for titles and Radio Canada for text, bundled as renamed static instances (`SiphonFraunces-*`, `SiphonRadioCanada-*`, made with fonttools' instancer) under the OFL. Apple: `Font.display` and `Font.ui(style)` (never `.font(.caption)` and friends directly; symbol images keep `.system`); widgets keep system fonts. Android: `Display` and `Body` families through the Material typography.
- **Saved library answers.** Every library read goes through `container()`, which saves the answer (`PlexCache.store`, in Application Support / `filesDir`, not the evictable caches folder; keyed by server, profile, path, query and headers). Screens show the saved answer first and then the server's (`CacheFirst.load` on Apple, `cacheFirst` on Android); a cache-only read is `PlexCache.$cacheOnly` / `withContext(PlexCache.CacheOnly)`. Artwork is cached by server and path, not address. Sign-out clears both.
- **Navigation.** Apple: a `RoutedStack` per tab or section with a `Router`, and `ShowRoute`/`ItemRoute` for menus and breadcrumbs. Android: `Nav` (a ViewModel) with a back stack per tab; each entry has an id, and a `SaveableStateHolder` keeps its scroll state until it leaves the stack; `ScreenMemory` keeps loaded lists in memory so a list is there (and scrolled) on return. Libraries remember mode, sort and filter (`LibraryMemory`). Long-press menus are `ItemMenu` on both.
- **No Liquid Glass.** Built with Xcode 26 and `UIDesignRequiresCompatibility = YES`; the chrome is our own flat Forest theme.
- **Reorder by dragging** (queue, download line; `ReorderableRows` on Android), never Move up/down buttons.
- **Transfers (Apple).** While the app is open, chunks use an ordinary URLSession; going to the background cancels those and re-queues the missing chunks on the background session (`TransferService.session`). The background daemon refuses unsigned builds and adds delay, which the first simulator run showed. Every retry waits in the app too, never only through `earliestBeginDate`.
- **Storage**: downloads live in Application Support (Apple, excluded from iCloud backup) and app-specific external storage (Android). The offline library is JSON written atomically; the chunk manifest is the source of truth for partial files.

## Testing without devices

- `screens.yml` (by hand) first takes a **tour** (`part: tour`): `TourTests` (Apple) and `TourTest` (Android phone and tablet) tap through every screen, then again with the mock switched off, and leave a screenshot at each stop. Update both when a screen changes. `*-tour.txt` has the results. The Mac app isn't tapped: it opens each place at launch, online and offline, and is photographed. It also opens and closes the player thirty times (`-demoReopen 15`) and leaves `heap` and `leaks` output (`mac-heap.txt`, `mac-leaks.txt`): no `MPVHandle` and at most one `PlayerModel` with its `MPVMetalLayer` may be left. That one is a closed player still referenced after the last close; it was one after ten opens and one after thirty (2026-12-25), so it doesn't add up. `mac-held.txt` traces what refers to it. If the iOS app ends during a tour, the job log has the crash in short (`crash-summary.py`). `tests` runs only the iPhone and iPad tests named, and `-demoHoldControls YES` keeps the player's controls up, because a slow simulator needs longer for a tap than they stay. The Android tour counts activities the same way and checks the screen's wake lock. When GitHub has no Apple silicon Mac free (the job is cancelled after 15 minutes), start it again with `runner: macos-26-intel`. That one is slow, and its virtual GPU has no Metal argument encoders, which ended the app inside MoltenVK until `MPVHandle.graphicsReady` switched them off for virtual Macs. The Mac run leaves mpv's own log as `mac-mpv-log.txt`. mpv can't be tried in the iOS simulator there at all: its GPU reports no memory and libplacebo ends the app, on iPhone and iPad alike (2026-12-22). Judge mpv on iPhone and iPad only from an Apple silicon run or a device.
- The rest of `screens.yml` (`part: engines`) runs the apps in the simulator against `mock/server.py`, queues a download in each quality (`-demoQueue YES`), and pushes screenshots plus the app's debug log to the `app-screens` branch. Read the log there: it is the end-to-end check of sign-in, conversions, transfers and the playback check. Clone that branch to read it (`git clone --branch app-screens --depth 1`).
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

A fix for an earlier version while `main` holds unreleased work goes on a `release-X.Y` branch made from that
version's commit (as `release-0.3` for v0.3.1): the fix, the VERSION bump and the changelog entry there, then
start `build.yml` by hand on that branch. Put the same fix on `main`, and its changelog entry into the next
release commit there (a push to main that touches CHANGELOG.md starts build.yml).

## Open decisions (Adam's call)

- Whether to ship to the App Store and Play Store (needs store records and review notes about Plex Pass).
- Siphon Relay (an optional Unraid companion that converts, sends each piece as it's ready, and pre-converts on a schedule): a maybe on the roadmap (Adam, 2026-12-25). Don't start it without a yes. Plex's own queue answers 503 until a conversion is finished, so the apps alone can't download while converting.
