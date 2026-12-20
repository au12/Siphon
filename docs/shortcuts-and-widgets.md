# Shortcuts and widgets

## iPhone and iPad

**Widgets** (long-press the Home Screen › Edit › Add Widget › Siphon):

- **Keep watching**: the download you're partway through, then the newest ones you haven't started, with posters and progress. Tap one to play it. Small, medium and large sizes.
- **Downloads**: how many downloads are ready, and how far along the rest are. Also comes in Lock Screen sizes.

The widgets show what's on the device, so they work offline. Siphon updates them when your downloads change.

**Shortcuts and Siri**, ready to use without setting anything up:

- "Keep watching in Siphon" plays where you left off.
- "What's downloaded in Siphon" says how many downloads are ready and how far along the rest are. In the Shortcuts app it also returns the number.
- "Open my Siphon downloads".

These also appear in Spotlight and can go on the Action button.

## Mac

The same Shortcuts actions, in the Shortcuts app and Spotlight. There are no Mac widgets yet.

## Android

- **Launcher shortcuts** (long-press the Siphon icon): Keep watching, Play queue, Downloads, Search. Drag one to the home screen to keep it there.
- **Keep watching widget**: the next download to watch, with its poster, progress, and how many are ready or downloading. Tap it to play.

## Links

Shortcuts, widgets and automations can open Siphon with these links:

| Link | Opens |
|---|---|
| `siphon://resume` | Keep watching (Android) |
| `siphon://play/<download id>` | That download in the player |
| `siphon://downloads`, `siphon://search`, `siphon://home` | That screen |
| `siphon://queue` | The play queue (Android) |

## Limits

- The iPhone and iPad widgets read what the app shares with them through an App Group. A build signed without App Groups switched on for Siphon in Apple's developer portal installs the widgets, but they show nothing downloaded.
- Tested in CI (the app builds with them, and the snapshot is written) but not yet on a real Home Screen.
