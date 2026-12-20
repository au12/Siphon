import Foundation
import SiphonCore
#if os(iOS)
import ActivityKit
#else
import AppKit
#endif

/// Shows download progress outside the app: a Live Activity on iPhone and iPad, a Dock badge on the Mac.
@MainActor
final class ProgressReporter {
    private let downloads: DownloadManager
    private var loop: Task<Void, Never>?
    #if os(iOS)
    private var activity: Activity<DownloadActivityAttributes>?
    private var lastState: DownloadActivityAttributes.ContentState?
    private var lastPush = Date.distantPast
    #else
    private var lastBadge: String?
    #endif

    init(downloads: DownloadManager) { self.downloads = downloads }

    func start() {
        guard loop == nil else { return }
        loop = Task { [weak self] in
            while !Task.isCancelled {
                self?.tick()
                try? await Task.sleep(nanoseconds: 2_000_000_000)
            }
        }
    }

    private struct Summary: Equatable {
        var title: String
        var detail: String
        var fraction: Double
        var count: Int
    }

    private func summary() -> Summary? {
        let active = downloads.records.filter { $0.state.isActive }
        guard !active.isEmpty else { return nil }
        let moving = active.filter { $0.state == .downloading }
        let total = moving.reduce(Int64(0)) { $0 + $1.bytesTotal }
        let done = moving.reduce(Int64(0)) { $0 + downloads.bytesDone($1) }
        let title = active.count == 1 ? active[0].displayTitle : "\(active.count) downloads"
        if !moving.isEmpty, moving.allSatisfy({ downloads.holds[$0.id] != nil }), let reason = downloads.holds[moving[0].id] {
            return Summary(title: title, detail: TransferGate.message(reason), fraction: total > 0 ? Double(done) / Double(total) : 0, count: active.count)
        }
        if !moving.isEmpty {
            return Summary(title: title, detail: "\(Format.bytes(done)) of \(Format.bytes(total))",
                           fraction: total > 0 ? min(1, Double(done) / Double(total)) : 0, count: active.count)
        }
        if let c = active.first(where: { $0.state == .converting }) {
            return Summary(title: title, detail: "Converting on \(c.serverName)" + (c.serverProgress.map { " · \(Int($0)) %" } ?? ""),
                           fraction: (c.serverProgress ?? 0) / 100, count: active.count)
        }
        if active.contains(where: { $0.state == .verifying }) {
            return Summary(title: title, detail: "Checking it plays", fraction: 1, count: active.count)
        }
        return Summary(title: title, detail: "Waiting for \(active[0].serverName)", fraction: -1, count: active.count)
    }

    private func tick() {
        let s = summary()
        #if os(iOS)
        updateActivity(s)
        #else
        let badge = s.map { String($0.count) }
        if badge != lastBadge {
            lastBadge = badge
            NSApp.dockTile.badgeLabel = badge
        }
        #endif
    }

    #if os(iOS)
    private func updateActivity(_ s: Summary?) {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        guard let s else {
            if let activity {
                let final = DownloadActivityAttributes.ContentState(title: "Downloads ready", detail: "Everything is checked to play.",
                                                                     fraction: 1, count: 0, done: true)
                self.activity = nil
                lastState = nil
                Task { await activity.end(ActivityContent(state: final, staleDate: nil), dismissalPolicy: .after(Date().addingTimeInterval(10 * 60))) }
                Log.info("Live Activity ended")
            }
            return
        }
        let state = DownloadActivityAttributes.ContentState(title: s.title, detail: s.detail, fraction: s.fraction, count: s.count, done: false)
        if activity == nil {
            // A Live Activity can only start while Siphon is in the foreground.
            guard downloads.appActive else { return }
            do {
                activity = try Activity.request(attributes: DownloadActivityAttributes(), content: ActivityContent(state: state, staleDate: nil))
                lastState = state
                lastPush = Date()
                Log.info("Live Activity started")
            } catch {
                Log.info("Live Activity unavailable: \(error.localizedDescription)")
            }
            return
        }
        // Small steps are skipped: the system rations updates, and a bar moving every few seconds is plenty.
        let moved = abs(state.fraction - (lastState?.fraction ?? -2)) >= 0.01
        let changed = state.title != lastState?.title || state.detail.prefix(12) != lastState?.detail.prefix(12) || state.count != lastState?.count
        guard changed || (moved && Date().timeIntervalSince(lastPush) > 4) else { return }
        lastState = state
        lastPush = Date()
        if let activity { Task { await activity.update(ActivityContent(state: state, staleDate: nil)) } }
    }
    #endif
}
