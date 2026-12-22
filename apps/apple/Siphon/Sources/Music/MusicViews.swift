import SwiftUI
import SiphonCore

// MARK: - Music library

/// A music library: artists, albums and playlists.
struct MusicLibraryView: View {
    var section: PlexDirectory
    @Environment(Session.self) private var session
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @State private var mode = "artists"
    @State private var items: [PlexMetadata] = []
    @State private var shownKey = ""
    @State private var loading = false
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Picker("Show", selection: $mode) {
                    Text("Artists").tag("artists")
                    Text("Albums").tag("albums")
                    Text("Playlists").tag("playlists")
                }
                .pickerStyle(.segmented)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: prefs.posterWidth + 16), spacing: 16)], alignment: .leading, spacing: 20) {
                    ForEach(items) { item in
                        NavigationLink(value: item) { SquareCell(item: item, round: item.type == "artist") }
                            .buttonStyle(.plain)
                    }
                }
                if loading && items.isEmpty { ProgressView().frame(maxWidth: .infinity).padding(30) }
                if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
                if !loading && items.isEmpty && error == nil {
                    EmptyState(icon: "music.note", title: "Nothing here", message: mode == "playlists" ? "No music playlists on this server." : "This library is empty.")
                }
            }
            .padding(Screen.margin)
        }
        .screenBackground(theme)
        .navigationTitle(section.title)
        .task(id: "\(section.key)|\(mode)|\(session.readKey)") { await reload() }
    }

    /// The whole list, saved copy first. Artists and albums come a few hundred at a time.
    private func reload() async {
        guard let library = session.library else { return }
        if shownKey != "\(section.key)|\(mode)" { items = []; shownKey = "\(section.key)|\(mode)" }
        error = nil
        loading = true
        defer { loading = false }
        let key = section.key, mode = mode
        let failed = await CacheFirst.load({ () async throws -> [PlexMetadata] in
            if mode == "playlists" { return try await library.playlists(type: "audio") }
            var all: [PlexMetadata] = [], seen = Set<String>()
            while true {
                let page = mode == "albums" ? try await library.music(section: key, type: 9, start: all.count, size: 300)
                    : try await library.items(section: key, start: all.count, size: 300)
                let fresh = page.items.filter { seen.insert($0.ratingKey).inserted }
                all += fresh
                if fresh.isEmpty || all.count >= page.total { return all }
            }
        }, apply: { items = $0 })
        if let failed { session.readFailed(failed); error = session.isOnline ? "Couldn't load \(section.title): \(failed.localizedDescription)" : "\(section.title) hasn't been saved on this \(Device.model) yet. Downloaded albums are in Downloads." }
    }
}

/// A square cover (albums, playlists) or a round one (artists), with a title under it.
struct SquareCell: View {
    var item: PlexMetadata
    var round = false
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(alignment: round ? .center : .leading, spacing: 6) {
            PosterView(request: session.cover(item.composite ?? item.thumb), title: item.title, ratio: 1,
                       corner: round ? 200 : 10)
            Text(item.title).font(.ui(.footnote).weight(.medium)).foregroundStyle(theme.text).lineLimit(1)
            Text(subtitle).font(.ui(.caption2)).foregroundStyle(theme.text3).lineLimit(1)
        }
        .contentShape(Rectangle())
    }
    private var subtitle: String {
        switch item.type {
        case "album": return [item.parentTitle, item.year.map(String.init)].compactMap { $0 }.joined(separator: " · ")
        case "playlist": return item.leafCount.map { "\($0) items" } ?? "Playlist"
        case "artist": return item.childCount.map { "\($0) albums" } ?? ""
        default: return item.year.map(String.init) ?? ""
        }
    }
}

// MARK: - Artist and album

struct ArtistView: View {
    var artist: PlexMetadata
    @Environment(Session.self) private var session
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @State private var albums: [PlexMetadata] = []
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 16) {
                    PosterView(request: session.cover(artist.thumb), title: artist.title, ratio: 1, corner: 200)
                        .frame(width: Device.isPhone ? 110 : 150)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(artist.title).font(.display(Device.isPhone ? 26 : 34)).foregroundStyle(theme.text)
                        if !albums.isEmpty { Text("\(albums.count) albums").font(.ui(.caption)).foregroundStyle(theme.text2) }
                    }
                }
                if let summary = artist.summary, !summary.isEmpty { Text(summary).font(.ui(.subheadline)).foregroundStyle(theme.text2).lineLimit(5) }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: prefs.posterWidth + 16), spacing: 16)], alignment: .leading, spacing: 20) {
                    ForEach(albums) { album in
                        NavigationLink(value: album) { SquareCell(item: album) }.buttonStyle(.plain)
                    }
                }
                if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
            }
            .padding(20)
        }
        .screenBackground(theme)
        .navigationTitle(artist.title)
        .inlineTitle()
        .task(id: session.readKey) {
            guard let client = session.library else { return }
            let key = artist.ratingKey
            if let failed = await CacheFirst.load({ try await client.children(key) }, apply: { albums = $0 }) { self.error = "Couldn't load albums: \(failed.localizedDescription)" }
        }
    }
}

struct AlbumView: View {
    var album: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var tracks: [PlexMetadata] = []
    @State private var error: String?
    @State private var downloading = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                HStack(alignment: .bottom, spacing: 16) {
                    PosterView(request: session.cover(album.thumb), title: album.title, ratio: 1)
                        .frame(width: Device.isPhone ? 140 : 200)
                        .shadow(color: .black.opacity(0.35), radius: 10, y: 4)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(album.title).font(.display(Device.isPhone ? 24 : 32)).foregroundStyle(theme.text).lineLimit(3)
                        Text([album.parentTitle, album.year.map(String.init), tracks.isEmpty ? nil : "\(tracks.count) tracks"].compactMap { $0 }.joined(separator: " · "))
                            .font(.ui(.caption)).foregroundStyle(theme.text2)
                    }
                }
                HStack(spacing: 10) {
                    Button { play(from: 0) } label: { Label("Play", systemImage: "play.fill") }.buttonStyle(PrimaryButtonStyle(wide: false))
                    Button { play(from: 0, shuffle: true) } label: { Label("Shuffle", systemImage: "shuffle") }.buttonStyle(SecondaryButtonStyle())
                    Button { Task { await downloadAll() } } label: {
                        Label(allDownloaded ? "Downloaded" : "Download", systemImage: allDownloaded ? "checkmark.circle" : "arrow.down.circle")
                    }
                    .buttonStyle(SecondaryButtonStyle())
                    .disabled(tracks.isEmpty || allDownloaded || downloading || !session.downloadsAllowed)
                }
                .disabled(tracks.isEmpty)
                LazyVStack(spacing: 0) {
                    ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in
                        TrackRow(track: t, number: t.index ?? (i + 1), playing: MusicPlayer.shared.current?.ratingKey == t.ratingKey) { play(from: i) }
                        Divider().overlay(theme.line)
                    }
                }
                if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
            }
            .padding(20)
            .frame(maxWidth: 900, alignment: .leading)
        }
        .screenBackground(theme)
        .navigationTitle(album.title)
        .inlineTitle()
        .task(id: session.readKey) {
            guard let client = session.library else { return }
            let key = album.ratingKey
            if let failed = await CacheFirst.load({ try await client.children(key) }, apply: { tracks = $0 }) { self.error = "Couldn't load tracks: \(failed.localizedDescription)" }
        }
    }

    private var allDownloaded: Bool {
        guard let server = session.server, !tracks.isEmpty else { return false }
        return tracks.allSatisfy { downloads.record(serverId: server.id, ratingKey: $0.ratingKey) != nil }
    }

    private func play(from i: Int, shuffle: Bool = false) {
        guard let server = session.server else { return }
        let list = tracks.compactMap { MusicTrack.make($0, serverId: server.id, client: session.client) }
        MusicPlayer.shared.play(list, from: i, shuffle: shuffle)
    }

    /// Downloads every track as it is on the server, and keeps the lyrics so they show offline.
    private func downloadAll() async {
        downloading = true
        defer { downloading = false }
        let added = await MusicDownloads.add(tracks)
        app.show(added == 1 ? "1 track added to Downloads" : "\(added) tracks added to Downloads")
    }
}

struct TrackRow: View {
    var track: PlexMetadata
    var number: Int
    var playing: Bool
    var action: () -> Void
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Group {
                    if playing { Image(systemName: "speaker.wave.2.fill").foregroundStyle(theme.accent) }
                    else { Text("\(number)").foregroundStyle(theme.text3) }
                }
                .font(.ui(.subheadline).monospacedDigit()).frame(width: 28)
                VStack(alignment: .leading, spacing: 2) {
                    Text(track.title).font(.ui(.subheadline).weight(.medium)).foregroundStyle(playing ? theme.accent : theme.text).lineLimit(1)
                    if let artist = track.grandparentTitle, artist != track.parentTitle {
                        Text(artist).font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
                    }
                }
                Spacer()
                if track.lyricsKey != nil { Image(systemName: "quote.bubble").font(.ui(.caption)).foregroundStyle(theme.text3) }
                DeviceBadge(serverId: session.server?.id, ratingKey: track.ratingKey, size: 20)
                Text(Format.clock(seconds: Double(track.duration ?? 0) / 1000)).font(.ui(.caption).monospacedDigit()).foregroundStyle(theme.text3)
            }
            .padding(.vertical, 10)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Collections and playlists

struct CollectionView: View {
    var collection: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @State private var items: [PlexMetadata] = []
    @State private var error: String?
    @State private var sheetItems: [PlexMetadata]?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                HStack(alignment: .bottom, spacing: 16) {
                    PosterView(request: session.poster(collection.thumb), title: collection.title).frame(width: Device.isPhone ? 110 : 150)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(collection.title).font(.display(Device.isPhone ? 26 : 34)).foregroundStyle(theme.text)
                        if !items.isEmpty { Text("\(items.count) titles").font(.ui(.subheadline)).foregroundStyle(theme.text2) }
                    }
                }
                if let summary = collection.summary, !summary.isEmpty { Text(summary).font(.ui(.subheadline)).foregroundStyle(theme.text2) }
                let playable = items.filter(\.isPlayable)
                if !playable.isEmpty {
                    HStack(spacing: 10) {
                        Button { app.playAll(playable) } label: { Label("Play all", systemImage: "play.fill") }.buttonStyle(PrimaryButtonStyle(wide: false))
                        Button { sheetItems = playable } label: { Label("Download all", systemImage: "arrow.down.circle") }
                            .buttonStyle(SecondaryButtonStyle())
                            .disabled(!session.downloadsAllowed)
                    }
                }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: prefs.posterWidth), spacing: 16)], alignment: .leading, spacing: 20) {
                    ForEach(items) { item in NavigationLink(value: item) { PosterCell(item: item) }.buttonStyle(.plain) }
                }
                if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
            }
            .padding(20)
        }
        .screenBackground(theme)
        .navigationTitle(collection.title)
        .inlineTitle()
        .sheet(item: Binding(get: { sheetItems.map(ItemBatch.init) }, set: { sheetItems = $0?.items })) { QualitySheet(items: $0.items) }
        .task(id: session.readKey) {
            guard let client = session.library else { return }
            let key = collection.ratingKey
            if let failed = await CacheFirst.load({ try await client.collectionItems(key) }, apply: { items = $0 }) { self.error = "Couldn't load the collection: \(failed.localizedDescription)" }
        }
    }
}

struct PlaylistView: View {
    var playlist: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var items: [PlexMetadata] = []
    @State private var error: String?
    @State private var sheetItems: [PlexMetadata]?

    private var isAudio: Bool { playlist.playlistType == "audio" }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                HStack(alignment: .bottom, spacing: 16) {
                    PosterView(request: session.cover(playlist.composite ?? playlist.thumb), title: playlist.title, ratio: 1)
                        .frame(width: Device.isPhone ? 130 : 180)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(playlist.title).font(.display(Device.isPhone ? 24 : 32)).foregroundStyle(theme.text)
                        Text("\(items.count) \(isAudio ? "tracks" : "videos")").font(.ui(.caption)).foregroundStyle(theme.text2)
                    }
                }
                if !items.isEmpty {
                    HStack(spacing: 10) {
                        Button { playAll(shuffle: false) } label: { Label("Play", systemImage: "play.fill") }.buttonStyle(PrimaryButtonStyle(wide: false))
                        if isAudio { Button { playAll(shuffle: true) } label: { Label("Shuffle", systemImage: "shuffle") }.buttonStyle(SecondaryButtonStyle()) }
                        Button {
                            if isAudio {
                                Task {
                                    let added = await MusicDownloads.add(items)
                                    app.show(added == 1 ? "1 track added to Downloads" : "\(added) tracks added to Downloads")
                                }
                            } else {
                                sheetItems = items.filter(\.isPlayable)
                            }
                        } label: { Label("Download all", systemImage: "arrow.down.circle") }
                        .buttonStyle(SecondaryButtonStyle()).disabled(!session.downloadsAllowed)
                    }
                }
                LazyVStack(spacing: 8) {
                    ForEach(Array(items.enumerated()), id: \.element.id) { i, item in
                        if isAudio {
                            TrackRow(track: item, number: i + 1, playing: MusicPlayer.shared.current?.ratingKey == item.ratingKey) { play(from: i) }
                        } else {
                            NavigationLink(value: item) { PlaylistRow(item: item) }.buttonStyle(.plain)
                        }
                    }
                }
                if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
            }
            .padding(20)
            .frame(maxWidth: 900, alignment: .leading)
        }
        .screenBackground(theme)
        .navigationTitle(playlist.title)
        .inlineTitle()
        .sheet(item: Binding(get: { sheetItems.map(ItemBatch.init) }, set: { sheetItems = $0?.items })) { QualitySheet(items: $0.items) }
        .task(id: session.readKey) {
            guard let client = session.library else { return }
            let key = playlist.ratingKey
            if let failed = await CacheFirst.load({ try await client.playlistItems(key) }, apply: { items = $0 }) { self.error = "Couldn't load the playlist: \(failed.localizedDescription)" }
        }
    }

    private func playAll(shuffle: Bool) {
        if isAudio { play(from: 0, shuffle: shuffle); return }
        app.playAll(items)
    }

    private func play(from i: Int, shuffle: Bool = false) {
        guard let server = session.server else { return }
        MusicPlayer.shared.play(items.compactMap { MusicTrack.make($0, serverId: server.id, client: session.client) }, from: i, shuffle: shuffle)
    }
}

struct PlaylistRow: View {
    var item: PlexMetadata
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    var body: some View {
        HStack(spacing: 12) {
            PosterView(request: session.still(item.type == "episode" ? (item.thumb ?? item.grandparentThumb) : item.art ?? item.thumb),
                       title: item.title, ratio: 16 / 9, corner: 8)
                .frame(width: Device.isPhone ? 112 : 150)
            VStack(alignment: .leading, spacing: 3) {
                Text(item.type == "episode" ? (item.grandparentTitle ?? item.title) : item.title).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(1)
                Text([item.episodeLabel, item.type == "episode" ? item.title : item.year.map(String.init), item.duration.map { Format.duration(ms: $0) }]
                    .compactMap { $0 }.joined(separator: " · ")).font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(8)
        .background(theme.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

// MARK: - Now playing

/// The bar above the tabs while music plays.
struct NowPlayingBar: View {
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @State private var expanded = false
    var body: some View {
        let player = MusicPlayer.shared
        if let track = player.current {
            HStack(spacing: 12) {
                PosterView(request: session.cover(track.thumb), file: track.artworkFile, title: track.album ?? track.title,
                           ratio: 1, corner: 6)
                    .frame(width: 42)
                VStack(alignment: .leading, spacing: 2) {
                    Text(track.title).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(1)
                    Text(track.artist ?? "").font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
                }
                Spacer()
                Button { player.togglePause() } label: { Image(systemName: player.paused ? "play.fill" : "pause.fill").font(.ui(.title3)) }
                    .buttonStyle(.plain).foregroundStyle(theme.text).accessibilityLabel(player.paused ? "Play" : "Pause")
                Button { player.next() } label: { Image(systemName: "forward.fill").font(.ui(.title3)) }
                    .buttonStyle(.plain).foregroundStyle(theme.text2).disabled(player.index + 1 >= player.queue.count).accessibilityLabel("Next track")
            }
            .padding(.horizontal, 14).padding(.vertical, 8)
            .background(theme.surface2, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(alignment: .bottom) {
                GeometryReader { g in
                    Capsule().fill(theme.accent).frame(width: g.size.width * (player.duration > 0 ? min(1, player.position / player.duration) : 0), height: 2)
                }
                .frame(height: 2).padding(.horizontal, 14)
            }
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(theme.line))
            .contentShape(Rectangle())
            .onTapGesture { expanded = true }
            .padding(.horizontal, 10).padding(.bottom, 6)
            .sheet(isPresented: $expanded) { NowPlayingView() }
        }
    }
}

/// The full player: artwork, controls, synced lyrics (tap a line to go there), and the queue.
struct NowPlayingView: View {
    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @Environment(\.theme) private var theme
    @State private var tab = "lyrics"
    @State private var scrubbing: Double?

    var body: some View {
        let player = MusicPlayer.shared
        NavigationStack {
            VStack(spacing: 18) {
                if let track = player.current {
                    HStack(spacing: 14) {
                        PosterView(request: session.cover(track.thumb), file: track.artworkFile,
                                   title: track.album ?? track.title, ratio: 1, corner: 12)
                            .frame(width: Device.isPhone ? 96 : 140)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(track.title).font(.display(22)).foregroundStyle(theme.text).lineLimit(2)
                            Text([track.artist, track.album].compactMap { $0 }.joined(separator: " · ")).font(.ui(.subheadline)).foregroundStyle(theme.text2).lineLimit(2)
                            if track.offline { Label("Downloaded", systemImage: "checkmark.circle").font(.ui(.caption)).foregroundStyle(theme.accent) }
                        }
                        Spacer(minLength: 0)
                    }
                    VStack(spacing: 4) {
                        Slider(value: Binding(get: { scrubbing ?? player.position }, set: { scrubbing = $0 }), in: 0...max(1, player.duration)) { editing in
                            if !editing, let s = scrubbing { player.seek(to: s); scrubbing = nil }
                        }
                        .tint(theme.accent)
                        HStack {
                            Text(Format.clock(seconds: scrubbing ?? player.position))
                            Spacer()
                            Text("-" + Format.clock(seconds: max(0, player.duration - (scrubbing ?? player.position))))
                        }
                        .font(.ui(.caption).monospacedDigit()).foregroundStyle(theme.text3)
                    }
                    HStack(spacing: 46) {
                        Button { player.previous() } label: { Image(systemName: "backward.fill").font(.ui(.title)) }
                        Button { player.togglePause() } label: { Image(systemName: player.paused ? "play.circle.fill" : "pause.circle.fill").font(.system(size: 56)) }
                        Button { player.next() } label: { Image(systemName: "forward.fill").font(.ui(.title)) }.disabled(player.index + 1 >= player.queue.count)
                    }
                    .buttonStyle(.plain).foregroundStyle(theme.text)
                    if let error = player.error { Text(error).font(.ui(.footnote)).foregroundStyle(theme.danger) }
                    Picker("Show", selection: $tab) {
                        Text("Lyrics").tag("lyrics")
                        Text("Up next").tag("queue")
                    }
                    .pickerStyle(.segmented)
                    if tab == "lyrics" { LyricsView() } else { MusicQueueView() }
                } else {
                    EmptyState(icon: "music.note", title: "Nothing playing", message: "Pick an album or a playlist to listen to.")
                }
                Spacer(minLength: 0)
            }
            .padding(20)
            .screenBackground(theme)
            .navigationTitle("Now playing")
            .inlineTitle()
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
        }
    }
}

struct LyricsView: View {
    @Environment(\.theme) private var theme
    var body: some View {
        let player = MusicPlayer.shared
        Group {
            if let lyrics = player.lyrics, !lyrics.synced.isEmpty {
                let current = player.lyricIndex
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 14) {
                            ForEach(Array(lyrics.synced.enumerated()), id: \.offset) { i, line in
                                Text(line.text.isEmpty ? "♪" : line.text)
                                    .font(.ui(.title3).weight(i == current ? .bold : .medium))
                                    .foregroundStyle(i == current ? theme.text : theme.text3)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .contentShape(Rectangle())
                                    .onTapGesture { player.seek(to: Double(line.ms) / 1000) }
                                    .id(i)
                            }
                        }
                        .padding(.vertical, 20)
                    }
                    .onChange(of: current) { _, i in withAnimation(.easeInOut(duration: 0.35)) { proxy.scrollTo(max(0, i), anchor: .center) } }
                }
            } else if let lyrics = player.lyrics, !lyrics.plain.isEmpty {
                ScrollView { Text(lyrics.plain.joined(separator: "\n")).font(.ui(.body)).foregroundStyle(theme.text2).frame(maxWidth: .infinity, alignment: .leading) }
            } else if player.lyricsLoading {
                ProgressView().padding(30)
            } else {
                Text("No lyrics for this track.").font(.ui(.subheadline)).foregroundStyle(theme.text3).padding(30)
            }
        }
        .frame(maxHeight: .infinity)
    }
}

struct MusicQueueView: View {
    @Environment(\.theme) private var theme
    var body: some View {
        let player = MusicPlayer.shared
        List {
            Text("Drag to reorder").font(.ui(.caption)).foregroundStyle(theme.text3).listRowBackground(Color.clear)
                .moveDisabled(true)
            ForEach(Array(player.queue.enumerated()), id: \.offset) { i, t in
                    Button { player.jump(to: i) } label: {
                        HStack(spacing: 10) {
                            Image(systemName: i == player.index ? "speaker.wave.2.fill" : "music.note").frame(width: 24)
                                .foregroundStyle(i == player.index ? theme.accent : theme.text3)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(t.title).font(.ui(.subheadline)).foregroundStyle(i == player.index ? theme.accent : theme.text).lineLimit(1)
                                Text(t.artist ?? "").font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
                            }
                            Spacer()
                            if t.offline { Image(systemName: "checkmark.circle").font(.ui(.caption)).foregroundStyle(theme.accent) }
                        }
                        .padding(.vertical, 4)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .listRowBackground(Color.clear)
            }
            .onMove { player.move(from: $0, to: $1) }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .frame(maxHeight: .infinity)
    }
}
