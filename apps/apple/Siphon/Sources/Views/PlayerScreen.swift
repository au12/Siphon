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

    /// The playback queue comes first, then the next downloaded episode.
    private var upNext: UpNext? {
        if let q = queue.next(for: app) { return UpNext(queued: q) }
        return downloads.nextEpisode(after: record).map(UpNext.init(record:))
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let model {
                PlayerSurface(model: model, next: upNext, onClose: close, onNext: playNext)
                    .id(model.item.id)
            }
        }
        .onAppear { makeModel() }
        .onDisappear { model?.close(); model = nil }
        .onChange(of: phase) { _, p in
            if p == .background { model?.appDidEnterBackground(); model?.saveProgress(force: true) }
            if p == .active { model?.appWillEnterForeground() }
        }
        #if os(iOS)
        .persistentSystemOverlays(.hidden)
        .statusBarHidden()
        #endif
    }

    private func makeModel() {
        guard model == nil else { return }
        let files = record.parts.map { downloads.fileURL(record, part: $0.index) }
        let subs = record.subtitles.map { ($0, downloads.directory(record).appendingPathComponent($0.fileName)) }
        let engine = prefs.engine == "auto" ? record.engine : (record.parts.count > 1 ? "mpv" : prefs.engine)
        let id = record.id
        let m = PlayerModel(record: record, files: files, subtitles: subs, engine: engine) { ms, duration in
            Task { @MainActor in AppModel.shared.downloads.saveProgress(id, ms: ms, durationMs: duration) }
        }
        model = m
        m.preferSubtitles = Demo.server != nil && UserDefaults.standard.bool(forKey: "demoSubs")
        m.start(style: prefs.subtitleStyle)
        Log.info("Playing \(record.displayTitle) in \(engine)")
    }

    private func close() {
        WatchTogether.shared.stop()
        model?.close()
        model = nil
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
                model?.close()
                model = nil
                record = r
                makeModel()
            } else {
                app.play(q)
            }
            return
        }
        guard let next = downloads.nextEpisode(after: record) else { return }
        model?.close()
        model = nil
        record = next
        makeModel()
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

struct PlayerSurface: View {
    var model: PlayerModel
    var next: UpNext?
    var onClose: () -> Void
    var onNext: () -> Void
    var stream: StreamControls? = nil
    var onFindSubtitles: (() -> Void)? = nil
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @State private var controls = true
    @State private var lastInteraction = Date()
    @State private var scrubbing: Double?
    @State private var scrubRange: ClosedRange<Double>?
    /// Where the timeline was let go, shown until the player reports a position near it (at most 3 s).
    @State private var landing: Double?
    @State private var flash: String?
    @State private var countdown: Int?
    @State private var together = WatchTogether.shared
    /// The play queue always moves on; otherwise Settings decides whether the next episode plays by itself.
    private var autoNext: Bool { prefs.autoplayNext || !PlayQueue.shared.isEmpty }

    var body: some View {
        ZStack {
            video.ignoresSafeArea()
                .contentShape(Rectangle())
                // Pinch out to fill the screen, pinch in to see the whole picture (as in Plex).
                .simultaneousGesture(MagnifyGesture().onEnded { v in
                    if v.magnification > 1.12, model.scaling == .fit { setScaling(.fill) }
                    else if v.magnification < 0.9, model.scaling != .fit { setScaling(.fit) }
                })
                .onTapGesture(count: 2, coordinateSpace: .local) { location in doubleTap(location) }
                .onTapGesture { toggleControls() }
            if model.engine == "native" && model.overlayCues != nil { SubtitleOverlay(model: model).ignoresSafeArea() }
            if model.buffering && !model.paused { ProgressView().controlSize(.large).tint(.white) }
            if let flash {
                Image(systemName: flash).font(.system(size: 44, weight: .semibold)).foregroundStyle(.white.opacity(0.9))
                    .padding(26).background(.black.opacity(0.35), in: Circle()).transition(.scale.combined(with: .opacity))
            }
            if controls || model.paused { overlay.transition(.opacity) }
            skipAndNext
            if let error = model.error {
                VStack(spacing: 14) {
                    Image(systemName: "exclamationmark.triangle").font(.ui(.largeTitle)).foregroundStyle(theme.danger)
                    Text(error).foregroundStyle(.white).multilineTextAlignment(.center)
                    Button("Close", action: onClose).buttonStyle(PrimaryButtonStyle()).frame(width: 200)
                }
                .padding(30).background(.black.opacity(0.8), in: RoundedRectangle(cornerRadius: 20))
            }
        }
        .animation(.easeInOut(duration: 0.2), value: controls)
        .animation(.spring(duration: 0.3), value: flash)
        .task(id: lastInteraction) {
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            if !model.paused && scrubbing == nil { controls = false }
        }
        .onChange(of: model.ended) { _, ended in if ended { startCountdown() } }
        .task(id: ObjectIdentifier(model)) { together.attach(model) }
        #if os(macOS)
        .onHover { _ in poke() }
        .onKeyPress(.space) { model.togglePause(); return .handled }
        .onKeyPress(.leftArrow) { model.skip(-10); return .handled }
        .onKeyPress(.rightArrow) { model.skip(10); return .handled }
        .onKeyPress(.escape) { onClose(); return .handled }
        .focusable()
        #endif
    }

    @ViewBuilder private var video: some View {
        if model.engine == "native", let layer = model.avLayer {
            PlayerLayerView(layer: layer, scaling: model.scaling)
        } else {
            MPVSurface(host: model.host)
        }
    }

    private var overlay: some View {
        VStack(spacing: 0) {
            HStack(spacing: 14) {
                Button(action: onClose) { Image(systemName: "xmark").font(.ui(.headline)) }
                    .buttonStyle(PlayerButtonStyle()).accessibilityLabel("Close")
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.item.isEpisode ? (model.item.showTitle ?? model.item.title) : model.item.title)
                        .font(.ui(.headline)).foregroundStyle(.white).lineLimit(1)
                    if model.item.isEpisode {
                        Text([model.item.episodeLabel, model.item.title].compactMap { $0 }.joined(separator: " · "))
                            .font(.ui(.caption)).foregroundStyle(.white.opacity(0.75)).lineLimit(1)
                    } else if let stream {
                        Text(stream.detail).font(.ui(.caption)).foregroundStyle(.white.opacity(0.75)).lineLimit(1)
                    }
                    if together.isActive {
                        Label(togetherSummary, systemImage: "person.2.fill")
                            .font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.accent).lineLimit(1)
                    }
                }
                Spacer()
                if model.canPictureInPicture {
                    Button { model.togglePictureInPicture() } label: { Image(systemName: "pip.enter") }
                        .buttonStyle(PlayerButtonStyle()).accessibilityLabel("Picture in picture")
                }
                #if os(iOS)
                if model.engine == "native" { RoutePicker().frame(width: 40, height: 40) }
                #endif
                togetherMenu
                trackMenu
            }
            .padding(.horizontal, 18).padding(.top, 14)
            .background(LinearGradient(colors: [.black.opacity(0.65), .clear], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
            Spacer()
            HStack(spacing: 44) {
                Button { model.skip(-10); poke() } label: { Image(systemName: "gobackward.10").font(.system(size: 30)) }
                Button { model.togglePause(); poke() } label: {
                    Image(systemName: model.paused ? "play.fill" : "pause.fill").font(.system(size: 44))
                }
                Button { model.skip(10); poke() } label: { Image(systemName: "goforward.10").font(.system(size: 30)) }
            }
            .buttonStyle(.plain)
            .foregroundStyle(.white)
            Spacer()
            VStack(spacing: 6) {
                // The range is fixed while dragging, and after letting go the thumb stays where it was dropped until the
                // player gets there, so a late position or length report can't throw it elsewhere.
                Slider(value: Binding(get: { scrubbing ?? landing ?? model.position }, set: { scrubbing = $0; poke() }),
                       in: scrubRange ?? 0...max(1, model.duration)) { editing in
                    if editing {
                        scrubRange = 0...max(1, model.duration)
                    } else {
                        if let s = scrubbing { land(at: s) }
                        scrubbing = nil
                        scrubRange = nil
                    }
                }
                .tint(theme.accent)
                .accessibilityIdentifier("player-timeline")
                HStack {
                    Text(Format.clock(seconds: scrubbing ?? landing ?? model.position))
                        .accessibilityIdentifier("player-elapsed")
                    Spacer()
                    Menu {
                        ForEach(model.engine == "native" ? [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2] : [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3, 4], id: \.self) { s in
                            Button { model.setSpeed(s) } label: { if model.speed == s { Label("\(s.formatted())×", systemImage: "checkmark") } else { Text("\(s.formatted())×") } }
                        }
                    } label: { Text("\(model.speed.formatted())×").font(.ui(.caption).weight(.semibold)) }
                    Menu {
                        Picker("Picture", selection: Binding(get: { model.scaling }, set: { setScaling($0) })) {
                            ForEach(VideoScaling.allCases) { m in
                                Label { Text(m.label); Text(m.detail) } icon: { Image(systemName: m.icon) }.tag(m)
                            }
                        }
                    } label: { Image(systemName: model.scaling.icon) }
                        .accessibilityLabel("Picture: \(model.scaling.label)")
                        .accessibilityIdentifier("player-scaling")
                    Spacer()
                    Text("-" + Format.clock(seconds: max(0, model.duration - (scrubbing ?? model.position))))
                }
                .font(.ui(.caption).monospacedDigit()).foregroundStyle(.white.opacity(0.85))
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 22).padding(.bottom, 18).padding(.top, 30)
            .background(LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
        }
    }

    private var togetherSummary: String {
        switch together.role {
        case .hosting: together.people.isEmpty ? "Watch Together · waiting for others" : "Watching with " + together.people.joined(separator: ", ")
        case .joined(let host): "Watching with \(host)"
        case .off: ""
        }
    }

    /// Host or end Watch Together. Joining is in the app's Watch Together sheet, so a guest opens what the host plays.
    private var togetherMenu: some View {
        Menu {
            switch together.role {
            case .off:
                Button { together.startHosting(model.item, player: model) } label: { Label("Watch together", systemImage: "person.2") }
                Text("Others on this network open Watch Together in Siphon and join. Everyone needs this title downloaded or the server in reach.")
            case .hosting:
                if together.people.isEmpty { Text("Waiting for others to join") }
                ForEach(together.people, id: \.self) { Text($0) }
                Button(role: .destructive) { together.stop() } label: { Label("End Watch Together", systemImage: "xmark") }
            case .joined(let host):
                Text("Following \(host)")
                Button(role: .destructive) { together.stop() } label: { Label("Leave", systemImage: "xmark") }
            }
        } label: {
            Image(systemName: together.isActive ? "person.2.fill" : "person.2").font(.ui(.headline))
                .foregroundStyle(together.isActive ? theme.accent : .white)
                .frame(width: 40, height: 40).background(.white.opacity(0.14), in: Circle())
        }
        .accessibilityLabel("Watch together")
    }

    private var trackMenu: some View {
        Menu {
            if !model.audio.isEmpty {
                Section("Audio") {
                    ForEach(model.audio) { t in
                        Button { model.selectAudio(t.id) } label: { if t.selected { Label(t.title, systemImage: "checkmark") } else { Text(t.title) } }
                    }
                }
            }
            Section("Subtitles") {
                Button { model.selectSubtitle(nil) } label: {
                    if !model.subtitles.contains(where: \.selected) { Label("Off", systemImage: "checkmark") } else { Text("Off") }
                }
                ForEach(model.subtitles) { t in
                    Button { model.selectSubtitle(t.id) } label: { if t.selected { Label(t.title, systemImage: "checkmark") } else { Text(t.title) } }
                }
            }
            if let find = onFindSubtitles {
                Button { find() } label: { Label("Find subtitles…", systemImage: "magnifyingglass") }
            }
            if let stream {
                Section("Quality") {
                    ForEach(Spec.streaming) { q in
                        Button { stream.change(q.id) } label: {
                            if q.id == stream.quality { Label(q.name, systemImage: "checkmark") } else { Text(q.name) }
                        }
                    }
                }
            }
            Section("Subtitle timing · \(String(format: "%+.1f", Double(model.subtitleDelayMs) / 1000)) s") {
                Button { model.setSubtitleDelay(model.subtitleDelayMs - 500) } label: { Label("Earlier by 0.5 s", systemImage: "backward") }
                Button { model.setSubtitleDelay(model.subtitleDelayMs - 100) } label: { Label("Earlier by 0.1 s", systemImage: "backward.frame") }
                Button { model.setSubtitleDelay(model.subtitleDelayMs + 100) } label: { Label("Later by 0.1 s", systemImage: "forward.frame") }
                Button { model.setSubtitleDelay(model.subtitleDelayMs + 500) } label: { Label("Later by 0.5 s", systemImage: "forward") }
                if model.subtitleDelayMs != 0 { Button("Reset timing") { model.setSubtitleDelay(0) } }
            }
        } label: {
            Image(systemName: "captions.bubble").font(.ui(.headline)).foregroundStyle(.white)
                .frame(width: 40, height: 40).background(.white.opacity(0.14), in: Circle())
        }
        .accessibilityLabel("Audio and subtitles")
    }

    @ViewBuilder private var skipAndNext: some View {
        VStack {
            Spacer()
            HStack {
                Spacer()
                if let countdown, let next {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Up next · \(countdown)").font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.accentLight)
                        Text([next.label, next.title].compactMap { $0 }.joined(separator: " · ")).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(.white)
                        HStack {
                            Button("Play now", action: onNext).buttonStyle(PrimaryButtonStyle())
                            Button("Cancel") { self.countdown = nil }.buttonStyle(SecondaryButtonStyle())
                        }
                    }
                    .padding(16).frame(width: 300).background(.black.opacity(0.75), in: RoundedRectangle(cornerRadius: 16))
                } else if prefs.showSkipButtons, let marker = model.currentMarker {
                    Button {
                        if marker.type == "credits", next != nil, autoNext { onNext() } else { model.seek(to: Double(marker.endMs) / 1000) }
                    } label: {
                        Text(marker.type == "intro" ? "Skip intro" : (next != nil && autoNext ? "Next episode" : "Skip credits"))
                            .font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.onAccent)
                            .padding(.horizontal, 18).padding(.vertical, 11).background(theme.accent, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .transition(.move(edge: .trailing).combined(with: .opacity))
                }
            }
            .padding(.trailing, 24).padding(.bottom, controls ? 110 : 40)
        }
        .animation(.spring(duration: 0.35), value: model.currentMarker?.type)
    }

    private func poke() { controls = true; lastInteraction = Date() }

    private func toggleControls() {
        controls.toggle()
        if controls { lastInteraction = Date() }
    }

    private func land(at target: Double) {
        landing = target
        model.seek(to: target)
        Task { @MainActor in
            for _ in 0..<30 {
                try? await Task.sleep(nanoseconds: 100_000_000)
                if landing != target { return }
                if abs(model.position - target) < 2 { break }
            }
            if landing == target { landing = nil }
        }
    }

    /// Changes how the picture sits on screen and remembers it for the next video.
    private func setScaling(_ m: VideoScaling) {
        model.scaling = m
        prefs.videoScaling = m.rawValue
        showFlash(m.icon)
        poke()
    }

    private func doubleTap(_ location: CGPoint) {
        #if os(iOS)
        let width = UIScreen.main.bounds.width
        if location.x < width / 3 { model.skip(-10); showFlash("gobackward.10") }
        else if location.x > width * 2 / 3 { model.skip(10); showFlash("goforward.10") }
        else { model.togglePause(); showFlash(model.paused ? "pause.fill" : "play.fill") }
        #else
        model.togglePause()
        #endif
    }

    private func showFlash(_ symbol: String) {
        flash = symbol
        Task { try? await Task.sleep(nanoseconds: 600_000_000); if flash == symbol { flash = nil } }
    }

    private func startCountdown() {
        guard autoNext, next != nil else { return }
        countdown = 5
        Task {
            while let c = countdown, c > 0 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard countdown != nil else { return }
                countdown = c - 1
            }
            if countdown == 0 { countdown = nil; onNext() }
        }
    }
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
