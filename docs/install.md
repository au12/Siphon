# Install

## Android (10 or later)

Download `Siphon-X.Y.Z.apk` from the [latest release](https://github.com/au12/Siphon/releases/latest), open it, and allow installing from your browser when asked. Updates install over the top as long as they're signed with the same key. Allow notifications so download progress shows.

## Mac (macOS 15 or later)

Download `Siphon-X.Y.Z-mac.zip`, unzip it and move **Siphon** to Applications. Until the Mac build is notarized, the first launch needs System Settings → Privacy & Security → **Open Anyway**.

## iPhone and iPad (iOS / iPadOS 18 or later)

- **TestFlight**, once it's set up for the repo: every release is uploaded by CI when the App Store Connect secrets are present (see [development.md](development.md)).
- **Build it yourself** with an Apple developer account: `brew install xcodegen`, clone the repo, run `xcodegen generate` in `apps/apple`, open `Siphon.xcodeproj`, choose your team for the Siphon and SiphonWidgets targets, pick your device and Run. The device needs Developer Mode on; the first build downloads MPVKit, which takes a few minutes.
- **Sideload** `Siphon-X.Y.Z-unsigned.ipa` from a release with a tool that signs it with your own Apple account.

## What happens in the background

| | Downloads | Conversions on the server |
|---|---|---|
| iPhone, iPad | Continue while the app is suspended or closed | Checked every minute or so in the background; the download starts by itself |
| Mac | Continue while the app is open | Checked every few seconds |
| Android | Continue with a notification while any download is active | Checked every few seconds |
