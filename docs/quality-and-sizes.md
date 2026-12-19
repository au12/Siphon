# Qualities and sizes

| Choice | Video | Audio | Notes |
|---|---|---|---|
| **Original** | As on the server | As on the server | Downloaded as-is when it plays properly here; otherwise converted at similar quality. |
| **4K HDR** | HEVC, up to 3840×2160, 20 Mbps, HDR kept | DD+ 5.1, 640 kbps | Needs HEVC encoding on the server. |
| **1080p HDR** | HEVC, up to 1920×1080, 10 Mbps, HDR kept | DD+ 5.1, 640 kbps | |
| **1080p** | H.264, up to 1920×1080, 8 Mbps | AAC stereo, 256 kbps | Plays everywhere. |
| **720p** | H.264, up to 1280×720, 4 Mbps | AAC stereo, 192 kbps | |
| **Data saver** | H.264, up to 854×480, 1.5 Mbps | AAC stereo, 128 kbps | |

Bitrates are ceilings. A source that is already smaller than a choice isn't converted up: Siphon downloads the original when it plays and fits within 15 % of the choice ("The original is already this small").

## How sizes are estimated

- **Original**: the exact file size from Plex.
- **Conversions**: video bitrate × length, plus audio, plus 1 % for the container. The video bitrate is the lower of the choice's ceiling and an equivalent of the source's quality (HEVC needs about 60 % of H.264's bitrate for the same picture; lower resolutions scale by area to the power 0.75). Sizes show with "≈" until the file exists.

The formula is written once in `spec/reference.py`; the Swift and Kotlin apps reproduce every one of its 30 test cases bit for bit.

## What "Original" decides

For each player on the device (mpv and the built-in one), Siphon checks the container, video codec, resolution and bit depth against the hardware decoders, whether software decoding would be too heavy for the device, Dolby Vision profiles, whether HDR needs an HDR screen, and the audio codec. Then:

1. If a player can play it properly, the original is downloaded as-is and plays in the best player for it.
2. If not, and the account has Plex Pass, Plex converts it at similar quality (keeping HDR when the device shows HDR and the server can encode HEVC).
3. Without Plex Pass, the original is downloaded with a warning that it may not play smoothly.

With **Prefer the built-in player** on, an MKV whose contents the built-in player can decode is repackaged as MP4 by Plex without re-encoding (same quality, picture in picture works).
