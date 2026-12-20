<p align="center"><img src="icon.png" width="128" alt="Siphon icon"></p>

<h1 align="center">Siphon</h1>

<p align="center"><b>Your Plex library, downloaded and checked to play anywhere.</b><br>
Offline downloads and playback for Plex on iPhone, iPad, Mac and Android. Free, no purchases inside.</p>

<p align="center"><img src="docs/screenshots/mobile-downloads.jpg" width="300" alt="Downloads on iPhone"></p>

## Why Siphon

The official Plex app's downloads are slow to convert, fail often, and sometimes say a file is downloaded when it won't play, which you find out on a plane. Siphon is built around one promise: **a download that says it's ready always plays, with no signal.**

- **Every quality shows its size first.** Original, 4K HDR, 1080p HDR, 1080p, 720p and Data saver, each with what will happen to the file and roughly how big it will be.
- **"Original" means a file that plays.** Siphon checks the video, audio, HDR and container against this device. If the original won't play properly, Plex converts it at similar quality instead, or repackages it without re-encoding.
- **Your server's hardware does the converting**, through Plex's own Downloads queue. HEVC keeps HDR when the server can encode it.
- **Downloads survive anything.** Chunks are written and synced one at a time, so a dropped connection, a locked phone or a restart picks up where it stopped. iPhone and iPad keep downloading in the background.
- **Checked before it's "Ready".** Size, file signature, and a test decode at 2 %, 50 % and 95 % on the player that will play it. Preflight re-checks everything before a trip.
- **Two players, picked per file**: the built-in one (picture in picture, AirPlay, better battery) when it can play the file in hardware, mpv for everything else.
- **Keep downloaded**: the next few episodes of a show stay on the device as you watch, within a storage limit you set, on Wi-Fi or while charging if you like.
- **Watched offline, synced later**: progress and watched marks go back to Plex when you're online.
- **Free themes**, including your own made from four colours and shared by link; subtitle styles and timing; skip intro and credits, next episode.
- **Quick to get around**: press and hold for a menu on any poster or episode, a link from every episode to its season and show, search inside each library, and pages that open instantly from what's saved on the device and keep your place when you go back.
- **Native sign-in**: your Plex email and password (with two-step codes) right in the app, or a code at plex.tv/link for Google, Apple and Facebook accounts. No browser pop-up.
- **A full Plex app everywhere**: streaming with a quality for home, away and cellular, search, collections and playlists, Plex Home profiles, ratings, subtitle search, and remembered audio and subtitle choices.
- **A play queue**: movies, episodes, whole seasons or shows, in order or shuffled; drag to reorder.
- **Music**: gapless, with lock-screen controls, synced lyrics and album downloads.
- **Watch Together**, peer to peer and offline-friendly; **Trakt, Simkl, MyAnimeList and AniList** sync; widgets and Siri shortcuts.

More in [docs/features.md](docs/features.md).

## Screenshots

| iPhone | Android | iPad |
|---|---|---|
| <img src="docs/screenshots/mobile-home.jpg" width="220"> | <img src="docs/screenshots/android-home.jpg" width="220"> | <img src="docs/screenshots/desktop-home.jpg" width="360"> |
| <img src="docs/screenshots/mobile-downloads.jpg" width="220"> | <img src="docs/screenshots/android-downloads.jpg" width="220"> | <img src="docs/screenshots/desktop-downloads.jpg" width="360"> |
| <img src="docs/screenshots/mobile-music.jpg" width="220"> | <img src="docs/screenshots/android-queue.jpg" width="220"> | <img src="docs/screenshots/desktop-music.jpg" width="360"> |

The screenshots come from the iPhone and iPad simulators and an Android emulator against the [mock Plex server](mock/server.py); every title is made up.

## Plex Pass

Converting downloads to smaller sizes uses Plex's Downloads feature, which **needs Plex Pass on your Plex account**, and the server's owner must allow downloads for your account. Without Plex Pass you can still download originals, and Siphon tells you when an original won't play well on your device. Details and the server settings that matter: [docs/plex-pass.md](docs/plex-pass.md).

## Install

| Device | How |
|---|---|
| Android 10+ | Download `Siphon-X.Y.Z.apk` from the [latest release](https://github.com/au12/Siphon/releases/latest) and open it. |
| Mac (macOS 15+) | Download `Siphon-X.Y.Z-mac.zip`, unzip, move Siphon to Applications. |
| iPhone and iPad (iOS 18+) | TestFlight for invited testers, or sideload the unsigned `.ipa`. |

More, including what each platform does in the background: [docs/install.md](docs/install.md).

## Docs

| Page | What's in it |
|---|---|
| [Features](docs/features.md) | Everything Siphon does |
| [Qualities and sizes](docs/quality-and-sizes.md) | The presets, how sizes are estimated, what "Original" decides |
| [Downloads](docs/downloads.md) | How downloads stay reliable, the check before Ready, keep downloaded, Wi-Fi and storage limits |
| [Playback](docs/playback.md) | mpv and the built-in players, formats, HDR and Dolby Vision, subtitle style and timing |
| [Streaming](docs/streaming.md) | Playing from the server, qualities, away from home, subtitle search, remembered choices, profiles |
| [Music](docs/music.md) | Music libraries, gapless playback, lyrics, album downloads |
| [Watch Together](docs/watch-together.md) | Watching in step with someone nearby |
| [Trackers](docs/trackers.md) | Trakt, Simkl, MyAnimeList and AniList |
| [Shortcuts and widgets](docs/shortcuts-and-widgets.md) | Home Screen widgets, Siri, launcher shortcuts, links |
| [Themes](docs/themes.md) | Making, sharing and the theme file |
| [Plex Pass](docs/plex-pass.md) | What needs it, and the server settings that matter |
| [Install](docs/install.md) | Every platform |
| [Privacy](docs/privacy.md) | What Siphon talks to, and the debug log |
| [Troubleshooting](docs/troubleshooting.md) | When something doesn't work |
| [Development](docs/development.md) | Building, tests, the mock server, releasing |
| [Roadmap](ROADMAP.md) | What's next, including the Plezy comparison |

## Credits

Plays with [mpv](https://mpv.io) through [MPVKit](https://github.com/mpvkit/MPVKit) (LGPL) on Apple platforms and [libmpv for Android](https://github.com/jarnedemeulemeester/libmpv-android) (GPL-3.0), plus AVFoundation and [Media3 ExoPlayer](https://developer.android.com/media/media3). Type is [Fraunces](https://github.com/undercasetype/Fraunces) and [Radio Canada](https://github.com/cbcrc/radiocanadafonts), bundled as static instances under the [SIL Open Font License](apps/apple/Siphon/Resources/Fonts/Fraunces-OFL.txt). Not affiliated with Plex, Inc.

## Licence

Siphon's own code is [MIT](LICENSE). The Android app bundles libmpv under the GPL-3.0, so the Android build as distributed is covered by the GPL-3.0 as well.
