# Watch Together

Watch the same thing as someone nearby, in step: when one of you pauses, seeks or plays, everyone does. It works between iPhone, iPad, Mac and Android in any mix.

## How it works

- **Everyone plays their own copy.** Only play, pause and the position go between devices, never the video. Each person needs the title downloaded or their own Plex server in reach. With downloads, it works on a plane with no internet at all.
- **Peer to peer.** No server of ours is involved. The host's device listens on the local network (port 47300). Others find it through Bonjour/DNS-SD, or connect to it by address.
- **Works on:** the same Wi-Fi, one phone's hotspot, or a Tailscale tailnet. On a tailnet, nearby discovery doesn't reach, so join by address instead.

## Hosting

1. Start playing something.
2. Tap the **two-people** button in the player and choose **Watch together**.
3. The player shows who has joined. **End Watch Together** in the same menu, or closing the player, ends it for everyone.

If the host moves on to the next episode, guests follow.

## Joining

1. Tap the **two-people** button on Home.
2. Pick the session from **Nearby**, or type the host's address (for example a Tailscale address like `100.101.102.103`) and choose **Join by address**.
3. Siphon opens what the host is playing: your download if you have it, otherwise a stream from your server.

A guest's play, pause and seek go to the host, who passes them on to everyone else. Leaving is in the same player menu.

## Keeping in step

Every few seconds the host sends where it is. A guest more than a second away jumps to match, allowing for the time the message took to arrive, so small drift doesn't make anyone stutter.

## Limits

- Everyone should be playing the same version of the title. Different cuts drift apart and are corrected every few seconds.
- iPhone and iPad ask for **Local Network** permission the first time you host or join. If you said no, turn it on in Settings › Privacy › Local Network › Siphon.
- Some guest Wi-Fi networks block devices from seeing each other. Use a hotspot instead.
- Tested in CI on one device talking to itself over loopback. Not yet tested between two real devices.
