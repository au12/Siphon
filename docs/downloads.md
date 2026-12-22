# Downloads

## How a download works

1. **Plan.** The quality sheet works out the plan: take the original, have Plex repackage it, or have Plex convert it.
2. **Convert (if needed).** Siphon adds the item to Plex's Downloads queue on the server. Plex converts one item at a time, using the hardware encoder when the server has one; Siphon shows the server's percentage and waits.
3. **Transfer.** The file comes down in chunks of 32 MB (bigger for very big files, so no file has more than about 256). Each chunk is checked against the byte range it asked for, written at its place in the file and synced to storage before it counts. If the file on the server changes size halfway, that part starts over rather than mixing two files.
4. **Check.** See below. Only then is it Ready.

## Why it doesn't fail like Plex's downloads

- **Resumable at chunk level.** A dropped connection loses at most the chunks in flight. Failed chunks retry with growing waits (4 s up to 5 min, eight times); a network error picks a fresh connection to the server first, so leaving home mid-download switches to the remote address.
- **Background transfers.** On iPhone and iPad, chunks move to the system's background transfer service when you leave the app, so downloads continue while it is suspended or closed, and the app is woken briefly to queue the next file. On Android 14 and newer, downloads run as a *user-initiated data transfer job*: the system shows its progress notification, waits for Wi-Fi or a charger itself when you've asked for that, and has no daily time limit. Android 10 to 13 use a foreground service with a notification.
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

Checks run one at a time, because decoders are shared and a busy one can fail a good file. When the built-in player's check fails, Siphon runs it again a few seconds later, then lets mpv check the file; a file that only mpv can play is marked Ready to play in mpv. An mpv check that ran out of time (rather than finding a fault) runs once more.

A file that still fails is downloaded again once. If it fails again the download shows the reason, for example *"Downloaded, but it won't play: Playback stalled at 50 %. Try a converted quality."*

## Keep downloaded

On a show's page, **Keep downloaded** keeps the next few unwatched episodes on the device without you thinking about it:

- **Keep**: the next 1, 2, 3, 5 or 10 unwatched episodes, or all of them. Specials are left out unless you include them.
- **Quality**: any of the qualities, including Original.
- **When one is watched**: remove it right away, remove it a day later (the default, so you can still finish a scene or show someone), or keep it.

Siphon checks kept shows when it opens, after you finish watching something, when you pull to refresh Downloads (Apple) or tap **Check now** (Android), and in the background every few hours (Android) or when iOS gives it time. Each check reads the show's episodes from the server and the watched marks (yours on the device win over the server's), then:

- adds the episodes that should be on the device and aren't;
- removes the show's watched episodes when their time comes;
- removes an unwatched episode only if it has fallen out of the window *and* isn't finished downloading.

It never removes a finished, unwatched episode, a download you made yourself, another show's downloads, or whatever is playing. Stopping a kept show asks whether to remove its downloads or keep them as ordinary downloads. If a check can't do everything (the server is unreachable, the storage limit is reached), the reason shows under the show in Downloads.

## Wi-Fi only and charging only

- **Download over mobile data / cellular** is off by default, so downloads wait for Wi-Fi. Low Data Mode, personal hotspots and metered Wi-Fi count as mobile data.
- **Only while charging** holds downloads until the device is plugged in.

A waiting download says why (*"Waiting for Wi-Fi"*, *"Waiting for a charger"*) and has **Download now**, which skips both conditions for that one download. On iPhone and iPad, transfers the system has already taken over in the background can't be paused for a charger; they finish, and the next ones wait.

## Storage limit

Settings › Storage:

- **Storage limit**: the most Siphon's downloads may take (8 GB to 256 GB, or no limit).
- **Keep free on this device**: space Siphon always leaves for everything else (1 to 20 GB; 2 GB by default).
- **Remove watched to make room**: when a new download doesn't fit, remove watched episodes that a kept show downloaded, oldest watched first. Downloads you made yourself are never removed automatically.

The quality sheet says before you download whether something fits, what it would remove to make room, or how much space is missing. Going past your own limit is allowed with **Download anyway**; the free-space reserve is not, because a full phone stops working properly. Queued downloads count at their estimated size, so a long queue can't overfill the device.

## Notifications and progress

- **Ready or failed**: a notification when a download is checked and ready, or needs attention, while you're away from Siphon. Settings › Downloads › *Tell me when downloads are ready* turns them off.
- **iPhone**: a Live Activity on the Lock Screen and in the Dynamic Island while downloads move: the current title, its progress and how many are left.
- **Mac**: the Dock icon shows how many downloads are in progress.
- **Android**: one progress notification for all downloads; on Android 16 it is the new progress-centric style.

## Trip check

**Trip check**, at the top of Downloads, re-checks every Ready download's files (present and the right size) in a second or two and tells you everything will play, or which need attention.

## Storage

- Apple: in the app's Application Support folder, excluded from iCloud and device backups.
- Android: the app's own storage on the device (`Android/data/com.au12.siphon`), removed if the app is uninstalled.
- Each download is a folder with its media, artwork, subtitle files and a `record.json`. There's no shared index that one bad write could ruin; every write is atomic.
- Siphon keeps the free space you set (2 GB unless you change it) and won't start a download that doesn't fit.
