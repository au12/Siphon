import SwiftUI
import SiphonCore

/// Search everything: titles saved on this device answer as you type, with or without a connection, and the server adds
/// episodes, collections and music.
struct SearchView: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(LibraryModel.self) private var library
    @Environment(\.theme) private var theme
    // End-to-end runs can start with a query (-demoSearch).
    @State private var query = Demo.server != nil ? (UserDefaults.standard.string(forKey: "demoSearch") ?? "") : ""
    @State private var hubs: [PlexHub] = []
    @State private var searching = false
    /// The query the shown results are for, so "No results" only shows after a search has answered.
    @State private var answered = ""
    @State private var error: String?
    @AppStorage("recentSearches") private var recentText = ""

    private var words: String { query.trimmingCharacters(in: .whitespaces) }
    private var recent: [String] { recentText.split(separator: "\n").map(String.init) }

    var body: some View {
        let local = words.isEmpty ? [] : library.search(words)
        let mine = Set(local.flatMap { $0.items.map(\.ratingKey) })
        // The server's rows, without the movies and shows already found here.
        let more = hubs.compactMap { h -> PlexHub? in
            var h = h
            h.metadata.removeAll { mine.contains($0.ratingKey) }
            return h.metadata.isEmpty ? nil : h
        }
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                StatusNotices().padding(.horizontal, Screen.margin)
                if words.isEmpty {
                    start
                } else {
                    ForEach(local, id: \.section.key) { found in
                        VStack(alignment: .leading, spacing: 12) {
                            SectionTitle(text: found.section.title, trailing: "\(found.items.count)").padding(.horizontal, Screen.margin)
                            PosterStrip(items: found.items)
                        }
                    }
                    ForEach(more, id: \.title) { serverRow($0) }
                    if searching || (session.isOnline && answered != words && error == nil) {
                        HStack(spacing: 10) { ProgressView().controlSize(.small); Text("Asking \(session.server?.name ?? "your server")…").font(.ui(.footnote)).foregroundStyle(theme.text3) }
                            .frame(maxWidth: .infinity)
                    } else if local.isEmpty && more.isEmpty && error == nil {
                        EmptyState(icon: "magnifyingglass", title: "Nothing called \u{201C}\(words)\u{201D}",
                                   message: session.isOnline ? "Check the spelling, or try part of the title." : "Offline, search covers the movies and shows saved on this \(Device.model).")
                    }
                    if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error).padding(.horizontal, Screen.margin) }
                }
            }
            .padding(.vertical, 16)
        }
        .scrollDismissesKeyboard(.immediately)
        .screenBackground(theme)
        .navigationTitle("Search")
        .searchable(text: $query, placement: Self.place, prompt: Features.music ? "Movies, shows, episodes, music" : "Movies, shows, episodes")
        .onSubmit(of: .search) { remember(words) }
        // Runs again once the server connects, so a search typed (or restored) before that still answers.
        .task(id: "\(query)|\(session.readKey)") { await search() }
        .task { await library.open(maxAge: 600) }
    }

    private static var place: SearchFieldPlacement {
        #if os(iOS)
        return Device.isPhone ? .navigationBarDrawer(displayMode: .always) : .automatic
        #else
        return .automatic
        #endif
    }

    @ViewBuilder private var start: some View {
        if !recent.isEmpty {
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    SectionTitle(text: "Recent")
                    Button("Clear") { recentText = "" }.font(.ui(.footnote).weight(.semibold)).foregroundStyle(theme.text2).buttonStyle(PressStyle())
                }
                ForEach(recent, id: \.self) { r in
                    Button { query = r } label: {
                        HStack(spacing: 12) {
                            Image(systemName: "clock.arrow.circlepath").foregroundStyle(theme.text3)
                            Text(r).foregroundStyle(theme.text)
                            Spacer()
                        }
                        .font(.ui(.body)).padding(.vertical, 11).contentShape(Rectangle())
                    }
                    .buttonStyle(PressStyle())
                }
            }
            .padding(.horizontal, Screen.margin)
        } else {
            EmptyState(icon: "magnifyingglass", title: "Find something to watch", message: "Search every library at once. Your saved movies and shows can be searched offline too.")
        }
    }

    @ViewBuilder private func serverRow(_ hub: PlexHub) -> some View {
        if hub.type == "track" {
            VStack(alignment: .leading, spacing: 8) {
                SectionTitle(text: hub.title)
                ForEach(Array(hub.metadata.enumerated()), id: \.element.id) { i, t in
                    TrackRow(track: t, number: i + 1, playing: MusicPlayer.shared.current?.ratingKey == t.ratingKey) { play(hub.metadata, from: i) }
                }
            }
            .padding(.horizontal, Screen.margin)
        } else if hub.type == "artist" || hub.type == "album" {
            VStack(alignment: .leading, spacing: 12) {
                SectionTitle(text: hub.title).padding(.horizontal, Screen.margin)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 14) {
                        ForEach(hub.metadata) { item in
                            NavigationLink(value: item) { SquareCell(item: item, round: item.type == "artist").frame(width: Device.isPhone ? 122 : 150) }.buttonStyle(PressStyle())
                        }
                    }
                    .padding(.horizontal, Screen.margin)
                }
            }
        } else if hub.type == "episode" {
            VStack(alignment: .leading, spacing: 6) {
                SectionTitle(text: hub.title)
                ForEach(hub.metadata.prefix(12)) { ep in
                    NavigationLink(value: ep) { PlaylistRow(item: ep) }.buttonStyle(PressStyle())
                }
            }
            .padding(.horizontal, Screen.margin)
        } else {
            HubRow(hub: hub)
        }
    }

    private func remember(_ q: String) {
        guard !q.isEmpty else { return }
        recentText = ([q] + recent.filter { $0.caseInsensitiveCompare(q) != .orderedSame }).prefix(8).joined(separator: "\n")
    }

    private func search() async {
        let q = words
        guard !q.isEmpty else { hubs = []; error = nil; answered = ""; return }
        guard let client = session.client else { hubs = []; searching = false; return }
        // Wait for a pause in typing.
        try? await Task.sleep(nanoseconds: 300_000_000)
        guard !Task.isCancelled else { return }
        searching = true
        do {
            let found = try await client.searchHubs(q)
            guard !Task.isCancelled else { return }
            // Only the kinds Siphon can open; people, genres and photos are left out.
            answered = q
            hubs = found.compactMap { hub in
                var h = hub
                h.metadata = hub.metadata.filter { SearchView.openable.contains($0.type) && (Features.music || $0.playlistType != "audio") }
                return h.metadata.isEmpty ? nil : h
            }
            error = nil
        } catch is CancellationError {
            return
        } catch {
            if Task.isCancelled { return }
            session.readFailed(error)
            self.error = "Couldn't search \(session.server?.name ?? "your server"): \(error.localizedDescription)"
        }
        searching = false
    }

    static var openable: Set<String> {
        Features.music ? ["movie", "show", "season", "episode", "collection", "playlist", "artist", "album", "track"]
            : ["movie", "show", "season", "episode", "collection", "playlist"]
    }

    private func play(_ tracks: [PlexMetadata], from i: Int) {
        guard let server = session.server else { return }
        MusicPlayer.shared.play(tracks.compactMap { MusicTrack.make($0, serverId: server.id, client: session.client) }, from: i)
    }
}
