import SwiftUI
import SiphonCore

/// Search the server: movies, shows, episodes, collections, artists, albums and tracks, one row per kind.
struct SearchView: View {
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    // End-to-end runs can start with a query (-demoSearch).
    @State private var query = Demo.server != nil ? (UserDefaults.standard.string(forKey: "demoSearch") ?? "") : ""
    @State private var hubs: [PlexHub] = []
    @State private var searching = false
    /// The query the shown results are for, so "No results" only shows after a search has answered.
    @State private var answered = ""
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                if !session.isOnline {
                    Banner(kind: .warning, icon: "wifi.slash", text: "Search needs a connection to your server.")
                } else if query.trimmingCharacters(in: .whitespaces).isEmpty {
                    EmptyState(icon: "magnifyingglass", title: "Search \(session.server?.name ?? "Plex")",
                               message: Features.music ? "Movies, shows, episodes, collections, artists, albums and tracks." : "Movies, shows, episodes, collections and playlists.")
                } else if hubs.isEmpty && error == nil && (searching || answered != query.trimmingCharacters(in: .whitespaces)) {
                    ProgressView().frame(maxWidth: .infinity).padding(40)
                } else if hubs.isEmpty && error == nil && answered == query.trimmingCharacters(in: .whitespaces) {
                    EmptyState(icon: "magnifyingglass", title: "No results", message: "Nothing on \(session.server?.name ?? "the server") matches \u{201C}\(query)\u{201D}.")
                }
                ForEach(hubs, id: \.title) { hub in
                    if hub.type == "track" {
                        VStack(alignment: .leading, spacing: 8) {
                            SectionTitle(text: hub.title)
                            ForEach(Array(hub.metadata.enumerated()), id: \.element.id) { i, t in
                                TrackRow(track: t, number: i + 1, playing: MusicPlayer.shared.current?.ratingKey == t.ratingKey) { play(hub.metadata, from: i) }
                            }
                        }
                    } else if hub.type == "artist" || hub.type == "album" {
                        VStack(alignment: .leading, spacing: 12) {
                            SectionTitle(text: hub.title)
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(alignment: .top, spacing: 14) {
                                    ForEach(hub.metadata) { item in
                                        NavigationLink(value: item) { SquareCell(item: item, round: item.type == "artist").frame(width: Device.isPhone ? 118 : 150) }
                                            .buttonStyle(.plain)
                                    }
                                }
                            }
                        }
                    } else {
                        HubRow(hub: hub)
                    }
                }
                if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
            }
            .padding(20)
        }
        .screenBackground(theme)
        .navigationTitle("Search")
        .searchable(text: $query, prompt: Features.music ? "Movies, shows, music" : "Movies and shows")
        // Runs again once the server connects, so a search typed (or restored) before that still answers.
        .task(id: "\(query)|\(session.client?.base.absoluteString ?? "")") { await search() }
    }

    private func search() async {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { hubs = []; error = nil; return }
        // Wait for a pause in typing.
        try? await Task.sleep(nanoseconds: 300_000_000)
        guard !Task.isCancelled, let client = session.client else { return }
        searching = true
        defer { searching = false }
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
        } catch {
            if !Task.isCancelled { self.error = "Search failed: \(error.localizedDescription)" }
        }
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
