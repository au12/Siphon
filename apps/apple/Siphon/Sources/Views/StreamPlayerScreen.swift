import SwiftUI
import SiphonCore

/// Full-screen playback straight from the server: the file itself when it plays here, the server's transcoder
/// otherwise, with the quality switchable while watching.
struct StreamPlayerScreen: View {
    var request: StreamRequest
    @Environment(AppModel.self) private var app
    @Environment(Preferences.self) private var prefs
    @Environment(\.scenePhase) private var phase
    @Environment(\.theme) private var theme
    @State private var model: PlayerModel?
    @State private var reporter: StreamReporter?
    @State private var current: StreamRequest?
    @State private var stage = "Starting…"
    @State private var error: String?
    /// Runs the start that failed again.
    @State private var failed: (() -> Void)?
    /// Keeps the screen on while there's no player to do it.
    @State private var hold = NSObject()
    @State private var next: PlexMetadata?
    @State private var findingSubtitles = false
    @State private var loading: Task<Void, Never>?
    @State private var queue = PlayQueue.shared

    private var active: StreamRequest { current ?? request }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let model {
                PlayerSurface(model: model, next: upNext, onClose: close, onNext: playNext, onReopen: { restart(engine: $0) },
                              stream: model.item.stream.map { s in
                                  StreamControls(quality: s.quality, detail: detail(s), change: { q in restart(quality: q) })
                              },
                              onFindSubtitles: { findingSubtitles = true })
                    .id(model.id)
            } else if let error {
                VStack(spacing: 14) {
                    Image(systemName: "exclamationmark.triangle").font(.ui(.largeTitle)).foregroundStyle(theme.danger)
                    Text(error).foregroundStyle(.white).multilineTextAlignment(.center)
                    if let failed { Button("Try again") { failed() }.buttonStyle(PrimaryButtonStyle()).frame(width: 200) }
                    Button("Close") { close() }.buttonStyle(SecondaryButtonStyle())
                }
                .padding(30).frame(maxWidth: 460)
            } else {
                VStack(spacing: 16) {
                    BrandMark(size: 54)
                    Text(active.title).font(.ui(.headline)).foregroundStyle(.white).multilineTextAlignment(.center)
                    HStack(spacing: 8) {
                        ProgressView().tint(.white)
                        Text(stage).font(.ui(.subheadline)).foregroundStyle(.white.opacity(0.75))
                    }
                    Button("Cancel") { close() }.buttonStyle(SecondaryButtonStyle()).padding(.top, 8)
                }
                .padding(30)
            }
        }
        .task { if model == nil && loading == nil { start(active, quality: active.quality, offsetMs: nil) } }
        .onDisappear { teardown() }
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

    private func detail(_ s: StreamContext) -> String {
        let quality = Spec.streamQuality(s.quality)?.name ?? s.quality
        return s.isTranscode ? "Converting on the server · \(quality)" : "Playing the original from the server"
    }

    /// What a new stream of the same title keeps from the one before it.
    private struct Again {
        var engine: String?
        var tracks: ServerTracks?
        var carry: PlayerCarry?
    }

    private func start(_ req: StreamRequest, quality: String?, offsetMs: Int64?, again: Again = Again()) {
        loading?.cancel()
        error = nil
        failed = nil
        // Connecting and converting can take longer than the screen stays on by itself.
        DisplayAwake.set(true, for: hold)
        loading = Task {
            do {
                let (item, picked) = try await StreamPreparer.prepare(req, quality: quality, offsetMs: offsetMs, tracks: again.tracks) { s in
                    if !Task.isCancelled { stage = s }
                }
                guard let context = item.stream else { return }
                let reporter = StreamReporter(context: context)
                guard !Task.isCancelled else {
                    // Closed while the server was getting ready: it mustn't go on converting for nobody.
                    reporter.stop(ms: offsetMs ?? 0, durationMs: item.source.durationMs)
                    return
                }
                let engine = item.urls.count > 1 ? "mpv" : again.engine ?? picked
                let m = PlayerModel(item: item, engine: engine, carry: again.carry) { ms, duration, paused in
                    reporter.progress(ms: ms, durationMs: duration, paused: paused)
                }
                m.onTranscodeSeek = { t in restart(at: t) }
                m.onServerTracks = { tracks, carry in restart(tracks: tracks, carry: carry) }
                m.onFallback = {
                    Log.info("The built-in player gave up on the stream, so mpv takes over")
                    restart(engine: "mpv")
                }
                self.reporter = reporter
                model = m
                m.start(style: prefs.subtitleStyle)
                DisplayAwake.set(false, for: hold)
                if prefs.autoplayNext, next == nil {
                    let following = await following(req, client: context.client)
                    if !Task.isCancelled { next = following }
                }
            } catch {
                guard !Task.isCancelled, !(error is CancellationError) else { return }
                DisplayAwake.set(false, for: hold)
                self.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
                failed = { start(req, quality: quality, offsetMs: offsetMs, again: again) }
                Log.error("Streaming \(req.title) failed: \(self.error ?? "")")
            }
        }
    }

    /// What the server has after this title: the next in its own list, or the next episode.
    private func following(_ req: StreamRequest, client: PlexServerClient) async -> PlexMetadata? {
        if let i = req.queue.firstIndex(of: req.ratingKey) {
            return i + 1 < req.queue.count ? try? await client.metadata(req.queue[i + 1]) : nil
        }
        guard req.queue.isEmpty, let meta = try? await client.metadata(req.ratingKey) else { return nil }
        return await StreamPreparer.nextEpisode(after: meta, client: client)
    }

    /// The same title from where the person was: another quality, player or audio track, or a seek in a conversion.
    private func restart(quality: String? = nil, at seconds: Double? = nil, engine: String? = nil, tracks: ServerTracks? = nil, carry: PlayerCarry? = nil) {
        guard let old = model, let context = old.item.stream else { return }
        let again = Again(engine: engine ?? (quality == nil ? old.engine : nil), tracks: tracks ?? (context.isTranscode ? context.tracks : nil),
                          carry: carry ?? old.carry())
        let ms = Int64((seconds ?? old.now) * 1000)
        stopCurrent()
        stage = "Switching…"
        start(active, quality: quality ?? context.quality, offsetMs: ms, again: again)
    }

    private func stopCurrent() {
        if let model {
            let ms = Int64(model.now * 1000), duration = Int64(model.duration * 1000)
            model.close()
            reporter?.stop(ms: ms, durationMs: duration)
        }
        model = nil
        reporter = nil
    }

    private func teardown() {
        loading?.cancel()
        DisplayAwake.set(false, for: hold)
        stopCurrent()
    }

    private func close() {
        WatchTogether.shared.stop()
        teardown()
        app.streaming = nil
        // Give the server a moment to take in where this stopped, then show it.
        Task { try? await Task.sleep(nanoseconds: 800_000_000); app.libraryVersion += 1 }
    }

    /// The playback queue comes first, unless this stream is playing its own list (a playlist or collection).
    private var usesQueue: Bool { active.queue.isEmpty && queue.next(for: app) != nil }
    private var upNext: UpNext? { usesQueue ? queue.next(for: app).map(UpNext.init(queued:)) : next.map(UpNext.init(item:)) }

    private func playNext() {
        if usesQueue, let q = queue.take(for: app) {
            if let r = app.downloads.record(serverId: q.serverId, ratingKey: q.ratingKey), r.state == .ready {
                teardown()
                app.play(q)
                return
            }
            teardown()
            self.next = nil
            let req = StreamRequest(serverId: q.serverId, ratingKey: q.ratingKey, title: q.displayTitle)
            current = req
            start(req, quality: nil, offsetMs: 0)
            return
        }
        guard let next else { return }
        teardown()
        self.next = nil
        var req = active
        req.ratingKey = next.ratingKey
        req.title = next.episodeLabel.map { "\(next.grandparentTitle ?? "") · \($0)" } ?? next.title
        current = req
        start(req, quality: nil, offsetMs: 0)
    }
}
