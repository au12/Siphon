import SwiftUI
import SiphonCore

/// A movie or an episode: play it, download it, queue it, and everything Plex knows about it.
struct DetailView: View {
    var item: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var full: PlexMetadata?
    @State private var showSheet = false
    @State private var queue = PlayQueue.shared

    var body: some View {
        let record = app.record(for: item)
        let m = DeviceLibrary.withWatchState(full ?? item, record)
        let ready = record?.state == .ready
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Hero(art: m.type == "episode" ? (m.thumb ?? m.grandparentArt) : (m.art ?? m.thumb), title: m.title, meta: meta(m), file: app.savedBackdrop(m), poster: m.type == "episode" ? m.grandparentThumb : m.thumb)
                VStack(alignment: .leading, spacing: 18) {
                    if m.type == "episode" {
                        ShowBreadcrumb(showTitle: m.grandparentTitle, showKey: m.grandparentRatingKey,
                                       seasonTitle: m.parentTitle ?? m.parentIndex.map { "Season \($0)" }, seasonKey: m.parentRatingKey, seasonIndex: m.parentIndex)
                    }
                    if !session.isOnline && !ready {
                        Banner(icon: "wifi.slash", text: "This isn't on this \(Device.model). It can play again when your server is in reach.")
                    }
                    actions(m, ready: ready, record: record)
                    if let p = m.progress, !m.isWatched {
                        VStack(alignment: .leading, spacing: 6) {
                            ThinBar(fraction: p)
                            if let left = m.timeLabel { Text(left).font(.ui(.caption)).foregroundStyle(theme.text3) }
                        }
                        .frame(maxWidth: 420)
                    }
                    if let record { DownloadStatusCard(record: record) }
                    if session.isOnline && !session.downloadsAllowed && record == nil {
                        Banner(kind: .error, icon: "lock", text: "The owner of \(session.server?.name ?? "this server") hasn't allowed downloads for your account.")
                    }
                    if let summary = m.summary, !summary.isEmpty { Text(summary).font(.ui(.body)).foregroundStyle(theme.text2).lineSpacing(4) }
                    if full != nil { RatingRow(item: m) }
                    facts(m)
                    if let full, let source = full.sourceMedia(mediaIndex: full.bestMediaIndex) { TechCard(source: source, versions: full.media.count) }
                    if let record, record.state == .ready { FileCard(record: record) }
                }
                .padding(.horizontal, Screen.margin)
                .frame(maxWidth: 900, alignment: .leading)
                if !m.roles.isEmpty { cast(m.roles) }
            }
            .padding(.bottom, 30)
        }
        .heroPage(m.title, theme: theme)
        .sheet(isPresented: $showSheet) { QualitySheet(items: [full ?? item]) }
        .task(id: "\(session.readKey)|\(app.libraryVersion)") {
            guard let library = session.library else { return }
            let key = item.ratingKey
            if let failed = await CacheFirst.load({ try await library.metadata(key) }, apply: { full = $0 }) { session.readFailed(failed) }
        }
    }

    private func actions(_ m: PlexMetadata, ready: Bool, record: DownloadRecord?) -> some View {
        let queued = session.server.map { queue.contains(serverId: $0.id, ratingKey: m.ratingKey) } ?? false
        return VStack(spacing: 10) {
            HStack(spacing: 10) {
                Button { app.play(m) } label: { Label(m.progress != nil && !m.isWatched ? "Resume" : "Play", systemImage: "play.fill") }
                    .buttonStyle(PrimaryButtonStyle(wide: Device.isPhone)).disabled(!ready && !session.isOnline)
                if record == nil {
                    Button { showSheet = true } label: { Label("Download", systemImage: "arrow.down.to.line") }.buttonStyle(SecondaryButtonStyle())
                        .disabled(!session.isOnline || !session.downloadsAllowed)
                }
                if !Device.isPhone { more(m, queued: queued); Spacer(minLength: 0) }
            }
            if Device.isPhone { HStack(spacing: 10) { more(m, queued: queued); Spacer(minLength: 0) } }
        }
    }

    @ViewBuilder private func more(_ m: PlexMetadata, queued: Bool) -> some View {
        Menu { QueueMenuItems(item: m) } label: { Label(queued ? "In your queue" : "Queue", systemImage: queued ? "checkmark" : "text.badge.plus") }
            .menuStyle(.button).menuIndicator(.hidden).buttonStyle(SecondaryButtonStyle())
        Button { app.setWatched(m, !m.isWatched) } label: { Label(m.isWatched ? "Mark unwatched" : "Mark watched", systemImage: m.isWatched ? "eye.slash" : "eye") }
            .buttonStyle(SecondaryButtonStyle()).disabled(!session.isOnline && app.record(for: m) == nil)
    }

    private func meta(_ m: PlexMetadata) -> [String] {
        [m.type == "episode" ? m.episodeLabel : m.year.map(String.init), m.contentRating, m.duration.map { Format.duration(ms: $0) }, m.isWatched ? "Watched" : nil].compactMap { $0 }
    }

    @ViewBuilder private func facts(_ m: PlexMetadata) -> some View {
        let rows = [("Genre", m.genres.prefix(4).joined(separator: ", ")), ("Directed by", m.directors.prefix(3).joined(separator: ", ")), ("Studio", m.studio ?? "")].filter { !$0.1.isEmpty }
        if !rows.isEmpty {
            Grid(alignment: .leadingFirstTextBaseline, horizontalSpacing: 16, verticalSpacing: 7) {
                ForEach(rows, id: \.0) { row in
                    GridRow {
                        Text(row.0).foregroundStyle(theme.text3)
                        Text(row.1).foregroundStyle(theme.text)
                    }
                    .font(.ui(.subheadline))
                }
            }
        }
    }

    private func cast(_ roles: [PlexRole]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle(text: "Cast").padding(.horizontal, Screen.margin)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 14) {
                    ForEach(Array(roles.prefix(20).enumerated()), id: \.offset) { _, r in
                        VStack(spacing: 6) {
                            PosterView(request: session.cover(r.thumb), title: String((r.tag ?? "?").prefix(1)), ratio: 1, corner: 40).frame(width: 76)
                            Text(r.tag ?? "").font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.text)
                            Text(r.role ?? "").font(.ui(.caption2)).foregroundStyle(theme.text3)
                        }
                        .lineLimit(2).multilineTextAlignment(.center).frame(width: 92)
                    }
                }
                .padding(.horizontal, Screen.margin)
            }
        }
    }
}

struct TechCard: View {
    var source: SourceMedia
    var versions = 1
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(versions > 1 ? "On the server · \(versions) versions, pick one when downloading" : "On the server").font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.text3)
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

/// Where a download stands, with the actions that fit: pause, retry, open elsewhere, remove.
struct DownloadStatusCard: View {
    var record: DownloadRecord
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var confirmDelete = false

    var body: some View {
        let ready = record.state == .ready, failed = record.state == .failed
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: ready ? "checkmark.circle.fill" : (failed ? "exclamationmark.circle.fill" : "arrow.down.circle.fill"))
                    .font(.system(size: 22)).foregroundStyle(ready ? theme.success : (failed ? theme.danger : theme.accent))
                VStack(alignment: .leading, spacing: 3) {
                    Text(ready ? "On this \(Device.model)" : (failed ? "Download failed" : "Downloading")).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text)
                    Text(ready ? "\(Spec.preset(record.presetId)?.name ?? record.presetId) · \(Format.bytes(record.bytesTotal)) · checked to play" : downloads.status(record))
                        .font(.ui(.footnote)).foregroundStyle(failed ? theme.danger : theme.text2).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
                if ready {
                    Menu { OpenElsewhere(url: downloads.fileURL(record)) } label: { Image(systemName: "ellipsis") }
                        .menuStyle(.button).menuIndicator(.hidden).buttonStyle(RoundButtonStyle(size: 38)).accessibilityLabel("More")
                }
                Button(role: .destructive) { confirmDelete = true } label: { Image(systemName: "trash") }
                    .buttonStyle(RoundButtonStyle(size: 38)).accessibilityLabel("Remove download")
            }
            if !ready {
                progress(downloads.fraction(record))
                HStack(spacing: 10) {
                    switch record.state {
                    case .failed: Button { downloads.retry(record.id) } label: { Label("Try again", systemImage: "arrow.clockwise") }.buttonStyle(ChipStyle(on: true))
                    case .paused: Button { downloads.resume(record.id) } label: { Label("Resume", systemImage: "play.fill") }.buttonStyle(ChipStyle(on: true))
                    case .verifying: EmptyView()
                    default: Button { downloads.pause(record.id) } label: { Label("Pause", systemImage: "pause.fill") }.buttonStyle(ChipStyle())
                    }
                    if let hold = downloads.holds[record.id], hold != .offline {
                        Button { downloads.downloadNow(record.id) } label: { Label("Download now", systemImage: "arrow.down") }.buttonStyle(ChipStyle())
                    }
                }
            }
        }
        .card(theme, padding: 14)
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
