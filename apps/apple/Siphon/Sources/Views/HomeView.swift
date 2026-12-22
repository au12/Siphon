import SwiftUI
import SiphonCore

/// What to watch now: carry on, what's queued, what's coming down, what's new, and what's on this device. The same
/// screen with or without a connection; without one, titles that aren't here are greyed out.
struct HomeView: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(Preferences.self) private var prefs
    @Environment(DownloadManager.self) private var downloads
    @Environment(LibraryModel.self) private var library
    @Environment(\.theme) private var theme

    var body: some View {
        let carryOn = prefs.showContinueWatching ? library.continueWatching() : []
        let here = library.onDevice()
        let rows = library.hubs.filter { !$0.metadata.isEmpty && !LibraryModel.isContinue($0) }
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                StatusNotices().padding(.horizontal, Screen.margin)
                if Device.isPhone { LibraryTiles().padding(.horizontal, Screen.margin) }
                if !carryOn.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        SectionTitle(text: "Continue watching").padding(.horizontal, Screen.margin)
                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(alignment: .top, spacing: 14) {
                                ForEach(carryOn) { WatchCard(item: $0).frame(width: Device.isPhone ? 226 : 270) }
                            }
                            .padding(.horizontal, Screen.margin)
                        }
                    }
                }
                HomePanels().padding(.horizontal, Screen.margin)
                if let first = rows.first { HubRow(hub: first) }
                if !here.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        SectionLink(text: "On this \(Device.model)", value: OnDeviceRoute()).padding(.horizontal, Screen.margin)
                        PosterStrip(items: Array(here.prefix(24)))
                    }
                }
                ForEach(rows.dropFirst(), id: \.self) { HubRow(hub: $0) }
                if !library.playlists.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        SectionLink(text: "Playlists", value: PlaylistsRoute()).padding(.horizontal, Screen.margin)
                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(alignment: .top, spacing: 14) {
                                ForEach(library.playlists.prefix(16)) { p in
                                    NavigationLink(value: p) { SquareCell(item: p).frame(width: Device.isPhone ? 122 : 150) }.buttonStyle(PressStyle())
                                }
                            }
                            .padding(.horizontal, Screen.margin)
                        }
                    }
                }
                if rows.isEmpty && carryOn.isEmpty && here.isEmpty { nothingYet }
            }
            .padding(.vertical, 14)
        }
        .screenBackground(theme)
        .navigationTitle("Home")
        #if os(iOS)
        .navigationBarTitleDisplayMode(Device.isPhone ? .inline : .large)
        #endif
        .toolbar {
            #if os(iOS)
            if Device.isPhone {
                ToolbarItem(placement: .topBarLeading) {
                    HStack(spacing: 8) {
                        BrandMark(size: 24)
                        Text("Siphon").font(.display(23)).foregroundStyle(theme.text)
                    }
                    .fixedSize()
                }
                ToolbarItem(placement: .principal) { Text("").accessibilityHidden(true) }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { app.showTogether = true } label: { Image(systemName: "person.2") }.accessibilityLabel("Watch Together")
                }
            }
            #endif
        }
        .refreshable { await session.refresh(force: true); await library.loadHome(); await library.open(maxAge: 0) }
        .task(id: "\(session.readKey)|\(app.libraryVersion)") { await library.loadHome() }
    }

    @ViewBuilder private var nothingYet: some View {
        switch session.link {
        case .connecting, .idle:
            VStack(spacing: 14) {
                ProgressView()
                Text(session.server.map { "Connecting to \($0.name)…" } ?? "Finding your servers…").font(.ui(.subheadline)).foregroundStyle(theme.text2)
            }
            .frame(maxWidth: .infinity).padding(50)
        case .online:
            if library.homeLoaded || library.homeProblem != nil {
                EmptyState(icon: "film.stack", title: library.homeProblem == nil ? "Your library is empty" : "Couldn't load your library",
                           message: library.homeProblem ?? "Add movies or shows to \(session.server?.name ?? "your server") and they'll show up here.",
                           button: "Try again") { Task { await library.loadHome() } }
            } else {
                ProgressView().frame(maxWidth: .infinity).padding(50)
            }
        case .offline:
            EmptyState(icon: "wifi.slash", title: "Nothing saved here yet",
                       message: "Open Siphon once with a connection to your server. After that your library stays on this \(Device.model), and anything you download plays anywhere.",
                       button: "Try again") { session.retry() }
        }
    }
}

/// What needs saying at the top of a screen: no connection, a sign-in that ran out, downloads that failed.
struct StatusNotices: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads

    var body: some View {
        if session.needsSignIn {
            Notice(kind: .error, icon: "person.crop.circle.badge.exclamationmark", title: "Sign in to Plex again",
                   text: "Plex no longer accepts this sign-in. Downloads and your saved library still work.", button: "Sign in") { app.showSignIn = true }
        }
        if case .offline(let why) = session.link {
            Notice(icon: "wifi.slash", title: "Offline", text: session.servers.isEmpty ? why : "Showing your saved library. Greyed-out titles need your server.",
                   button: "Try again") { session.retry() }
        }
        let failed = downloads.marks.failedCount
        if failed > 0 {
            Notice(kind: .error, icon: "exclamationmark.arrow.circlepath", title: failed == 1 ? "A download needs attention" : "\(failed) downloads need attention",
                   text: "Open Downloads to see why and try again.", button: "Open") { app.openTab = "downloads" }
        }
    }
}

/// One line for a screen that needs its room: no connection, and what the grey means. A tap tries again.
struct OfflineLine: View {
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    var body: some View {
        Button { session.retry() } label: {
            HStack(spacing: 9) {
                Image(systemName: "wifi.slash").font(.system(size: 14)).foregroundStyle(theme.accent)
                Text("Offline. Greyed-out titles need your server.").font(.ui(.footnote)).foregroundStyle(theme.text2).lineLimit(1).minimumScaleFactor(0.8)
                Spacer(minLength: 0)
            }
            .padding(.vertical, 4)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint("Tries again")
    }
}

/// One tap into each library, with how much is in it.
struct LibraryTiles: View {
    @Environment(Session.self) private var session
    @Environment(LibraryModel.self) private var library
    @Environment(\.theme) private var theme
    var body: some View {
        if !session.sections.isEmpty {
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 10), count: session.sections.count == 2 || session.sections.count == 4 ? 2 : min(3, session.sections.count)), spacing: 10) {
                ForEach(session.sections) { s in
                    NavigationLink(value: s) {
                        VStack(alignment: .leading, spacing: 5) {
                            Image(systemName: s.symbol).font(.system(size: 17, weight: .semibold)).foregroundStyle(theme.accent).frame(height: 22)
                            Text(s.title).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(1).minimumScaleFactor(0.8)
                            Text(library.lists[s.key].map { "\($0.count)" } ?? "Open").font(.ui(.caption)).foregroundStyle(theme.text3)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .card(theme, padding: 12)
                    }
                    .buttonStyle(PressStyle())
                }
            }
        }
    }
}

/// The queue and the downloads under way, side by side where there's room.
struct HomePanels: View {
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @State private var queue = PlayQueue.shared

    var body: some View {
        let hasQueue = !queue.isEmpty, busy = downloads.marks.workingCount > 0
        if hasQueue || busy {
            let layout = Device.isPhone ? AnyLayout(VStackLayout(spacing: 14)) : AnyLayout(HStackLayout(alignment: .top, spacing: 16))
            layout {
                if hasQueue { queuePanel }
                if busy { DownloadingPanel() }
            }
        }
    }

    private var queuePanel: some View {
        Panel(title: "Up next in your queue", link: "Open queue", open: { app.openTab = "queue" }) {
            ForEach(queue.items.prefix(3)) { item in
                Button { queue.remove(item); app.play(item) } label: { QueueLine(item: item) }
                    .buttonStyle(PressStyle()).disabled(!app.canPlay(item))
            }
        }
    }
}

struct DownloadingPanel: View {
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    var body: some View {
        let busy = downloads.records.filter { $0.state.isActive }.sorted { ($0.state == .queued ? 1 : 0, $0.order) < ($1.state == .queued ? 1 : 0, $1.order) }
        Panel(title: "Downloading", link: "All downloads", open: { app.openTab = "downloads" }) {
            ForEach(busy.prefix(3)) { r in
                NavigationLink(value: r) {
                    HStack(spacing: 12) {
                        PosterView(request: nil, file: r.backdropFile.map { downloads.directory(r).appendingPathComponent($0) }, title: "", ratio: 16 / 9, corner: 7).frame(width: 72)
                        VStack(alignment: .leading, spacing: 5) {
                            Text(r.displayTitle).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(1)
                            DownloadBar(record: r)
                            Text(downloads.status(r)).font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
                        }
                    }
                }
                .buttonStyle(PressStyle())
            }
        }
    }
}

/// The bar that fits what a download is doing.
struct DownloadBar: View {
    var record: DownloadRecord
    var height: CGFloat = 4
    @Environment(DownloadManager.self) private var downloads
    var body: some View {
        switch record.state {
        case .converting, .waitingForServer: StripeBar(fraction: record.serverProgress.map { $0 / 100 }, height: height)
        case .verifying: SweepBar(height: height)
        case .downloading, .paused, .queued: LiquidBar(fraction: downloads.fraction(record), height: height)
        default: EmptyView()
        }
    }
}

/// A card with a heading and a way to all of it.
struct Panel<Content: View>: View {
    var title: String
    var link: String
    var open: () -> Void
    @ViewBuilder var content: () -> Content
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(alignment: .leading, spacing: 13) {
            HStack(alignment: .firstTextBaseline) {
                Text(title).font(.display(18)).foregroundStyle(theme.text).lineLimit(1).accessibilityAddTraits(.isHeader)
                Spacer()
                Button(action: open) { SeeAll(text: link) }.buttonStyle(PressStyle())
            }
            content()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .card(theme, padding: 15)
    }
}

/// A queued title in a panel.
struct QueueLine: View {
    var item: QueueItem
    @Environment(AppModel.self) private var app
    @Environment(\.theme) private var theme
    var body: some View {
        let near = app.canPlay(item)
        HStack(spacing: 12) {
            QueueThumb(item: item).frame(width: 72)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.type == "episode" ? (item.showTitle ?? item.title) : item.title)
                    .font(.ui(.subheadline).weight(.semibold)).foregroundStyle(near ? theme.text : theme.text3).lineLimit(1)
                Text(item.detail).font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
            }
            Spacer(minLength: 0)
        }
    }
}

extension QueueItem {
    /// "S1 · E3 · Long Water" or "Movie · 1 h 52 min".
    var detail: String {
        type == "episode" ? [episodeLabel, title].compactMap { $0 }.joined(separator: " · ")
            : ["Movie", durationMs.map { Format.duration(ms: $0) }].compactMap { $0 }.joined(separator: " · ")
    }
}

struct QueueThumb: View {
    var item: QueueItem
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    var body: some View {
        let near = app.canPlay(item)
        let r = downloads.record(serverId: item.serverId, ratingKey: item.ratingKey)
        PosterView(request: session.server?.id == item.serverId ? session.still(item.thumb) : nil,
                   file: r.flatMap { r in r.backdropFile.map { downloads.directory(r).appendingPathComponent($0) } }, title: "", ratio: 16 / 9, corner: 7)
            .saturation(near ? 1 : 0).opacity(near ? 1 : 0.45)
    }
}

extension LibraryModel {
    static func isContinue(_ hub: PlexHub) -> Bool {
        let id = (hub.hubIdentifier ?? "").lowercased()
        return id.contains("continue") || id.contains("ondeck")
    }
}
