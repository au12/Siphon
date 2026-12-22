import SwiftUI
import SiphonCore

/// What a tap can do with a title, the same wherever the title appears.
extension AppModel {
    func record(for m: PlexMetadata) -> DownloadRecord? {
        session.server.flatMap { downloads.record(serverId: $0.id, ratingKey: m.ratingKey) }
    }

    func isReady(_ m: PlexMetadata) -> Bool { mark(m) == .ready }

    func mark(_ m: PlexMetadata) -> DeviceMarks.Mark? {
        session.server.flatMap { downloads.marks.items[DownloadRecord.makeId(serverId: $0.id, ratingKey: m.ratingKey)] }
    }

    /// Whether anything of it can play right now: always with a connection, otherwise only what's on the device.
    func isWithinReach(_ m: PlexMetadata) -> Bool {
        if session.isOnline { return true }
        guard let server = session.server else { return false }
        switch m.type {
        case "show": return downloads.marks.ready(server: server.id, show: m.ratingKey) > 0
        case "season":
            return downloads.records.contains { $0.serverId == server.id && $0.state == .ready && $0.showRatingKey == m.parentRatingKey && $0.seasonIndex == m.index }
        case "movie", "episode", "track", "clip": return isReady(m)
        default: return true
        }
    }

    /// Plays a movie or episode: the download when it's ready here, otherwise from the server.
    func play(_ m: PlexMetadata) {
        if let r = record(for: m), r.state == .ready { playing = r; return }
        guard session.isOnline, let server = session.server else {
            show("\(ItemMenu.title(m)) isn't on this \(Device.model), and your server is out of reach.")
            return
        }
        streaming = StreamRequest(serverId: server.id, ratingKey: m.ratingKey, title: ItemMenu.title(m))
    }

    /// Plays a list from its first title: straight from the server, or without a connection, the ones that are here.
    func playAll(_ items: [PlexMetadata]) {
        let playable = items.filter(\.isPlayable)
        guard let server = session.server, let first = playable.first else { return }
        if session.isOnline {
            streaming = StreamRequest(serverId: server.id, ratingKey: first.ratingKey, title: ItemMenu.title(first), queue: playable.map(\.ratingKey))
        } else {
            let here = playable.filter { isReady($0) }
            guard !here.isEmpty else { show("None of these are on this \(Device.model)"); return }
            PlayQueue.shared.add(here.map { QueueItem($0, serverId: server.id) }, next: true)
            playQueue()
        }
    }

    func addToQueue(_ m: PlexMetadata, scope: PlayQueue.Scope = .items, shuffle: Bool = false, next: Bool = false) {
        Task {
            let n = await PlayQueue.shared.add(m, scope: scope, shuffle: shuffle, next: next, app: self)
            switch (n, scope) {
            case (0, _): show("Couldn't find any episodes to add")
            case (1, .items): show(next ? "Plays next" : "Added to your queue")
            default: show("\(shuffle ? "Shuffled" : "Added") \(n) episode\(n == 1 ? "" : "s")\(next ? " to play next" : " in your queue")")
            }
        }
    }

    /// Marks a title watched or not. A download remembers it offline and tells the server later.
    func setWatched(_ m: PlexMetadata, _ watched: Bool) {
        if let r = record(for: m) { downloads.setWatched(r.id, watched) }
        let edit: @Sendable (inout PlexMetadata) -> Void = { i in
            if i.type == "show" || i.type == "season" { i.viewedLeafCount = watched ? i.leafCount : 0 }
            else { i.viewCount = watched ? max(1, i.viewCount ?? 0) : 0; i.viewOffset = nil }
        }
        Task {
            await library.change(m.ratingKey, edit)
            guard let client = session.client else {
                if record(for: m) == nil { show("Your server is out of reach") } else { libraryVersion += 1 }
                return
            }
            do {
                if watched { try await client.scrobble(ratingKey: m.ratingKey) } else { try await client.unscrobble(ratingKey: m.ratingKey) }
                if m.type == "season" || m.type == "show" || m.type == "episode",
                   let key = m.type == "show" ? m.ratingKey : (m.type == "season" ? m.parentRatingKey : m.grandparentRatingKey) {
                    try? await library.syncShow(key)
                }
                show(watched ? "Marked as watched" : "Marked as unwatched")
            } catch {
                show(error.localizedDescription)
            }
            libraryVersion += 1
        }
    }
}
