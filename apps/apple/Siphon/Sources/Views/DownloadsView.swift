import SwiftUI
import SiphonCore

struct DownloadsView: View {
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @State private var showPreflight = false
    @State private var confirmDelete: DownloadRecord?
    @State private var editing: KeepRule?

    var body: some View {
        let inProgress = downloads.records.filter { [.downloading, .converting, .waitingForServer, .verifying].contains($0.state) }
        let queue = downloads.records.filter { $0.state == .queued || $0.state == .paused }.sorted { $0.order < $1.order }
        let failed = downloads.failed
        let ready = downloads.ready.filter { !$0.isTrack }
        let albums = OfflineAlbum.group(downloads.ready.filter(\.isTrack))
        List {
            Section {
                StorageSummary(showPreflight: $showPreflight)
                PlayQueueCard()
            }
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 8, trailing: 16))

            if !app.rules.rules.isEmpty {
                Section("Kept downloaded") {
                    ForEach(app.rules.rules) { rule in
                        Button { editing = rule } label: { KeepRow(rule: rule) }
                            .buttonStyle(.plain)
                            .listRowBackground(theme.surface)
                            .listRowSeparatorTint(theme.line)
                    }
                }
            }
            if downloads.records.isEmpty {
                EmptyState(icon: "arrow.down.circle", title: "No downloads yet",
                           message: "Pick a movie or episode and choose Download. Siphon checks every file plays before calling it ready.")
                    .listRowBackground(Color.clear)
            }
            if !failed.isEmpty {
                Section("Needs attention") { ForEach(failed) { row($0) } }
            }
            if !inProgress.isEmpty {
                Section("In progress") { ForEach(inProgress) { row($0) } }
            }
            if !queue.isEmpty {
                Section {
                    ForEach(queue) { row($0) }
                        .onMove { from, to in downloads.move(queue, from: from, to: to) }
                } header: {
                    HStack {
                        Text("Up next")
                        Spacer()
                        Text("Drag to reorder").font(.ui(.caption2)).foregroundStyle(theme.text3).textCase(nil)
                    }
                }
            }
            if !ready.isEmpty {
                Section("Ready to watch · \(ready.count)") {
                    ForEach(ready) { row($0) }
                }
            }
            if !albums.isEmpty {
                Section("Music · \(albums.count == 1 ? "1 album" : "\(albums.count) albums")") {
                    ForEach(albums) { album in
                        OfflineAlbumRow(album: album)
                            .listRowBackground(theme.surface)
                            .listRowSeparatorTint(theme.line)
                            .contextMenu {
                                Button { MusicPlayer.shared.play(album.tracks.map { MusicTrack.make($0) }, from: 0) } label: { Label("Play", systemImage: "play") }
                                Button { MusicPlayer.shared.play(album.tracks.map { MusicTrack.make($0) }, from: 0, shuffle: true) } label: {
                                    Label("Shuffle", systemImage: "shuffle")
                                }
                                Button(role: .destructive) { Task { for t in album.tracks { await downloads.remove(t.id) } } } label: {
                                    Label("Remove album", systemImage: "trash")
                                }
                            }
                    }
                }
            }
        }
        .listStyle(.inset)
        .scrollContentBackground(.hidden)
        .background(theme.bg.ignoresSafeArea())
        .navigationTitle("Downloads")
        .animation(.snappy, value: downloads.records.map(\.state))
        .sheet(isPresented: $showPreflight) { PreflightView() }
        .sheet(item: $editing) { rule in KeepSheet(showKey: rule.ratingKey, title: rule.title, thumb: rule.thumb) }
        .confirmationDialog("Remove this download?", isPresented: Binding(get: { confirmDelete != nil }, set: { if !$0 { confirmDelete = nil } }),
                            titleVisibility: .visible, presenting: confirmDelete) { r in
            Button("Remove \(r.title)", role: .destructive) { Task { await downloads.remove(r.id) } }
        } message: { r in
            Text("\(Format.bytes(r.bytesDone)) will be freed. It stays on \(r.serverName).")
        }
        .refreshable {
            await downloads.syncWatchState()
            await app.rules.refresh(force: true, reason: "pulled to refresh")
        }
    }

    private func row(_ r: DownloadRecord) -> some View {
        NavigationLink(value: r) { DownloadRow(record: r) }
            .listRowBackground(theme.surface)
            .listRowSeparatorTint(theme.line)
            .swipeActions(edge: .trailing) {
                Button(role: .destructive) { confirmDelete = r } label: { Label("Remove", systemImage: "trash") }
                if r.state.isActive && r.state != .verifying {
                    Button { downloads.pause(r.id) } label: { Label("Pause", systemImage: "pause") }.tint(theme.accentDeep)
                }
            }
            .swipeActions(edge: .leading) {
                if let hold = downloads.holds[r.id], hold != .offline {
                    Button { downloads.downloadNow(r.id) } label: { Label("Download now", systemImage: "arrow.down.circle") }.tint(theme.accent)
                }
                if r.state == .ready {
                    Button { downloads.setWatched(r.id, !r.watched) } label: {
                        Label(r.watched ? "Unwatched" : "Watched", systemImage: r.watched ? "eye.slash" : "eye")
                    }.tint(theme.accent)
                }
            }
            .contextMenu { RecordActions(record: r, confirmDelete: $confirmDelete) }
    }
}

struct RecordActions: View {
    var record: DownloadRecord
    @Binding var confirmDelete: DownloadRecord?
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(Session.self) private var session
    @Environment(Router.self) private var router: Router?
    var body: some View {
        if record.state == .ready {
            Button { app.playing = record } label: { Label("Play", systemImage: "play") }
            if !record.isTrack {
                Button { PlayQueue.shared.add(record, next: true); app.show("Plays next") } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                Button { PlayQueue.shared.add(record); app.show("Added to the queue") } label: { Label("Add to Queue", systemImage: "text.badge.plus") }
            }
            Button { downloads.setWatched(record.id, !record.watched) } label: {
                Label(record.watched ? "Mark unwatched" : "Mark watched", systemImage: record.watched ? "eye.slash" : "eye")
            }
            OpenElsewhere(url: downloads.fileURL(record))
        }
        if let hold = downloads.holds[record.id], hold != .offline {
            Button { downloads.downloadNow(record.id) } label: { Label("Download now", systemImage: "arrow.down.circle") }
        }
        if record.state == .failed { Button { downloads.retry(record.id) } label: { Label("Retry", systemImage: "arrow.clockwise") } }
        if record.state == .paused { Button { downloads.resume(record.id) } label: { Label("Resume", systemImage: "play") } }
        if record.state.isActive && record.state != .verifying { Button { downloads.pause(record.id) } label: { Label("Pause", systemImage: "pause") } }
        // To the title in the library, when the server it came from is the one connected.
        if session.isOnline, session.server?.id == record.serverId, !record.isTrack {
            Section {
                if record.isEpisode, let show = record.showRatingKey {
                    Button { router?.push(ShowRoute(showKey: show, seasonIndex: record.seasonIndex)) } label: {
                        Label(record.seasonIndex.map { "Go to season \($0)" } ?? "Go to season", systemImage: "rectangle.stack")
                    }
                    Button { router?.push(ShowRoute(showKey: show)) } label: { Label("Go to \(record.showTitle ?? "show")", systemImage: "tv") }
                } else {
                    Button { router?.push(ItemRoute(ratingKey: record.ratingKey)) } label: { Label("Open in library", systemImage: "film") }
                }
            }
        }
        Button(role: .destructive) { confirmDelete = record } label: { Label("Remove download", systemImage: "trash") }
    }
}

struct DownloadRow: View {
    var record: DownloadRecord
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var justFinished = false

    var body: some View {
        let fraction = downloads.fraction(record)
        HStack(spacing: 12) {
            PosterView(request: nil, file: record.posterFile.map { downloads.directory(record).appendingPathComponent($0) }, title: record.title)
                .frame(width: 46)
                .overlay(alignment: .bottomTrailing) {
                    if record.state == .ready {
                        Image(systemName: "checkmark.circle.fill").font(.system(size: 16)).foregroundStyle(theme.accent)
                            .background(Circle().fill(theme.bg)).offset(x: 5, y: 5)
                            .scaleEffect(justFinished ? 1.25 : 1)
                    }
                }
            VStack(alignment: .leading, spacing: 5) {
                Text(record.isEpisode ? (record.showTitle ?? record.title) : record.title)
                    .font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(1)
                if record.isEpisode {
                    Text([record.episodeLabel, record.title].compactMap { $0 }.joined(separator: " · ")).font(.ui(.caption)).foregroundStyle(theme.text2).lineLimit(1)
                }
                switch record.state {
                case .converting, .waitingForServer: StripeBar(fraction: record.serverProgress.map { $0 / 100 }, height: 5)
                case .verifying: SweepBar(height: 5)
                case .downloading, .paused, .queued: LiquidBar(fraction: fraction, height: 5)
                default: EmptyView()
                }
                Text(downloads.status(record))
                    .font(.ui(.caption2)).foregroundStyle(record.state == .failed ? theme.danger : theme.text3).lineLimit(2)
            }
            Spacer(minLength: 4)
            if let hold = downloads.holds[record.id], hold != .offline {
                Button { downloads.downloadNow(record.id) } label: {
                    Text("Now").font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.accent)
                        .padding(.horizontal, 10).padding(.vertical, 6).background(theme.surface3, in: Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Download now")
            } else if record.state == .ready {
                Button { app.playing = record } label: {
                    Image(systemName: "play.fill").font(.system(size: 13, weight: .bold)).foregroundStyle(theme.onAccent)
                        .frame(width: 34, height: 34).background(theme.brassGradient, in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Play")
            } else if record.state == .failed {
                Button { downloads.retry(record.id) } label: { Image(systemName: "arrow.clockwise").foregroundStyle(theme.accent) }
                    .buttonStyle(.plain).accessibilityLabel("Retry")
            } else if record.state == .paused {
                Button { downloads.resume(record.id) } label: { Image(systemName: "play.circle").font(.ui(.title3)).foregroundStyle(theme.accent) }
                    .buttonStyle(.plain).accessibilityLabel("Resume")
            }
        }
        .padding(.vertical, 4)
        .onChange(of: record.state) { old, new in
            guard new == .ready, old != .ready else { return }
            withAnimation(.spring(response: 0.3, dampingFraction: 0.45)) { justFinished = true }
            Task { try? await Task.sleep(nanoseconds: 450_000_000); withAnimation(.spring) { justFinished = false } }
        }
    }
}

struct StorageSummary: View {
    @Binding var showPreflight: Bool
    @Environment(DownloadManager.self) private var downloads
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    var body: some View {
        let free = DiskSpace.available(at: downloads.root) ?? 0
        let used = downloads.usedBytes
        let limit = prefs.storage.limitBytes
        HStack(spacing: 14) {
            VStack(alignment: .leading, spacing: 4) {
                Text(Format.bytes(used)).font(.display(22)).foregroundStyle(theme.text)
                Text(limit.map { "used of \(Format.bytes($0)) · \(Format.bytes(free)) free" } ?? "used · \(Format.bytes(free)) free")
                    .font(.ui(.caption)).foregroundStyle(theme.text3)
                if let limit, limit > 0 {
                    LiquidBar(fraction: min(1, Double(used) / Double(limit)), height: 4).frame(maxWidth: 180)
                }
            }
            Spacer()
            Button { showPreflight = true } label: { Label("Preflight", systemImage: "airplane.departure") }
                .buttonStyle(SecondaryButtonStyle())
                .disabled(downloads.ready.isEmpty)
        }
        .card(theme, padding: 14)
    }
}

/// "Will all of this play on the plane?" Checks every Ready download is still complete.
struct PreflightView: View {
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss
    @State private var problems: [(DownloadRecord, String)]?
    @State private var appear = false

    var body: some View {
        NavigationStack {
            VStack(spacing: 22) {
                Spacer()
                if let problems {
                    ZStack {
                        Circle().fill((problems.isEmpty ? theme.accent : theme.danger).opacity(0.15)).frame(width: 140, height: 140)
                            .scaleEffect(appear ? 1 : 0.6)
                        Image(systemName: problems.isEmpty ? "checkmark" : "exclamationmark")
                            .font(.ui(size: 54, weight: .bold)).foregroundStyle(problems.isEmpty ? theme.accent : theme.danger)
                            .scaleEffect(appear ? 1 : 0.3)
                    }
                    .onAppear { withAnimation(.spring(response: 0.45, dampingFraction: 0.55)) { appear = true } }
                    Text(problems.isEmpty ? "Ready for takeoff" : "\(problems.count) need\(problems.count == 1 ? "s" : "") attention")
                        .font(.display(26)).foregroundStyle(theme.text)
                    Text(problems.isEmpty
                         ? "All \(downloads.ready.count) downloads are complete and were checked to play. \(Format.bytes(downloads.ready.reduce(0) { $0 + $1.bytesTotal })) on this device."
                         : problems.map { "\($0.0.displayTitle): \($0.1)" }.joined(separator: "\n"))
                        .font(.ui(.subheadline)).foregroundStyle(theme.text2).multilineTextAlignment(.center).padding(.horizontal, 30)
                } else {
                    ProgressView()
                    Text("Checking your downloads…").foregroundStyle(theme.text2)
                }
                Spacer()
                Button("Done") { dismiss() }.buttonStyle(PrimaryButtonStyle()).padding(20)
            }
            .frame(maxWidth: .infinity)
            .background(theme.bg.ignoresSafeArea())
            .navigationTitle("Preflight")
            .inlineTitle()
        }
        .frame(minWidth: 420, minHeight: 480)
        .task {
            try? await Task.sleep(nanoseconds: 500_000_000)
            problems = await downloads.preflight()
        }
    }
}

/// A download's own page, which works offline.
struct DownloadDetailView: View {
    var id: String
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme

    var body: some View {
        if let r = downloads.record(id) {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    if r.isEpisode, session.isOnline, session.server?.id == r.serverId {
                        ShowBreadcrumb(showTitle: r.showTitle, showKey: r.showRatingKey, seasonIndex: r.seasonIndex)
                    }
                    Hero(art: nil, poster: nil, title: r.isEpisode ? r.title : r.title,
                         meta: [r.showTitle, r.episodeLabel, r.year.map(String.init), r.contentRating, Format.duration(ms: r.source.durationMs)].compactMap { $0 },
                         summary: r.summary,
                         localBackdrop: r.backdropFile.map { downloads.directory(r).appendingPathComponent($0) },
                         localPoster: r.posterFile.map { downloads.directory(r).appendingPathComponent($0) })
                    DownloadStatusCard(record: r)
                    VStack(alignment: .leading, spacing: 8) {
                        Text("File").font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.text3)
                        Text(Format.detail(r.plan, source: r.source)).font(.ui(.footnote)).foregroundStyle(theme.text2)
                        Text("Plays in \(r.engine == "native" ? "the built-in player" : "mpv")").font(.ui(.footnote)).foregroundStyle(theme.text2)
                        if let v = r.verify {
                            Label(v.detail, systemImage: v.ok ? "checkmark.seal" : "xmark.seal")
                                .font(.ui(.footnote)).foregroundStyle(v.ok ? theme.accent : theme.danger)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .card(theme)
                }
                .padding(20)
                .frame(maxWidth: 900, alignment: .leading)
            }
            .screenBackground(theme)
            .navigationTitle(r.isEpisode ? (r.showTitle ?? r.title) : r.title)
            .inlineTitle()
        } else {
            EmptyState(icon: "trash", title: "Removed", message: "This download is gone.")
        }
    }
}


/// One keep-downloaded show in the Downloads list.
struct KeepRow: View {
    var rule: KeepRule
    @Environment(AppModel.self) private var app
    @Environment(\.theme) private var theme

    var body: some View {
        let mine = app.rules.downloads(of: rule)
        let ready = mine.filter { $0.state == .ready && !$0.watched }.count
        let coming = mine.filter { $0.state.isActive }.count
        HStack(spacing: 12) {
            DropFill(fraction: rule.limit > 0 ? min(1, Double(ready) / Double(rule.limit)) : (ready > 0 ? 1 : 0))
                .frame(width: 30, height: 38)
            VStack(alignment: .leading, spacing: 3) {
                Text(rule.title).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(1)
                Text([rule.limit == 0 ? "All unwatched" : "Next \(rule.limit)", "\(ready) ready", coming > 0 ? "\(coming) on the way" : nil]
                        .compactMap { $0 }.joined(separator: " · "))
                    .font(.ui(.caption)).foregroundStyle(theme.text2)
                if let note = rule.note {
                    Text(note).font(.ui(.caption2)).foregroundStyle(theme.danger).lineLimit(2)
                }
            }
            Spacer()
            if app.rules.checking.contains(rule.id) {
                ProgressView().controlSize(.small)
            } else {
                Image(systemName: "chevron.right").font(.ui(.caption)).foregroundStyle(theme.text3)
            }
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
    }
}

/// Hands a downloaded file to another app (VLC, Infuse, the Files app; on the Mac, the default player or Finder).
/// Only downloaded files: a stream's address carries the Plex sign-in, which shouldn't leave Siphon.
struct OpenElsewhere: View {
    var url: URL
    var body: some View {
        #if os(macOS)
        Button { NSWorkspace.shared.open(url) } label: { Label("Open in another app", systemImage: "arrow.up.forward.app") }
        Button { NSWorkspace.shared.activateFileViewerSelecting([url]) } label: { Label("Show in Finder", systemImage: "folder") }
        #else
        ShareLink(item: url) { Label("Open in another app", systemImage: "arrow.up.forward.app") }
        #endif
    }
}

/// Downloaded tracks gathered by album, for the Music section of Downloads.
struct OfflineAlbum: Identifiable {
    var id: String
    var title: String
    var artist: String?
    var tracks: [DownloadRecord]
    var cover: DownloadRecord? { tracks.first { $0.posterFile != nil } }

    static func group(_ records: [DownloadRecord]) -> [OfflineAlbum] {
        Dictionary(grouping: records) { $0.albumRatingKey ?? $0.albumTitle ?? $0.showTitle ?? $0.id }
            .map { key, recs in
                let sorted = recs.sorted { ($0.seasonIndex ?? 0, $0.episodeIndex ?? 0, $0.title) < ($1.seasonIndex ?? 0, $1.episodeIndex ?? 0, $1.title) }
                return OfflineAlbum(id: key, title: sorted.first?.albumTitle ?? "Unknown album", artist: sorted.first?.showTitle, tracks: sorted)
            }
            .sorted { ($0.artist ?? "", $0.title) < ($1.artist ?? "", $1.title) }
    }
}

struct OfflineAlbumRow: View {
    var album: OfflineAlbum
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    var body: some View {
        Button { MusicPlayer.shared.play(album.tracks.map { MusicTrack.make($0) }, from: 0) } label: {
            HStack(spacing: 12) {
                PosterView(request: nil, file: album.cover.flatMap { r in r.posterFile.map { downloads.directory(r).appendingPathComponent($0) } },
                           title: album.title, ratio: 1, corner: 6)
                    .frame(width: 46)
                VStack(alignment: .leading, spacing: 3) {
                    Text(album.title).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(1)
                    Text([album.artist, album.tracks.count == 1 ? "1 track" : "\(album.tracks.count) tracks",
                          Format.bytes(album.tracks.reduce(0) { $0 + $1.bytesDone })].compactMap { $0 }.joined(separator: " · "))
                        .font(.ui(.caption)).foregroundStyle(theme.text3).lineLimit(1)
                }
                Spacer()
                Image(systemName: "play.circle").font(.ui(.title3)).foregroundStyle(theme.accent)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
