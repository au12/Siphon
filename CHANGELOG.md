# Changelog

## v0.1.0 — 2026-12-19

The first version of Siphon: download movies and shows from your Plex server to iPhone, iPad, Mac and Android, checked to play before they're called ready.

### Added
- **Quality choices with real size estimates.** Original, 4K HDR, 1080p HDR, 1080p, 720p and Data saver, each showing what will happen to the file and roughly how big it will be, before you download.
- **"Original" that always plays.** Siphon checks the file's video, audio, HDR and container against what this device can play. When the original won't play properly, it has Plex convert it at similar quality (or repackage it without re-encoding) instead.
- **Conversions on the server's hardware.** Uses Plex's own Downloads queue (Plex Pass), so your server's hardware encoder does the work; HEVC keeps HDR when the server can encode it.
- **Downloads that survive anything.** Files come down in chunks that are written and synced one at a time, so a dropped connection, a locked phone or a restart resumes where it stopped. On iPhone and iPad they keep going in the background.
- **A check before "Ready".** Every finished download is checked: size, file signature, and a test decode at 2 %, 50 % and 95 % on the player that will play it. A bad file is downloaded again, never shown as ready.
- **Preflight.** One tap re-checks everything before a trip.
- **Two players, picked per file.** The built-in player (picture in picture, AirPlay, longer battery) when it can play the file with hardware decoding; mpv for everything else. Settings can force either.
- **Watch state that syncs.** Progress and watched marks made offline go back to Plex when you're online again.
- **Skip intro and credits, next episode**, audio and subtitle choices, playback speed.
- **Free themes.** Forest, Ink, Harbor, Midnight and Paper, plus your own accent colour. No purchases, no analytics.
- **A debug log** you can switch on and share as one file.
