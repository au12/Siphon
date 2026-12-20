import SwiftUI
import SiphonCore

struct RootView: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    /// Screenshot runs open one of the v0.2 screens over the app ("theme", "subtitles", "keep").
    @State private var demoSheet: String?
    @State private var together = WatchTogether.shared

    var body: some View {
        @Bindable var app = app
        ZStack {
            theme.bg.ignoresSafeArea()
            switch session.phase {
            case .loading:
                BrandMark(size: 72)
            case .signedOut:
                SignInView().transition(.opacity)
            case .signedIn:
                MainView().transition(.opacity)
            }
            #if os(macOS)
            if let r = app.playing {
                PlayerScreen(record: r).transition(.opacity).zIndex(10)
            }
            if let s = app.streaming {
                StreamPlayerScreen(request: s).transition(.opacity).zIndex(11)
            }
            #endif
        }
        .animation(.easeInOut(duration: 0.3), value: session.phase)
        .task {
            // End-to-end runs: open a ready download in the player ("native", "mpv" or "any").
            guard Demo.server != nil, let which = UserDefaults.standard.string(forKey: "demoPlay") else { return }
            for _ in 0..<60 where !app.downloads.ready.contains(where: { which == "any" || $0.engine == which }) {
                try? await Task.sleep(nanoseconds: 500_000_000)
            }
            app.playing = app.downloads.ready.first { which == "any" || $0.engine == which }
        }
        .task {
            // End-to-end runs: connect every tracker to the mock (device codes, a pasted token, MyAnimeList's exchange).
            guard Demo.server != nil, UserDefaults.standard.bool(forKey: "demoTrackers") else { return }
            let sync = TrackerSync.shared
            for kind in [TrackerKind.trakt, .simkl] {
                if let code = try? await sync.client.startDevice(kind) { try? await sync.waitForApproval(kind, code: code) }
            }
            sync.save(TrackerToken(access: "anilist-token"), for: .anilist)
            if let token = try? await sync.client.malExchange(code: "mock-code", verifier: "demo") { sync.save(token, for: .mal) }
            Log.info("Demo: trackers connected: \(TrackerKind.allCases.filter(sync.connected).map(\.name).joined(separator: ", "))")
        }
        .task {
            // End-to-end runs: play (and download) the first album of the mock music library.
            guard Demo.server != nil, UserDefaults.standard.bool(forKey: "demoMusic") else { return }
            guard await app.waitForConnection(), let client = app.session.client, let server = app.session.server,
                  let album = try? await client.music(section: "3", type: 9, start: 0, size: 5).items.first,
                  let tracks = try? await client.children(album.ratingKey), !tracks.isEmpty else {
                Log.error("Demo: no music to play")
                return
            }
            let added = await MusicDownloads.add(tracks)
            Log.info("Demo: playing \(album.title) (\(added) tracks queued for download)")
            MusicPlayer.shared.play(tracks.compactMap { MusicTrack.make($0, serverId: server.id, client: client) }, from: 0)
        }
        .task {
            // End-to-end runs: stream a mock movie, at a quality that makes the server convert it ("4m") or as it is.
            guard Demo.server != nil, let title = UserDefaults.standard.string(forKey: "demoStream") else { return }
            guard await app.waitForConnection(), let client = app.session.client, let server = app.session.server,
                  let movie = try? await client.items(section: "1", start: 0, size: 20).items.first(where: { $0.title == title }) else {
                Log.error("Demo: nothing to stream")
                return
            }
            app.streaming = StreamRequest(serverId: server.id, ratingKey: movie.ratingKey, title: movie.title,
                                          quality: UserDefaults.standard.string(forKey: "demoStreamQuality"))
        }
        .overlay(alignment: .bottom) {
            if let toast = app.toast {
                Text(toast).font(.ui(.subheadline).weight(.medium)).foregroundStyle(theme.text)
                    .padding(.horizontal, 16).padding(.vertical, 11)
                    .background(theme.surface3, in: Capsule())
                    .overlay(Capsule().stroke(theme.line))
                    .padding(.bottom, 90)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.spring(duration: 0.35), value: app.toast)
        .task(id: session.phase) {
            guard session.phase == .signedIn, let screen = Demo.screen, ["theme", "subtitles", "keep"].contains(screen) else { return }
            if screen == "keep" { for _ in 0..<40 where app.rules.rules.isEmpty { try? await Task.sleep(nanoseconds: 500_000_000) } }
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            demoSheet = screen
        }
        .sheet(item: Binding(get: { demoSheet.map(DemoSheet.init) }, set: { demoSheet = $0?.id })) { sheet in
            switch sheet.id {
            case "theme": NavigationStack { ThemeEditor() }
            case "subtitles": NavigationStack { SubtitleStyleView() }
            default:
                if let rule = app.rules.rules.first { KeepSheet(showKey: rule.ratingKey, title: rule.title, thumb: rule.thumb) }
            }
        }
        .onOpenURL { url in
            // A shared theme: siphon://theme/…
            if url.absoluteString.hasPrefix(ThemeMath.linkPrefix) { app.themeLink = url.absoluteString }
            // MyAnimeList's sign-in coming back: siphon://mal?code=…
            if url.host == "mal" { Task { await TrackerSync.shared.handleCallback(url) } }
            // Widgets and shortcuts: siphon://play/<download>, siphon://downloads, siphon://home, siphon://search.
            switch url.host {
            case "play":
                let id = url.path.removingPercentEncoding.map { String($0.drop(while: { $0 == "/" })) } ?? ""
                if let r = app.downloads.record(id), r.state == .ready { app.streaming = nil; app.playing = r } else { app.openTab = "downloads" }
            case "downloads", "home", "search": app.openTab = url.host
            default: break
            }
        }
        .sheet(isPresented: $app.showTogether) { WatchTogetherView() }
        .sheet(item: Binding(get: { app.downloadSheet.map(ItemBatch.init) }, set: { app.downloadSheet = $0?.items })) { batch in
            QualitySheet(items: batch.items)
        }
        // A guest opens what the host plays: their download when they have it, otherwise a stream from the server.
        .onChange(of: together.hostItem) { _, item in
            guard let item else { return }
            // The join sheet closes first: iOS can't present the player while a sheet is still going away.
            Task { @MainActor in
            if app.showTogether { app.showTogether = false; try? await Task.sleep(nanoseconds: 700_000_000) }
            if let r = app.downloads.ready.first(where: { $0.serverId == item.serverId && $0.ratingKey == item.ratingKey }) {
                if app.playing?.id != r.id { app.streaming = nil; app.playing = r }
            } else if app.streaming?.ratingKey != item.ratingKey {
                app.playing = nil
                app.streaming = StreamRequest(serverId: item.serverId, ratingKey: item.ratingKey, title: item.title)
            }
            }
        }
        .task {
            // End-to-end runs: queue two movies and a shuffled season, show the queue, then play it.
            guard Demo.server != nil, UserDefaults.standard.bool(forKey: "demoPlayQueue") else { return }
            guard await app.waitForConnection(), let client = app.session.client,
                  let movies = try? await client.items(section: "1", start: 0, size: 5).items,
                  let show = try? await client.items(section: "2", start: 0, size: 20).items.first(where: { $0.title == "Kitchen Physics" }),
                  let season = try? await client.children(show.ratingKey).first(where: { $0.type == "season" }) else {
                Log.error("Demo: nothing to queue")
                return
            }
            let q = PlayQueue.shared
            q.clear()
            for m in movies.prefix(2) { _ = await q.add(m, scope: .items, session: app.session) }
            let n = await q.add(season, scope: .season, shuffle: true, session: app.session)
            _ = await q.add(movies[2], scope: .items, next: true, session: app.session)
            Log.info("Demo: queue has \(q.items.count) (\(n) shuffled episodes): \(q.items.map(\.displayTitle).joined(separator: " | "))")
            app.openTab = "downloads"
            try? await Task.sleep(nanoseconds: 8_000_000_000)
            app.playQueue()
            Log.info("Demo: playing the queue, \(q.items.count) left")
        }
        .task {
            // End-to-end runs: host Watch Together from the player, join it from a second session on this device over
            // the loopback address, pause from the guest and check that the host's player paused.
            guard Demo.server != nil, UserDefaults.standard.bool(forKey: "demoTogether") else { return }
            for _ in 0..<80 where together.player == nil {
                try? await Task.sleep(nanoseconds: 500_000_000)
                if let p = together.lastOpened, together.role == .off, p.duration > 0 { together.startHosting(p.item, player: p) }
            }
            guard let host = together.player else { Log.error("Demo: Watch Together had no player to host"); return }
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            let guest = WatchTogether()
            guest.join(address: "127.0.0.1")
            for _ in 0..<20 where guest.hostItem == nil { try? await Task.sleep(nanoseconds: 500_000_000) }
            guard guest.hostItem != nil else { Log.error("Demo: Watch Together guest couldn't join"); guest.stop(); return }
            guest.command("pause")
            for _ in 0..<20 where !host.paused { try? await Task.sleep(nanoseconds: 250_000_000) }
            Log.info("Demo: Watch Together guest saw \(guest.hostItem?.title ?? "?"), \(together.people.count) joined, host \(host.paused ? "paused" : "still playing") after the guest paused")
            guest.command("play")
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            Log.info("Demo: Watch Together guest got \(guest.received) messages; host \(host.paused ? "paused" : "playing")")
            guest.stop()
        }
        .sheet(isPresented: Binding(get: { app.themeLink != nil }, set: { if !$0 { app.themeLink = nil } })) {
            ThemeImportView(initialText: app.themeLink ?? "")
        }
        #if os(iOS)
        .fullScreenCover(item: $app.playing) { r in
            PlayerScreen(record: r)
        }
        .fullScreenCover(item: $app.streaming) { s in
            StreamPlayerScreen(request: s)
        }
        #endif
    }
}

enum NavItem: Hashable {
    case home
    case search
    case library(PlexDirectory)
    case downloads
    case settings
}

extension PlexDirectory {
    var symbol: String {
        switch type { case "show": return "tv"; case "artist": return "music.note"; default: return "film" }
    }
}

struct MainView: View {
    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var size
    #endif
    var body: some View {
        #if os(iOS)
        if size == .compact { PhoneTabs() } else { SplitNav() }
        #else
        SplitNav()
        #endif
    }
}

struct PhoneTabs: View {
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @State private var tab = 0
    var body: some View {
        TabView(selection: $tab) {
            RoutedStack { HomeView() }
                .safeAreaInset(edge: .bottom) { if Features.music { NowPlayingBar() } }
                .tabItem { Label("Browse", systemImage: "rectangle.stack") }.tag(0)
            RoutedStack { SearchView() }
                .safeAreaInset(edge: .bottom) { if Features.music { NowPlayingBar() } }
                .tabItem { Label("Search", systemImage: "magnifyingglass") }.tag(3)
            RoutedStack { DownloadsView() }
                .safeAreaInset(edge: .bottom) { if Features.music { NowPlayingBar() } }
                .tabItem { Label("Downloads", systemImage: "arrow.down.circle") }.tag(1)
                .badge(downloads.records.filter { $0.state.isActive }.count)
            NavigationStack { SettingsView() }
                .tabItem { Label("Settings", systemImage: "gearshape") }.tag(2)
        }
        .onAppear {
            // Open on Downloads when there's no connection: that's what can be watched.
            if case .offline = session.link, !downloads.ready.isEmpty { tab = 1 }
            switch Demo.screen { case "downloads": tab = 1; case "settings": tab = 2; case "search": tab = 3; default: break }
        }
        .onChange(of: app.openTab) { _, t in
            guard let t else { return }
            switch t { case "downloads": tab = 1; case "search": tab = 3; case "queue": tab = 1; default: tab = 0 }
            app.openTab = nil
        }
    }
}

struct SplitNav: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var selection: NavItem? = {
        switch Demo.screen { case "downloads": return .downloads; case "settings": return .settings; case "search": return .search; default: return .home }
    }()

    var body: some View {
        NavigationSplitView {
            List(selection: $selection) {
                Section {
                    Label("Home", systemImage: "house").tag(NavItem.home)
                    Label("Search", systemImage: "magnifyingglass").tag(NavItem.search)
                    ForEach(session.sections) { s in
                        Label(s.title, systemImage: s.symbol).tag(NavItem.library(s))
                    }
                } header: {
                    Text(session.server?.name ?? "Plex")
                }
                Section {
                    DownloadsSidebarRow().tag(NavItem.downloads)
                    Label("Settings", systemImage: "gearshape").tag(NavItem.settings)
                }
            }
            .navigationSplitViewColumnWidth(min: 200, ideal: 230)
            .scrollContentBackground(.hidden)
            .background(theme.surface)
        } detail: {
            RoutedStack {
                Group {
                    switch selection ?? .home {
                    case .home: HomeView()
                    case .search: SearchView()
                    case .library(let s): LibraryView(section: s)
                    case .downloads: DownloadsView()
                    case .settings: SettingsView()
                    }
                }
            }
            .id(selection)
            .safeAreaInset(edge: .bottom) { if Features.music { NowPlayingBar().frame(maxWidth: 640) } }
        }
        .onChange(of: app.openTab) { _, t in
            guard let t else { return }
            switch t { case "downloads", "queue": selection = .downloads; case "search": selection = .search; default: selection = .home }
            app.openTab = nil
        }
    }
}

/// The sidebar's Downloads row. Its badge (downloads in progress) lives in its own view, so the count changing as
/// downloads move redraws only this row, not the whole sidebar list, and the row's selection tag stays outermost.
/// In 0.3.0 the badge sat after the tag and was worked out in the sidebar itself, and tapping Downloads on iPad did
/// nothing. SidebarTests checks that every sidebar item opens.
struct DownloadsSidebarRow: View {
    @Environment(DownloadManager.self) private var downloads
    var body: some View {
        Label("Downloads", systemImage: "arrow.down.circle")
            .badge(downloads.records.filter { $0.state.isActive }.count)
    }
}

extension View {
    func withBrowseDestinations() -> some View {
        self.navigationDestination(for: PlexMetadata.self) { ItemRouter(item: $0) }
            .navigationDestination(for: PlexDirectory.self) { LibraryView(section: $0) }
            .navigationDestination(for: DownloadRecord.self) { DownloadDetailView(id: $0.id) }
            .navigationDestination(for: ShowRoute.self) { ShowRouteView(route: $0) }
            .navigationDestination(for: ItemRoute.self) { ItemRouteView(route: $0) }
    }

    func screenBackground(_ theme: Theme) -> some View {
        self.scrollContentBackground(.hidden).background(theme.bg.ignoresSafeArea())
    }
}

// MARK: - Home

struct HomeView: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(Preferences.self) private var prefs
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var hubs: [PlexHub] = []
    @State private var playlists: [PlexMetadata] = []
    @State private var loadError: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                header
                if case .offline(let why) = session.link {
                    Banner(kind: .warning, icon: "wifi.slash", text: why + (downloads.ready.isEmpty ? "" : " Everything in Downloads plays without a connection."))
                }
                if !session.canConvert && session.account != nil {
                    Banner(icon: "sparkles", text: "Converting downloads to smaller sizes needs Plex Pass. You can still download originals.")
                }
                let resuming = downloads.ready.filter { $0.viewOffsetMs > 0 && !$0.watched }.sorted { ($0.lastPlayedAt ?? .distantPast) > ($1.lastPlayedAt ?? .distantPast) }
                if !resuming.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        SectionTitle(text: "Keep watching offline")
                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(spacing: 14) {
                                ForEach(resuming) { r in OfflineCard(record: r).frame(width: 260) }
                            }
                        }
                    }
                }
                if session.isOnline {
                    ForEach(hubs.filter { !$0.metadata.isEmpty && (prefs.showContinueWatching || !Self.isContinue($0)) }, id: \.title) { hub in
                        HubRow(hub: hub)
                    }
                    if hubs.isEmpty && loadError == nil {
                        ProgressView().frame(maxWidth: .infinity).padding(40)
                    }
                    if !playlists.isEmpty {
                        HubRow(hub: PlexHub(title: "Playlists", type: "playlist", metadata: playlists))
                    }
                    if !session.sections.isEmpty && Device.isPhone {
                        VStack(alignment: .leading, spacing: 12) {
                            SectionTitle(text: "Libraries")
                            ForEach(session.sections) { s in
                                NavigationLink(value: s) {
                                    HStack {
                                        Image(systemName: s.symbol).foregroundStyle(theme.accent).frame(width: 28)
                                        Text(s.title).foregroundStyle(theme.text)
                                        Spacer()
                                        Image(systemName: "chevron.right").font(.ui(.caption)).foregroundStyle(theme.text3)
                                    }
                                    .card(theme, padding: 14)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                } else if downloads.ready.isEmpty, session.link != .connecting {
                    EmptyState(icon: "arrow.down.circle", title: "Nothing downloaded yet",
                               message: "Connect to your Plex server to pick movies and shows to take with you.")
                }
                if let loadError { Banner(kind: .error, icon: "exclamationmark.triangle", text: loadError) }
            }
            .padding(20)
        }
        .screenBackground(theme)
        .navigationTitle("Home")
        .inlineTitle()
        .refreshable { await session.refresh(); await load() }
        .task(id: "\(session.client?.base.absoluteString ?? "")|\(app.libraryVersion)") { await load() }
    }

    static func isContinue(_ hub: PlexHub) -> Bool {
        let id = hub.hubIdentifier ?? ""
        return id.contains("continue") || id.contains("onDeck") || id.contains("ondeck")
    }

    private var header: some View {
        HStack(spacing: 12) {
            BrandMark(size: 34)
            VStack(alignment: .leading, spacing: 2) {
                Text("Siphon").font(.display(26)).foregroundStyle(theme.text)
                HStack(spacing: 6) {
                    Circle().fill(statusColor).frame(width: 7, height: 7)
                    Text(statusText).font(.ui(.caption)).foregroundStyle(theme.text2)
                }
            }
            Spacer()
            Button { app.showTogether = true } label: { Image(systemName: "person.2") }
                .buttonStyle(SecondaryButtonStyle())
                .accessibilityLabel("Watch together")
            if session.servers.count > 1 {
                Menu {
                    ForEach(session.servers) { s in
                        Button { Task { await session.select(s.id) } } label: {
                            if s.id == session.server?.id { Label(s.name, systemImage: "checkmark") } else { Text(s.name) }
                        }
                    }
                } label: {
                    Label(session.server?.name ?? "Server", systemImage: "server.rack").labelStyle(.titleAndIcon)
                }
                .buttonStyle(SecondaryButtonStyle())
            }
        }
    }

    private var statusColor: Color {
        switch session.link { case .online: theme.success; case .connecting, .idle: theme.accentLight; case .offline: theme.danger }
    }

    private var statusText: String {
        switch session.link {
        case .online: return "Connected to \(session.server?.name ?? "Plex")"
        case .connecting: return "Connecting to \(session.server?.name ?? "Plex")…"
        case .idle: return "Starting…"
        case .offline: return "Offline"
        }
    }

    private func load() async {
        guard let client = session.client else { return }
        if let failed = await CacheFirst.load({ try await client.hubs() }, apply: { hubs = $0; loadError = nil }) {
            loadError = "Couldn't load your server's home screen: \(failed.localizedDescription)"
        }
        await CacheFirst.load({ try await client.playlists(type: "video") }) { playlists = $0 }
    }
}

struct HubRow: View {
    var hub: PlexHub
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle(text: hub.title)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 14) {
                    ForEach(hub.metadata) { item in
                        NavigationLink(value: item) { PosterCell(item: item).frame(width: Device.isPhone ? 118 : 150) }
                            .buttonStyle(.plain)
                    }
                }
            }
        }
    }
}

struct PosterCell: View {
    var item: PlexMetadata
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    var body: some View {
        let poster = item.type == "episode" ? (item.grandparentThumb ?? item.thumb) : (item.type == "playlist" ? item.composite ?? item.thumb : item.thumb)
        let record = session.server.flatMap { downloads.record(serverId: $0.id, ratingKey: item.ratingKey) }
        VStack(alignment: .leading, spacing: 6) {
            PosterView(request: session.imageRequest(poster, width: 300, height: 450), title: item.title)
                .overlay(alignment: .topTrailing) {
                    DownloadBadge(record: record, fraction: record.map { downloads.fraction($0) } ?? 0).padding(6)
                }
                .overlay(alignment: .bottom) {
                    if let offset = item.viewOffset, let d = item.duration, d > 0, offset > 0 {
                        GeometryReader { g in
                            Capsule().fill(theme.accent).frame(width: g.size.width * Double(offset) / Double(d), height: 3)
                        }
                        .frame(height: 3).padding(.horizontal, 8).padding(.bottom, 6)
                    }
                }
            Text(item.type == "episode" ? (item.grandparentTitle ?? item.title) : item.title)
                .font(.ui(.footnote).weight(.medium)).foregroundStyle(theme.text).lineLimit(1)
            Text(item.type == "episode" ? (item.episodeLabel ?? "") : item.year.map(String.init) ?? "")
                .font(.ui(.caption2)).foregroundStyle(theme.text3).lineLimit(1)
        }
        .contentShape(Rectangle())
        .contextMenu { ItemMenu(item: item) }
    }
}

struct OfflineCard: View {
    var record: DownloadRecord
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    var body: some View {
        Button { app.playing = record } label: {
            VStack(alignment: .leading, spacing: 8) {
                PosterView(request: nil, file: record.backdropFile.map { downloads.directory(record).appendingPathComponent($0) },
                           title: record.title, ratio: 16 / 9)
                    .overlay {
                        Image(systemName: "play.circle.fill").font(.system(size: 40)).foregroundStyle(theme.accentLight)
                            .shadow(radius: 6)
                    }
                    .overlay(alignment: .bottom) {
                        GeometryReader { g in Capsule().fill(theme.accent).frame(width: g.size.width * record.resumeFraction, height: 3) }
                            .frame(height: 3).padding(.horizontal, 8).padding(.bottom, 6)
                    }
                Text(record.displayTitle).font(.ui(.footnote).weight(.medium)).foregroundStyle(theme.text).lineLimit(1)
            }
        }
        .buttonStyle(.plain)
    }
}

struct DemoSheet: Identifiable { var id: String }
