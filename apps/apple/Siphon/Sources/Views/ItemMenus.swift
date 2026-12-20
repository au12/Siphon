import SwiftUI
import SiphonCore

/// The long-press menu for a movie, episode, season or show, wherever it appears (posters, rows, search results):
/// play, queue, download, watched, and the way to its season or show.
struct ItemMenu: View {
    var item: PlexMetadata
    /// Off on the show's own page, where "Go to show" would go nowhere.
    var showNavigation = true
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(Router.self) private var router: Router?

    var body: some View {
        let record = session.server.flatMap { downloads.record(serverId: $0.id, ratingKey: item.ratingKey) }
        if item.isPlayable {
            Section {
                if let record, record.state == .ready {
                    Button { app.playing = record } label: { Label("Play download", systemImage: "play.fill") }
                }
                if session.isOnline, let server = session.server {
                    Button { app.streaming = StreamRequest(serverId: server.id, ratingKey: item.ratingKey, title: ItemMenu.title(item)) } label: {
                        Label((item.viewOffset ?? 0) > 20_000 ? "Resume" : (record?.state == .ready ? "Stream" : "Play"), systemImage: "play")
                    }
                }
                QueueMenuItems(item: item)
            }
            Section {
                if record == nil, session.isOnline, session.downloadsAllowed {
                    Button { app.downloadSheet = [item] } label: { Label("Download…", systemImage: "arrow.down.circle") }
                } else if let record {
                    Button { router?.push(record) } label: { Label("Show download", systemImage: "arrow.down.circle.fill") }
                }
                watchedButton
            }
        }
        if item.type == "show" || item.type == "season" {
            Section {
                Button { queue(item.type == "show" ? .show : .season, shuffle: true) } label: {
                    Label(item.type == "show" ? "Shuffle show" : "Shuffle season", systemImage: "shuffle")
                }
                Button { queue(item.type == "show" ? .show : .season, shuffle: false) } label: {
                    Label("Add to queue", systemImage: "text.badge.plus")
                }
                watchedButton
            }
        }
        if showNavigation, let route = ItemMenu.route(for: item) {
            Section {
                if item.type == "episode", let season = item.parentRatingKey {
                    Button { router?.push(ShowRoute(showKey: route.showKey, seasonKey: season)) } label: {
                        Label(item.parentIndex.map { "Go to season \($0)" } ?? "Go to season", systemImage: "rectangle.stack")
                    }
                }
                Button { router?.push(ShowRoute(showKey: route.showKey)) } label: {
                    Label(item.grandparentTitle.map { "Go to \($0)" } ?? item.parentTitle.map { "Go to \($0)" } ?? "Go to show", systemImage: "tv")
                }
            }
        }
    }

    @ViewBuilder private var watchedButton: some View {
        if session.isOnline {
            let watched = item.type == "show" || item.type == "season"
                ? (item.leafCount ?? 0) > 0 && item.viewedLeafCount == item.leafCount
                : item.isWatched
            Button { setWatched(!watched) } label: {
                Label(watched ? "Mark as unwatched" : "Mark as watched", systemImage: watched ? "eye.slash" : "eye")
            }
        }
    }

    private func queue(_ scope: PlayQueue.Scope, shuffle: Bool) {
        Task {
            let n = await PlayQueue.shared.add(item, scope: scope, shuffle: shuffle, session: session)
            app.show(n == 0 ? "Couldn't load the episodes" : "\(shuffle ? "Shuffled" : "Added") \(n) episode\(n == 1 ? "" : "s")")
        }
    }

    private func setWatched(_ watched: Bool) {
        guard let client = session.client else { return }
        let key = item.ratingKey
        Task {
            do {
                if watched { try await client.scrobble(ratingKey: key) } else { try await client.unscrobble(ratingKey: key) }
                if let server = session.server, let r = downloads.record(serverId: server.id, ratingKey: key) { downloads.setWatched(r.id, watched) }
                app.libraryVersion += 1
                app.show(watched ? "Marked as watched" : "Marked as unwatched")
            } catch {
                app.show(error.localizedDescription)
            }
        }
    }

    /// The show an episode or season belongs to.
    static func route(for item: PlexMetadata) -> ShowRoute? {
        switch item.type {
        case "episode": return item.grandparentRatingKey.map { ShowRoute(showKey: $0, seasonKey: item.parentRatingKey) }
        case "season": return item.parentRatingKey.map { ShowRoute(showKey: $0, seasonKey: item.ratingKey) }
        default: return nil
        }
    }

    static func title(_ m: PlexMetadata) -> String {
        m.type == "episode" ? "\(m.grandparentTitle ?? "") · \(m.episodeLabel ?? m.title)" : m.title
    }
}

/// "Kitchen Physics › Season 2" above an episode: one tap to the show or the season.
struct ShowBreadcrumb: View {
    var showTitle: String?
    var showKey: String?
    var seasonTitle: String?
    var seasonKey: String?
    var seasonIndex: Int?
    @Environment(\.theme) private var theme

    var body: some View {
        if let showKey {
            HStack(spacing: 6) {
                NavigationLink(value: ShowRoute(showKey: showKey)) {
                    Label(showTitle ?? "Show", systemImage: "tv").lineLimit(1)
                }
                if seasonKey != nil || seasonIndex != nil {
                    Image(systemName: "chevron.right").font(.ui(.caption2).weight(.bold)).foregroundStyle(theme.text3)
                    NavigationLink(value: ShowRoute(showKey: showKey, seasonKey: seasonKey, seasonIndex: seasonIndex)) {
                        Text(seasonTitle ?? seasonIndex.map { "Season \($0)" } ?? "Season").lineLimit(1)
                    }
                }
            }
            .font(.ui(.subheadline).weight(.semibold))
            .foregroundStyle(theme.accent)
            .buttonStyle(.plain)
            .accessibilityElement(children: .contain)
        }
    }
}
