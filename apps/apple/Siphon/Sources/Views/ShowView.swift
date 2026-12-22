import SwiftUI
import SiphonCore

struct ItemRouter: View {
    var item: PlexMetadata
    var body: some View {
        switch item.type {
        case "show": ShowView(show: item)
        case "season": ShowView(show: item, initialSeason: item.ratingKey, initialSeasonIndex: item.index)
        case "collection": CollectionView(collection: item)
        case "playlist": PlaylistView(playlist: item)
        case "artist": ArtistView(artist: item)
        case "album": AlbumView(album: item)
        default: DetailView(item: item)
        }
    }
}

struct ItemBatch: Identifiable {
    var items: [PlexMetadata]
    var id: String { items.map(\.ratingKey).joined(separator: ",") }
}

/// The picture across the top of a page, fading into it, with the title over its foot.
struct Hero: View {
    var art: String?
    var title: String
    var meta: [String]
    var file: URL? = nil
    var poster: String? = nil
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    var body: some View {
        RemoteImage(request: session.backdrop(art), file: file, backup: poster.flatMap { session.poster($0) })
            .frame(maxWidth: .infinity)
            .frame(height: Device.isPhone ? 300 : 380)
            .clipped()
            .overlay(LinearGradient(stops: [.init(color: theme.bg.opacity(0.25), location: 0), .init(color: .clear, location: 0.3),
                                            .init(color: theme.bg.opacity(0.75), location: 0.72), .init(color: theme.bg, location: 1)], startPoint: .top, endPoint: .bottom))
            .overlay(alignment: .bottomLeading) {
                VStack(alignment: .leading, spacing: 6) {
                    Text(title).font(.display(Device.isPhone ? 31 : 42)).foregroundStyle(theme.text).lineLimit(3).minimumScaleFactor(0.7)
                        .accessibilityAddTraits(.isHeader)
                    if !meta.isEmpty { Text(meta.joined(separator: " · ")).font(.ui(.subheadline)).foregroundStyle(theme.text2) }
                }
                .padding(.horizontal, Screen.margin).padding(.bottom, 8)
            }
    }
}

extension View {
    /// For pages with a picture at the top: it runs up under the bar, which shows no title of its own over it.
    func heroPage(_ title: String, theme: Theme) -> some View {
        self.screenBackground(theme)
            .navigationTitle(title)
            .inlineTitle()
            #if os(iOS)
            .ignoresSafeArea(.container, edges: .top)
            .toolbar { ToolbarItem(placement: .principal) { Text("").accessibilityHidden(true) } }
            #endif
    }
}

/// A show, whole: every season and episode the server has. What's on this device has a green check; offline, the rest
/// is greyed out but still there.
struct ShowView: View {
    var show: PlexMetadata
    var initialSeason: String? = nil
    var initialSeasonIndex: Int? = nil
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(LibraryModel.self) private var library
    @Environment(\.theme) private var theme
    @State private var pack: ShowPack?
    @State private var season: Int?
    @State private var sheetItems: [PlexMetadata]?
    @State private var keeping = false
    @State private var error: String?
    @State private var looked = false
    @State private var wholeSummary = false

    private var showKey: String { show.type == "season" ? (show.parentRatingKey ?? show.ratingKey) : show.ratingKey }
    /// The show itself: from the saved copy, or what the list that led here knew.
    private var info: PlexMetadata {
        if let pack { return pack.show }
        guard show.type == "season" else { return show }
        var m = PlexMetadata(ratingKey: showKey, type: "show", title: show.parentTitle ?? show.title)
        m.thumb = show.parentThumb; m.art = show.art
        return m
    }
    private var rule: KeepRule? { session.server.flatMap { app.rules.rule(serverId: $0.id, showKey: showKey) } }
    private var ready: Set<String> { Set((pack?.episodes ?? []).filter { app.isReady($0) }.map(\.ratingKey)) }

    var body: some View {
        let ready = ready
        let episodes = pack?.episodes(inSeason: season) ?? []
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Hero(art: info.art ?? info.thumb, title: info.title, meta: meta, file: app.savedBackdrop(info), poster: info.thumb)
                Group {
                    if !session.isOnline { offlineNote(ready.count) }
                    if let pack, let next = pack.nextUp(among: session.isOnline ? nil : ready) { actions(next, pack: pack, episodes: episodes, ready: ready) }
                    if let summary = info.summary, !summary.isEmpty {
                        Text(summary).font(.ui(.subheadline)).foregroundStyle(theme.text2).lineSpacing(3).lineLimit(wholeSummary ? nil : 3)
                            .onTapGesture { withAnimation { wholeSummary.toggle() } }
                    }
                }
                .padding(.horizontal, Screen.margin)
                if let pack {
                    if pack.seasons.count > 1 { seasonCards(pack, ready: ready) }
                    LazyVStack(spacing: 4) {
                        ForEach(episodes) { ep in EpisodeRow(episode: ep).id(ep.id) }
                    }
                    .padding(.horizontal, Screen.margin)
                } else if looked && !session.isOnline {
                    EmptyState(icon: "tv", title: "Episodes aren't saved yet", message: "Open this show once with a connection and its whole list stays on this \(Device.model).")
                } else if let error {
                    EmptyState(icon: "exclamationmark.triangle", title: "Couldn't load the episodes", message: error, button: "Try again") { Task { await refresh() } }
                } else {
                    ProgressView().frame(maxWidth: .infinity).padding(40)
                }
            }
            .padding(.bottom, 30)
        }
        .heroPage(info.title, theme: theme)
        .sheet(item: Binding(get: { sheetItems.map(ItemBatch.init) }, set: { sheetItems = $0?.items })) { QualitySheet(items: $0.items) }
        .sheet(isPresented: $keeping) { KeepSheet(showKey: showKey, title: info.title, thumb: info.thumb) }
        .refreshable { await refresh() }
        .task(id: "\(session.readKey)|\(app.libraryVersion)") { await refresh() }
        .onChange(of: downloads.marks) { _, _ in Task { await read() } }
    }

    // MARK: Reading

    private func refresh() async {
        await read()
        guard session.isOnline else { return }
        do {
            try await library.syncShow(showKey)
            error = nil
            await read()
        } catch is CancellationError {
        } catch {
            if pack == nil { self.error = error.localizedDescription }
        }
    }

    /// The copy on this device, which already has the downloads in it.
    private func read() async {
        guard let p = await library.show(showKey) else { looked = true; return }
        pack = p
        looked = true
        if season == nil || !p.seasons.contains(where: { $0.index == season }) {
            season = initialSeasonIndex
                ?? initialSeason.flatMap { key in p.seasons.first { $0.ratingKey == key }?.index }
                ?? p.nextUp(among: session.isOnline ? nil : ready)?.parentIndex ?? p.seasons.first?.index
        }
    }

    // MARK: Parts

    private var meta: [String] {
        let seasons = pack?.seasons.filter { ($0.index ?? 1) != 0 }.count ?? info.childCount ?? 0
        let episodes = pack?.episodes.count ?? info.leafCount ?? 0
        return [info.year.map(String.init), seasons > 0 ? "\(seasons) season\(seasons == 1 ? "" : "s")" : nil,
                episodes > 0 ? "\(episodes) episode\(episodes == 1 ? "" : "s")" : nil, info.contentRating].compactMap { $0 }
    }

    private func offlineNote(_ here: Int) -> some View {
        let total = pack?.episodes.count ?? 0
        return HStack(spacing: 10) {
            Image(systemName: "wifi.slash").foregroundStyle(theme.accent)
            (Text(session.link == .connecting ? "Connecting. " : "Offline. ").fontWeight(.semibold).foregroundStyle(theme.text)
                + Text(here == 0 ? "No episodes are on this \(Device.model)." : "\(here) of \(total) episodes \(here == 1 ? "is" : "are") on this \(Device.model)."))
                .font(.ui(.subheadline)).foregroundStyle(theme.text2)
            Spacer(minLength: 0)
        }
        .card(theme, padding: 13)
    }

    private func actions(_ next: PlexMetadata, pack: ShowPack, episodes: [PlexMetadata], ready: Set<String>) -> some View {
        VStack(spacing: 10) {
            HStack(spacing: 10) {
                Button { app.play(next) } label: { Label(playLabel(next, pack), systemImage: "play.fill") }.buttonStyle(PrimaryButtonStyle(wide: Device.isPhone))
                queueMenu(pack)
                if !Device.isPhone { shuffleButton; downloadMenu(pack, episodes, ready); keepButton; watchedButton(pack); Spacer(minLength: 0) } else { shuffleButton.labelStyle(.iconOnly) }
            }
            if Device.isPhone {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) { downloadMenu(pack, episodes, ready); keepButton; watchedButton(pack) }
                }
            }
        }
    }

    private func playLabel(_ ep: PlexMetadata, _ pack: ShowPack) -> String {
        let label = "S\(ep.parentIndex ?? 1) E\(ep.index ?? 1)"
        if ep.progress != nil && !ep.isWatched { return "Resume \(label)" }
        return pack.episodes.allSatisfy(\.isWatched) ? "Play again" : "Play \(label)"
    }

    private func current(_ pack: ShowPack) -> PlexMetadata? { pack.seasons.first { $0.index == season } }

    private func queueMenu(_ pack: ShowPack) -> some View {
        Menu {
            if let s = current(pack), pack.seasons.count > 1 {
                Section(s.title) {
                    Button { app.addToQueue(s, scope: .season) } label: { Label("Add season to queue", systemImage: "text.badge.plus") }
                    Button { app.addToQueue(s, scope: .season, next: true) } label: { Label("Play season next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                    Button { app.addToQueue(s, scope: .season, shuffle: true) } label: { Label("Shuffle season into queue", systemImage: "shuffle") }
                }
            }
            Section(info.title) {
                Button { app.addToQueue(info, scope: .show) } label: { Label("Add show to queue", systemImage: "text.badge.plus") }
                Button { app.addToQueue(info, scope: .show, shuffle: true) } label: { Label("Shuffle show into queue", systemImage: "shuffle") }
            }
        } label: { Label("Queue", systemImage: "text.badge.plus") }
        .menuStyle(.button).menuIndicator(.hidden).buttonStyle(SecondaryButtonStyle())
    }

    /// Plays the show in a new order straight away, from what can play now.
    private var shuffleButton: some View {
        Button {
            Task {
                let n = await PlayQueue.shared.add(info, scope: .show, shuffle: true, next: true, app: app)
                if n > 0 { app.playQueue() } else { app.show("Nothing here can play right now") }
            }
        } label: { Label("Shuffle", systemImage: "shuffle") }
        .buttonStyle(SecondaryButtonStyle()).accessibilityLabel("Shuffle")
    }

    private func downloadMenu(_ pack: ShowPack, _ episodes: [PlexMetadata], _ ready: Set<String>) -> some View {
        let missing = episodes.filter { app.mark($0) == nil }
        let unwatched = pack.episodes.filter { !$0.isWatched && ($0.parentIndex ?? 1) != 0 && app.mark($0) == nil }
        return Menu {
            if !missing.isEmpty { Button { sheetItems = missing } label: { Label("This season (\(missing.count) episodes)", systemImage: "square.stack") } }
            if unwatched.count > 1 { Button { sheetItems = Array(unwatched.prefix(5)) } label: { Label("Next \(min(5, unwatched.count)) unwatched", systemImage: "forward") } }
            if unwatched.count > 5 { Button { sheetItems = unwatched } label: { Label("All \(unwatched.count) unwatched", systemImage: "tray.and.arrow.down") } }
        } label: { Label(missing.isEmpty && !episodes.isEmpty ? "Season downloaded" : "Download", systemImage: missing.isEmpty && !episodes.isEmpty ? "checkmark" : "arrow.down.to.line") }
        .menuStyle(.button).menuIndicator(.hidden).buttonStyle(SecondaryButtonStyle())
        .disabled(!session.isOnline || !session.downloadsAllowed || (missing.isEmpty && unwatched.isEmpty))
    }

    private var keepButton: some View {
        Button { keeping = true } label: {
            Label(rule.map { $0.limit == 0 ? "Keeping all unwatched" : "Keeping next \($0.limit)" } ?? "Keep downloaded", systemImage: rule == nil ? "drop" : "drop.fill")
        }
        .buttonStyle(SecondaryButtonStyle()).disabled(rule == nil && (!session.isOnline || !session.downloadsAllowed))
    }

    private func watchedButton(_ pack: ShowPack) -> some View {
        let s = pack.seasons.count > 1 ? current(pack) : nil
        let eps = s == nil ? pack.episodes : pack.episodes(inSeason: season)
        let done = !eps.isEmpty && eps.allSatisfy(\.isWatched)
        return Button { app.setWatched(s ?? info, !done) } label: { Label(done ? "Mark unwatched" : "Mark watched", systemImage: done ? "eye.slash" : "eye") }
            .buttonStyle(SecondaryButtonStyle()).disabled(!session.isOnline)
            .accessibilityLabel("\(done ? "Mark unwatched" : "Mark watched"): \(s?.title ?? info.title)")
    }

    private func seasonCards(_ pack: ShowPack, ready: Set<String>) -> some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 10) {
                    ForEach(pack.seasons) { s in
                        let eps = pack.episodes(inSeason: s.index)
                        let here = eps.filter { ready.contains($0.ratingKey) }.count
                        let left = eps.filter { !$0.isWatched }.count
                        let on = s.index == season
                        let dim = !session.isOnline && here == 0
                        Button { season = s.index } label: {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(s.title).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(dim ? theme.text3 : theme.text).lineLimit(1)
                                Text(here > 0 ? "\(here) of \(eps.count) here" : (session.isOnline ? (left == 0 ? "Watched" : "\(left) to watch") : "None here"))
                                    .font(.ui(.caption)).foregroundStyle(here > 0 ? theme.success : theme.text3)
                            }
                            .frame(minWidth: 86, alignment: .leading)
                            .padding(.horizontal, 13).padding(.vertical, 10)
                            .background(on ? theme.surface2 : theme.surface, in: RoundedRectangle(cornerRadius: theme.radius, style: .continuous))
                            .overlay(RoundedRectangle(cornerRadius: theme.radius, style: .continuous).stroke(on ? theme.accent : theme.line, lineWidth: on ? 2 : 1))
                        }
                        .buttonStyle(PressStyle()).id(s.index ?? -1)
                        .accessibilityAddTraits(on ? .isSelected : [])
                    }
                }
                .padding(.horizontal, Screen.margin).padding(.vertical, 2)
            }
            .onChange(of: season, initial: true) { _, s in if let s { proxy.scrollTo(s, anchor: .center) } }
        }
    }
}

/// One episode: its picture and length, whether it's here, and buttons to play or download it. The row opens its page.
struct EpisodeRow: View {
    var episode: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme

    var body: some View {
        let mark = app.mark(episode)
        let near = session.isOnline || mark == .ready
        HStack(spacing: 12) {
            NavigationLink(value: episode) {
                HStack(spacing: 12) {
                    PosterView(request: session.still(episode.thumb), file: app.savedBackdrop(episode), title: episode.episodeLabel ?? "", ratio: 16 / 9, corner: 8)
                        .frame(width: Device.isPhone ? 112 : 168)
                        .overlay(alignment: .bottom) { if let p = episode.progress, !episode.isWatched { ThinBar(fraction: p).padding(6) } }
                        .saturation(near ? 1 : 0).opacity(near ? 1 : 0.4)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("\(episode.index.map { "\($0). " } ?? "")\(episode.title)").font(.ui(.subheadline).weight(.semibold))
                            .foregroundStyle(near ? theme.text : theme.text3).lineLimit(2).multilineTextAlignment(.leading)
                        Text(detail(mark)).font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
                        if !Device.isPhone, let summary = episode.summary, !summary.isEmpty {
                            Text(summary).font(.ui(.footnote)).foregroundStyle(near ? theme.text2 : theme.text3).lineLimit(2).multilineTextAlignment(.leading)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(PressStyle())
            DeviceBadge(serverId: session.server?.id, ratingKey: episode.ratingKey)
            if mark == nil {
                Button { app.downloadSheet = [episode] } label: { Image(systemName: "arrow.down.to.line") }
                    .buttonStyle(RoundButtonStyle(size: 38)).disabled(!session.isOnline || !session.downloadsAllowed)
                    .accessibilityLabel("Download \(episode.title)")
            }
            if near {
                Button { app.play(episode) } label: { Image(systemName: "play.fill") }.buttonStyle(RoundButtonStyle(size: 38))
                    .accessibilityLabel("\(episode.progress == nil ? "Play" : "Resume") \(episode.title)")
            }
        }
        .padding(.vertical, 7)
        .contextMenu { ItemMenu(item: episode, showNavigation: false) }
    }

    private func detail(_ mark: DeviceMarks.Mark?) -> String {
        let state: String?
        switch mark {
        case .working: state = "Downloading"
        case .paused: state = "Paused"
        case .failed: state = "Download failed"
        case .ready: state = nil
        case nil: state = session.isOnline ? nil : "Not downloaded"
        }
        return [episode.timeLabel, episode.isWatched ? "Watched" : nil, state].compactMap { $0 }.joined(separator: " · ")
    }
}
