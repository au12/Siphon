# Plex Pass and server settings

## What needs Plex Pass

| Feature | Needs |
|---|---|
| Browsing, playing downloads, watch-state sync | A Plex account |
| Downloading originals | The server's owner allowing downloads for your account (owners always can) |
| **Converting or repackaging downloads** | **Plex Pass on your Plex account**, plus downloads allowed |
| HEVC conversions (the HDR qualities) | Plex Pass, and HEVC encoding turned on on the server |

Converting uses Plex's own Downloads feature, which is a Plex Pass feature. Siphon never works around that, for example by saving a stream. When your account has no Plex Pass, Siphon says so where it matters and offers the original instead. (Accounts made before 1 August 2022 can download without their own Plex Pass from a server whose owner has Plex Pass and an account just as old; Plex decides that, and Siphon follows what the server allows.)

## Server settings that matter

In Plex Web on the server (Settings, then the server):

- **Transcoder → Use hardware acceleration when available** (and **hardware-accelerated video encoding**): makes conversions many times faster.
- **Transcoder → Enable HEVC video encoding**: needed for the HDR qualities; Siphon shows whether it's on in Settings (owners only).
- **Users → (a shared user) → Allow downloads**: shared users can't download anything without it.
- **Transcoder temporary directory** on a disk with room: Plex keeps a converted file there until Siphon has it, then Siphon removes it from the queue.

## Remote access

Downloads work on any connection Plex offers: home network, remote access, or Plex's relay (slow). Since 21 September 2026 Plex requires a pass for remote *streaming* in third-party apps; downloads you've already made play offline regardless.
