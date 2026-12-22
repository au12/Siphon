import SwiftUI
import SiphonCore

/// Menu entries that put a movie or episode in the queue.
struct QueueMenuItems: View {
    var item: PlexMetadata
    @Environment(AppModel.self) private var app

    var body: some View {
        Button { app.addToQueue(item, next: true) } label: { Label("Play next", systemImage: "text.line.first.and.arrowtriangle.forward") }
        Button { app.addToQueue(item) } label: { Label("Add to queue", systemImage: "text.badge.plus") }
    }
}

/// The queue, a place of its own: what plays next, in order. The same list offline, where the titles that aren't on this
/// device are greyed out and keep their places.
struct QueueView: View {
    @State private var queue = PlayQueue.shared
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    @State private var confirmClear = false
    @State private var sheetItems: [PlexMetadata]?
    @State private var fetching = false

    var body: some View {
        Group { if queue.isEmpty { empty } else { list } }
            .screenBackground(theme)
            .navigationTitle("Queue")
            .confirmationDialog("Clear the queue?", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("Clear \(queue.items.count) titles", role: .destructive) { queue.clear() }
            } message: { Text("Downloads stay where they are.") }
            .sheet(item: Binding(get: { sheetItems.map(ItemBatch.init) }, set: { sheetItems = $0?.items })) { QualitySheet(items: $0.items) }
    }

    private var empty: some View {
        ScrollView {
            EmptyState(icon: "list.bullet", title: "Line up what to watch",
                       message: "Choose Queue on any movie, episode, season or show. It all plays in order here, and downloaded titles play without a connection.",
                       button: "Browse your library") { app.openTab = "library" }
                .padding(.top, 40)
        }
    }

    private var list: some View {
        let here = queue.items.filter { downloads.marks.items[DownloadRecord.makeId(serverId: $0.serverId, ratingKey: $0.ratingKey)] == .ready }.count
        let missing = queue.items.filter { downloads.marks.items[DownloadRecord.makeId(serverId: $0.serverId, ratingKey: $0.ratingKey)] == nil && $0.serverId == session.server?.id }
        return List {
            Section {
                VStack(alignment: .leading, spacing: 14) {
                    Text(summary(here)).font(.ui(.subheadline)).foregroundStyle(theme.text2)
                    HStack(spacing: 10) {
                        Button { app.playQueue() } label: { Label("Play", systemImage: "play.fill") }.buttonStyle(PrimaryButtonStyle(wide: Device.isPhone))
                            .disabled(queue.next(for: app) == nil)
                        Button { withAnimation { queue.shuffle() } } label: { Label("Shuffle", systemImage: "shuffle") }.buttonStyle(SecondaryButtonStyle()).disabled(queue.items.count < 2)
                        Button { confirmClear = true } label: { Label("Clear", systemImage: "xmark").labelStyle(.titleOnly) }.buttonStyle(SecondaryButtonStyle())
                    }
                    if session.isOnline && session.downloadsAllowed && !missing.isEmpty {
                        Button { Task { await downloadMissing(missing) } } label: {
                            HStack(spacing: 10) {
                                if fetching { ProgressView().controlSize(.small) } else { Image(systemName: "arrow.down.to.line").foregroundStyle(theme.accent) }
                                Text("Download \(missing.count == 1 ? "the 1 title that isn't" : "the \(missing.count) titles that aren't") on this \(Device.model)")
                                    .font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text).multilineTextAlignment(.leading)
                                Spacer(minLength: 0)
                                Image(systemName: "chevron.right").font(.system(size: 11, weight: .bold)).foregroundStyle(theme.text3)
                            }
                            .card(theme, padding: 13)
                        }
                        .buttonStyle(PressStyle()).disabled(fetching)
                    }
                }
                .padding(.vertical, 6)
            }
            .listRowBackground(Color.clear).listRowSeparator(.hidden)
            .listRowInsets(EdgeInsets(top: 4, leading: Screen.listMargin, bottom: 4, trailing: Screen.listMargin))
            .moveDisabled(true)

            Section {
                ForEach(queue.items) { item in
                    row(item)
                        .listRowBackground(theme.surface).listRowSeparatorTint(theme.line)
                        .contextMenu {
                            if app.canPlay(item) { Button { queue.remove(item); app.play(item) } label: { Label("Play now", systemImage: "play.fill") } }
                            Button { queue.add([item], next: true) } label: { Label("Move to the top", systemImage: "arrow.up.to.line") }
                            Button(role: .destructive) { queue.remove(item) } label: { Label("Remove from queue", systemImage: "xmark") }
                        }
                }
                .onMove { queue.move(from: $0, to: $1) }
            } header: { Text("Up next · drag to reorder").font(.ui(.footnote)).foregroundStyle(theme.text3).textCase(nil) }
        }
        .listStyle(.inset)
        #if os(iOS)
        // Always in editing mode, for the drag handles.
        .environment(\.editMode, .constant(.active))
        #endif
    }

    private func summary(_ here: Int) -> String {
        let n = queue.items.count, time = queue.items.reduce(Int64(0)) { $0 + ($1.durationMs ?? 0) }
        return ["\(n) title\(n == 1 ? "" : "s")", time > 0 ? Format.duration(ms: time) : nil,
                here == n ? "all on this \(Device.model)" : "\(here) on this \(Device.model)"].compactMap { $0 }.joined(separator: " · ")
    }

    private func row(_ item: QueueItem) -> some View {
        let near = app.canPlay(item)
        let mark = downloads.marks.items[DownloadRecord.makeId(serverId: item.serverId, ratingKey: item.ratingKey)]
        return HStack(spacing: 12) {
            Button { queue.remove(item); app.play(item) } label: {
                HStack(spacing: 12) {
                    QueueThumb(item: item).frame(width: Device.isPhone ? 92 : 124)
                        .overlay { if near { Image(systemName: "play.fill").font(.system(size: 13, weight: .bold)).foregroundStyle(.white).padding(9).background(.black.opacity(0.55), in: Circle()) } }
                    VStack(alignment: .leading, spacing: 3) {
                        Text(item.type == "episode" ? (item.showTitle ?? item.title) : item.title)
                            .font(.ui(.subheadline).weight(.semibold)).foregroundStyle(near ? theme.text : theme.text3).lineLimit(1)
                        Text(item.detail).font(.ui(.caption)).foregroundStyle(near ? theme.text2 : theme.text3).lineLimit(1)
                        Text(place(mark, near: near)).font(.ui(.caption)).foregroundStyle(mark == .ready ? theme.success : theme.text3).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.borderless).disabled(!near)
            .accessibilityLabel("Play \(item.displayTitle)")
            Button { withAnimation { queue.remove(item) } } label: { Image(systemName: "xmark").font(.system(size: 13, weight: .semibold)).foregroundStyle(theme.text3).frame(width: 36, height: 44).contentShape(Rectangle()) }
                .buttonStyle(.borderless).accessibilityLabel("Remove \(item.displayTitle) from the queue")
        }
        .padding(.vertical, 3)
    }

    private func place(_ mark: DeviceMarks.Mark?, near: Bool) -> String {
        switch mark {
        case .ready: return "On this \(Device.model)"
        case .working: return near ? "Downloading · streams until then" : "Downloading"
        case .paused: return near ? "Download paused · streams" : "Download paused"
        case .failed, nil: return near ? "Streams from \(session.server?.name ?? "the server")" : "Not on this \(Device.model)"
        }
    }

    private func downloadMissing(_ missing: [QueueItem]) async {
        guard let client = session.client else { return }
        fetching = true
        defer { fetching = false }
        do { sheetItems = try await client.metadata(missing.map(\.ratingKey)) } catch { app.show(error.localizedDescription) }
    }
}
