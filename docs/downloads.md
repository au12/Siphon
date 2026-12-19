# Downloads

## How a download works

1. **Plan.** The quality sheet works out the plan: take the original, have Plex repackage it, or have Plex convert it.
2. **Convert (if needed).** Siphon adds the item to Plex's Downloads queue on the server. Plex converts one item at a time, using the hardware encoder when the server has one; Siphon shows the server's percentage and waits.
3. **Transfer.** The file comes down in chunks of 32 MB (bigger for very big files, so no file has more than about 256). Each chunk is checked against the byte range it asked for, written at its place in the file and synced to storage before it counts. If the file on the server changes size halfway, that part starts over rather than mixing two files.
4. **Check.** See below. Only then is it Ready.

## Why it doesn't fail like Plex's downloads

- **Resumable at chunk level.** A dropped connection loses at most the chunks in flight. Failed chunks retry with growing waits (4 s up to 5 min, eight times); a network error picks a fresh connection to the server first, so leaving home mid-download switches to the remote address.
- **Background transfers.** On iPhone and iPad every chunk is a background transfer, so downloads continue while the app is suspended or closed, and the app is woken briefly to queue the next file. On Android a foreground service with a notification keeps them going (Android 15 limits these services to about six hours a day; anything left continues when you open Siphon).
- **Conversions checked while away.** On iPhone and iPad, Siphon keeps asking the server whether a conversion is done using background requests, so the download starts without you opening the app.
- **Nothing is trusted until checked.** An HTML error page, a truncated file or a conversion that stopped early can't become "Ready".

## The check before "Ready"

| Check | Catches |
|---|---|
| Size equals the server's size, byte for byte | Missing or extra bytes |
| The first bytes match the container (MKV, MP4, TS and others) | Error pages and junk saved as media |
| The length is at least 97 % of the title's length | Conversions that stopped early |
| A test decode at 2 %, 50 % and 95 % on the player that will play it | Damaged files, unsupported streams |

The test decode uses the built-in decoder for files that play in the built-in player (AVFoundation on Apple devices, MediaCodec on Android) and a headless mpv for the rest. On iPhone and iPad, decoders are limited while the app is in the background, so a check that can't finish there waits until the app is open instead of failing.

A failed check downloads the file again once. If it fails again the download shows the reason, for example *"Downloaded, but it won't play: Playback stalled at 50 %. Try a converted quality."*

## Preflight

Downloads → Preflight re-checks every Ready download's files (present and the right size) in a second or two and tells you everything will play, or which need attention.

## Storage

- Apple: in the app's Application Support folder, excluded from iCloud and device backups.
- Android: the app's own storage on the device (`Android/data/com.au12.siphon`), removed if the app is uninstalled.
- Each download is a folder with its media, artwork, subtitle files and a `record.json`. There's no shared index that one bad write could ruin; every write is atomic.
- Siphon keeps 1 GB free and won't start a download that doesn't fit.
