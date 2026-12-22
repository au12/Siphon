# Troubleshooting

Start with **Settings › Help and support › Check everything**. It goes through your sign-in, server, library, downloads and storage, and says what's wrong. If that doesn't settle it, switch on **debug mode**, make the problem happen again, then **Make a report**: one file to share.

| What you see | What to do |
|---|---|
| "Converting downloads needs Plex Pass" | Your Plex account has no Plex Pass. Download the original, or get Plex Pass. |
| "…hasn't allowed downloads for your account" | Ask the server's owner to turn on *Allow downloads* for you in Plex. |
| Stuck on "Waiting for … to start converting" | Plex converts one item at a time; others wait in its queue. Check the server is awake and transcoding works (Plex Web → Dashboard). |
| "Needs HEVC encoding turned on" | Turn on HEVC encoding in the server's Transcoder settings, or pick 1080p. |
| "Downloaded, but it won't play" | The file is damaged on the server or uses something this device can't decode. Pick a converted quality. |
| "Not enough free space" | Free space on the device (Downloads shows what Siphon uses), then Retry. |
| "Waiting for Wi-Fi" (Android) | Downloads over mobile data are off; turn them on in Settings if you want. |
| Downloads stop overnight on Android 15 | Android limits background transfers to about six hours a day; open Siphon to continue. |
| "Sign in to Plex again" on Home | Plex stopped accepting the saved sign-in, for example after a password change. Your library and downloads stay; tap Sign in. |
| "Episodes aren't saved yet" offline | Siphon hadn't finished copying your library. Leave it open for a minute with a connection to your server. |
| A Ready download fails Trip check | Its file went missing or changed size (for example, storage was cleaned up). Tap Retry. |
