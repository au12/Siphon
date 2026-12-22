import SwiftUI
import SiphonCore

/// Artwork saved with a download, for a title whose own picture isn't here.
extension AppModel {
    func savedPoster(_ m: PlexMetadata) -> URL? { saved(m, \.posterFile) }
    func savedBackdrop(_ m: PlexMetadata) -> URL? { saved(m, \.backdropFile) }

    private func saved(_ m: PlexMetadata, _ file: KeyPath<DownloadRecord, String?>) -> URL? {
        guard let server = session.server else { return nil }
        if session.isOnline, m.thumb != nil { return nil }
        let r: DownloadRecord?
        if m.type == "show" {
            guard downloads.marks.ready(server: server.id, show: m.ratingKey) > 0 else { return nil }
            r = downloads.records.first { $0.serverId == server.id && $0.showRatingKey == m.ratingKey && $0[keyPath: file] != nil }
        } else {
            guard mark(m) != nil else { return nil }
            r = record(for: m)
        }
        return r.flatMap { r in r[keyPath: file].map { downloads.directory(r).appendingPathComponent($0) } }
    }
}

extension PlexMetadata {
    /// How far someone got, 0 to 1, or nil when it isn't started.
    var progress: Double? {
        guard let offset = viewOffset, let duration, duration > 0, offset > 20_000 else { return nil }
        return min(1, Double(offset) / Double(duration))
    }

    /// "21 min left" while it's started, otherwise its length.
    var timeLabel: String? {
        guard let duration, duration > 0 else { return nil }
        if progress != nil, let offset = viewOffset { return "\(Format.duration(ms: max(60_000, duration - offset))) left" }
        return Format.duration(ms: duration)
    }
}

/// A poster with its title: movies, shows, seasons, episodes, collections and playlists.
struct PosterCell: View {
    var item: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme

    var body: some View {
        let near = app.isWithinReach(item)
        VStack(alignment: .leading, spacing: 7) {
            PosterView(request: session.poster(poster), file: app.savedPoster(item), title: item.type == "episode" ? (item.grandparentTitle ?? item.title) : item.title)
                .overlay(alignment: .bottom) { if let p = item.progress, !item.isWatched { ThinBar(fraction: p).padding(8) } }
                .saturation(near ? 1 : 0).opacity(near ? 1 : 0.42)
                .overlay(alignment: .topTrailing) {
                    Group {
                        if item.type == "show" { ShowBadge(serverId: session.server?.id, show: item) }
                        else { DeviceBadge(serverId: session.server?.id, ratingKey: item.ratingKey) }
                    }
                    .padding(7)
                }
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.ui(.footnote).weight(.semibold)).foregroundStyle(near ? theme.text : theme.text3).lineLimit(1)
                Text(subtitle).font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
            }
        }
        .contentShape(Rectangle())
        .contextMenu { ItemMenu(item: item) }
        .accessibilityElement(children: .combine)
        .accessibilityHint(near ? "" : "Not on this \(Device.model)")
    }

    private var poster: String? {
        switch item.type {
        case "episode": return item.grandparentThumb ?? item.parentThumb ?? item.thumb
        case "season": return item.thumb ?? item.parentThumb
        case "playlist": return item.composite ?? item.thumb
        default: return item.thumb
        }
    }

    private var title: String {
        switch item.type {
        case "episode": return item.grandparentTitle ?? item.title
        case "season": return item.parentTitle ?? item.title
        default: return item.title
        }
    }

    private var subtitle: String {
        switch item.type {
        case "episode": return item.episodeLabel ?? item.title
        case "season": return item.title
        case "collection", "playlist": return (item.leafCount ?? item.childCount).map { "\($0) titles" } ?? ""
        case "show":
            let left = (item.leafCount ?? 0) - (item.viewedLeafCount ?? 0)
            return [item.year.map(String.init), (item.leafCount ?? 0) == 0 ? nil : (left > 0 ? "\(left) to watch" : "Watched")].compactMap { $0 }.joined(separator: " · ")
        default: return [item.year.map(String.init), item.isWatched ? "Watched" : nil].compactMap { $0 }.joined(separator: " · ")
        }
    }
}

/// A wide card for something being watched: the button plays it, the rest opens its page.
struct WatchCard: View {
    var item: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme

    var body: some View {
        let near = app.isWithinReach(item)
        VStack(alignment: .leading, spacing: 8) {
            NavigationLink(value: item) {
                PosterView(request: session.still(item.type == "episode" ? (item.thumb ?? item.grandparentArt) : (item.art ?? item.thumb)),
                           file: app.savedBackdrop(item), title: item.type == "episode" ? (item.grandparentTitle ?? item.title) : item.title, ratio: 16 / 9, corner: theme.radius - 2)
                    .overlay(alignment: .bottom) { if let p = item.progress { ThinBar(fraction: p).padding(.horizontal, 10).padding(.bottom, 8) } }
                    .saturation(near ? 1 : 0).opacity(near ? 1 : 0.42)
            }
            .buttonStyle(PressStyle())
            .overlay(alignment: .topTrailing) { DeviceBadge(serverId: session.server?.id, ratingKey: item.ratingKey).padding(8).allowsHitTesting(false) }
            .overlay(alignment: .bottomLeading) {
                if near {
                    Button { app.play(item) } label: { Image(systemName: "play.fill") }
                        .buttonStyle(RoundButtonStyle(prominent: true, size: 42)).padding(.leading, 10).padding(.bottom, 18)
                        .accessibilityLabel("\(item.progress == nil ? "Play" : "Resume") \(ItemMenu.title(item))")
                }
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(item.type == "episode" ? (item.grandparentTitle ?? item.title) : item.title)
                    .font(.ui(.subheadline).weight(.semibold)).foregroundStyle(near ? theme.text : theme.text3).lineLimit(1)
                Text([item.type == "episode" ? item.episodeLabel : nil, near ? item.timeLabel : "Not on this \(Device.model)"].compactMap { $0 }.joined(separator: " · "))
                    .font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
            }
        }
        .contextMenu { ItemMenu(item: item) }
    }
}

/// One of the server's rows: its first titles, and all of them behind "See all".
struct HubRow: View {
    var hub: PlexHub
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Group {
                if hub.more == true || hub.metadata.count > 6 { SectionLink(text: hub.title, value: hub) } else { SectionTitle(text: hub.title) }
            }
            .padding(.horizontal, Screen.margin)
            PosterStrip(items: hub.metadata)
        }
    }
}

/// A sideways row of posters that runs to the screen's edges.
struct PosterStrip: View {
    var items: [PlexMetadata]
    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            LazyHStack(alignment: .top, spacing: 14) {
                ForEach(items) { item in
                    NavigationLink(value: item) { PosterCell(item: item).frame(width: Device.isPhone ? 122 : 150) }.buttonStyle(PressStyle())
                }
            }
            .padding(.horizontal, Screen.margin)
        }
    }
}

enum Screen {
    static var margin: CGFloat { Device.isPhone ? 16 : 24 }
    /// The same margin for a row in a list, which brings some of its own on iPad and all of it on the Mac.
    static var listMargin: CGFloat {
        #if os(macOS)
        0
        #else
        Device.isPhone ? 16 : 8
        #endif
    }
}

/// Everything in one of the server's rows.
struct HubGrid: View {
    var hub: PlexHub
    @Environment(Session.self) private var session
    @State private var items: [PlexMetadata] = []
    var body: some View {
        PosterGrid(items: items.isEmpty ? hub.metadata : items)
            .navigationTitle(hub.title)
            .inlineTitle()
            .task(id: session.readKey) {
                guard hub.more == true, let key = hub.key, let library = session.library else { return }
                await CacheFirst.load({ try await library.hubItems(key) }) { if $0.count >= hub.metadata.count { items = $0 } }
            }
    }
}

/// A plain grid of posters.
struct PosterGrid: View {
    var items: [PlexMetadata]
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    var body: some View {
        ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: prefs.posterWidth), spacing: 14, alignment: .top)], alignment: .leading, spacing: 20) {
                ForEach(items) { item in NavigationLink(value: item) { PosterCell(item: item) }.buttonStyle(PressStyle()) }
            }
            .padding(Screen.margin)
        }
        .screenBackground(theme)
    }
}

/// Everything downloaded, looking the way it does in the library.
struct OnDeviceView: View {
    @Environment(LibraryModel.self) private var library
    var body: some View {
        PosterGrid(items: library.onDevice()).navigationTitle("On this \(Device.model)").inlineTitle()
    }
}
