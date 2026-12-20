# Privacy

- Siphon talks to **plex.tv** (sign-in, your account's servers), **your Plex servers**, and only if you connect them, **Trakt, Simkl, MyAnimeList or AniList** (to mark what you watched). Nothing else: no analytics, no crash reporting, no accounts of ours.
- **Watch Together** goes straight between your devices on the local network or your tailnet. It sends the title's server and ID, the device's name, and play, pause and position. No server of ours is involved.
- Tracker sign-ins are kept like the Plex token. Watches waiting to be sent sit in a small file on the device until they're delivered.
- **Signing in**: your email or username, password and any two-step code go straight to plex.tv over https, the same request Plex's own apps make. Siphon never saves or logs your password; it keeps only the sign-in token Plex sends back.
- **Saved library data** (the server's answers for library pages, details and artwork) sits in the app's cache folder so pages open instantly and offline. The system may clear it when space is low; signing out or deleting the app removes it.
- Your Plex token is kept in the Keychain (Apple) or encrypted with a key held in the Android Keystore, and only sent to Plex. Plain http is only used for addresses on your home network or tailnet; everything else is https.
- Downloads, artwork and watch progress stay on the device, excluded from backups.
- The **debug log** is off by default. When on, it records what Siphon does (connections, conversions, checks) in a file on the device, with tokens removed. It leaves the device only if you share it from Settings.
