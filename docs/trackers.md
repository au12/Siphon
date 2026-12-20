# Trackers: Trakt, Simkl, MyAnimeList and AniList

Siphon can mark what you watch on Trakt, Simkl, MyAnimeList and AniList, including what you watched offline. Connect any of them in **Settings › Trackers**.

## What gets sent

- A movie or episode counts as watched once you're **90 % of the way through**, or when you mark it watched. This applies to downloads and streams alike.
- Watches are **queued on the device** and sent when you're online. A week of offline viewing on a trip goes up when you land, each with the time you watched it.
- **Trakt and Simkl** match titles by the IMDb, TMDB and TVDB IDs that Plex already has.
- **MyAnimeList and AniList** match by title (and "Show Season N" for later seasons) and set your episode progress.
- Siphon only sends to the trackers you connect, and only what you've watched. It never reads your tracker history.

## Connecting

| Tracker | How you sign in |
|---|---|
| Trakt | A code shown in Siphon that you enter at trakt.tv/activate |
| Simkl | A code shown in Siphon that you enter at simkl.com/pin |
| MyAnimeList | The MyAnimeList sign-in page opens and returns to Siphon |
| AniList | The AniList page shows a token; paste it into Siphon |

Disconnecting deletes the sign-in from the device (Keychain on Apple, encrypted storage on Android).

## For people building Siphon

Each tracker needs its own API client registered by whoever builds the app. The client IDs come from the build environment (repo secrets in CI). A build without an ID shows "Not set up in this build" for that tracker.

| Secret | Where to register | Redirect / notes |
|---|---|---|
| `TRAKT_CLIENT_ID`, `TRAKT_CLIENT_SECRET` | trakt.tv › Settings › Your API Apps | Redirect `urn:ietf:wg:oauth:2.0:oob` (device codes) |
| `SIMKL_CLIENT_ID` | simkl.com › Settings › Developer | PIN sign-in, no redirect needed |
| `MAL_CLIENT_ID` | myanimelist.net › Account Settings › API | App type "other", redirect `siphon://mal` |
| `ANILIST_CLIENT_ID` | anilist.co › Settings › Developer | Redirect `https://anilist.co/api/v2/oauth/pin` |

## Limits

- Tested in CI against a mock of each service's API, not the real services yet.
- Anime matching by title can miss a show whose title on Plex differs from MyAnimeList or AniList. Such a show is logged and skipped, never matched to the wrong one.
