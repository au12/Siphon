# Features

Siphon does one job above all: take movies and shows from your Plex server, put them on your device, and make sure they play with no connection. Around that it's a full Plex app on iPhone, iPad, Mac and Android: streaming, search, music, a play queue, Watch Together and tracker sync.

## Browsing

- **Sign in right in the app** with your Plex email or username and password, and the 6-digit code if your account uses two-step verification. Password managers fill it in. No browser window. If you made your Plex account with Google, Apple or Facebook (so it has no Plex password), **Sign in with a code instead** shows a code for plex.tv/link on any device, with Copy and (on Apple) a QR code; Siphon carries on by itself once you approve, and a code that runs out is replaced with a fresh one. Your password goes only to Plex, and Siphon keeps just Plex's sign-in token in the Keychain (Apple) or encrypted storage (Android).
- Every server on your account is listed, and Siphon picks the fastest connection: on your home network first, then remote, then Plex's relay.
- Home shows your server's own rows (Continue Watching, Recently Added and the rest) plus **Keep watching offline** for downloads you've started. Continue Watching can be hidden in Settings.
- Libraries as poster grids, sorted by title, recently added, release date, year, rating or recently watched, with an unwatched filter. Small, medium or large posters.
- **Search inside each library**: the search field at the top of a library narrows its own grid as you type.
- **Each library remembers** its view (Recommended, Library or Collections), sort and unwatched filter, across launches.
- **Back keeps your place.** Open a show from a long list and go back, and the list is where you left it. Leaving for another section and coming back starts at the top.
- **Press and hold** a poster, an episode or a download for its menu: play or resume, stream, play next, add to queue, shuffle (seasons and shows), download, mark watched or unwatched, and **Go to season** or **Go to show**.
- **From an episode to its show.** An episode's page shows "Show › Season" at the top; each opens that page. Downloads have the same, plus Open in library.
- A show's page has one button for what you're most likely to want: **Resume** the episode in progress or **Play next** unwatched one. Every episode row has its own play button and a progress bar.
- **Opens instantly.** Library pages, shows, episodes, details and artwork are saved on the device as they load, so the next visit shows them straight away (and offline) while Siphon checks the server for changes. Up to 150 MB of library data and 600 MB of artwork on Apple; Android's artwork cache is managed by the system.
- Shows by season, with **Download season**, **Next 3 unwatched** and **Keep downloaded**.
- Every poster carries a small badge for its download: progress, converting, ready or failed.
- **Search** across the server as you type: movies, shows, episodes, collections, playlists, artists, albums and tracks.
- Each library has three views: **Recommended** (its own rows from the server), **Library** (the poster grid) and **Collections**.
- **Collections and playlists** with Play all and Download all; your video playlists have a row on Home.
- **Plex Home profiles**: switch between the people in your Plex Home, with their PIN when a profile has one.
- **Ratings**: your star rating, set with a tap and saved on the server, beside the critics' and audience scores.

## Downloading

- A quality sheet for each download, or a whole batch: Original, 4K HDR, 1080p HDR, 1080p, 720p and Data saver, each with its size and what will happen (see [quality-and-sizes.md](quality-and-sizes.md)).
- Recommended choice marked; your default quality remembered in Settings.
- "Original" never gives you a file this device can't play: Siphon converts or repackages instead, and says so in one sentence.
- Multiple versions of a title (say a 4K and a 1080p file): pick which one to download.
- **Keep downloaded**: the next few unwatched episodes of a show stay on the device; watched ones are removed when you say (see [downloads.md](downloads.md#keep-downloaded)).
- A **storage limit** for Siphon, a free-space reserve for the device, and optional removal of watched kept episodes to make room. The quality sheet says before you start whether it fits.
- Up to four downloads at once; the rest wait in line. **Drag to reorder** the line.
- Pause, resume, retry, remove, from the list or each download's page.
- Conversions use Plex's Downloads queue on your server's hardware; the server's progress shows live.
- Background downloading on iPhone and iPad (the system's background transfer service); on Android 14+ a user-initiated transfer job with no daily time limit (a foreground service before that).
- **Wi-Fi only** (the default) and **charging only**, with **Download now** to skip them for one download.
- A notification when downloads are ready or need attention; a Live Activity on the iPhone Lock Screen and Dynamic Island; a count on the Mac's Dock icon; Android 16's progress notification.

## Streaming

**Play** streams a title from the server: the original file when this device can play it within the quality you chose, otherwise a conversion by your server. A quality for home, away and cellular in Settings, changeable while watching. Details: [streaming.md](streaming.md).

## The check before "Ready"

Every finished download is checked before it's called ready: the size matches exactly, the file starts with the right signature for its container (so an error page saved as a movie is caught), and the player that will play it decodes a little at 2 %, 50 % and 95 %. Conversions that stopped early (a known Plex failure) are caught by their length. A failed check downloads the file again once; if it fails again, the download says why and offers what to do. Details: [downloads.md](downloads.md).

**Preflight** re-checks everything marked Ready, in one tap, before a trip.

## Playback

- mpv plays everything; the built-in player (AVPlayer, ExoPlayer) is used when it can play the file in hardware, for picture in picture, AirPlay and battery life. Settings can force either.
- Resume where you left off; playback speed from 0.5× to 2× (to 4× on mpv); ±10 second skips; double-tap the sides to skip on phones.
- **Picture: Fit, Fill or Stretch**, from the button beside the speed or by pinching on iPhone, iPad and Mac (pinch out to fill, in to fit). Fit shows the whole picture with black bars, Fill fills the screen by trimming the edges, Stretch fills it by changing the picture's shape. Siphon remembers your choice; the default is in Settings › Playback › Picture.
- The picture stays fitted to the screen when you turn an iPad or phone, or resize the window on a Mac, while it plays.
- Audio and subtitle choices, including subtitle files saved next to the download. Siphon **remembers the languages you pick** for each show and movie.
- **Find subtitles…** while watching: Plex's subtitle search, saved on the server and next to the download.
- **Open in another app**: hand a downloaded file to VLC, Infuse or the Files app on iPhone and iPad, to any player or Finder on the Mac, or to any video app on Android.
- **Subtitle style** (size, font, colour, outline, shadow or box, position) on both players, and **subtitle timing** in 0.1 s steps while watching. See [playback.md](playback.md#subtitles).
- **Skip intro** and **Skip credits** from Plex's markers, offline too; **Next episode** with a five-second countdown when the next one is downloaded.
- Picture in picture; lock-screen and Control Center controls on Apple devices.
- Keyboard on the Mac: space, ← and →, Esc.

## Play queue

Line up movies and episodes to play one after another: **Play Next** or **Add to Queue** on a movie or episode, and **Queue** on a show for its season or the whole show, in order or **shuffled**. The queue (in Downloads) can be dragged into a new order, shuffled or cleared; each item plays from its download when there is one, otherwise from the server. Details: [playback.md](playback.md#play-queue).

## Music

Music libraries with gapless playback, lock-screen and headset controls, synced lyrics and album downloads. Details: [music.md](music.md).

## Watch Together

Watch in step with someone nearby, each from your own copy, peer to peer over Wi-Fi, a hotspot or Tailscale: works offline with downloads. Details: [watch-together.md](watch-together.md).

## Trackers

Trakt, Simkl, MyAnimeList and AniList: what you watch, offline included, is marked there when you're back online. Details: [trackers.md](trackers.md).

## Shortcuts and widgets

Keep watching and Downloads widgets and Siri shortcuts on iPhone and iPad; launcher shortcuts and a Keep watching widget on Android. Details: [shortcuts-and-widgets.md](shortcuts-and-widgets.md).

## Watch state

Progress and watched marks are saved on the device as you watch and sent back to Plex when the server is reachable; changes made elsewhere come back the other way for downloads you haven't touched.

## Look and feel

- Five free themes (Forest, Ink, Harbor, Midnight, Paper) and your own accent colour. Nothing is locked behind a purchase, because there are no purchases.
- **Make your own theme** from four colours; Siphon works out the other shades and warns when text would be hard to read. **Share it** as a link or a QR code that adds it to Siphon on another device. See [themes.md](themes.md).
- Phone and tablet layouts on both platforms; a sidebar on iPad, Mac and Android tablets.
- Small animations that mean something: liquid brass for downloading, moving stripes while the server converts, a sweep while checking, a pop when a download is ready, and a drop that fills as a kept show's episodes arrive.

## Help

A debug log you can switch on and share as one file. It never contains your Plex sign-in. See [troubleshooting.md](troubleshooting.md).
