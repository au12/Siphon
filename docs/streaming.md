# Streaming

On iPhone, iPad and Mac, Siphon also plays titles straight from your server, without downloading them first. Android gets streaming in 0.4.

## Playing a title

On a movie or episode page, **Play** (or **Resume**) streams it. Once a title is downloaded, the page offers the download instead, which plays without a connection.

Siphon picks one of two ways to stream:

- **The original file**, played as it is, when this device can play it and it fits the quality you chose. It's the best picture and the server does no work.
- **A conversion by your server**, when the original won't play on this device or is bigger than the quality you chose. Plex converts it as you watch (on its hardware encoder when it has one) and sends it as HLS.

The player's track menu shows which one is playing ("Playing the original from the server" or "Converting on the server · 4 Mbps 720p").

## Quality

Settings › Streaming has a quality for each kind of connection:

| Connection | Default |
|---|---|
| At home (the server's own network, or a tailnet address) | Original |
| Away from home | 12 Mbps 1080p |
| On cellular (iPhone and iPad) | 4 Mbps 720p |

The choices are Original, 20, 12 and 8 Mbps at 1080p, 4 and 2 Mbps at 720p, and 1 Mbps at 480p. You can change the quality in the player's track menu while watching; the stream carries on from the same moment.

Seeking in a conversion starts a new conversion at the new point, which takes a moment, as in Plex's own apps.

## Away from home

Plex decides whether a stream away from home is allowed. For movies and shows it needs one of: Plex Pass on the server owner's account, Plex Pass on your account, or a Remote Watch Pass on your account. When the server says no, Siphon shows Plex's reason instead of a spinning wheel.

Streaming needs no Plex Pass at home. Converting a **download** to a smaller size still needs Plex Pass, because Siphon uses Plex's Downloads feature for that (see [plex-pass.md](plex-pass.md)); Siphon never saves a stream as a download.

## Subtitles

Subtitle files the server keeps next to a title are fetched when the stream starts, and drawn by Siphon in the same style and timing as downloads (see [playback.md](playback.md#subtitles)). Subtitles inside the file play on the original; a conversion leaves them out and uses the subtitle files.

**Find subtitles…** in the track menu searches for subtitles through your server (Plex's subtitle search, from OpenSubtitles), in your device's languages first. A subtitle you add is saved on the server, so every app sees it, and next to the download when you're watching one.

## Remembered choices

Siphon remembers the audio and subtitle languages you pick for each show and movie, and starts the next episode with them: the same audio language, and subtitles off or in the same language. It works on both players, for streams and downloads. Settings › Streaming › Remember audio and subtitles turns it off.

## Watch state

While you stream, Siphon tells the server how far you are, so Continue Watching and other Plex apps stay right, and it ends the conversion on the server when you stop.

## Profiles

If your Plex account has a Plex Home, Settings › Plex › Profile switches between its people (a protected profile asks for its PIN). Downloads stay on the device for everyone, and each download keeps the watch state of the profile that downloaded it.
