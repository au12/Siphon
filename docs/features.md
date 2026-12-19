# Features

Siphon does one job: take movies and shows from your Plex server, put them on your device, and make sure they play with no connection.

## Browsing

- Sign in with Plex in the browser (or with a code at plex.tv/link). Every server on your account is listed, and Siphon picks the fastest connection: on your home network first, then remote, then Plex's relay.
- Home shows your server's own rows (Continue Watching, Recently Added and the rest) plus **Keep watching offline** for downloads you've started.
- Libraries as poster grids, sorted by title, recently added, year or rating, with an unwatched filter.
- Shows by season, with **Download season** and **Next 3 unwatched**.
- Every poster carries a small badge for its download: progress, converting, ready or failed.

## Downloading

- A quality sheet for each download, or a whole batch: Original, 4K HDR, 1080p HDR, 1080p, 720p and Data saver, each with its size and what will happen (see [quality-and-sizes.md](quality-and-sizes.md)).
- Recommended choice marked; your default quality remembered in Settings.
- "Original" never gives you a file this device can't play: Siphon converts or repackages instead, and says so in one sentence.
- Multiple versions of a title (say a 4K and a 1080p file): pick which one to download.
- Free space checked before you start, with a reserve so the device keeps working.
- Up to four downloads at once; the rest wait in line. **Drag to reorder** the line.
- Pause, resume, retry, remove, from the list or each download's page.
- Conversions use Plex's Downloads queue on your server's hardware; the server's progress shows live.
- Background downloading on iPhone and iPad (the system's background transfer service), a foreground service with a progress notification on Android.
- Downloads over mobile data are off by default.

## The check before "Ready"

Every finished download is checked before it's called ready: the size matches exactly, the file starts with the right signature for its container (so an error page saved as a movie is caught), and the player that will play it decodes a little at 2 %, 50 % and 95 %. Conversions that stopped early (a known Plex failure) are caught by their length. A failed check downloads the file again once; if it fails again, the download says why and offers what to do. Details: [downloads.md](downloads.md).

**Preflight** re-checks everything marked Ready, in one tap, before a trip.

## Playback

- mpv plays everything; the built-in player (AVPlayer, ExoPlayer) is used when it can play the file in hardware, for picture in picture, AirPlay and battery life. Settings can force either.
- Resume where you left off; playback speed from 0.5× to 2×; ±10 second skips; double-tap the sides to skip on phones.
- Audio and subtitle choices, including subtitle files saved next to the download. Subtitle size in Settings.
- **Skip intro** and **Skip credits** from Plex's markers; **Next episode** with a five-second countdown when the next one is downloaded.
- Picture in picture; lock-screen and Control Center controls on Apple devices.
- Keyboard on the Mac: space, ← and →, Esc.

## Watch state

Progress and watched marks are saved on the device as you watch and sent back to Plex when the server is reachable; changes made elsewhere come back the other way for downloads you haven't touched.

## Look and feel

- Five free themes (Forest, Ink, Harbor, Midnight, Paper) and your own accent colour. Nothing is locked behind a purchase, because there are no purchases.
- Phone and tablet layouts on both platforms; a sidebar on iPad, Mac and Android tablets.
- Small animations that mean something: liquid brass for downloading, moving stripes while the server converts, a sweep while checking, a pop when a download is ready.

## Help

A debug log you can switch on and share as one file. It never contains your Plex sign-in. See [troubleshooting.md](troubleshooting.md).
