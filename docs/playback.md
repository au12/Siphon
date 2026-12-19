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

## Controls

Tap to show or hide controls; double-tap the left or right third to skip 10 seconds (phones); drag the bar to seek. On the Mac: space plays and pauses, ← and → skip, Esc closes.
