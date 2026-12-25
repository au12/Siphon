import SwiftUI
import AVKit
import SiphonCore

/// Full-screen playback of a download, with Siphon's own controls on either player.
struct PlayerScreen: View {
    @State var record: DownloadRecord
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(Preferences.self) private var prefs
    @Environment(\.scenePhase) private var phase
    @State private var model: PlayerModel?
    @State private var queue = PlayQueue.shared
    @State private var findingSubtitles = false

    /// The playback queue comes first, then the next downloaded episode.
    private var upNext: UpNext? {
        if let q = queue.next(for: app) { return UpNext(queued: q) }
        return downloads.nextEpisode(after: record).map(UpNext.init(record:))
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let model {
                PlayerSurface(model: model, next: upNext, onClose: close, onNext: playNext, onReopen: reopen,
                              onFindSubtitles: app.session.isOnline ? { findingSubtitles = true } : nil)
                    .id(model.id)
            }
        }
        .onAppear { if model == nil { open() } }
        .onDisappear(perform: shut)
        .onChange(of: phase) { _, p in
            if p == .background { model?.appDidEnterBackground(); model?.saveProgress(force: true) }
            if p == .active { model?.appWillEnterForeground() }
        }
        .sheet(isPresented: $findingSubtitles) {
            if let model { SubtitleSearchView(model: model) }
        }
        #if os(iOS)
        .persistentSystemOverlays(.hidden)
        .statusBarHidden()
        #endif
    }

    /// Opens `record`: from its resume point, or from `startAt` when the other player takes over.
    private func open(engine: String? = nil, startAt: Double? = nil, carry: PlayerCarry? = nil) {
        model?.close()
        // The copy in the library has the newest resume point.
        let r = downloads.record(record.id) ?? record
        let dir = downloads.directory(r)
        var item = PlaybackItem(record: r, files: r.parts.map { downloads.fileURL(r, part: $0.index) },
                                subtitles: r.subtitles.map { SubtitleFile(sub: $0, url: dir.appendingPathComponent($0.fileName)) })
        item.artworkFile = r.posterFile.map { dir.appendingPathComponent($0) }
        item.previewsFile = dir.appendingPathComponent(DownloadManager.previewsFile)
        let engine = engine ?? (prefs.engine == "auto" ? r.engine : (r.parts.count > 1 ? "mpv" : prefs.engine))
        let id = r.id
        let m = PlayerModel(item: item, engine: engine, startAt: startAt, carry: carry) { ms, duration, _ in
            AppModel.shared.downloads.saveProgress(id, ms: ms, durationMs: duration)
        }
        m.preferSubtitles = Demo.server != nil && UserDefaults.standard.bool(forKey: "demoSubs")
        m.onFallback = { [weak m] in
            Log.info("The built-in player gave up, so mpv takes over")
            if let m { open(engine: "mpv", startAt: m.now, carry: m.carry()) }
        }
        app.playingId = id
        model = m
        m.start(style: prefs.subtitleStyle)
        Log.info("Playing \(r.displayTitle) in \(engine)")
        Task { await downloads.savePreviews(r) }
    }

    /// The same title again in either player, from where it is: a second try, or a change of player.
    private func reopen(engine: String) { open(engine: engine, startAt: model?.now, carry: model?.carry()) }

    private func shut() {
        model?.close()
        model = nil
        if app.playingId == record.id { app.playingId = nil }
    }

    private func close() {
        WatchTogether.shared.stop()
        shut()
        app.playing = nil
        Task {
            await downloads.syncWatchState()
            await app.rules.refresh(force: true, reason: "player closed")
            app.libraryVersion += 1
        }
    }

    private func playNext() {
        if let q = queue.take(for: app) {
            if let r = downloads.record(serverId: q.serverId, ratingKey: q.ratingKey), r.state == .ready {
                record = r
                open()
            } else {
                shut()
                app.play(q)
            }
            return
        }
        guard let next = downloads.nextEpisode(after: record) else { return }
        record = next
        open()
    }
}

/// What plays after this: the next downloaded episode, or the next item of a stream's queue.
struct UpNext {
    var title: String
    var label: String?
    init(record: DownloadRecord) { title = record.title; label = record.episodeLabel }
    init(item: PlexMetadata) { title = item.title; label = item.episodeLabel }
    init(queued: QueueItem) { title = queued.type == "episode" ? (queued.showTitle ?? queued.title) : queued.title; label = queued.episodeLabel }
}

/// For streams: the quality in use and how to change it.
struct StreamControls {
    var quality: String
    var detail: String
    var change: (String) -> Void
}

struct PlayerButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.foregroundStyle(.white)
            .frame(width: 40, height: 40)
            .background(.white.opacity(configuration.isPressed ? 0.28 : 0.14), in: Circle())
    }
}

#if os(iOS)
struct MPVSurface: UIViewRepresentable {
    var host: MPVHostView
    func makeUIView(context: Context) -> MPVHostView { host }
    func updateUIView(_ view: MPVHostView, context: Context) {}
}

final class PlayerLayerHost: UIView {
    var playerLayer: AVPlayerLayer? {
        didSet {
            oldValue?.removeFromSuperlayer()
            if let playerLayer { layer.addSublayer(playerLayer) }
            setNeedsLayout()
        }
    }
    override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin(); CATransaction.setDisableActions(true)
        playerLayer?.frame = bounds
        CATransaction.commit()
    }
}

struct PlayerLayerView: UIViewRepresentable {
    var layer: AVPlayerLayer
    var scaling: VideoScaling
    func makeUIView(context: Context) -> PlayerLayerHost {
        let v = PlayerLayerHost()
        v.backgroundColor = .black
        v.playerLayer = layer
        return v
    }
    func updateUIView(_ view: PlayerLayerHost, context: Context) {
        layer.videoGravity = scaling.videoGravity
    }
}

struct RoutePicker: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let v = AVRoutePickerView()
        v.tintColor = .white
        v.prioritizesVideoDevices = true
        return v
    }
    func updateUIView(_ view: AVRoutePickerView, context: Context) {}
}
#else
struct MPVSurface: NSViewRepresentable {
    var host: MPVHostView
    func makeNSView(context: Context) -> MPVHostView { host }
    func updateNSView(_ view: MPVHostView, context: Context) {}
}

final class PlayerLayerHost: NSView {
    var playerLayer: AVPlayerLayer? {
        didSet {
            wantsLayer = true
            oldValue?.removeFromSuperlayer()
            if let playerLayer { layer?.addSublayer(playerLayer) }
            needsLayout = true
        }
    }
    override func layout() {
        super.layout()
        CATransaction.begin(); CATransaction.setDisableActions(true)
        playerLayer?.frame = bounds
        CATransaction.commit()
    }
}

struct PlayerLayerView: NSViewRepresentable {
    var layer: AVPlayerLayer
    var scaling: VideoScaling
    func makeNSView(context: Context) -> PlayerLayerHost {
        let v = PlayerLayerHost()
        v.wantsLayer = true
        v.layer?.backgroundColor = NSColor.black.cgColor
        v.playerLayer = layer
        return v
    }
    func updateNSView(_ view: PlayerLayerHost, context: Context) {
        layer.videoGravity = scaling.videoGravity
    }
}
#endif
