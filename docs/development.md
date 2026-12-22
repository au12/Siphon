# Development

## Layout

| Path | What |
|---|---|
| `spec/` | The shared rules: `reference.py` (playback checks, plans, size estimates) and JSON fixtures. |
| `apps/apple/Packages/SiphonCore` | Swift core: models, rules, Plex client, download records and store. Builds and tests on Linux. |
| `apps/apple/Siphon` | The SwiftUI app for iPhone, iPad and Mac (`project.yml`, XcodeGen). |
| `apps/android/core` | Kotlin core: the same as SiphonCore, plain JVM. |
| `apps/android/app` | The Compose app. |
| `mock/server.py` | A fake plex.tv and Plex Media Server, standard-library Python. |

## The shared rules

`spec/reference.py` is the source of truth for what plays, what gets converted and how big it will be. Both cores must reproduce every case in `spec/cases.json` exactly, including integer byte counts.

```sh
python3 spec/reference.py --check      # the reference agrees with its fixtures
python3 spec/reference.py --write      # after changing the rules: regenerate the expectations
```

Never hand-edit `spec/cases.json`. Use only the helpers `rnd`, `round100` and `pow075` for arithmetic so the three languages agree bit for bit.

## Building and testing

```sh
# Swift core (macOS or Linux), including tests against the mock server
cd apps/apple/Packages/SiphonCore && swift test

# Apple apps (macOS, Xcode 26)
cd apps/apple && brew install xcodegen && xcodegen generate && open Siphon.xcodeproj

# Kotlin core and the Android app (JDK 17, Android SDK 36)
cd apps/android && ./gradlew :core:test :app:assembleDebug
```

The core test suites start `mock/server.py` themselves (set `SIPHON_MOCK=0` to skip). With `ffmpeg` installed, the mock renders real 30-second test videos into `mock/media/` so the apps can decode them.

## Running the apps against the mock server

```sh
MOCK_THROTTLE=0.3 python3 mock/server.py --port 32400 --convert-seconds 20
```

On Apple platforms, launch with the environment variable `SIPHON_DEMO=http://127.0.0.1:32400`: the app signs in to the mock by itself. Launch arguments `-screen downloads|settings` pick the first screen, `-demoQueue YES` queues a download in each quality and `-demoPlay native|mpv` opens a ready download in that player.

On Android (debug builds only), the same comes from the launch intent:
`adb shell am start -n com.au12.siphon/.ui.MainActivity --es demoServer http://10.0.2.2:32400 --es screen downloads --ez demoQueue true --es demoPlay mpv`.

`MOCK_THROTTLE` (seconds per MiB) slows transfers so progress is visible.

## CI

| Workflow | When | What |
|---|---|---|
| `build.yml` | A push to `main` that changes `VERSION` or `CHANGELOG.md`, or by hand | Spec check and both core suites, then the three apps, then the tag and GitHub release (only when `VERSION` has no tag yet and `CHANGELOG.md` has its section) |
| `ios.yml`, `mac.yml`, `android.yml` | Called by `build.yml`, or by hand to try a build | One app each; the package is a run artifact |
| `screens.yml` | By hand (which apps; tour, engines or all) | A tour that taps through every screen online and offline on iPhone, iPad, an Android phone and an Android tablet, then on the iPhone and iPad simulators (two jobs in parallel) and an Android emulator against the mock server: sign-in, a download in every quality, both players, streaming, search, music, the play queue, Watch Together over loopback and trackers; screenshots plus each app's log, pushed to the `app-screens` branch |
| `ui-tests.yml` | By hand | The XCUITest suite on an iPad simulator against the mock server (every sidebar item opens its screen) |

Apple builds use Xcode 26 on `macos-26` so iOS keeps the traditional look (`UIDesignRequiresCompatibility`).

## Secrets

| Secret | For |
|---|---|
| `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` | Signing the APK. Without them it's signed with a throwaway key. |
| `APPLE_TEAM_ID`, `APPLE_API_KEY_ID`, `APPLE_API_ISSUER_ID`, `APPLE_API_KEY_P8` | TestFlight uploads and Mac notarization (the key needs the Admin role). |
| `DEVELOPER_ID_APP_P12`, `DEVELOPER_ID_P12_PASSWORD` | Developer ID signing for the Mac app. |

## Releasing

One commit on `main` that bumps `VERSION` (if needed) and turns the top of `CHANGELOG.md` into `## vX.Y.Z — YYYY-MM-DD`. `build.yml` does the rest. A failed release is retried with Run workflow on `main`.

## Licences of what's bundled

- MPVKit (mpv and FFmpeg, LGPL builds) on Apple platforms, as dynamic frameworks.
- libmpv for Android (`dev.jdtech.mpv:libmpv`, GPL-3.0 build), so the Android app as distributed is GPL-3.0. Version 1.0.0 is used because 1.1.0 needs compile SDK 37.
- Media3 ExoPlayer, OkHttp, Coil, kotlinx.serialization (Apache 2.0).
