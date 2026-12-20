import SwiftUI
import SiphonCore

/// Menu entries that put a movie or episode in the queue.
struct QueueMenuItems: View {
    var item: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session

    var body: some View {
        Button { queue(next: true) } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
        Button { queue(next: false) } label: { Label("Add to Queue", systemImage: "text.badge.plus") }
    }

    private func queue(next: Bool) {
        Task {
            let n = await PlayQueue.shared.add(item, scope: .items, next: next, session: session)
            if n > 0 { app.show(next ? "Plays next" : "Added to the queue") }
        }
    }
}

/// Queue a season or a whole show, in order or shuffled.
struct SeasonQueueMenu: View {
    var season: PlexMetadata?
    var show: PlexMetadata
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme

    var body: some View {
        Menu {
            if let season {
                Section(season.title) {
                    Button { run(season, .season) } label: { Label("Add Season to Queue", systemImage: "text.badge.plus") }
                    Button { run(season, .season, next: true) } label: { Label("Play Season Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                    Button { run(season, .season, shuffle: true) } label: { Label("Shuffle Season", systemImage: "shuffle") }
                }
            }
            Section(show.type == "season" ? (show.parentTitle ?? "Show") : show.title) {
                Button { run(show, .show) } label: { Label("Add Show to Queue", systemImage: "text.badge.plus") }
                Button { run(show, .show, shuffle: true) } label: { Label("Shuffle Show", systemImage: "shuffle") }
            }
        } label: {
            Label("Queue", systemImage: "list.bullet")
        }
        .buttonStyle(SecondaryButtonStyle())
    }

    private func run(_ m: PlexMetadata, _ scope: PlayQueue.Scope, shuffle: Bool = false, next: Bool = false) {
        Task {
            let n = await PlayQueue.shared.add(m, scope: scope, shuffle: shuffle, next: next, session: session)
            app.show(n == 0 ? "Couldn't load the episodes" : "\(shuffle ? "Shuffled" : "Added") \(n) episode\(n == 1 ? "" : "s")\(next ? " to play next" : "")")
        }
    }
}

/// A link to the queue, shown at the top of Downloads when anything is waiting.
struct PlayQueueCard: View {
    @State private var queue = PlayQueue.shared
    @Environment(AppModel.self) private var app
    @Environment(\.theme) private var theme

    var body: some View {
        if !queue.isEmpty {
            NavigationLink { PlayQueueView() } label: {
                HStack(spacing: 12) {
                    Image(systemName: "list.bullet").font(.ui(.headline)).foregroundStyle(theme.accent).frame(width: 28)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Queue").font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text)
                        Text("\(queue.items.count) waiting · next: \(queue.items[0].displayTitle)").font(.ui(.caption)).foregroundStyle(theme.text2).lineLimit(1)
                    }
                    Spacer()
                    Button { app.playQueue() } label: { Image(systemName: "play.fill") }
                        .buttonStyle(PrimaryButtonStyle()).frame(width: 56)
                        .accessibilityLabel("Play the queue")
                }
                .card(theme, padding: 12)
            }
            .buttonStyle(.plain)
        }
    }
}

/// What plays next, in order: drag to reorder, swipe to remove, shuffle or clear.
struct PlayQueueView: View {
    @State private var queue = PlayQueue.shared
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var confirmClear = false

    var body: some View {
        List {
            if queue.isEmpty {
                Text("Nothing in the queue. Use Add to Queue or Play Next on a movie, episode, season or show.")
                    .foregroundStyle(theme.text2)
                    .listRowBackground(theme.surface)
            }
            ForEach(queue.items) { item in
                row(item)
                    .listRowBackground(theme.surface)
                    .contextMenu {
                        Button { queue.remove(item); app.play(item) } label: { Label("Play Now", systemImage: "play.fill") }
                        Button(role: .destructive) { queue.remove(item) } label: { Label("Remove", systemImage: "trash") }
                    }
            }
            .onMove { queue.move(from: $0, to: $1) }
            .onDelete { queue.remove(at: $0) }
        }
        .scrollContentBackground(.hidden)
        .background(theme.bg.ignoresSafeArea())
        .navigationTitle("Queue")
        .inlineTitle()
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button { app.playQueue() } label: { Label("Play", systemImage: "play.fill") }.disabled(queue.isEmpty)
                Button { queue.shuffle() } label: { Label("Shuffle", systemImage: "shuffle") }.disabled(queue.items.count < 2)
                Button(role: .destructive) { confirmClear = true } label: { Label("Clear", systemImage: "trash") }.disabled(queue.isEmpty)
            }
            #if os(iOS)
            ToolbarItem(placement: .topBarLeading) { EditButton().disabled(queue.isEmpty) }
            #endif
        }
        .confirmationDialog("Clear the queue?", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("Clear \(queue.items.count) items", role: .destructive) { queue.clear() }
        }
    }

    private func row(_ item: QueueItem) -> some View {
        let record = downloads.record(serverId: item.serverId, ratingKey: item.ratingKey)
        let local = record?.state == .ready
        return HStack(spacing: 12) {
            PosterView(request: local ? nil : session.imageRequest(item.thumb, width: 240, height: 136),
                       file: record?.posterFile.map { downloads.directory(record!).appendingPathComponent($0) },
                       title: item.title, ratio: 16 / 9, corner: 6)
                .frame(width: 84)
            VStack(alignment: .leading, spacing: 3) {
                Text(item.type == "episode" ? (item.showTitle ?? item.title) : item.title)
                    .font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).lineLimit(1)
                Text([item.episodeLabel, item.type == "episode" ? item.title : nil, item.durationMs.map { Format.duration(ms: $0) }]
                    .compactMap { $0 }.joined(separator: " · "))
                    .font(.ui(.caption)).foregroundStyle(theme.text2).lineLimit(1)
                Label(local ? "Downloaded" : "Streams from the server", systemImage: local ? "arrow.down.circle.fill" : "antenna.radiowaves.left.and.right")
                    .font(.ui(.caption2)).foregroundStyle(local ? theme.accent : theme.text3)
            }
        }
        .padding(.vertical, 2)
    }
}
