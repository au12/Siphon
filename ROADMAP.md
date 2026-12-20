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

## Next

- **v0.4**: v0.3's streaming, search, collections, playlists and profiles on Android; music on every platform (gapless, lock-screen controls, album downloads, synced lyrics); Watch Together; Trakt, Simkl, MyAnimeList and AniList sync; ratings; Live TV and DVR; Shortcuts and widgets.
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
| Search, collections, playlists | v0.3 on Apple, v0.4 on Android |
| Plex Home profile switcher | v0.3 on Apple, v0.4 on Android |
| Trakt, AniList, Simkl scrobbling | v0.4 |
| Watch Together | v0.4 |
| Live TV and DVR | v0.4 (not downloadable) |
| Jellyfin and Emby servers | Later: the server layer is kept separate so a second one can be added |
| Desktop (Windows, Linux) and TV apps | Later: Apple TV first |

## Ideas

- **Siphon Relay**: an optional Unraid container that pre-converts chosen shows overnight on the server, so downloads start instantly. Deferred until the apps settle (Adam, 2026-12-19).
- **Share a download** to another of your devices on the same network without asking the server again.

## Deferred

- **Plex's JWT device sign-in.** Its tokens last seven days and need a signed refresh; an offline week would break watch-state sync. Revisit if Plex retires the long-lived token.
