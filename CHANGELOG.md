# Changelog

## v1.1.0 — 2026-12-25

The screen stays on while a video plays, and the player has the features you'd expect from a Plex app.

### Added
- **Chapters**, as marks on the timeline and in a list, from Plex or from the file itself.
- **Preview pictures** while you drag along the timeline, when your server has made them. They're saved with new downloads, and with older ones the next time you play them, so they work offline.
- **A sleep timer**: 15 to 90 minutes, or when this title ends.
- **Skipping intros and credits by itself**, if you turn it on in Settings › Player. Going back into one plays it.
- **Playback info**, **Switch player** (the same title in the other player, from where you are) and **Lock the controls**, all in the player's More menu.
- **Hold a finger on the picture for double speed.** Pinch to fill the screen or fit the picture on Android too.
- **Sound timing** in mpv, for when the sound and the picture don't match.
- **More keyboard shortcuts**: chapters, subtitles, next title, jump to any tenth, playback info.
- **Android**: slide up or down for brightness and volume, headset and Bluetooth buttons, and buttons in the picture-in-picture window.

### Fixed
- **The screen no longer goes to sleep during a video.** On iPhone, iPad and Mac it did whenever mpv was playing. On Android it stayed on even while paused, which it no longer does.
- **Freezes and crashes in the player.** mpv has its own thread, and nothing keeps running after you close a video.
- **Lost places.** Closing a video early no longer loses where you were, and changing quality or player keeps your speed, tracks and timing.
- **When a video can't play**, the player says so and offers to try again or use the other player. A lost connection no longer counts as finishing a title.
- **Sound.** A call, another app or unplugged headphones pause the video, and music and video never play over each other.
- **A video opened right after closing another** keeps its sound on iPhone and iPad.
- **The controls stay up** while VoiceOver or Switch Control is on.
- **Signing in on iPhone and iPad**: typing works again after you show the password.
- **Watch Together on Android** keeps following the host when the controls fade.
- **Downloads** no longer get stuck after a quick pause and resume, and one that was waiting for your server carries on by itself once it's back.

## v1.0.0 — 2026-12-22

Siphon is rebuilt. Your whole library lives on the device, so it opens at once and looks the same with or without a connection. The queue has a place of its own, signing in works, and every screen is new. Downloads and playback, which worked, are the parts that stayed.

### Added
- **Your library offline.** Every movie and show on your server is kept on the device with its details and episode lists. With no connection you browse the same Home, Movies, TV Shows, collections and playlists as online. A show shows all its seasons and episodes: a green check marks what's downloaded, and the rest is greyed out but still there.
- **A Queue tab.** The queue sits in the tab bar on phones and in the sidebar on iPad, Mac and Android tablets, with a count, and on Home when there's something in it. Add to it from any movie, episode, season or show, offline too. Without a connection it plays what's on the device and keeps the rest in place for later.
- **A sidebar that stays put** on iPad, Mac and Android tablets: Home, Search, each library with its size, Collections, Playlists, Queue, Downloads, Watch Together and Settings, with the space downloads take and your server at the bottom.
- **Home shows what's going on**: carry on watching, up next in your queue, what's downloading, what's new, what's on this device, and your playlists.
- **Filters in every library**: unwatched, on this device, and by genre, with five ways to sort and letters down the side to jump by.
- **Settings › Help and support › Check everything** walks through your sign-in, server, library, downloads and storage, and says what's wrong in plain words. **Make a report** puts the same with recent activity in one file, with names, addresses and sign-ins left out.
- **Two more looks**, Marquee and Daylight, beside the rebuilt Forest. All free.

### Changed
- **Every screen is redesigned.** Big pictures, buttons with words on them, and nothing tucked away: Play, Queue, Download and Mark watched are on the page, not behind a menu.
- **Settings** are one short list where each row says how things stand, with a page behind each.
- **Trip check** (was Preflight) is at the top of Downloads.

### Fixed
- **Signing in.** Signing in with an email and password stopped halfway: closing the sign-in screen cancelled the steps that follow it. It now carries on until your library is open, tries again by itself when Plex is slow, and says what went wrong when something does.
- **A sign-in that has run out** no longer empties the app. Your library and downloads stay, and a line on Home asks you to sign in again.
- **A video that could freeze as it started** on iPhone, iPad and Mac, when the player and the app each waited for the other, now always starts.

### Faster
- **Pages open from the device first.** Libraries, shows and searches in a library no longer wait for the server. Siphon checks for changes in the background and only fetches what's different.
- **Scrolling while downloading** is smooth: a download's progress no longer redraws every poster on the screen.

## v0.5.1 — 2026-12-20

The picture now stays fitted when you turn an iPad mid-play, and you can choose how it fills the screen.

### Fixed
- **Turning an iPad (or phone) while a video plays** no longer leaves the picture at its old size, crammed toward a corner. Start in portrait, turn to landscape, and the picture fills the screen as it should, for downloads and streams alike. The same goes for resizing the window on a Mac.

### Added
- **Fit, Fill or Stretch**, as in Plex: Fit shows the whole picture with black bars, Fill fills the screen by trimming the edges, Stretch fills it by changing the shape. Pick it from the button beside the playback speed, or pinch on iPhone, iPad and Mac (out to fill, in to fit). Siphon remembers your choice, and Settings › Playback › Picture sets the default. On both platforms and both players.

## v0.5.0 — 2026-12-20

Siphon is quicker to get around and easier to start. Sign in right in the app, get from any episode to its show, press and hold anything for its menu, and pages open instantly from what's already on the device.

### Added
- **Native sign-in.** Sign in with your Plex email or username and password inside the app, with the 6-digit code when your account uses two-step verification; password managers fill it in. Accounts made with Google, Apple or Facebook use **Sign in with a code instead**: a big code for plex.tv/link with Copy, a QR code on Apple, and the system browser if you want it there. Siphon carries on by itself once you approve, and swaps in a fresh code if one runs out.
- **Press and hold for a menu** on posters, episodes and downloads: play or resume, stream, play next, add to queue, shuffle a season or show, download, mark watched or unwatched, and go to the season or show.
- **From an episode to its show.** Episode pages (and downloaded episodes) show "Show › Season" at the top, and each part opens that page.
- **Search inside each library**, narrowing its grid as you type.
- **Resume or Play next on every show**, for the episode you're most likely to want, and a play button and progress bar on every episode row.
- **More sorts**: release date and recently watched, beside title, recently added, year and rating.

### Changed
- **New type.** Titles are set in Fraunces, a soft, slightly wonky serif, and everything else in Radio Canada, which stays clear at small sizes. Both follow the system text size.
- **Pages open instantly.** Libraries, shows, episodes, details and artwork are saved on the device as they load. The next visit shows them straight away, even offline, while Siphon checks the server for changes. Artwork stays cached whether you reach your server at home or away.
- **Back keeps your place.** Going back to a long list (your TV shows, say) puts you where you were. Leaving for another section and coming back starts at the top.
- **Each library remembers** its view (Recommended, Library or Collections), sort and unwatched filter, across launches.
- **Signing out** also clears the saved library data and artwork, so the next account starts clean.

### Fixed
- **Sign-in through Plex's web page** often didn't return to Siphon after you'd signed in, and the page showed ads. Sign-in now happens in Siphon itself, and the plex.tv/link code never opens a browser inside the app.

## v0.4.0 — 2026-12-20

Siphon is now a full Plex app on every platform. Android catches up with streaming and search, and everywhere you get music, a play queue, Watch Together, tracker sync, and widgets and shortcuts.

### Added
- **Android catches up with 0.3:** streaming with a quality for home, away and cellular (changeable while watching), search, Recommended, Library and Collections views, collections and playlists, Plex Home profiles, remembered audio and subtitles, Find subtitles…, and Open in another app.
- **Play queue.** Play Next and Add to Queue on any movie or episode. On a show, Queue adds the season or the whole show, in order or shuffled. The Queue (in Downloads) drags into a new order, shuffles or clears. Each item plays from its download when there is one, otherwise from the server, and the player moves on to the next by itself.
- **Music** on every platform. Music libraries, gapless playback, lock-screen, headset and car controls, synced lyrics (tap a line to jump there), a queue you drag to reorder, and album and playlist downloads with their lyrics for offline.
- **Watch Together.** Host from the player, and others nearby join from Home: on the same Wi-Fi, a phone's hotspot, or by address on a Tailscale tailnet. Everyone plays their own copy, so with downloads it works with no internet at all. Peer to peer, across iPhone, iPad, Mac and Android.
- **Trakt, Simkl, MyAnimeList and AniList.** Connect any of them in Settings › Trackers. What you watch (90 % through, or marked watched) is sent there, offline watches included once you're back online.
- **Ratings.** Rate movies and episodes with stars, saved on your server, next to the critics' and audience scores.
- **Widgets and shortcuts.** On iPhone and iPad: Keep watching and Downloads widgets, and Siri shortcuts ("Keep watching in Siphon", "What's downloaded in Siphon"). On the Mac: Shortcuts actions. On Android: launcher shortcuts and a Keep watching widget. `siphon://` links open screens and downloads.

### Changed
- **Android's music player** uses proper next and previous track buttons. The download line is labelled "Waiting to download" so it isn't confused with the play queue.

### Not in this release
- **Live TV and DVR** moved to the roadmap. Plex's tuner APIs aren't documented and there was no tuner to test with. See ROADMAP.md.

## v0.3.2 — 2026-12-20

Fixes for the player on iPad: the picture fills the screen in landscape, and the timeline stays where you drop it.

### Fixed
- **The picture fills the screen after turning an iPad to landscape.** mpv kept drawing at the size the player opened with, so the video sat small in the bottom-left corner. It now follows the screen's size, and a paused picture is redrawn.
- **The timeline stays where you let go.** While dragging, the timeline's length holds still, and after you let go the thumb stays at the spot until the player gets there, so it no longer jumps elsewhere. Each seek is now written to the debug log (where it was asked to go and where it ended up), in case anything still goes wrong.

## v0.3.1 — 2026-12-20

A fix for iPad: the Downloads item in the sidebar opens again.

### Fixed
- **Downloads opens from the iPad sidebar.** Tapping Downloads did nothing while every other sidebar item worked. The row's download count now lives in its own small view, and a new UI test taps every sidebar item on an iPad simulator.

## v0.3.0 — 2026-12-19

Siphon on iPhone, iPad and Mac is now a full Plex app as well as a downloader: stream with a quality for home, away and cellular, search, browse collections and playlists, and switch Plex Home profiles. Android gets these in 0.4.

### Added
- **Streaming (iPhone, iPad and Mac).** Play streams a title from your server: the original file when this device can play it within the quality you chose, otherwise a conversion by your server's encoder. Qualities from 1 Mbps 480p to Original, set separately for home, away and cellular, and changeable in the player while watching. When Plex won't stream away from home (it needs Plex Pass on the server owner's account, your Plex Pass, or a Remote Watch Pass), Siphon shows Plex's reason.
- **Search** across your server as you type: movies, shows, episodes, collections and playlists.
- **Recommended, Library and Collections** views for each library, **collections and playlists** with Play all and Download all, and your video playlists on Home.
- **Plex Home profiles.** Switch between the people in your Plex Home (with their PIN when a profile has one). Downloads stay for everyone, and each keeps the watch state of the profile that downloaded it.
- **Remembered audio and subtitles.** The languages you pick for a show or movie are used for its next episode too, on both players. It can be turned off in Settings.
- **Find subtitles…** in the player: Plex's subtitle search, in your device's languages first. A subtitle you add is saved on the server and next to the download.
- **Open in another app.** Hand a downloaded file to VLC, Infuse or the Files app on iPhone and iPad, or to any player (or Finder) on the Mac.

### Fixed
- **Android's built-in player keeps the picture's shape.** It stretched every video to the screen: 16:9 on a 20:9 phone, wide films, and anything watched with the phone upright.

## v0.2.0 — 2026-12-19

Siphon now keeps your shows downloaded by itself, within limits you set, and you can make it look and read the way you like.

### Added
- **Keep downloaded.** On a show's page, keep the next 1, 2, 3, 5 or 10 unwatched episodes (or all of them) on the device in the quality you choose. Siphon adds the next ones as you watch and removes watched ones right away, a day later, or never. It never removes an unwatched finished episode, a download you made yourself, or what's playing.
- **Storage limit.** Cap what Siphon's downloads may take, keep space free for everything else, and optionally remove watched kept episodes (oldest first) to make room. The quality sheet says before you start whether a download fits.
- **Wi-Fi only and charging only.** Downloads wait for Wi-Fi (the default) or a charger, say why they're waiting, and have **Download now** to skip the wait for one download.
- **Notifications** when a download is ready or needs attention, a **Live Activity** on the iPhone Lock Screen and Dynamic Island, a download count on the Mac's Dock icon, and Android 16's progress notification.
- **Your own theme.** Pick four colours and Siphon works out the rest, warning when text would be hard to read. Share it as a link or QR code that adds it to Siphon on another device.
- **Subtitle style**: size, font, colour, bold, outline, shadow or background box, and position, on both players, with a live preview.
- **Subtitle timing**: move subtitles earlier or later in 0.1 and 0.5 second steps while watching.
- **Poster size** (small, medium, large) and a switch to hide Continue Watching on Home.
- **Faster playback** up to 4× on mpv.

### Changed
- **Android 14 and newer download as a user-initiated transfer job** instead of a foreground service, so there's no daily time limit and the system waits for Wi-Fi or a charger itself.

### Fixed
- **Skip intro and Skip credits now work offline for every episode**, including ones downloaded from a season list, which were missing Plex's markers.
- **Subtitle files saved next to a download now show on the built-in player** on iPhone, iPad and Mac. AVPlayer can't load them, so Siphon draws them itself.
- **Subtitles on Android's mpv player now have fonts to draw with**, so text subtitles that came out blank show.
- Android no longer adds a new app-lifecycle watcher every time the main screen is recreated.
- **A good file is no longer called broken because the device was busy.** Checks run one at a time; a check that fails in the built-in player runs again, then in mpv, and a file only mpv can play is marked Ready to play in mpv. The Android check also no longer resets the decoder before its first frame, which made some good files fail it. Before, a stalled decoder could make Siphon download a good file again, or mark it as won't play.
- **Overlay subtitles fit the picture when the phone is upright**, instead of being sized for the whole screen.
- **The picture shows in mpv on Android.** mpv started before the video surface existed, gave up on the picture for the whole file and played sound and subtitles over black; it now waits for the surface.
- **Subtitle files and artwork are retried and repaired.** They were fetched once and a failure was ignored, so a download could be Ready without its subtitle file; each piece is now saved as it arrives, retried, and fetched again later if still missing.
- **Next episode on Android shows its picture.** The player screen kept the first episode's surface and controls, so the next episode played over black and taps went to the old player.
- A download that a keep-downloaded rule removed while its subtitle file was still being fetched no longer logs an error and a retry.

## v0.1.0 — 2026-12-19

The first version of Siphon: download movies and shows from your Plex server to iPhone, iPad, Mac and Android, checked to play before they're called ready.

### Added
- **Quality choices with real size estimates.** Original, 4K HDR, 1080p HDR, 1080p, 720p and Data saver, each showing what will happen to the file and roughly how big it will be, before you download.
- **"Original" that always plays.** Siphon checks the file's video, audio, HDR and container against what this device can play. When the original won't play properly, it has Plex convert it at similar quality (or repackage it without re-encoding) instead.
- **Conversions on the server's hardware.** Uses Plex's own Downloads queue (Plex Pass), so your server's hardware encoder does the work; HEVC keeps HDR when the server can encode it.
- **Downloads that survive anything.** Files come down in chunks that are written and synced one at a time, so a dropped connection, a locked phone or a restart resumes where it stopped. On iPhone and iPad they keep going in the background.
- **A check before "Ready".** Every finished download is checked: size, file signature, and a test decode at 2 %, 50 % and 95 % on the player that will play it. A bad file is downloaded again, never shown as ready.
- **Preflight.** One tap re-checks everything before a trip.
- **Two players, picked per file.** The built-in player (picture in picture, AirPlay, longer battery) when it can play the file with hardware decoding; mpv for everything else. Settings can force either.
- **Watch state that syncs.** Progress and watched marks made offline go back to Plex when you're online again.
- **Skip intro and credits, next episode**, audio and subtitle choices, playback speed.
- **Free themes.** Forest, Ink, Harbor, Midnight and Paper, plus your own accent colour. No purchases, no analytics.
- **A debug log** you can switch on and share as one file.
