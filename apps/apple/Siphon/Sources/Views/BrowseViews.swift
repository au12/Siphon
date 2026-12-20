import SwiftUI
import SiphonCore

// MARK: - Library grid

/// A library: its own rows (Recommended), everything in it, or its collections. Music libraries have their own view.
struct LibraryView: View {
    var section: PlexDirectory
    var body: some View {
        if section.type == "artist" { MusicLibraryView(section: section) } else { VideoLibraryView(section: section) }
    }
}

struct VideoLibraryView: View {
    var section: PlexDirectory
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    // Remembered per library across launches: the tab, the sort and the filter.
    @State private var mode: String
    @State private var sort: String
    @State private var unwatched: Bool
    @State private var items: [PlexMetadata] = []
    @State private var total = 0
    @State private var loading = false
    @State private var error: String?
    @State private var hubs: [PlexHub] = []
    @State private var query = ""
    /// What's on screen now, so coming back from a title doesn't reload (and jump to the top).
    @State private var loadedKey = ""

    private let sorts = [("titleSort", "Title"), ("addedAt:desc", "Recently added"), ("year:desc", "Year"), ("rating:desc", "Rating")]

    init(section: PlexDirectory) {
        self.section = section
        _mode = State(initialValue: LibraryMemory.string(section, "mode", default: "library"))
        _sort = State(initialValue: LibraryMemory.string(section, "sort", default: "titleSort"))
        _unwatched = State(initialValue: LibraryMemory.string(section, "unwatched", default: "0") == "1")
    }

    private var searching: Bool { !query.trimmingCharacters(in: .whitespaces).isEmpty }
    private var listKey: String { "\(section.key)|\(sort)|\(unwatched)|\(searching ? "library" : mode)|\(query)|\(session.client?.cacheScope ?? "")" }

    var body: some View {
        ScrollView {
            if !searching {
                Picker("Show", selection: $mode) {
                    Text("Recommended").tag("recommended")
                    Text("Library").tag("library")
                    Text("Collections").tag("collections")
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 20).padding(.top, 12)
            }
            if mode == "recommended" && !searching {
                VStack(alignment: .leading, spacing: 26) {
                    ForEach(hubs.filter { !$0.metadata.isEmpty }, id: \.title) { HubRow(hub: $0) }
                }
                .padding(20)
            } else {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: prefs.posterWidth), spacing: 16)], alignment: .leading, spacing: 20) {
                    ForEach(items) { item in
                        NavigationLink(value: item) { PosterCell(item: item) }
                            .buttonStyle(.plain)
                            .onAppear { if item.id == items.last?.id, mode == "library" || searching { Task { await loadMore() } } }
                    }
                }
                .padding(20)
            }
            if loading && items.isEmpty && hubs.isEmpty { ProgressView().padding(30) }
            if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error).padding(20) }
            if !loading && items.isEmpty && error == nil && (mode != "recommended" || searching) {
                if searching {
                    EmptyState(icon: "magnifyingglass", title: "Nothing called \u{201C}\(query)\u{201D}", message: "Nothing in \(section.title) matches. Search on the Search tab looks across every library.")
                } else {
                    EmptyState(icon: "film.stack", title: "Nothing here", message: unwatched ? "Everything in \(section.title) is watched." : "This library is empty.")
                }
            }
        }
        .screenBackground(theme)
        .navigationTitle(section.title)
        .searchable(text: $query, prompt: "Search \(section.title)")
        .toolbar {
            ToolbarItem {
                Menu {
                    Picker("Sort", selection: $sort) { ForEach(sorts, id: \.0) { Text($0.1).tag($0.0) } }
                    Toggle("Unwatched only", isOn: $unwatched)
                } label: { Label("Sort", systemImage: "line.3.horizontal.decrease.circle") }
            }
        }
        .onChange(of: mode) { _, v in LibraryMemory.set(section, "mode", v) }
        .onChange(of: sort) { _, v in LibraryMemory.set(section, "sort", v) }
        .onChange(of: unwatched) { _, v in LibraryMemory.set(section, "unwatched", v ? "1" : "0") }
        .task(id: listKey) {
            // Typing: wait for a pause before asking the server.
            if searching { try? await Task.sleep(nanoseconds: 300_000_000); if Task.isCancelled { return } }
            if loadedKey == listKey { await refresh(); return }
            await reload()
            loadedKey = listKey
        }
        .onChange(of: app.libraryVersion) { _, _ in Task { await refresh() } }
    }

    /// A different list: show its saved copy at once (or a spinner), then the server's.
    private func reload() async {
        error = nil
        guard let client = session.client else { return }
        loading = true
        defer { loading = false }
        let key = section.key, sort = sort, unwatched = unwatched, title = searching ? query : nil
        switch searching ? "library" : mode {
        case "recommended":
            items = []; total = 0
            if let failed = await CacheFirst.load({ try await client.sectionHubs(key) }, apply: { hubs = $0 }) {
                error = "Couldn't load \(section.title): \(failed.localizedDescription)"
            }
        case "collections":
            hubs = []
            if let failed = await CacheFirst.load({ try await client.collections(section: key) }, apply: { items = $0; total = $0.count }) {
                error = "Couldn't load collections: \(failed.localizedDescription)"
            }
        default:
            hubs = []
            let saved = await CacheFirst.saved { try await client.items(section: key, start: 0, size: 60, sort: sort, unwatched: unwatched, title: title) }
            if let saved { items = saved.items; total = saved.total } else { items = []; total = 0 }
            do {
                let page = try await client.items(section: key, start: 0, size: max(60, min(items.count, 300)), sort: sort, unwatched: unwatched, title: title)
                if !Task.isCancelled { items = page.items; total = page.total }
            } catch is CancellationError {
            } catch {
                if saved == nil { self.error = "Couldn't load \(section.title): \(error.localizedDescription)" }
            }
        }
    }

    /// The same list again (back from a title, or watch state changed): update in place, keeping the scroll position.
    private func refresh() async {
        guard let client = session.client else { return }
        let key = section.key, sort = sort, unwatched = unwatched, title = searching ? query : nil
        switch searching ? "library" : mode {
        case "recommended": if let h = try? await client.sectionHubs(key) { hubs = h }
        case "collections": if let c = try? await client.collections(section: key) { items = c; total = c.count }
        default:
            let count = max(60, items.count)
            if let page = try? await client.items(section: key, start: 0, size: count, sort: sort, unwatched: unwatched, title: title) {
                items = page.items; total = page.total
            }
        }
    }

    private func loadMore() async {
        guard let client = session.client, !loading, !items.isEmpty, items.count < total else { return }
        loading = true
        defer { loading = false }
        do {
            let page = try await client.items(section: section.key, start: items.count, size: 60, sort: sort, unwatched: unwatched,
                                              title: searching ? query : nil)
            let seen = Set(items.map(\.id))
            items += page.items.filter { !seen.contains($0.id) }
            total = page.total
        } catch {
            self.error = "Couldn't load \(section.title): \(error.localizedDescription)"
        }
    }
}

struct ItemRouter: View {
    var item: PlexMetadata
    var body: some View {
        switch item.type {
        case "show": ShowView(show: item)
        case "season": ShowView(show: item, initialSeason: item.ratingKey)
        case "collection": CollectionView(collection: item)
        case "playlist": PlaylistView(playlist: item)
        case "artist": ArtistView(artist: item)
        case "album": AlbumView(album: item)
        default: DetailView(item: item)
        }
    }
}

// MARK: - Shows

struct ShowView: View {
    var show: PlexMetadata
    var initialSeason: String? = nil
    var initialSeasonIndex: Int? = nil
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var seasons: [PlexMetadata] = []
    @State private var season: String?
    @State private var episodes: [PlexMetadata] = []
    @State private var sheetItems: [PlexMetadata]?
    @State private var keeping = false
    @State private var error: String?
    /// Every episode, for the Resume / Play next button.
    @State private var allEpisodes: [PlexMetadata] = []
    @Environment(AppModel.self) private var app

    var showKey: String { show.type == "season" ? (show.parentRatingKey ?? show.ratingKey) : show.ratingKey }
    var showTitle: String { show.type == "season" ? (show.parentTitle ?? show.title) : show.title }
    private var rule: KeepRule? { session.server.flatMap { app.rules.rule(serverId: $0.id, showKey: showKey) } }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                Hero(art: show.art, poster: show.type == "season" ? show.parentThumb ?? show.thumb : show.thumb,
                     title: show.type == "season" ? (show.parentTitle ?? show.title) : show.title,
                     meta: [show.year.map(String.init), show.contentRating, show.childCount.map { "\($0) seasons" }].compactMap { $0 },
                     summary: show.summary)
                if let next = nextUp {
                    HStack(spacing: 10) {
                        Button { play(next) } label: {
                            Label(playLabel(next), systemImage: "play.fill").lineLimit(1)
                        }
                        .buttonStyle(PrimaryButtonStyle())
                        .fixedSize(horizontal: false, vertical: true)
                        Menu {
                            Button { queueShow(shuffle: true) } label: { Label("Shuffle show", systemImage: "shuffle") }
                            Button { queueShow(shuffle: false) } label: { Label("Add show to queue", systemImage: "text.badge.plus") }
                        } label: {
                            Image(systemName: "shuffle").font(.ui(.headline)).frame(width: 44, height: 44)
                        }
                        .buttonStyle(SecondaryButtonStyle()).fixedSize()
                        .accessibilityLabel("Shuffle or queue the show")
                    }
                }
                if seasons.count > 1 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(seasons) { s in
                                Button(s.title) { season = s.ratingKey }
                                    .buttonStyle(.plain)
                                    .font(.ui(.subheadline).weight(.semibold))
                                    .foregroundStyle(season == s.ratingKey ? theme.onAccent : theme.text)
                                    .padding(.horizontal, 14).padding(.vertical, 8)
                                    .background(season == s.ratingKey ? AnyShapeStyle(theme.brassGradient) : AnyShapeStyle(theme.surface3), in: Capsule())
                            }
                        }
                    }
                }
                if !episodes.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 10) {
                            Button { keeping = true } label: {
                                Label(rule.map { $0.limit == 0 ? "Keeping all unwatched" : "Keeping next \($0.limit)" } ?? "Keep downloaded",
                                      systemImage: rule == nil ? "drop" : "drop.fill")
                            }
                            .buttonStyle(SecondaryButtonStyle())
                            .disabled(!session.downloadsAllowed)
                            Button { sheetItems = episodes } label: { Label("Download season", systemImage: "arrow.down.circle") }
                                .buttonStyle(SecondaryButtonStyle())
                            SeasonQueueMenu(season: seasons.first { $0.ratingKey == season }, show: show)
                            let unwatched = episodes.filter { !$0.isWatched }
                            if !unwatched.isEmpty {
                                Button { sheetItems = Array(unwatched.prefix(3)) } label: { Label("Next \(min(3, unwatched.count)) unwatched", systemImage: "forward") }
                                    .buttonStyle(SecondaryButtonStyle())
                            }
                        }
                    }
                }
                LazyVStack(spacing: 10) {
                    ForEach(episodes) { ep in
                        NavigationLink(value: ep) { EpisodeRow(episode: ep) }.buttonStyle(.plain)
                            .contextMenu { ItemMenu(item: ep, showNavigation: false) }
                    }
                }
                if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
            }
            .padding(20)
        }
        .screenBackground(theme)
        .navigationTitle(show.type == "season" ? (show.parentTitle ?? show.title) : show.title)
        .inlineTitle()
        .sheet(item: Binding(get: { sheetItems.map(ItemBatch.init) }, set: { sheetItems = $0?.items })) { batch in
            QualitySheet(items: batch.items)
        }
        .sheet(isPresented: $keeping) {
            KeepSheet(showKey: showKey, title: showTitle, thumb: show.type == "season" ? (show.parentThumb ?? show.thumb) : show.thumb)
        }
        .task(id: app.libraryVersion) { await loadSeasons() }
        .task(id: "\(season ?? "")|\(app.libraryVersion)") { await loadEpisodes() }
    }

    /// The episode to carry on with: one started, else the first unwatched, else the first.
    private var nextUp: PlexMetadata? {
        let eps = allEpisodes.isEmpty ? episodes : allEpisodes
        guard !eps.isEmpty, session.isOnline || eps.contains(where: { localReady($0) }) else { return nil }
        return eps.first { ($0.viewOffset ?? 0) > 20_000 && !$0.isWatched } ?? eps.first { !$0.isWatched } ?? eps.first
    }

    private func localReady(_ ep: PlexMetadata) -> Bool {
        guard let server = session.server, let r = downloads.record(serverId: server.id, ratingKey: ep.ratingKey) else { return false }
        return r.state == .ready
    }

    private func playLabel(_ ep: PlexMetadata) -> String {
        let label = ep.episodeLabel ?? ep.title
        if (ep.viewOffset ?? 0) > 20_000 && !ep.isWatched { return "Resume \(label)" }
        if allEpisodes.allSatisfy(\.isWatched) && !allEpisodes.isEmpty { return "Play again \(label)" }
        return "Play \(label)"
    }

    private func play(_ ep: PlexMetadata) {
        if let server = session.server, let r = downloads.record(serverId: server.id, ratingKey: ep.ratingKey), r.state == .ready {
            app.playing = r
        } else if let server = session.server {
            app.streaming = StreamRequest(serverId: server.id, ratingKey: ep.ratingKey, title: ItemMenu.title(ep))
        }
    }

    private func queueShow(shuffle: Bool) {
        Task {
            let n = await PlayQueue.shared.add(show, scope: .show, shuffle: shuffle, session: session)
            app.show(n == 0 ? "Couldn't load the episodes" : "\(shuffle ? "Shuffled" : "Added") \(n) episodes")
        }
    }

    private func loadSeasons() async {
        guard let client = session.client else { return }
        let key = showKey
        let failed = await CacheFirst.load({ try await client.children(key) }) { all in
            seasons = all.filter { $0.type == "season" }
            if season == nil {
                season = initialSeason
                    ?? initialSeasonIndex.flatMap { i in seasons.first { $0.index == i }?.ratingKey }
                    ?? seasons.first(where: { ($0.viewedLeafCount ?? 0) < ($0.leafCount ?? 0) })?.ratingKey ?? seasons.first?.ratingKey
            }
        }
        if let failed { self.error = "Couldn't load seasons: \(failed.localizedDescription)" }
        await CacheFirst.load({ try await client.allLeaves(key) }) { allEpisodes = $0 }
    }

    private func loadEpisodes() async {
        guard let client = session.client, let season else { return }
        if let failed = await CacheFirst.load({ try await client.children(season) }, apply: { episodes = $0 }) {
            self.error = "Couldn't load episodes: \(failed.localizedDescription)"
        }
    }
}

struct ItemBatch: Identifiable {
    var items: [PlexMetadata]
    var id: String { items.map(\.ratingKey).joined(separator: ",") }
}

struct EpisodeRow: View {
    var episode: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    var body: some View {
        let record = session.server.flatMap { downloads.record(serverId: $0.id, ratingKey: episode.ratingKey) }
        HStack(spacing: 14) {
            PosterView(request: session.imageRequest(episode.thumb, width: 320, height: 180), title: episode.title, ratio: 16 / 9, corner: 8)
                .frame(width: Device.isPhone ? 128 : 170)
                .overlay(alignment: .topTrailing) { DownloadBadge(record: record, fraction: record.map { downloads.fraction($0) } ?? 0).padding(5) }
                .overlay(alignment: .bottom) {
                    if let offset = episode.viewOffset, let d = episode.duration, d > 0, offset > 0, !episode.isWatched {
                        GeometryReader { g in Capsule().fill(theme.accent).frame(width: g.size.width * Double(offset) / Double(d), height: 3) }
                            .frame(height: 3).padding(.horizontal, 6).padding(.bottom, 5)
                    }
                }
            VStack(alignment: .leading, spacing: 4) {
                Text("\(episode.index.map { "\($0). " } ?? "")\(episode.title)").font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(2)
                Text([episode.duration.map { Format.duration(ms: $0) }, episode.isWatched ? "Watched" : nil].compactMap { $0 }.joined(separator: " · "))
                    .font(.ui(.caption)).foregroundStyle(theme.text3)
                if let summary = episode.summary, !Device.isPhone {
                    Text(summary).font(.ui(.caption)).foregroundStyle(theme.text2).lineLimit(2)
                }
            }
            Spacer(minLength: 0)
            // Play straight from the list: the download when it's ready, otherwise a stream.
            if record?.state == .ready || session.isOnline {
                Button {
                    if let record, record.state == .ready { app.playing = record }
                    else if let server = session.server { app.streaming = StreamRequest(serverId: server.id, ratingKey: episode.ratingKey, title: ItemMenu.title(episode)) }
                } label: {
                    Image(systemName: "play.fill").font(.ui(.subheadline)).foregroundStyle(theme.onAccent)
                        .frame(width: 36, height: 36).background(theme.brassGradient, in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel((episode.viewOffset ?? 0) > 20_000 ? "Resume \(episode.title)" : "Play \(episode.title)")
            }
        }
        .padding(10)
        .background(theme.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}

// MARK: - Movie and episode detail

struct Hero: View {
    var art: String?
    var poster: String?
    var title: String
    var meta: [String]
    var summary: String?
    var localBackdrop: URL? = nil
    var localPoster: URL? = nil
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            ZStack(alignment: .bottomLeading) {
                PosterView(request: session.imageRequest(art, width: 1280, height: 720), file: localBackdrop, title: "", ratio: 16 / 9, corner: 16)
                    .overlay(LinearGradient(colors: [.clear, theme.bg.opacity(0.85)], startPoint: .center, endPoint: .bottom)
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous)))
                HStack(alignment: .bottom, spacing: 14) {
                    PosterView(request: session.imageRequest(poster, width: 300, height: 450), file: localPoster, title: title)
                        .frame(width: Device.isPhone ? 84 : 120)
                        .shadow(color: .black.opacity(0.4), radius: 10, y: 4)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(title).font(.display(Device.isPhone ? 24 : 32)).foregroundStyle(theme.text).lineLimit(3)
                        Text(meta.joined(separator: " · ")).font(.ui(.caption)).foregroundStyle(theme.text2)
                    }
                }
                .padding(16)
            }
            if let summary, !summary.isEmpty {
                Text(summary).font(.ui(.subheadline)).foregroundStyle(theme.text2).lineSpacing(3)
            }
        }
    }
}

struct DetailView: View {
    var item: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var full: PlexMetadata?
    @State private var showSheet = false
    @State private var error: String?

    var body: some View {
        let m = full ?? item
        let record = session.server.flatMap { downloads.record(serverId: $0.id, ratingKey: item.ratingKey) }
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                if m.type == "episode" {
                    ShowBreadcrumb(showTitle: m.grandparentTitle, showKey: m.grandparentRatingKey,
                                   seasonTitle: m.parentTitle ?? m.parentIndex.map { "Season \($0)" }, seasonKey: m.parentRatingKey, seasonIndex: m.parentIndex)
                }
                Hero(art: m.type == "episode" ? (m.thumb ?? m.grandparentArt) : m.art,
                     poster: m.type == "episode" ? (m.grandparentThumb ?? m.parentThumb) : m.thumb,
                     title: m.type == "episode" ? m.title : m.title,
                     meta: meta(m), summary: m.summary)
                if full != nil { RatingRow(item: m) }
                if let record, record.state == .ready {
                    DownloadStatusCard(record: record)
                } else {
                    HStack(spacing: 10) {
                        if session.isOnline, let server = session.server, m.isPlayable {
                            Button {
                                app.streaming = StreamRequest(serverId: server.id, ratingKey: m.ratingKey, title: m.type == "episode" ? "\(m.grandparentTitle ?? "") · \(m.episodeLabel ?? m.title)" : m.title)
                            } label: {
                                Label((m.viewOffset ?? 0) > 20_000 ? "Resume" : "Play", systemImage: "play.fill")
                            }
                            .buttonStyle(PrimaryButtonStyle())
                        }
                        if record == nil {
                            Button { showSheet = true } label: { Label("Download", systemImage: "arrow.down.circle") }
                                .buttonStyle(SecondaryButtonStyle())
                                .disabled(full == nil || !session.downloadsAllowed)
                        }
                    }
                    if let record { DownloadStatusCard(record: record) }
                    if record == nil && !session.downloadsAllowed {
                        Banner(kind: .error, icon: "lock", text: "The owner of \(session.server?.name ?? "this server") hasn't allowed downloads for your account.")
                    }
                }
                if m.isPlayable && (session.isOnline || record?.state == .ready) {
                    Menu { QueueMenuItems(item: m) } label: { Label("Queue", systemImage: "list.bullet") }
                        .buttonStyle(SecondaryButtonStyle()).fixedSize()
                }
                if let full, full.media.count > 1 {
                    Text("\(full.media.count) versions on the server; pick one when downloading.").font(.ui(.caption)).foregroundStyle(theme.text3)
                }
                if let full, let source = full.sourceMedia(mediaIndex: full.bestMediaIndex) {
                    TechCard(source: source)
                }
                if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
            }
            .padding(20)
            .frame(maxWidth: 900, alignment: .leading)
        }
        .screenBackground(theme)
        .navigationTitle(m.type == "episode" ? (m.grandparentTitle ?? m.title) : m.title)
        .inlineTitle()
        .sheet(isPresented: $showSheet) { QualitySheet(items: [full ?? item]) }
        .task(id: app.libraryVersion) {
            guard let client = session.client else { return }
            let key = item.ratingKey
            if let failed = await CacheFirst.load({ try await client.metadata(key) }, apply: { full = $0 }) {
                self.error = "Couldn't load details: \(failed.localizedDescription)"
            }
        }
    }

    private func meta(_ m: PlexMetadata) -> [String] {
        var out: [String] = []
        if m.type == "episode", let label = m.episodeLabel { out.append(label) }
        if let y = m.year, m.type != "episode" { out.append(String(y)) }
        if let r = m.contentRating { out.append(r) }
        if let d = m.duration { out.append(Format.duration(ms: d)) }
        if m.isWatched { out.append("Watched") }
        return out
    }
}

struct TechCard: View {
    var source: SourceMedia
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("On the server").font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.text3)
            HStack(spacing: 6) {
                if let v = source.video {
                    Pill(text: v.resolutionLabel)
                    if let h = Format.hdr(v.hdr) { Pill(text: h, tint: theme.accent) }
                    Pill(text: Format.codec(v.codec))
                }
                if let a = source.defaultAudio { Pill(text: "\(Format.codec(a.codec)) \(Format.channels(a.channels ?? 2))") }
                Pill(text: source.container.uppercased())
                if let size = source.sizeBytes { Pill(text: Format.bytes(size)) }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .card(theme, padding: 14)
    }
}

/// Where a download stands, with the actions that fit: play, pause, retry, remove.
struct DownloadStatusCard: View {
    var record: DownloadRecord
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var confirmDelete = false

    var body: some View {
        let fraction = downloads.fraction(record)
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(record.state == .ready ? "Downloaded" : "Download").font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.text3)
                Spacer()
                Text(Spec.preset(record.presetId)?.name ?? record.presetId).font(.ui(.caption)).foregroundStyle(theme.text3)
            }
            progress(fraction)
            Text(downloads.status(record))
                .font(.ui(.footnote)).foregroundStyle(record.state == .failed ? theme.danger : theme.text2)
                .fixedSize(horizontal: false, vertical: true)
            if let hold = downloads.holds[record.id], hold != .offline {
                Button { downloads.downloadNow(record.id) } label: { Label("Download now", systemImage: "arrow.down.circle") }
                    .buttonStyle(SecondaryButtonStyle())
            }
            HStack(spacing: 10) {
                switch record.state {
                case .ready:
                    Button { app.playing = record } label: { Label(record.viewOffsetMs > 0 ? "Resume" : "Play", systemImage: "play.fill") }
                        .buttonStyle(PrimaryButtonStyle())
                case .failed:
                    Button { downloads.retry(record.id) } label: { Label("Retry", systemImage: "arrow.clockwise") }.buttonStyle(PrimaryButtonStyle())
                case .paused:
                    Button { downloads.resume(record.id) } label: { Label("Resume", systemImage: "play.fill") }.buttonStyle(PrimaryButtonStyle())
                default:
                    Button { downloads.pause(record.id) } label: { Label("Pause", systemImage: "pause.fill") }.buttonStyle(SecondaryButtonStyle())
                }
                if record.state == .ready {
                    Menu { OpenElsewhere(url: downloads.fileURL(record)) } label: { Image(systemName: "ellipsis") }
                        .menuStyle(.button)
                        .menuIndicator(.hidden)
                        .buttonStyle(SecondaryButtonStyle())
                        .accessibilityLabel("More")
                }
                Button(role: .destructive) { confirmDelete = true } label: { Image(systemName: "trash") }
                    .buttonStyle(SecondaryButtonStyle())
                    .accessibilityLabel("Remove download")
            }
        }
        .card(theme)
        .confirmationDialog("Remove this download?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Remove", role: .destructive) { Task { await downloads.remove(record.id) } }
        } message: {
            Text("\(Format.bytes(record.bytesDone)) will be freed. It stays on your Plex server.")
        }
    }

    @ViewBuilder private func progress(_ fraction: Double) -> some View {
        switch record.state {
        case .converting, .waitingForServer: StripeBar(fraction: record.serverProgress.map { $0 / 100 })
        case .verifying: SweepBar()
        case .ready: EmptyView()
        default: LiquidBar(fraction: fraction)
        }
    }
}
