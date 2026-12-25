import SwiftUI
import SiphonCore

struct RootView: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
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
                    #if os(macOS)
                    // The player covers the window, so the page's title and buttons step aside.
                    .toolbar(app.playing != nil || app.streaming != nil ? .hidden : .automatic, for: .windowToolbar)
                    #endif
            }
            #if os(macOS)
            if let r = app.playing {
                // A new title is a new player; without the id the old one would stay on the screen.
                PlayerScreen(record: r).id(r.id).transition(.opacity).zIndex(10)
            }
            if let s = app.streaming {
                StreamPlayerScreen(request: s).id(s.id).transition(.opacity).zIndex(11)
            }
            #endif
        }
        .animation(.easeInOut(duration: 0.3), value: session.phase)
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
        .onOpenURL { url in
            // A shared theme: siphon://theme/…
            if url.absoluteString.hasPrefix(ThemeMath.linkPrefix) { app.themeLink = url.absoluteString }
            // MyAnimeList's sign-in coming back: siphon://mal?code=…
            if url.host == "mal" { Task { await TrackerSync.shared.handleCallback(url) } }
            // Widgets and shortcuts: siphon://play/<download>, siphon://downloads, siphon://queue, and the other tabs.
            switch url.host {
            case "play":
                let id = url.path.removingPercentEncoding.map { String($0.drop(while: { $0 == "/" })) } ?? ""
                if let r = app.downloads.record(id), r.state == .ready { app.open(r) } else { app.openTab = "downloads" }
            case "downloads", "home", "search", "library", "queue": app.openTab = url.host
            default: break
            }
        }
        .modifier(DemoHooks())
        .sheet(isPresented: $app.showTogether) { WatchTogetherView() }
        .sheet(isPresented: $app.showSignIn) { SignInView(again: true) }
        .onChange(of: session.needsSignIn) { _, needed in if !needed { app.showSignIn = false } }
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
                if app.playingId != r.id { app.open(r) }
            } else if app.streaming?.ratingKey != item.ratingKey {
                app.open(StreamRequest(serverId: item.serverId, ratingKey: item.ratingKey, title: item.title))
            }
            }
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

/// The app's places. iPhone shows five as tabs; iPad and Mac show them all in the sidebar.
enum NavItem: Hashable {
    case home, search, collections, playlists, queue, downloads, settings
    case library(PlexDirectory)

    init?(tab: String) {
        switch tab {
        case "home": self = .home
        case "search": self = .search
        case "downloads": self = .downloads
        case "queue": self = .queue
        case "settings": self = .settings
        default: return nil
        }
    }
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

// MARK: - iPhone

struct PhoneTabs: View {
    @Environment(AppModel.self) private var app
    @Environment(\.theme) private var theme
    @State private var tab: String = Demo.screen.flatMap { ["home", "library", "search", "downloads", "queue"].contains($0) ? $0 : nil } ?? "home"
    @State private var routers: [String: Router] = ["home": Router(), "library": Router(), "search": Router(), "downloads": Router(), "queue": Router()]
    @State private var queue = PlayQueue.shared

    /// Tapping the tab you're on goes back to its start.
    private var selection: Binding<String> {
        Binding(get: { tab }, set: { t in if t == tab { routers[t]?.home() } else { tab = t } })
    }

    var body: some View {
        TabView(selection: selection) {
            page("home", "Home", "house") { HomeView() }
            page("library", "Library", "books.vertical") { LibraryHome() }
            page("search", "Search", "magnifyingglass") { SearchView() }
            page("downloads", "Downloads", "arrow.down.circle") { DownloadsView() }
                .badge(app.downloads.marks.workingCount)
            page("queue", "Queue", "list.bullet") { QueueView() }
                .badge(queue.items.count)
        }
        .onAppear { if Demo.screen == "settings" { routers["home"]?.push(SettingsRoute()) } }
        .onChange(of: app.openTab) { _, t in
            guard let t else { return }
            if routers[t] != nil { tab = t; routers[t]?.home() }
            app.openTab = nil
        }
    }

    private func page<V: View>(_ id: String, _ title: String, _ icon: String, @ViewBuilder _ root: @escaping () -> V) -> some View {
        RoutedStack(router: routers[id]) { root().phoneToolbar() }
            .safeAreaInset(edge: .bottom) { if Features.music { NowPlayingBar() } }
            .tabItem { Label(title, systemImage: icon) }
            .tag(id)
            .tabBarColour(theme.surface)
    }
}

extension View {
    @ViewBuilder fileprivate func tabBarColour(_ colour: Color) -> some View {
        #if os(iOS)
        self.toolbarBackground(colour, for: .tabBar)
        #else
        self
        #endif
    }

    /// Watch Together and your profile (Settings), at the top right of every tab on iPhone.
    @ViewBuilder func phoneToolbar() -> some View {
        #if os(iOS)
        self.toolbar {
            ToolbarItem(placement: .topBarTrailing) { ProfileButton() }
        }
        #else
        self
        #endif
    }
}

struct ProfileButton: View {
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    var body: some View {
        NavigationLink(value: SettingsRoute()) {
            Avatar(size: 30).overlay(alignment: .topTrailing) {
                if session.needsSignIn { Circle().fill(theme.danger).frame(width: 10, height: 10) }
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Settings and profile")
    }
}

/// The signed-in person's picture, or their initial.
struct Avatar: View {
    var size: CGFloat = 34
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    var body: some View {
        let name = session.account?.title ?? session.account?.username ?? "?"
        ZStack {
            Circle().fill(theme.accent)
            Text(String(name.prefix(1)).uppercased()).font(.ui(size: size * 0.44, weight: .bold)).foregroundStyle(theme.onAccent)
        }
        .frame(width: size, height: size)
    }
}

// MARK: - iPad and Mac

struct SplitNav: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(LibraryModel.self) private var library
    @Environment(\.theme) private var theme
    /// Goes up when the row you are on is tapped again, which starts its place over from the top.
    @State private var visit = 0
    @State private var selection: NavItem? = Demo.screen.flatMap(NavItem.init(tab:)) ?? .home

    /// On iPad the rows are buttons: a List that keeps its own selection can't tell that the row you are on was tapped
    /// again, and a tap gesture beside it stops the taps. The Mac's list keeps its own, for the arrow keys.
    private func sidebar<Rows: View>(@ViewBuilder _ rows: () -> Rows) -> some View {
        #if os(iOS)
        List(content: rows).listStyle(.sidebar).labelStyle(SidebarLabelStyle())
            // The keyboard covers the lower rows while searching; pulling the sidebar puts it away.
            .scrollDismissesKeyboard(.immediately)
        #else
        List(selection: $selection, content: rows)
        #endif
    }

    var body: some View {
        NavigationSplitView {
            sidebar {
                Section {
                    Label("Home", systemImage: "house").place(.home, $selection, $visit)
                    Label("Search", systemImage: "magnifyingglass").place(.search, $selection, $visit)
                } header: {
                    HStack(spacing: 9) {
                        BrandMark(size: 26)
                        Text("Siphon").font(.display(24)).foregroundStyle(theme.text)
                    }
                    .textCase(nil).padding(.bottom, 8)
                }
                Section("Library") {
                    ForEach(session.sections) { s in
                        LibrarySidebarRow(section: s).place(.library(s), $selection, $visit)
                    }
                    Label("Collections", systemImage: "square.stack").place(.collections, $selection, $visit)
                    Label("Playlists", systemImage: "music.note.list").place(.playlists, $selection, $visit)
                }
                Section("Watch") {
                    QueueSidebarRow().place(.queue, $selection, $visit)
                    DownloadsSidebarRow().place(.downloads, $selection, $visit)
                    Button { app.showTogether = true } label: { Label("Watch Together", systemImage: "person.2") }
                        .buttonStyle(.plain)
                }
                Section {
                    Label("Settings", systemImage: "gearshape").place(.settings, $selection, $visit)
                }
            }
            .font(.ui(.body))
            .navigationSplitViewColumnWidth(min: 220, ideal: 250)
            .scrollContentBackground(.hidden)
            .background(theme.surface)
            .safeAreaInset(edge: .bottom) { SidebarFooter(open: { selection = $0 }) }
        } detail: {
            RoutedStack {
                Group {
                    switch selection ?? .home {
                    case .home: HomeView()
                    case .search: SearchView()
                    case .library(let s): LibraryView(section: s)
                    case .collections: CollectionsView()
                    case .playlists: PlaylistsView()
                    case .queue: QueueView()
                    case .downloads: DownloadsView()
                    case .settings: SettingsView()
                    }
                }
            }
            .id(Visit(place: selection, number: visit))
            .safeAreaInset(edge: .bottom) { if Features.music { NowPlayingBar().frame(maxWidth: 640) } }
        }
        .onChange(of: app.openTab) { _, t in
            guard let t else { return }
            if t == "library" { selection = session.sections.first.map(NavItem.library) ?? .home } else if let item = NavItem(tab: t) { selection = item }
            app.openTab = nil
        }
        .onChange(of: session.sections) { _, now in
            // Another server: its libraries are different ones.
            if case .library(let s) = selection, !now.isEmpty, !now.contains(s) { selection = .home }
        }
    }
}

private struct Visit: Hashable { var place: NavItem?; var number: Int }

/// A sidebar row on iPad. Tapping the one you are on goes back to its start, as tapping a tab again does.
private struct SidebarPlace<Row: View>: View {
    var item: NavItem
    @Binding var selection: NavItem?
    @Binding var visit: Int
    var row: Row
    @Environment(\.theme) private var theme
    var body: some View {
        let here = selection == item
        Button { if here { visit += 1 } else { selection = item } } label: {
            row.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(here ? theme.surface3 : .clear))
        .accessibilityAddTraits(here ? .isSelected : [])
    }
}

private struct SidebarLabelStyle: LabelStyle {
    @Environment(\.theme) private var theme
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 12) {
            configuration.icon.foregroundStyle(theme.accent).frame(width: 26)
            configuration.title.foregroundStyle(theme.text)
        }
    }
}

extension View {
    @ViewBuilder fileprivate func place(_ item: NavItem, _ selection: Binding<NavItem?>, _ visit: Binding<Int>) -> some View {
        #if os(iOS)
        SidebarPlace(item: item, selection: selection, visit: visit, row: self)
        #else
        self.tag(item)
        #endif
    }
}

struct LibrarySidebarRow: View {
    var section: PlexDirectory
    @Environment(LibraryModel.self) private var library
    @Environment(\.theme) private var theme
    var body: some View {
        HStack {
            Label(section.title, systemImage: section.symbol)
            Spacer()
            if let n = library.lists[section.key]?.count {
                Text("\(n)").font(.ui(.footnote)).foregroundStyle(theme.text3)
            }
        }
    }
}

/// The sidebar's Downloads row. Its count (downloads in progress) lives in its own view, so the count changing redraws
/// only this row, not the whole sidebar list, and the row's selection tag stays outermost. In 0.3.0 the badge sat after
/// the tag and was worked out in the sidebar itself, and tapping Downloads on iPad did nothing. SidebarTests checks
/// that every sidebar item opens.
struct DownloadsSidebarRow: View {
    @Environment(DownloadManager.self) private var downloads
    var body: some View {
        HStack { Label("Downloads", systemImage: "arrow.down.circle"); Spacer(); SidebarCount(count: downloads.marks.workingCount) }
    }
}

struct QueueSidebarRow: View {
    @State private var queue = PlayQueue.shared
    var body: some View {
        HStack { Label("Queue", systemImage: "list.bullet"); Spacer(); SidebarCount(count: queue.items.count) }
    }
}

/// How many are waiting, in the accent so it's seen.
private struct SidebarCount: View {
    var count: Int
    @Environment(\.theme) private var theme
    var body: some View {
        if count > 0 {
            Text("\(count)").font(.ui(.caption).weight(.bold)).monospacedDigit().foregroundStyle(theme.onAccent)
                .padding(.horizontal, 8).padding(.vertical, 2).background(theme.accent, in: Capsule())
        }
    }
}

/// Space used by downloads, and the server with how it's doing.
struct SidebarFooter: View {
    var open: (NavItem) -> Void
    @Environment(DownloadManager.self) private var downloads
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme

    var body: some View {
        VStack(spacing: 12) {
            Button { open(.downloads) } label: { StorageMeter() }.buttonStyle(PressStyle())
            HStack(spacing: 10) {
                Button { open(.settings) } label: { Avatar(size: 34) }.buttonStyle(PressStyle()).accessibilityLabel("Profile and settings")
                ServerMenu()
                Spacer(minLength: 0)
            }
        }
        .padding(14)
        .background(theme.surface)
    }
}

/// How much of this device Siphon's downloads take.
struct StorageMeter: View {
    @Environment(DownloadManager.self) private var downloads
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    var body: some View {
        let used = downloads.usedBytes, free = DiskSpace.available(at: downloads.root) ?? 0
        let room = prefs.storage.limitBytes.map { max(0, min($0 - used, free)) } ?? free
        VStack(alignment: .leading, spacing: 7) {
            Text(used == 0 ? "No downloads yet" : "\(Format.bytes(used)) on this \(Device.model)").font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text)
            ThinBar(fraction: used + room > 0 ? Double(used) / Double(used + room) : 0)
            Text("\(Format.bytes(room)) \(prefs.storage.limitBytes == nil ? "free" : "left of your limit")").font(.ui(.caption)).foregroundStyle(theme.text3)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(theme.surface2, in: RoundedRectangle(cornerRadius: theme.radius, style: .continuous))
    }
}

/// The server in use and whether it answers; other servers are one tap away.
struct ServerMenu: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    var body: some View {
        Menu {
            ForEach(session.servers) { s in
                Button { Task { await session.select(s.id); await app.library.open(); await app.library.loadHome() } } label: {
                    if s.id == session.server?.id { Label(s.name, systemImage: "checkmark") } else { Text(s.name) }
                }
            }
            Divider()
            Button { session.retry() } label: { Label("Check the connection", systemImage: "arrow.clockwise") }
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text(session.server?.name ?? "Your server").font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(1)
                HStack(spacing: 5) {
                    Circle().fill(color).frame(width: 7, height: 7)
                    Text(status).font(.ui(.caption)).foregroundStyle(theme.text2)
                }
            }
            .contentShape(Rectangle())
        }
        .menuIndicator(.hidden)
        .buttonStyle(.plain)
        .accessibilityLabel("\(session.server?.name ?? "Server"), \(status)")
    }

    private var color: Color {
        switch session.link { case .online: theme.success; case .connecting, .idle: theme.accent; case .offline: theme.text3 }
    }

    private var status: String {
        switch session.link { case .online: "Connected"; case .connecting, .idle: "Connecting…"; case .offline: "Offline" }
    }
}

extension View {
    func withBrowseDestinations() -> some View {
        self.navigationDestination(for: PlexMetadata.self) { ItemRouter(item: $0) }
            .navigationDestination(for: PlexDirectory.self) { LibraryView(section: $0) }
            .navigationDestination(for: PlexHub.self) { HubGrid(hub: $0) }
            .navigationDestination(for: DownloadRecord.self) { DownloadDetailView(id: $0.id) }
            .navigationDestination(for: ShowRoute.self) { ShowRouteView(route: $0) }
            .navigationDestination(for: ItemRoute.self) { ItemRouteView(route: $0) }
            .navigationDestination(for: OnDeviceRoute.self) { _ in OnDeviceView() }
            .navigationDestination(for: PlaylistsRoute.self) { _ in PlaylistsView() }
            .navigationDestination(for: SettingsRoute.self) { _ in SettingsView() }
    }

    func screenBackground(_ theme: Theme) -> some View {
        self.scrollContentBackground(.hidden).background(theme.bg.ignoresSafeArea())
    }
}
