# Playback

## Two players

| | mpv | Built-in (AVPlayer / ExoPlayer) |
|---|---|---|
| Plays | Everything ffmpeg reads: MKV, MP4, TS, AVI…, H.264, HEVC, AV1, VP9, MPEG-2, VC-1…, TrueHD, DTS, FLAC…, PGS, ASS, SRT… | What the device decodes in hardware: MP4/MOV (Apple), MP4/MKV/TS (Android) |
| Picture in picture | Android | Yes |
| AirPlay | — | Yes (iPhone, iPad) |
| HDR | Tone-maps to SDR screens; HDR passthrough on HDR screens | Device dependent |
| Battery | Good | Best |

**Automatic** (the default) uses the built-in player when the file plays there with hardware decoding and the chosen subtitles; otherwise mpv. Settings can force either. Multi-part files (CD1/CD2) are joined into one timeline and always play in mpv.

## HDR and Dolby Vision

- HDR10 and HLG play on both players. On SDR screens mpv tone-maps; the built-in player is only chosen for HDR when the device can show it properly.
- Dolby Vision profile 5 and 8 play in the built-in player on devices with a Dolby Vision decoder. Profile 8 falls back to its HDR10 base layer elsewhere. Profile 7 (UHD Blu-ray) plays its base layer in mpv.
- Converting to a smaller HDR quality keeps HDR when the server can encode HEVC; otherwise Plex converts to SDR so it looks right.

## Subtitles

Text subtitle files the server has next to the movie (SRT, ASS, WebVTT) are saved with the download. Subtitles inside the file are kept. Picture subtitles (PGS, VobSub) play in mpv.

### Style

Settings › Playback › Subtitles sets how they look, with a live preview: size (50 to 200 %), font (sans serif, serif or monospaced), colour, bold, the edge (outline, drop shadow, a background box with its opacity, or none) and its colour, and how far up from the bottom they sit. The same style applies on both players:

- **mpv** gets the matching options (`sub-scale`, `sub-color`, `sub-border-style`, `sub-outline-size`, `sub-back-color`, `sub-margin-y` and so on).
- **The built-in player** on Apple devices styles subtitles inside the file with the system's text style rules; subtitle files saved next to a download are drawn by Siphon itself in your style, because AVPlayer can't load them. On Android, Siphon draws every text subtitle on the built-in player.
- **Styled subtitles** (ASS/SSA, common for anime and signs) keep their own look and only follow the size, unless you turn on *Also restyle subtitles with their own styling*.

### Timing

If subtitles are early or late, the subtitles menu in the player has **Earlier** and **Later** in steps of 0.1 and 0.5 seconds, and **Reset timing**. On mpv it shifts every subtitle; on the built-in player it shifts subtitle files (Siphon draws those itself). Timing is per playback and starts at zero each time.

## Speed

0.5× to 2× on the built-in player; mpv adds 2.5×, 3× and 4×. mpv keeps the pitch natural at every speed.

## Play queue

- **Play Next** puts a movie or episode at the front of the queue, and **Add to Queue** puts it at the end. Both are on its page, and in a download's menu.
- On a show, **Queue** adds the season you're looking at or the whole show (specials left out), in order or shuffled, or plays the season next.
- Adding something that's already queued moves it, so nothing plays twice.
- The **Queue** in Downloads lists what's waiting and says whether each item is downloaded or will stream. Drag to reorder (long-press and drag on Android), swipe or tap × to remove, **Shuffle** to mix up the rest, **Clear** to empty it, **Play** to start.
- When something ends, the player shows the next queued item with the usual countdown. It plays from your download if there is one, otherwise it streams. An item that isn't downloaded while the server is out of reach is skipped, with a note.
- A playlist or collection started with Play all plays its own list first. The queue takes over when that list ends.
- The queue is saved, so it survives a restart.

## Skip intro and credits

Plex's intro and credits markers are saved with every download, including episodes downloaded from a season list, so **Skip intro** and **Skip credits** work with no connection.

## Controls

Tap to show or hide controls; double-tap the left or right third to skip 10 seconds (phones); drag the bar to seek. On the Mac: space plays and pauses, ← and → skip, Esc closes.

## Another player

A downloaded file can be opened in another app: **Open in another app** in a download's menu (the ⋯ button on its page, or a long press in Downloads). On iPhone and iPad that's the share sheet, so VLC, Infuse, the Files app and others that take video files appear; on the Mac it opens the file in your default player, with **Show in Finder** beside it. Streams can't be handed on, because their address carries your Plex sign-in; players such as Infuse can sign in to Plex themselves.
