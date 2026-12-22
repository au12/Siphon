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
    @State private var next: PlexMetadata?
    @State private var findingSubtitles = false
    @State private var loading: Task<Void, Never>?
    @State private var queue = PlayQueue.shared

    private var active: StreamRequest { current ?? request }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let model {
                PlayerSurface(model: model, next: upNext, onClose: close, onNext: playNext,
                              stream: model.item.stream.map { s in
                                  StreamControls(quality: s.quality, detail: detail(s), change: { q in restart(quality: q, at: model.position) })
                              },
                              onFindSubtitles: { findingSubtitles = true })
                    .id(model.item.id + (model.item.stream?.session ?? "") + (model.item.stream?.quality ?? ""))
            } else if let error {
                VStack(spacing: 14) {
                    Image(systemName: "exclamationmark.triangle").font(.ui(.largeTitle)).foregroundStyle(theme.danger)
                    Text(error).foregroundStyle(.white).multilineTextAlignment(.center)
                    Button("Close") { close() }.buttonStyle(PrimaryButtonStyle()).frame(width: 200)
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
        .task { start(active, quality: active.quality, offsetMs: nil) }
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

    private func start(_ req: StreamRequest, quality: String?, offsetMs: Int64?) {
        loading?.cancel()
        error = nil
        loading = Task {
            do {
                let (item, engine) = try await StreamPreparer.prepare(req, quality: quality, offsetMs: offsetMs) { s in stage = s }
                guard !Task.isCancelled, let context = item.stream else { return }
                let reporter = StreamReporter(context: context)
                let m = PlayerModel(item: item, engine: engine) { ms, duration, paused in reporter.progress(ms: ms, durationMs: duration, paused: paused) }
                m.onTranscodeSeek = { t in restart(quality: context.quality, at: t) }
                self.reporter = reporter
                model = m
                m.start(style: prefs.subtitleStyle)
                if prefs.autoplayNext {
                    if let i = req.queue.firstIndex(of: req.ratingKey), i + 1 < req.queue.count {
                        next = try? await context.client.metadata(req.queue[i + 1])
                    } else if req.queue.isEmpty, let meta = try? await context.client.metadata(req.ratingKey) {
                        next = await StreamPreparer.nextEpisode(after: meta, client: context.client)
                    } else {
                        next = nil
                    }
                }
            } catch is CancellationError {
            } catch {
                self.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
                Log.error("Streaming \(req.title) failed: \(self.error ?? "")")
            }
        }
    }

    /// Another quality, or a seek in a transcoded stream: a new stream from where the person was.
    private func restart(quality: String, at seconds: Double) {
        let ms = Int64(seconds * 1000)
        stopCurrent()
        stage = "Switching…"
        start(active, quality: quality, offsetMs: ms)
    }

    private func stopCurrent() {
        if let model {
            model.close()
            reporter?.stop(ms: Int64(model.position * 1000), durationMs: Int64(model.duration * 1000))
        }
        model = nil
        reporter = nil
    }

    private func teardown() {
        loading?.cancel()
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
