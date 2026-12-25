# Roadmap

## Shipped

### v0.1 (first release)
- Sign-in with Plex (browser or plex.tv/link), all servers on the account, best-connection picking.
- Browsing: home rows, libraries, shows and seasons, movie and episode pages.
- Quality sheet with size estimates; "Original" that converts or repackages when the file wouldn't play.
- Conversions through Plex's Downloads queue; chunked, resumable, background downloads.
- The check before Ready (size, signature, length, test decode on the right player); Preflight.
- mpv and built-in playback behind one set of controls; skip intro and credits; next episode; picture in picture.
- Offline watch state with sync back to Plex.
- Free themes and accent colour; debug log.

### v0.2
- Keep downloaded: the next N unwatched episodes of a show, refreshed as you watch, watched ones removed on your schedule.
- Storage limit, space kept free, and making room from watched kept episodes; the quality sheet says whether a download fits.
- Wi-Fi-only and charging-only downloads, with Download now for one download.
- Ready and failed notifications, a Lock Screen Live Activity, the Mac Dock count, Android 16 progress notifications.
- Android 14+ user-initiated transfer jobs (no daily time limit).
- Theme editor with readability warnings; themes shared by link or QR code.
- Subtitle style and timing on both players; skip intro and credits offline for every episode.
- Poster size, Continue Watching switch, speeds up to 4× on mpv.

### v0.3 (iPhone, iPad and Mac)
- Streaming: the original or a server conversion, with a quality for home, away and cellular, switchable while watching.
- Search; Recommended, Library and Collections views; collections and playlists with Play all and Download all.
- Plex Home profiles; downloads keep the profile that made them.
- Remembered audio and subtitle languages per show; subtitle search through Plex; Open in another app for downloads.

### v0.4
- Android catches up: streaming, search, collections and playlists, Plex Home profiles, subtitle search, remembered tracks, Open in another app.
- Music on every platform: gapless, lock-screen and headset controls, synced lyrics, album downloads, drag to reorder Up next.
- A play queue: movies, episodes, seasons and whole shows, in order or shuffled; drag to reorder.
- Watch Together, peer to peer between any of the apps, over Wi-Fi, a hotspot or a tailnet.
- Trakt, Simkl, MyAnimeList and AniList sync, offline watches included; ratings.
- Widgets and Siri shortcuts on iPhone and iPad, Shortcuts actions on the Mac, launcher shortcuts and a widget on Android.

### v0.5
- Native sign-in: email or username and password with two-step codes; a plex.tv/link code for Google, Apple and Facebook accounts. No browser.
- Press-and-hold menus on posters, episodes and downloads; "Show › Season" links from every episode; Resume or Play next on every show.
- Search inside each library; each library remembers its view, sort and filter; going back keeps your place.
- Pages open instantly from library data and artwork saved on the device.
- New type: Fraunces for titles and Radio Canada for text.

### v0.5.1
- The picture stays fitted when an iPad turns mid-play; Fit, Fill or Stretch on every player.

### v1.0
- The whole library kept on the device: browsing, shows with every season, collections, playlists and filters work the same offline, with what isn't downloaded greyed out.
- Queue as a tab and sidebar item, working offline.
- Every screen redesigned (the rebuilt Forest look, with Marquee and Daylight beside it); a permanent sidebar on iPad, Mac and Android tablets; settings as a short list with a page behind each row.
- Sign-in that finishes by itself on slow connections, and asks again without emptying the app when it has run out.
- Check everything, and a one-file report.

### v1.1
- The screen stays on while a video plays, on every device and both players.
- Player: chapters, preview pictures on the timeline, sleep timer, automatic skipping of intros and credits, playback info, switching player mid-play, control lock, hold for double speed, sound timing.

## Next

- **libmpv 1.1** on Android once the build moves to Android Gradle Plugin 9 and compile SDK 37.

## Matching and passing Plezy

Plezy is a full Plex and Jellyfin client; Siphon's focus is downloads that always play. Where they overlap, Siphon has to be at least as good, free, and with every theme included.

| Plezy feature | Siphon |
|---|---|
| Offline downloads | **v0.1**, with quality sizes, server conversions, background transfers and the check before Ready (beyond Plezy) |
| libmpv playback, wide codec support, HDR, Dolby Vision | **v0.1** (mpv plus the built-in player chosen per file) |
| Skip intro and credits, next episode | **v0.1** |
| Audio and subtitle selection, playback speed | **v0.1**; speeds to 4× on mpv in **v0.2** (Plezy goes to 8×) |
| Picture in picture | **v0.1** |
| Watch-state sync | **v0.1**, including offline changes |
| Theming | **v0.1**, free (Plezy charges for it); your own themes, shared by link or QR code, in **v0.2** |
| Multiple servers | **v0.1** |
| Advanced subtitle styling | **v0.2**, plus subtitle timing |
| Grid density, continue-watching settings | **v0.2** |
| Search, collections, playlists | **v0.3** on Apple, **v0.4** on Android |
| Plex Home profile switcher | **v0.3** on Apple, **v0.4** on Android |
| Trakt, AniList, Simkl scrobbling | **v0.4**, plus MyAnimeList, with offline watches queued |
| Watch Together | **v0.4**, peer to peer (no relay server), works offline with downloads |
| Play queue | **v0.4**, with shuffle season and shuffle show |
| Music | **v0.4**, with album downloads |
| Live TV and DVR | Deferred (see below) |
| Jellyfin and Emby servers | Later: the server layer is kept separate so a second one can be added |
| Desktop (Windows, Linux) and TV apps | Later: Apple TV first |

## Ideas

- **Siphon Relay (maybe)**: an optional Unraid container that does the converting itself. Plex sends nothing until a whole conversion is done; Relay could send each piece as soon as it's ready, so converting and downloading overlap, and still check and resume every download. It could also convert chosen shows overnight, so those downloads start instantly. Not planned yet (Adam, 2026-12-25).
- **Share a download** to another of your devices on the same network without asking the server again.

## Deferred

- **Live TV and DVR.** Plex's tuner sessions, keep-alive heartbeats and recording templates aren't documented, and nothing here has a tuner to test with; a guessed version could break on real hardware. Revisit with an HDHomeRun (or similar) to test against and a debug log from it (2026-12-20).

- **Plex's JWT device sign-in.** Its tokens last seven days and need a signed refresh; an offline week would break watch-state sync. Revisit if Plex retires the long-lived token.
