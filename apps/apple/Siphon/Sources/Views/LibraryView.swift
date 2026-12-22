import SwiftUI
import SiphonCore

/// The Library tab on iPhone: every library, collections and playlists, switched along the top.
struct LibraryHome: View {
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @AppStorage("libraryTab") private var chosen = ""

    var body: some View {
        let section = session.sections.first { $0.key == chosen } ?? (chosen == "collections" || chosen == "playlists" ? nil : session.sections.first)
        Group {
            if let section {
                LibraryView(section: section).id(section.key)
            } else if chosen == "collections" {
                CollectionsView()
            } else if chosen == "playlists" {
                PlaylistsView()
            } else {
                ScrollView {
                    VStack(spacing: 20) {
                        StatusNotices()
                        if case .offline = session.link {
                            EmptyState(icon: "books.vertical", title: "No library saved yet",
                                       message: "Open Siphon once with a connection to your server and your whole library stays on this \(Device.model).")
                        } else {
                            ProgressView().padding(50)
                        }
                    }
                    .padding(Screen.margin)
                }
                .screenBackground(theme)
            }
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if !session.sections.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(session.sections) { s in chip(s.title, s.key, on: section?.key == s.key) }
                        chip("Collections", "collections", on: section == nil && chosen == "collections")
                        chip("Playlists", "playlists", on: section == nil && chosen == "playlists")
                    }
                    .padding(.horizontal, Screen.margin).padding(.vertical, 8)
                }
                .background(theme.bg)
            }
        }
        .navigationTitle("Library")
        .inlineTitle()
    }

    private func chip(_ title: String, _ key: String, on: Bool) -> some View {
        Button(title) { chosen = key }.buttonStyle(ChipStyle(on: on)).accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// A library: everything in it, its own rows (Recommended), or its collections. Music libraries have their own view.
struct LibraryView: View {
    var section: PlexDirectory
    var body: some View {
        if section.type == "artist" { MusicLibraryView(section: section) } else { VideoLibraryView(section: section) }
    }
}

/// A movie or TV library, from the copy on this device: sorting, filtering and searching are instant and work offline.
struct VideoLibraryView: View {
    var section: PlexDirectory
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(Preferences.self) private var prefs
    @Environment(DownloadManager.self) private var downloads
    @Environment(LibraryModel.self) private var library
    @Environment(\.theme) private var theme
    // Remembered per library across launches: the tab, the sort and the filters.
    @State private var mode: String
    @State private var query: LibraryQuery
    @State private var text = ""
    /// The titles on screen, worked out off the main thread; nil until the first time.
    @State private var shown: [PlexMetadata]?
    @State private var letters: [(letter: String, id: String)] = []
    @State private var genres: [String] = []
    @State private var hubs: [PlexHub] = []
    @State private var collections: [PlexMetadata]?

    private static let sorts = [("titleSort", "Title"), ("addedAt:desc", "Recently added"), ("originallyAvailableAt:desc", "Release date"),
                                ("rating:desc", "Rating"), ("lastViewedAt:desc", "Recently watched")]

    init(section: PlexDirectory) {
        self.section = section
        _mode = State(initialValue: LibraryMemory.string(section, "mode", default: "library"))
        let sort = LibraryMemory.string(section, "sort", default: "titleSort"), genre = LibraryMemory.string(section, "genre", default: "")
        _query = State(initialValue: LibraryQuery(sort: LibraryQuery.sorts.contains(sort) ? sort : "titleSort",
                                                  unwatched: LibraryMemory.string(section, "unwatched", default: "0") == "1",
                                                  downloaded: LibraryMemory.string(section, "downloaded", default: "0") == "1",
                                                  genre: genre.isEmpty ? nil : genre))
    }

    private struct Work: Equatable {
        var version: Int, query: LibraryQuery, marks: DeviceMarks, server: String?
    }

    private var searching: Bool { !text.trimmingCharacters(in: .whitespaces).isEmpty }
    private var filtered: Bool { query.unwatched || query.downloaded || query.genre != nil }
    private var work: Work {
        var q = query
        q.text = text
        // A search looks through the whole library, whatever the filters say.
        if searching { q.unwatched = false; q.downloaded = false; q.genre = nil }
        return Work(version: library.version, query: q, marks: downloads.marks, server: session.server?.id)
    }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if case .offline = session.link { StatusNotices() }
                    if !searching {
                        Picker("Show", selection: $mode) {
                            Text("All").tag("library")
                            Text("Recommended").tag("recommended")
                            Text("Collections").tag("collections")
                        }
                        .pickerStyle(.segmented).labelsHidden()
                    }
                }
                .padding(.horizontal, Screen.margin).padding(.top, 10)
                if searching || mode == "library" { everything } else if mode == "recommended" { recommended } else { CollectionGrid(items: collections, library: section.title) }
            }
            .overlay(alignment: .trailing) {
                if !searching && mode == "library" && query.sort == "titleSort" && (shown?.count ?? 0) > 30 && letters.count > 4 {
                    LetterStrip(letters: letters.map(\.letter)) { i in proxy.scrollTo(letters[i].id, anchor: .top) }
                }
            }
        }
        .screenBackground(theme)
        .navigationTitle(section.title)
        .searchable(text: $text, prompt: "Search \(section.title)")
        .refreshable { await session.refresh(force: true); await library.sync(section, maxAge: 0) }
        .onChange(of: mode) { _, v in LibraryMemory.set(section, "mode", v) }
        .onChange(of: query) { _, q in
            LibraryMemory.set(section, "sort", q.sort)
            LibraryMemory.set(section, "unwatched", q.unwatched ? "1" : "0")
            LibraryMemory.set(section, "downloaded", q.downloaded ? "1" : "0")
            LibraryMemory.set(section, "genre", q.genre ?? "")
        }
        .task(id: "\(session.readKey)|\(app.libraryVersion)") { await library.open(section, maxAge: app.libraryVersion > 0 ? 20 : 60) }
        .task(id: "\(session.readKey)|\(mode)|\(app.libraryVersion)") { await loadMode() }
        .task(id: work) { await arrange() }
    }

    /// Sorts and filters off the main thread. A big library takes a few milliseconds.
    private func arrange() async {
        guard let base = library.lists[section.key] ?? (session.isOnline ? nil : []) else { shown = nil; return }
        let w = work, records = library.records(for: section), type = section.type ?? "movie"
        let available = w.server.map { w.marks.available(server: $0) } ?? []
        let result = await Task.detached(priority: .userInitiated) {
            let all = DeviceLibrary.merge(base, type: type, records: records)
            let items = w.query.apply(all, available: available)
            let letters = w.query.sort == "titleSort" ? LibraryQuery.letters(items).map { (letter: $0.letter, id: items[$0.index].id) } : []
            return (items, letters, Array(Set(all.flatMap(\.genres))).sorted())
        }.value
        guard !Task.isCancelled else { return }
        shown = result.0
        letters = result.1
        genres = result.2
    }

    private func loadMode() async {
        guard let client = session.library else { return }
        let key = section.key
        switch mode {
        case "recommended": await CacheFirst.load({ try await client.sectionHubs(key) }) { hubs = $0 }
        case "collections":
            let failed = await CacheFirst.load({ try await client.collections(section: key) }) { collections = $0 }
            if failed != nil, collections == nil { collections = [] }
        default: break
        }
    }

    // MARK: All

    @ViewBuilder private var everything: some View {
        if !searching { filters }
        if let shown {
            if shown.isEmpty {
                empty
            } else {
                Text(count(shown.count)).font(.ui(.footnote)).foregroundStyle(theme.text3)
                    .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, Screen.margin)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: prefs.posterWidth), spacing: 14, alignment: .top)], alignment: .leading, spacing: 20) {
                    ForEach(shown) { item in
                        NavigationLink(value: item) { PosterCell(item: item) }.buttonStyle(PressStyle()).id(item.id)
                    }
                }
                .padding(.leading, Screen.margin).padding(.trailing, letters.count > 4 && shown.count > 30 && !searching ? Screen.margin + 14 : Screen.margin)
                .padding(.bottom, 24)
            }
        } else if let problem = library.problems[section.key] {
            EmptyState(icon: "exclamationmark.triangle", title: "Couldn't load \(section.title)", message: problem, button: "Try again") {
                Task { await library.sync(section, maxAge: 0) }
            }
        } else {
            VStack(spacing: 14) {
                ProgressView()
                Text("Reading \(section.title) for the first time. After this it opens at once.").font(.ui(.subheadline)).foregroundStyle(theme.text2).multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity).padding(50)
        }
    }

    private var filters: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Menu {
                    Picker("Sort by", selection: $query.sort) { ForEach(Self.sorts, id: \.0) { Text($0.1).tag($0.0) } }
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "arrow.up.arrow.down").font(.system(size: 12, weight: .semibold))
                        Text(Self.sorts.first { $0.0 == query.sort }?.1 ?? "Title")
                    }
                }
                .menuStyle(.button).menuIndicator(.hidden).buttonStyle(ChipStyle())
                .accessibilityLabel("Sort")
                Button { query.unwatched.toggle() } label: { Text("Unwatched") }.buttonStyle(ChipStyle(on: query.unwatched)).accessibilityAddTraits(query.unwatched ? .isSelected : [])
                Button { query.downloaded.toggle() } label: { Text("Downloaded") }.buttonStyle(ChipStyle(on: query.downloaded)).accessibilityAddTraits(query.downloaded ? .isSelected : [])
                if !genres.isEmpty {
                    Menu {
                        Picker("Genre", selection: $query.genre) {
                            Text("All genres").tag(String?.none)
                            ForEach(genres, id: \.self) { Text($0).tag(String?.some($0)) }
                        }
                    } label: { Text(query.genre ?? "Genre") }
                    .menuStyle(.button).menuIndicator(.hidden).buttonStyle(ChipStyle(on: query.genre != nil))
                }
                if filtered { Button { query.unwatched = false; query.downloaded = false; query.genre = nil } label: { Image(systemName: "xmark") }.buttonStyle(ChipStyle()).accessibilityLabel("Clear filters") }
            }
            .padding(.horizontal, Screen.margin).padding(.vertical, 4)
        }
    }

    private func count(_ n: Int) -> String {
        let kind = section.type == "show" ? (n == 1 ? "show" : "shows") : (n == 1 ? "movie" : "movies")
        return "\(n.formatted()) \(kind)"
    }

    @ViewBuilder private var empty: some View {
        if searching {
            EmptyState(icon: "magnifyingglass", title: "Nothing called \u{201C}\(text)\u{201D}", message: "Nothing in \(section.title) matches. Search looks across every library.")
        } else if filtered {
            EmptyState(icon: "line.3.horizontal.decrease", title: "Nothing matches", message: "No title in \(section.title) fits these filters.", button: "Clear filters") {
                query.unwatched = false; query.downloaded = false; query.genre = nil
            }
        } else {
            EmptyState(icon: "film.stack", title: "Nothing here yet", message: session.isOnline ? "Titles added to \(section.title) show up here." : "\(section.title) hasn't been saved on this \(Device.model) yet. Open it once with a connection.")
        }
    }

    // MARK: Recommended

    @ViewBuilder private var recommended: some View {
        let rows = hubs.filter { !$0.metadata.isEmpty }
        if rows.isEmpty {
            if session.link == .connecting || session.isOnline { ProgressView().frame(maxWidth: .infinity).padding(50) } else {
                EmptyState(icon: "sparkles", title: "Not saved yet", message: "Your server makes these rows. They'll be here offline after you open them once.")
            }
        } else {
            VStack(alignment: .leading, spacing: 28) { ForEach(rows, id: \.self) { HubRow(hub: $0) } }.padding(.vertical, 16)
        }
    }
}

/// A to Z down the side: tap or slide to jump.
struct LetterStrip: View {
    var letters: [String]
    var jump: (Int) -> Void
    @Environment(\.theme) private var theme
    @State private var at: Int?

    var body: some View {
        GeometryReader { g in
            let height = min(g.size.height - 40, CGFloat(letters.count) * 19)
            VStack(spacing: 0) {
                ForEach(Array(letters.enumerated()), id: \.offset) { i, l in
                    Text(l).font(.ui(size: 11, weight: at == i ? .bold : .semibold)).foregroundStyle(at == i ? theme.accent : theme.text2)
                        .frame(width: 24, height: height / CGFloat(max(1, letters.count)))
                }
            }
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0).onChanged { v in
                let i = max(0, min(letters.count - 1, Int(v.location.y / max(1, height) * CGFloat(letters.count))))
                if i != at { at = i; jump(i) }
            }.onEnded { _ in at = nil })
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .center)
        }
        .frame(width: 24)
        .sensoryFeedback(.selection, trigger: at)
        .accessibilityElement()
        .accessibilityLabel("Jump to a letter")
    }
}

// MARK: - Collections and playlists

struct CollectionGrid: View {
    var items: [PlexMetadata]?
    var library: String
    @Environment(Session.self) private var session
    @Environment(Preferences.self) private var prefs
    var body: some View {
        if let items {
            if items.isEmpty {
                EmptyState(icon: "square.stack", title: "No collections", message: session.isOnline ? "Collections you make in Plex for \(library) show up here." : "Collections show here offline once you've opened them with a connection.")
            } else {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: prefs.posterWidth), spacing: 14, alignment: .top)], alignment: .leading, spacing: 20) {
                    ForEach(items) { item in NavigationLink(value: item) { PosterCell(item: item) }.buttonStyle(PressStyle()) }
                }
                .padding(Screen.margin)
            }
        } else {
            ProgressView().frame(maxWidth: .infinity).padding(50)
        }
    }
}

/// Collections from every movie and TV library.
struct CollectionsView: View {
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @State private var found: [String: [PlexMetadata]] = [:]
    @State private var done = false

    var body: some View {
        let sections = session.sections.filter { !(found[$0.key] ?? []).isEmpty }
        ScrollView {
            if sections.isEmpty {
                CollectionGrid(items: done ? [] : nil, library: "your libraries")
            }
            ForEach(sections) { s in
                VStack(alignment: .leading, spacing: 0) {
                    if sections.count > 1 { SectionTitle(text: s.title).padding(.horizontal, Screen.margin).padding(.top, 14) }
                    CollectionGrid(items: found[s.key], library: s.title)
                }
            }
        }
        .screenBackground(theme)
        .navigationTitle("Collections")
        .task(id: session.readKey) {
            guard let library = session.library else { return }
            for s in session.sections where s.type != "artist" {
                await CacheFirst.load({ try await library.collections(section: s.key) }) { found[s.key] = $0 }
            }
            done = true
        }
    }
}

struct PlaylistsView: View {
    @Environment(Session.self) private var session
    @Environment(LibraryModel.self) private var library
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    var body: some View {
        ScrollView {
            if library.playlists.isEmpty {
                EmptyState(icon: "music.note.list", title: "No playlists", message: session.isOnline ? "Playlists you make in Plex show up here." : "Playlists show here offline once they've been loaded with a connection.")
            } else {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: prefs.posterWidth + 16), spacing: 14, alignment: .top)], alignment: .leading, spacing: 20) {
                    ForEach(library.playlists) { p in NavigationLink(value: p) { SquareCell(item: p) }.buttonStyle(PressStyle()) }
                }
                .padding(Screen.margin)
            }
        }
        .screenBackground(theme)
        .navigationTitle("Playlists")
        .task(id: session.readKey) { await library.loadHome() }
    }
}
