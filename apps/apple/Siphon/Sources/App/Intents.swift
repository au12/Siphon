import AppIntents
import Foundation
import SiphonCore

/// Shortcuts and Siri: keep watching offline, open Downloads, and ask what's downloaded.
struct KeepWatchingIntent: AppIntent {
    static let title: LocalizedStringResource = "Keep Watching"
    static let description = IntentDescription("Plays the download you were last watching, or the newest one you haven't started.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let app = AppModel.shared
        for _ in 0..<30 where !app.downloads.loaded { try? await Task.sleep(nanoseconds: 100_000_000) }
        let videos = app.downloads.ready.filter { !$0.isTrack && !$0.watched }
        let pick = videos.filter { $0.viewOffsetMs > 0 }.max { ($0.lastPlayedAt ?? .distantPast) < ($1.lastPlayedAt ?? .distantPast) }
            ?? videos.max { ($0.completedAt ?? $0.addedAt) < ($1.completedAt ?? $1.addedAt) }
        guard let pick else {
            app.openTab = "downloads"
            return .result(dialog: "There's nothing downloaded to watch yet.")
        }
        app.streaming = nil
        app.playing = pick
        return .result(dialog: "Playing \(pick.displayTitle).")
    }
}

struct OpenDownloadsIntent: AppIntent {
    static let title: LocalizedStringResource = "Open Downloads"
    static let description = IntentDescription("Opens Siphon on your downloads.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        AppModel.shared.openTab = "downloads"
        return .result()
    }
}

struct OpenQueueIntent: AppIntent {
    static let title: LocalizedStringResource = "Open Queue"
    static let description = IntentDescription("Opens Siphon on what's up next.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        AppModel.shared.openTab = "queue"
        return .result()
    }
}

struct DownloadStatusIntent: AppIntent {
    static let title: LocalizedStringResource = "Downloads Status"
    static let description = IntentDescription("Says how many downloads are ready to watch offline and how far along the rest are.")

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<Int> & ProvidesDialog {
        let d = AppModel.shared.downloads
        for _ in 0..<20 where !d.loaded { try? await Task.sleep(nanoseconds: 100_000_000) }
        let ready = d.ready.filter { !$0.isTrack && !$0.watched }.count
        let active = d.records.filter { $0.state.isActive && !$0.isTrack }
        var text = ready == 1 ? "1 download is ready to watch." : "\(ready) downloads are ready to watch."
        if !active.isEmpty {
            let total = active.reduce(Int64(0)) { $0 + $1.bytesTotal }
            let done = active.reduce(Int64(0)) { $0 + d.bytesDone($1) }
            let pct = total > 0 ? Int(Double(done) / Double(total) * 100) : 0
            text += " \(active.count) still downloading, \(pct) % done."
        }
        return .result(value: ready, dialog: IntentDialog(stringLiteral: text))
    }
}

struct SiphonShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: KeepWatchingIntent(), phrases: ["Keep watching in \(.applicationName)", "Resume \(.applicationName)"],
                    shortTitle: "Keep Watching", systemImageName: "play.fill")
        AppShortcut(intent: DownloadStatusIntent(), phrases: ["What's downloaded in \(.applicationName)", "\(.applicationName) downloads status"],
                    shortTitle: "Downloads Status", systemImageName: "arrow.down.circle")
        AppShortcut(intent: OpenDownloadsIntent(), phrases: ["Open my \(.applicationName) downloads"],
                    shortTitle: "Open Downloads", systemImageName: "tray.full")
        AppShortcut(intent: OpenQueueIntent(), phrases: ["Open my \(.applicationName) queue"],
                    shortTitle: "Open Queue", systemImageName: "list.bullet")
    }
}
