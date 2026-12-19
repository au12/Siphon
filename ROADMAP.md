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

## Next

- **Smart downloads**: keep the next N unwatched episodes of a show, refreshed automatically, and remove watched ones.
- **Download notifications** when something becomes ready (Apple), and Android's user-initiated transfer jobs instead of a foreground service on Android 14+ (no daily time limit).
- **Custom subtitle styling** (font, colour, background, position) and subtitle delay.
- **Search** and collections in the app (the Plex client already supports them).
- **Plex Home users**: switch profiles without signing out.
- **Android screenshots and an emulator end-to-end run** in `screens.yml`.
- **libmpv 1.1** on Android once the build moves to Android Gradle Plugin 9 and compile SDK 37.

## Matching and passing Plezy

Plezy is a full Plex and Jellyfin client; Siphon's focus is downloads that always play. Where they overlap, Siphon has to be at least as good, free, and with every theme included.

| Plezy feature | Siphon |
|---|---|
| Offline downloads | **v0.1**, with quality sizes, server conversions, background transfers and the check before Ready (beyond Plezy) |
| libmpv playback, wide codec support, HDR, Dolby Vision | **v0.1** (mpv plus the built-in player chosen per file) |
| Skip intro and credits, next episode | **v0.1** |
| Audio and subtitle selection, playback speed | **v0.1** (speed to 2×; Plezy goes to 8×: next) |
| Picture in picture | **v0.1** |
| Watch-state sync | **v0.1**, including offline changes |
| Theming | **v0.1**, free (Plezy charges for it) |
| Multiple servers | **v0.1** |
| Advanced subtitle styling | Next |
| Grid density, continue-watching settings | Next |
| Search, collections, playlists | Next |
| Plex Home profile switcher | Next |
| Trakt, AniList, Simkl scrobbling | Later |
| Watch Together | Later |
| Live TV and DVR | Later (not downloadable) |
| Jellyfin and Emby servers | Later: the server layer is kept separate so a second one can be added |
| Desktop (Windows, Linux) and TV apps | Later: Apple TV first |

## Ideas

- **Siphon Relay**: an optional Unraid container that pre-converts chosen shows overnight on the server, so downloads start instantly. Deferred until the apps settle (Adam, 2026-12-19).
- **Wi-Fi-only overnight queue**: start big downloads when the device is charging on Wi-Fi.
- **Share a download** to another of your devices on the same network without asking the server again.

## Deferred

- **Plex's JWT device sign-in.** Its tokens last seven days and need a signed refresh; an offline week would break watch-state sync. Revisit if Plex retires the long-lived token.
