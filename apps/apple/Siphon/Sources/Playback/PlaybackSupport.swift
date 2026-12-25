import AVFoundation
import MediaPlayer
import Observation
import SiphonCore
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// Keeps the screen on while something is watching video: mpv doesn't do it, and AVPlayer only does for itself. Each
/// player holds it while it plays and lets go when paused. The hold ends a few seconds after the last one lets go, so
/// the gap between two episodes can't put the device to sleep.
@MainActor
enum DisplayAwake {
    private static var holders = Set<ObjectIdentifier>()
    private static var letGo: Task<Void, Never>?
    #if os(macOS)
    private static var activity: NSObjectProtocol?
    #endif
    private(set) static var isOn = false

    static func set(_ on: Bool, for owner: AnyObject) {
        let id = ObjectIdentifier(owner)
        if on { holders.insert(id) } else { holders.remove(id) }
        letGo?.cancel()
        letGo = nil
        if !holders.isEmpty {
            apply(true)
        } else if isOn {
            letGo = Task {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                if !Task.isCancelled { apply(false) }
            }
        }
    }

    private static func apply(_ on: Bool) {
        guard on != isOn else { return }
        isOn = on
        #if os(iOS)
        UIApplication.shared.isIdleTimerDisabled = on
        #else
        if on {
            activity = ProcessInfo.processInfo.beginActivity(options: [.userInitiated, .idleDisplaySleepDisabled], reason: "Playing a video")
        } else if let a = activity {
            ProcessInfo.processInfo.endActivity(a)
            activity = nil
        }
        #endif
        Log.info("Screen: \(on ? "kept on while a video plays" : "may sleep again")")
    }
}

/// Lock screen, Control Center and headset buttons that one player answers. Removing them leaves another player's alone.
@MainActor
final class RemoteCommands {
    private var targets: [(MPRemoteCommand, Any)] = []
    var isEmpty: Bool { targets.isEmpty }

    func on(_ command: MPRemoteCommand, _ action: @escaping @MainActor () -> Void) {
        command.isEnabled = true
        targets.append((command, command.addTarget { _ in
            Task { @MainActor in action() }
            return .success
        }))
    }

    func onSeek(_ action: @escaping @MainActor (Double) -> Void) {
        let command = MPRemoteCommandCenter.shared().changePlaybackPositionCommand
        command.isEnabled = true
        targets.append((command, command.addTarget { event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let t = e.positionTime
            Task { @MainActor in action(t) }
            return .success
        }))
    }

    func removeAll() {
        for (command, target) in targets { command.removeTarget(target) }
        targets = []
    }
}

/// Phone calls, Siri and other apps taking the sound, and headphones pulled out. AVPlayer handles these for itself; mpv
/// knows nothing about them.
@MainActor
final class AudioInterruptions {
    private var observers: [NSObjectProtocol] = []

    /// `interrupted(true)` when something takes the sound, `interrupted(false)` when it's fine to go on.
    init(interrupted: @escaping @MainActor (Bool) -> Void, unplugged: @escaping @MainActor () -> Void) {
        #if os(iOS)
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { note in
            guard let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt, let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
            let options = (note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt).map(AVAudioSession.InterruptionOptions.init(rawValue:)) ?? []
            MainActor.assumeIsolated {
                if type == .began { interrupted(true) } else if options.contains(.shouldResume) { interrupted(false) }
            }
        })
        observers.append(center.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { note in
            guard let raw = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  AVAudioSession.RouteChangeReason(rawValue: raw) == .oldDeviceUnavailable else { return }
            MainActor.assumeIsolated { unplugged() }
        })
        #endif
    }

    func stop() {
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
    }
}

/// Stops playing after a while, or when this title ends. It carries on across episodes and quality changes, so it
/// belongs to the app rather than to one player.
@MainActor
@Observable
final class SleepTimer {
    static let shared = SleepTimer()
    enum Mode: Equatable { case off, minutes(Int), endOfTitle }
    private(set) var mode: Mode = .off
    private(set) var endsAt: Date?
    /// Pauses what's playing (set by the player on screen).
    @ObservationIgnored var pause: (() -> Void)?
    @ObservationIgnored private var task: Task<Void, Never>?

    static let choices = [15, 30, 45, 60, 90]

    func set(_ m: Mode) {
        task?.cancel()
        task = nil
        mode = m
        endsAt = nil
        guard case .minutes(let n) = m else { return }
        endsAt = Date().addingTimeInterval(Double(n) * 60)
        task = Task { [weak self] in
            // Checked against the clock, because a sleep stands still while the app is suspended.
            while let end = self?.endsAt, end > Date() {
                try? await Task.sleep(nanoseconds: UInt64(min(15, max(0.2, end.timeIntervalSinceNow)) * 1_000_000_000))
                if Task.isCancelled { return }
            }
            guard !Task.isCancelled else { return }
            Log.info("Sleep timer: time's up")
            self?.pause?()
            self?.mode = .off
            self?.endsAt = nil
        }
    }

    /// At the end of a title: true when the timer was waiting for it, so nothing plays after it.
    func titleEnded() -> Bool {
        guard mode == .endOfTitle else { return false }
        set(.off)
        return true
    }
}

/// The small picture shown while dragging the timeline: from the file saved with a download, or from the server.
@MainActor
final class PreviewPictures {
    private let file: URL?
    private let remote: (PlexServerClient, Int)?
    private var bif: Bif?
    private var opened = false
    private let cache = NSCache<NSNumber, PlatformImage>()

    init(file: URL?, remote: (PlexServerClient, Int)?) {
        self.file = file
        self.remote = remote
        cache.countLimit = 80
    }

    private func open() async -> Bif? {
        // The file may still arrive while the title plays.
        if !opened, let file, FileManager.default.fileExists(atPath: file.path) {
            opened = true
            bif = await Task.detached { (try? Data(contentsOf: file, options: .mappedIfSafe)).flatMap(Bif.init) }.value
        }
        return bif
    }

    /// The picture at `ms`, or nil when there's none (or the drag has already moved on).
    func picture(at ms: Int64) async -> PlatformImage? {
        // Plex makes one picture every couple of seconds.
        let slot = NSNumber(value: ms / 2000)
        if let hit = cache.object(forKey: slot) { return hit }
        var data = await open()?.picture(at: ms)
        if data == nil, let (client, part) = remote {
            // A fast drag passes over most places without asking for them.
            try? await Task.sleep(nanoseconds: 60_000_000)
            if Task.isCancelled { return nil }
            data = try? await client.http.send("GET", client.previewURL(partId: part, ms: ms / 2000 * 2000), token: client.token, timeout: 8).0
        }
        guard let data, !Task.isCancelled, let image = PlatformImage(data: data) else { return nil }
        cache.setObject(image, forKey: slot)
        return image
    }
}

/// What goes from one player to the next when a stream restarts (a seek in a conversion, another quality, another audio
/// track) or the other player takes over, so nothing the person chose is lost.
struct PlayerCarry {
    var speed: Double = 1
    var subtitleDelayMs = 0
    var audioDelayMs = 0
    var paused = false
    /// The languages in use, picked again with the same rules as a remembered choice.
    var tracks: TrackMemory?
    /// The subtitle file that was showing.
    var subtitleFile: Int?
}

/// Tracks picked on the server for a conversion, which carries one audio track and no subtitles of its own.
struct ServerTracks: Equatable {
    var audio: Int?
    /// A subtitle track inside the file, drawn into the picture by the server.
    var burn: Int?
}
