# Troubleshooting

Turn on **Settings → Help → Keep a debug log**, reproduce the problem, then **Share the log**.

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
| A Ready download fails Preflight | Its file went missing or changed size (for example, storage was cleaned up). Tap Retry. |
