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
        let mark = app.mark(item), near = app.isWithinReach(item)
        if item.isPlayable {
            Section {
                if near {
                    Button { app.play(item) } label: { Label(item.progress != nil && !item.isWatched ? "Resume" : "Play", systemImage: "play.fill") }
                }
                if mark == .ready, session.isOnline, let server = session.server {
                    Button { app.streaming = StreamRequest(serverId: server.id, ratingKey: item.ratingKey, title: ItemMenu.title(item)) } label: {
                        Label("Stream from the server", systemImage: "antenna.radiowaves.left.and.right")
                    }
                }
                QueueMenuItems(item: item)
            }
            Section {
                if mark == nil {
                    if session.isOnline, session.downloadsAllowed {
                        Button { app.downloadSheet = [item] } label: { Label("Download…", systemImage: "arrow.down.to.line") }
                    }
                } else if let record = app.record(for: item) {
                    Button { router?.push(record) } label: { Label("Show download", systemImage: "arrow.down.circle") }
                    Button(role: .destructive) { Task { await downloads.remove(record.id) } } label: { Label("Remove download", systemImage: "trash") }
                }
                watchedButton
            }
        }
        if item.type == "show" || item.type == "season" {
            let scope: PlayQueue.Scope = item.type == "show" ? .show : .season
            Section {
                Button { app.addToQueue(item, scope: scope) } label: { Label("Add to queue", systemImage: "text.badge.plus") }
                Button { app.addToQueue(item, scope: scope, shuffle: true) } label: {
                    Label(item.type == "show" ? "Shuffle show into queue" : "Shuffle season into queue", systemImage: "shuffle")
                }
                watchedButton
            }
        }
        if showNavigation, let route = ItemMenu.route(for: item) {
            Section {
                if item.type == "episode", let season = item.parentRatingKey {
                    Button { router?.push(ShowRoute(showKey: route.showKey, seasonKey: season, seasonIndex: item.parentIndex)) } label: {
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
        if session.isOnline || app.mark(item) == .ready {
            let watched = item.isFullyWatched
            Button { app.setWatched(item, !watched) } label: {
                Label(watched ? "Mark as unwatched" : "Mark as watched", systemImage: watched ? "eye.slash" : "eye")
            }
        }
    }

    /// The show an episode or season belongs to.
    static func route(for item: PlexMetadata) -> ShowRoute? {
        switch item.type {
        case "episode": return item.grandparentRatingKey.map { ShowRoute(showKey: $0, seasonKey: item.parentRatingKey, seasonIndex: item.parentIndex) }
        case "season": return item.parentRatingKey.map { ShowRoute(showKey: $0, seasonKey: item.ratingKey, seasonIndex: item.index) }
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
