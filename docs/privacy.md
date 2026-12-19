# Privacy

- Siphon talks to **plex.tv** (sign-in, your account's servers) and **your Plex servers**. Nothing else: no analytics, no crash reporting, no accounts of ours.
- Your Plex token is kept in the Keychain (Apple) or encrypted with a key held in the Android Keystore, and only sent to Plex. Plain http is only used for addresses on your home network or tailnet; everything else is https.
- Downloads, artwork and watch progress stay on the device, excluded from backups.
- The **debug log** is off by default. When on, it records what Siphon does (connections, conversions, checks) in a file on the device, with tokens removed. It leaves the device only if you share it from Settings.
