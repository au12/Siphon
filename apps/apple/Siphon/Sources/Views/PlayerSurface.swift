import SwiftUI
import SiphonCore

/// The picture and everything over it: controls, skip buttons, what plays next, errors.
struct PlayerSurface: View {
    var model: PlayerModel
    var next: UpNext?
    var onClose: () -> Void
    var onNext: () -> Void
    /// The same title in this or the other player, from where it is.
    var onReopen: (String) -> Void
    var stream: StreamControls? = nil
    var onFindSubtitles: (() -> Void)? = nil
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @State private var controls = true
    @State private var lastInteraction = Date()
    @State private var scrubbing: Double?
    @State private var flash: String?
    @State private var countdown: Int?
    @State private var stayedHere = false
    @State private var showInfo = false
    /// Controls locked against stray touches; a tap shows the button that unlocks them.
    @State private var locked = false
    @State private var together = WatchTogether.shared
    @State private var sleep = SleepTimer.shared
    @State private var size = CGSize.zero
    @State private var mouse = CGPoint.zero
    @State private var heldUntil = Date.distantPast
    @GestureState private var holding = false
    #if os(macOS)
    @FocusState private var focused: Bool
    #endif

    /// The play queue always moves on; otherwise Settings decides whether the next episode plays by itself.
    private var autoNext: Bool { prefs.autoplayNext || !PlayQueue.shared.isEmpty }
    /// A guest in Watch Together goes where the host goes.
    private var following: Bool { if case .joined = together.role { return true } else { return false } }
    private var visible: Bool { (controls || model.paused || scrubbing != nil) && !locked && model.error == nil }

    var body: some View {
        ZStack {
            picture
            if model.engine == "native" && model.overlayCues != nil { SubtitleOverlay(model: model).ignoresSafeArea() }
            if model.buffering && !model.paused || !model.hasPlayed, model.error == nil {
                ProgressView().controlSize(.large).tint(.white).allowsHitTesting(false)
            }
            if let flash {
                Image(systemName: flash).font(.system(size: 44, weight: .semibold)).foregroundStyle(.white.opacity(0.9))
                    .padding(26).background(.black.opacity(0.35), in: Circle()).transition(.scale.combined(with: .opacity))
                    .allowsHitTesting(false)
            }
            // Faded rather than removed: taking it away would close a menu that's open in it.
            overlay.opacity(visible ? 1 : 0).allowsHitTesting(visible).accessibilityHidden(!visible)
            if !locked { skipAndNext }
            if model.holdingFast { fastBadge }
            if locked && controls { unlockButton }
            if showInfo { PlaybackInfo(model: model) { showInfo = false } }
            if let error = model.error { problem(error) }
        }
        .onGeometryChange(for: CGSize.self) { $0.size } action: { size = $0 }
        .animation(.easeInOut(duration: 0.2), value: visible)
        .animation(.easeInOut(duration: 0.2), value: controls)
        .animation(.spring(duration: 0.3), value: flash)
        .task(id: HideKey(last: lastInteraction, paused: model.paused, scrubbing: scrubbing != nil)) {
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            guard !Task.isCancelled, !model.paused, scrubbing == nil, !holdsControls else { return }
            controls = false
            #if os(macOS)
            if NSApp.isActive { NSCursor.setHiddenUntilMouseMoves(true) }
            #endif
        }
        // Belongs to this view, so closing the player or going back from the end ends it.
        .task(id: model.ended) { await afterTheEnd() }
        .task(id: model.id) { together.attach(model) }
        .onChange(of: model.currentMarker, initial: true) { _, marker in skipByItself(marker) }
        .onChange(of: holding) { _, on in
            model.holdFast(on)
            if !on { heldUntil = Date() }
        }
        #if os(iOS)
        .background { KeyboardCommands(action: key) }
        .onAppear { TouchLog.start() }
        #else
        .focusable()
        .focusEffectDisabled()
        .focused($focused)
        .onAppear { focused = true }
        .onKeyPress(phases: [.down, .repeat]) { press in
            // Shortcuts with Command belong to the system and the menus.
            guard press.modifiers.isDisjoint(with: [.command, .control, .option]) else { return .ignored }
            return key(press.characters.lowercased(), press.key, press.modifiers.contains(.shift), press.phase == .repeat) ? .handled : .ignored
        }
        .onContinuousHover { hover in
            guard case .active(let at) = hover, abs(at.x - mouse.x) + abs(at.y - mouse.y) > 2 else { return }
            mouse = at
            if !controls || Date().timeIntervalSince(lastInteraction) > 0.5 { poke() }
        }
        #endif
    }

    /// VoiceOver and Switch Control move through the controls one by one, so for them the controls stay.
    private var holdsControls: Bool {
        #if os(iOS)
        if UIAccessibility.isVoiceOverRunning || UIAccessibility.isSwitchControlRunning { return true }
        #endif
        return Demo.server != nil && UserDefaults.standard.bool(forKey: "demoHoldControls")
    }

    private struct HideKey: Equatable { var last: Date; var paused: Bool; var scrubbing: Bool }

    // MARK: Picture

    private var picture: some View {
        video.ignoresSafeArea()
            .contentShape(Rectangle())
            // Pinch out to fill the screen, pinch in to see the whole picture (as in Plex).
            .simultaneousGesture(MagnifyGesture().onEnded { v in
                guard !locked else { return }
                if v.magnification > 1.12, model.scaling == .fit { setScaling(.fill) }
                else if v.magnification < 0.9, model.scaling != .fit { setScaling(.fit) }
            })
            #if os(iOS)
            // Hold a finger down for double speed.
            .simultaneousGesture(LongPressGesture(minimumDuration: 0.45).sequenced(before: DragGesture(minimumDistance: 0))
                .updating($holding) { value, state, _ in
                    if case .second(true, _) = value, !locked { state = true }
                })
            #endif
            .onTapGesture(count: 2, coordinateSpace: .local) { location in doubleTap(location) }
            .onTapGesture { toggleControls() }
    }

    @ViewBuilder private var video: some View {
        if model.engine == "native", let layer = model.avLayer {
            PlayerLayerView(layer: layer, scaling: model.scaling)
        } else {
            MPVSurface(host: model.host)
        }
    }

    // MARK: Controls

    private var overlay: some View {
        VStack(spacing: 0) {
            topBar
            Spacer()
            HStack(spacing: 44) {
                Button { model.skip(-10); poke() } label: { Image(systemName: "gobackward.10").font(.system(size: 30)).frame(width: 56, height: 56).contentShape(Rectangle()) }
                    .accessibilityLabel("Back 10 seconds")
                Button { model.togglePause(); poke() } label: {
                    Image(systemName: model.paused ? "play.fill" : "pause.fill").font(.system(size: 44)).frame(width: 68, height: 68).contentShape(Rectangle())
                }
                .accessibilityLabel(model.paused ? "Play" : "Pause")
                Button { model.skip(10); poke() } label: { Image(systemName: "goforward.10").font(.system(size: 30)).frame(width: 56, height: 56).contentShape(Rectangle()) }
                    .accessibilityLabel("Forward 10 seconds")
            }
            .buttonStyle(.plain)
            .foregroundStyle(.white)
            Spacer()
            VStack(spacing: 4) {
                PlayerTimeline(model: model, scrubbing: $scrubbing, poke: poke)
                HStack(spacing: 6) {
                    PlayerClock(model: model, scrubbing: scrubbing, remaining: false)
                    Spacer(minLength: 4)
                    bottomButtons
                    Spacer(minLength: 4)
                    PlayerClock(model: model, scrubbing: scrubbing, remaining: true)
                }
                .font(.ui(.caption).monospacedDigit()).foregroundStyle(.white.opacity(0.85))
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 22).padding(.bottom, 14).padding(.top, 30)
            .background(LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
        }
    }

    /// On a narrow screen the title gets a line of its own, so the buttons don't squeeze it away.
    private var narrow: Bool { size.width > 0 && size.width < 560 }

    private var topBar: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: narrow ? 10 : 14) {
                Button { Log.info("Close tapped"); onClose() } label: { Image(systemName: "xmark").font(.ui(.headline)) }
                    .buttonStyle(PlayerButtonStyle()).accessibilityLabel("Close")
                if !narrow { titles }
                Spacer(minLength: 0)
                if model.canPictureInPicture {
                    Button { model.togglePictureInPicture() } label: { Image(systemName: "pip.enter") }
                        .buttonStyle(PlayerButtonStyle()).accessibilityLabel("Picture in picture")
                }
                #if os(iOS)
                if model.engine == "native" { RoutePicker().frame(width: 40, height: 40) }
                #endif
                togetherMenu
                trackMenu
                moreMenu
            }
            if narrow { titles }
        }
        .padding(.horizontal, 18).padding(.top, 14).padding(.bottom, 10)
        .background(LinearGradient(colors: [.black.opacity(0.65), .clear], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
    }

    private var titles: some View {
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
            if let text = sleepSummary {
                Label(text, systemImage: "moon.zzz.fill")
                    .font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.accent).lineLimit(1)
            }
        }
    }

    @ViewBuilder private var bottomButtons: some View {
        Menu {
            ForEach(model.engine == "native" ? [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2] : [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3, 4], id: \.self) { s in
                choice("\(s.formatted())×", model.speed == s) { model.setSpeed(s) }
            }
        } label: { Text("\(model.speed.formatted())×").font(.ui(.caption).weight(.semibold)).playerIcon() }
            .accessibilityLabel("Speed: \(model.speed.formatted())×")
        Menu {
            Picker("Picture", selection: Binding(get: { model.scaling }, set: { setScaling($0) })) {
                ForEach(VideoScaling.allCases) { m in
                    Label { Text(m.label); Text(m.detail) } icon: { Image(systemName: m.icon) }.tag(m)
                }
            }
        } label: { Image(systemName: model.scaling.icon).playerIcon() }
            .accessibilityLabel("Picture: \(model.scaling.label)")
            .accessibilityIdentifier("player-scaling")
        if model.chapters.count > 1 { ChapterMenu(model: model) }
        if next != nil {
            Button(action: onNext) { Image(systemName: "forward.end.fill").playerIcon() }
                .accessibilityLabel("Next: \([next?.label, next?.title].compactMap { $0 }.joined(separator: " · "))")
        }
        #if os(macOS)
        Button { model.toggleMute() } label: {
            Image(systemName: model.muted || model.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill").playerIcon()
        }
        .accessibilityLabel(model.muted ? "Sound on" : "Mute")
        Slider(value: Binding(get: { model.muted ? 0 : model.volume }, set: { model.setVolume($0); poke() }), in: 0...1)
            .controlSize(.mini).tint(.white).frame(width: 80).accessibilityLabel("Volume")
        Button(action: toggleFullScreen) { Image(systemName: "arrow.up.left.and.arrow.down.right.square").playerIcon() }
            .accessibilityLabel("Full screen")
        #endif
    }

    private func choice(_ title: String, _ on: Bool, _ action: @escaping () -> Void) -> some View {
        Button { action(); poke() } label: { if on { Label(title, systemImage: "checkmark") } else { Text(title) } }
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
                ForEach(Array(together.people.enumerated()), id: \.offset) { Text($0.element) }
                Button(role: .destructive) { together.stop() } label: { Label("End Watch Together", systemImage: "xmark") }
            case .joined(let host):
                Text("Following \(host)")
                Button(role: .destructive) { together.stop() } label: { Label("Leave", systemImage: "xmark") }
            }
        } label: {
            menuIcon(together.isActive ? "person.2.fill" : "person.2", on: together.isActive)
        }
        .accessibilityLabel("Watch together")
    }

    private func menuIcon(_ symbol: String, on: Bool = false) -> some View {
        Image(systemName: symbol).font(.ui(.headline)).foregroundStyle(on ? theme.accent : .white)
            .frame(width: 40, height: 40).background(.white.opacity(0.14), in: Circle())
    }

    private var trackMenu: some View {
        Menu {
            if !model.audio.isEmpty {
                Section("Audio") {
                    ForEach(model.audio) { t in choice(t.title, t.selected) { model.selectAudio(t.id) } }
                }
            }
            Section("Subtitles") {
                choice("Off", !model.subtitles.contains(where: \.selected)) { model.selectSubtitle(nil) }
                ForEach(model.subtitles) { t in choice(t.title, t.selected) { model.selectSubtitle(t.id) } }
            }
            if let find = onFindSubtitles {
                Button { find() } label: { Label("Find subtitles…", systemImage: "magnifyingglass") }
            }
            if let stream {
                Section("Quality") {
                    ForEach(Spec.streaming) { q in choice(q.name, q.id == stream.quality) { stream.change(q.id) } }
                }
            }
            timing("Subtitle timing", model.subtitleDelayMs) { model.setSubtitleDelay($0) }
            if model.engine == "mpv" { timing("Sound timing", model.audioDelayMs) { model.setAudioDelay($0) } }
        } label: { menuIcon("captions.bubble") }
        .accessibilityLabel("Audio and subtitles")
    }

    private func timing(_ title: String, _ now: Int, _ set: @escaping (Int) -> Void) -> some View {
        Menu("\(title) · \(String(format: "%+.1f", Double(now) / 1000)) s") {
            Button { set(now - 500) } label: { Label("Earlier by 0.5 s", systemImage: "backward") }
            Button { set(now - 100) } label: { Label("Earlier by 0.1 s", systemImage: "backward.frame") }
            Button { set(now + 100) } label: { Label("Later by 0.1 s", systemImage: "forward.frame") }
            Button { set(now + 500) } label: { Label("Later by 0.5 s", systemImage: "forward") }
            if now != 0 { Button("Reset timing") { set(0) } }
        }
    }

    private var sleepSummary: String? {
        switch sleep.mode {
        case .off: nil
        case .endOfTitle: "Stops when this ends"
        case .minutes: sleep.endsAt.map { "Stops at \($0.formatted(date: .omitted, time: .shortened))" }
        }
    }

    private var moreMenu: some View {
        Menu {
            Menu {
                choice("Off", sleep.mode == .off) { sleep.set(.off) }
                ForEach(SleepTimer.choices, id: \.self) { n in choice("\(n) minutes", sleep.mode == .minutes(n)) { sleep.set(.minutes(n)) } }
                choice("When this ends", sleep.mode == .endOfTitle) { sleep.set(.endOfTitle) }
            } label: { Label("Sleep timer", systemImage: "moon.zzz") }
            if let other = model.otherEngine {
                Button { onReopen(other) } label: { Label(other == "mpv" ? "Switch to mpv" : "Switch to the built-in player", systemImage: "arrow.triangle.2.circlepath") }
            }
            Button { showInfo.toggle() } label: { Label("Playback info", systemImage: "info.circle") }
            #if os(iOS)
            Button { locked = true; controls = true; lastInteraction = Date() } label: { Label("Lock the controls", systemImage: "lock") }
            #endif
        } label: { menuIcon("ellipsis", on: sleep.mode != .off) }
        .accessibilityLabel("More")
    }

    // MARK: Over the picture

    private var fastBadge: some View {
        VStack {
            Label("2×", systemImage: "forward.fill").font(.ui(.subheadline).weight(.bold)).foregroundStyle(.white)
                .padding(.horizontal, 14).padding(.vertical, 8).background(.black.opacity(0.55), in: Capsule()).padding(.top, 20)
            Spacer()
        }
        .allowsHitTesting(false)
    }

    private var unlockButton: some View {
        VStack {
            Spacer()
            Button { locked = false; poke() } label: { Label("Unlock the controls", systemImage: "lock.open.fill") }
                .buttonStyle(PrimaryButtonStyle(wide: false)).padding(.bottom, 40)
        }
        .transition(.opacity)
    }

    private func problem(_ error: String) -> some View {
        VStack(spacing: 14) {
            Image(systemName: "exclamationmark.triangle").font(.ui(.largeTitle)).foregroundStyle(theme.danger)
            Text(error).foregroundStyle(.white).multilineTextAlignment(.center)
            Button("Try again") { onReopen(model.engine) }.buttonStyle(PrimaryButtonStyle())
            if let other = model.otherEngine {
                Button(other == "mpv" ? "Try mpv" : "Try the built-in player") { onReopen(other) }.buttonStyle(SecondaryButtonStyle())
            }
            Button("Close", action: onClose).buttonStyle(SecondaryButtonStyle())
        }
        .frame(maxWidth: 320).padding(30).background(.black.opacity(0.85), in: RoundedRectangle(cornerRadius: 20))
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
                            Button("Play now") { self.countdown = nil; stayedHere = true; onNext() }.buttonStyle(PrimaryButtonStyle())
                            Button("Cancel") { self.countdown = nil; stayedHere = true }.buttonStyle(SecondaryButtonStyle())
                        }
                    }
                    .padding(16).frame(width: 300).background(.black.opacity(0.75), in: RoundedRectangle(cornerRadius: 16))
                } else if prefs.showSkipButtons, model.error == nil, !model.ended, let marker = model.currentMarker {
                    Button { skip(marker) } label: {
                        Text(marker.type == "intro" ? "Skip intro" : (goesToNext ? "Next episode" : "Skip credits"))
                            .font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.onAccent)
                            .padding(.horizontal, 18).padding(.vertical, 11).background(theme.accent, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .transition(.move(edge: .trailing).combined(with: .opacity))
                }
            }
            .padding(.trailing, 24).padding(.bottom, visible ? 110 : 40)
        }
        .animation(.spring(duration: 0.35), value: model.currentMarker?.type)
    }

    /// Credits lead on to the next title when there is one and playing goes on by itself.
    private var goesToNext: Bool { next != nil && autoNext && !following && sleep.mode != .endOfTitle }

    private func skip(_ marker: Marker) {
        if marker.type == "credits", goesToNext { onNext() } else { model.seek(to: Double(marker.endMs) / 1000) }
    }

    private func skipByItself(_ marker: Marker?) {
        guard let marker, !following, marker.type == "intro" ? prefs.autoSkipIntro : prefs.autoSkipCredits,
              model.shouldSkipByItself(marker) else { return }
        Log.info("Skipping the \(marker.type) by itself")
        showFlash("forward.end.fill")
        skip(marker)
    }

    /// The title is over: the next one after a countdown, unless the sleep timer waited for this or the person cancels.
    private func afterTheEnd() async {
        countdown = nil
        stayedHere = false
        guard model.ended, !SleepTimer.shared.titleEnded(), next != nil, autoNext, !following else { return }
        #if os(iOS)
        // Nobody sees a countdown in the background, and with the sound over the system soon stops the app.
        if UIApplication.shared.applicationState == .background { onNext(); return }
        #endif
        for n in stride(from: 5, to: 0, by: -1) {
            countdown = n
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            if Task.isCancelled || stayedHere { return }
        }
        countdown = nil
        onNext()
    }

    // MARK: Touch, mouse and keys

    private func poke() { controls = true; lastInteraction = Date() }

    private func toggleControls() {
        // The tap that ends holding for double speed isn't one for the controls.
        guard Date().timeIntervalSince(heldUntil) > 0.35 else { return }
        #if os(macOS)
        focused = true
        #endif
        controls.toggle()
        if controls { lastInteraction = Date() }
    }

    /// Changes how the picture sits on screen and remembers it for the next video.
    private func setScaling(_ m: VideoScaling) {
        model.scaling = m
        prefs.videoScaling = m.rawValue
        showFlash(m.icon)
        poke()
    }

    private func doubleTap(_ location: CGPoint) {
        guard !locked else { return }
        #if os(iOS)
        if location.x < size.width / 3 { model.skip(-10); showFlash("gobackward.10") }
        else if location.x > size.width * 2 / 3 { model.skip(10); showFlash("goforward.10") }
        else { model.togglePause(); showFlash(model.paused ? "pause.fill" : "play.fill") }
        #else
        toggleFullScreen()
        #endif
    }

    private func showFlash(_ symbol: String) {
        flash = symbol
        Task { try? await Task.sleep(nanoseconds: 600_000_000); if flash == symbol { flash = nil } }
    }

    /// Keyboards on the Mac and iPad. Listed in docs/playback.md. Says whether the key did something.
    private func key(_ character: String, _ key: KeyEquivalent, _ far: Bool, _ held: Bool) -> Bool {
        guard !locked, model.error == nil else { return false }
        switch key {
        case .space: if !held { model.togglePause() }
        case .leftArrow: model.skip(far ? -60 : -10)
        case .rightArrow: model.skip(far ? 60 : 10)
        #if os(macOS)
        case .upArrow: model.setVolume(model.volume + 0.05)
        case .downArrow: model.setVolume(model.volume - 0.05)
        #endif
        case .escape:
            #if os(macOS)
            if let w = NSApp.keyWindow, w.styleMask.contains(.fullScreen) { w.toggleFullScreen(nil); return true }
            #endif
            if !held { onClose() }
            return true
        default:
            switch character {
            case "k": if !held { model.togglePause() }
            case "j": model.skip(-10)
            case "l": model.skip(10)
            case "c": if !held { model.cycleSubtitles() }
            case "[": model.previousChapter()
            case "]": model.nextChapter()
            case "n": if next != nil, !held { onNext() }
            case "i": if !held { showInfo.toggle() }
            #if os(macOS)
            case "m": if !held { model.toggleMute() }
            case "f": if !held { toggleFullScreen() }
            #endif
            case let d where d.count == 1 && d.first!.isASCII && d.first!.isNumber: model.seek(to: model.duration * Double(d)! / 10)
            default: return false
            }
        }
        poke()
        return true
    }

    #if os(macOS)
    private func toggleFullScreen() { NSApp.keyWindow?.toggleFullScreen(nil) }
    #endif
}

#if os(iOS)
/// The keys of a keyboard connected to an iPad or iPhone, as shortcuts of buttons nobody sees. Nothing in the player may
/// hold the keyboard (a focusable view, or a first responder of our own): the on-screen keyboard then comes up over the
/// picture as soon as one of the player's menus opens.
private struct KeyboardCommands: View {
    var action: (_ character: String, _ key: KeyEquivalent, _ shift: Bool, _ held: Bool) -> Bool
    @State private var last = Last()

    private final class Last { var name = ""; var at = Date.distantPast }

    var body: some View {
        ZStack {
            command("Play or pause", .space)
            command("Play or pause", "k")
            command("Back 10 seconds", .leftArrow)
            command("Forward 10 seconds", .rightArrow)
            command("Back 1 minute", .leftArrow, .shift)
            command("Forward 1 minute", .rightArrow, .shift)
            command("Back 10 seconds", "j")
            command("Forward 10 seconds", "l")
            command("Close", .escape)
            Group {
                command("Next subtitles", "c")
                command("Previous chapter", "[")
                command("Next chapter", "]")
                command("Next title", "n")
                command("Playback info", "i")
                command("Jump to 0 %", "0")
                command("Jump to 10 %", "1").accessibilityHidden(true)
                command("Jump to 20 %", "2").accessibilityRepresentation { EmptyView() }
                command("Jump to 30 %", "3").accessibilityElement(children: .ignore).accessibilityHidden(true)
                command("Jump to 40 %", "4").accessibilityLabel("").accessibilityHidden(true)
                command("Jump to 50 %", "5").buttonStyle(Unseen())
                command("Jump to 60 %", "6").buttonStyle(Unseen()).accessibilityHidden(true)
                command("Jump to 70 %", "7").hidden()
                command("Jump to 80 %", "8").frame(width: 0, height: 0).clipped()
                command("Jump to 90 %", "9").accessibilityElement(children: .contain).accessibilityHidden(true)
            }
        }
        .opacity(0)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private func command(_ name: String, _ key: KeyEquivalent, _ modifiers: EventModifiers = []) -> some View {
        Button(name) {
            // A key held down presses the button again and again, with nothing that says so.
            let held = last.name == name && Date().timeIntervalSince(last.at) < 0.2
            last.name = name
            last.at = Date()
            _ = action(String(key.character), key, modifiers.contains(.shift), held)
        }
        .keyboardShortcut(key, modifiers: modifiers)
    }
}
#endif

#if os(iOS)
private struct Unseen: PrimitiveButtonStyle {
    func makeBody(configuration: Configuration) -> some View { Color.clear.frame(width: 1, height: 1) }
}

/// Demo only: what each touch in the player lands on.
@MainActor final class TouchLog: NSObject, UIGestureRecognizerDelegate {
    static let shared = TouchLog()
    static func start() {
        guard Demo.server != nil else { return }
        Task {
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
                for w in scene.windows where !(w.gestureRecognizers ?? []).contains(where: { $0.name == "touchlog" }) {
                    let g = UITapGestureRecognizer(target: shared, action: #selector(tapped))
                    g.name = "touchlog"
                    g.cancelsTouchesInView = false
                    g.delegate = shared
                    w.addGestureRecognizer(g)
                }
            }
        }
    }
    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
    func gestureRecognizer(_ g: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        let w = g.view as? UIWindow
        let at = touch.location(in: w)
        var chain: [String] = []
        var v = touch.view
        while let u = v, chain.count < 5 { chain.append("\(type(of: u))\(u.frame.integral)"); v = u.superview }
        Log.info("Touch at \(Int(at.x)),\(Int(at.y)) in \(w.map { String(describing: type(of: $0)) } ?? "?"): \(chain.joined(separator: " < ")) recognizers \((touch.gestureRecognizers ?? []).map { "\(type(of: $0)):\($0.state.rawValue)" }.joined(separator: ","))")
        return true
    }
    @objc private func tapped(_ g: UIGestureRecognizer) { Log.info("Touch: tap ended") }
}
#endif

extension View {
    /// One of the small buttons under the timeline, big enough to hit.
    fileprivate func playerIcon() -> some View {
        self.font(.system(size: 14, weight: .semibold)).foregroundStyle(.white).frame(minWidth: 38, minHeight: 36).contentShape(Rectangle())
    }
}

/// Its own view, because it's the one part of the controls that redraws as the picture plays.
private struct PlayerClock: View {
    var model: PlayerModel
    var scrubbing: Double?
    var remaining: Bool
    var body: some View {
        let at = scrubbing ?? model.position
        if remaining {
            Text("-" + Format.clock(seconds: max(0, model.duration - at)))
        } else {
            Text(Format.clock(seconds: at)).accessibilityIdentifier("player-elapsed")
        }
    }
}

/// Looks up the playing chapter as the picture plays; only a new one redraws the menu itself.
private struct ChapterMenu: View {
    var model: PlayerModel
    var body: some View {
        ChapterList(model: model, current: PlayerRules.chapter(model.chapters, at: Int64(model.position * 1000)))
    }
}

private struct ChapterList: View {
    var model: PlayerModel
    var current: Int?
    var body: some View {
        Menu {
            ForEach(Array(model.chapters.enumerated()), id: \.offset) { i, c in
                Button { model.seek(to: Double(c.startMs) / 1000) } label: {
                    if i == current { Label(title(c, i), systemImage: "checkmark") } else { Text(title(c, i)) }
                }
            }
        } label: { Image(systemName: "list.bullet").playerIcon() }
        .menuOrder(.fixed)
        .accessibilityLabel("Chapters")
    }
    private func title(_ c: Chapter, _ i: Int) -> String { "\(PlayerRules.chapterTitle(c, index: i)) · \(Format.clock(seconds: Double(c.startMs) / 1000))" }
}

/// The timeline: chapter marks on it, and the picture and chapter at the finger while dragging.
private struct PlayerTimeline: View {
    var model: PlayerModel
    @Binding var scrubbing: Double?
    var poke: () -> Void
    @Environment(\.theme) private var theme
    /// Fixed while dragging, so a late length report can't throw the thumb elsewhere.
    @State private var range: ClosedRange<Double>?
    @State private var width: CGFloat = 0
    @State private var picture: PlatformImage?

    #if os(iOS)
    private let thumb: CGFloat = 14
    #else
    private let thumb: CGFloat = 10
    #endif

    var body: some View {
        let range = range ?? 0...max(1, model.duration)
        Slider(value: Binding(get: { min(range.upperBound, max(0, scrubbing ?? model.position)) }, set: { scrubbing = $0; poke() }), in: range) { editing in
            if editing {
                self.range = 0...max(1, model.duration)
            } else {
                if let s = scrubbing { model.seek(to: s) }
                scrubbing = nil
                self.range = nil
            }
        }
        .tint(theme.accent)
        .accessibilityLabel("Timeline")
        .accessibilityIdentifier("player-timeline")
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .overlay { marks.allowsHitTesting(false).accessibilityHidden(true) }
        .overlay(alignment: .topLeading) {
            if let s = scrubbing { preview(at: s).allowsHitTesting(false) }
        }
        .task(id: scrubbing.map { Int64($0) }) {
            guard let s = scrubbing else { picture = nil; return }
            if let p = await model.previews.picture(at: Int64(s * 1000)), !Task.isCancelled { picture = p }
        }
    }

    private func x(_ seconds: Double) -> CGFloat {
        thumb + CGFloat(min(1, max(0, seconds / max(1, model.duration)))) * max(0, width - 2 * thumb)
    }

    @ViewBuilder private var marks: some View {
        if model.chapters.count > 1 {
            ZStack(alignment: .leading) {
                Color.clear
                ForEach(Array(model.chapters.enumerated()).filter { $0.element.startMs > 0 }, id: \.offset) { _, c in
                    Capsule().fill(.white.opacity(0.75)).frame(width: 2, height: 9).offset(x: x(Double(c.startMs) / 1000) - 1)
                }
            }
        }
    }

    private func preview(at s: Double) -> some View {
        let w: CGFloat = 176
        let chapter = model.chapters.count > 1 ? PlayerRules.chapter(model.chapters, at: Int64(s * 1000)) : nil
        return VStack(spacing: 5) {
            if let picture {
                Image(platformImage: picture).resizable().aspectRatio(contentMode: .fit).frame(width: w).frame(maxHeight: 130)
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(.white.opacity(0.35)))
            }
            Text(Format.clock(seconds: s)).font(.ui(.subheadline).weight(.semibold).monospacedDigit())
            if let chapter { Text(PlayerRules.chapterTitle(model.chapters[chapter], index: chapter)).font(.ui(.caption)).lineLimit(1) }
        }
        .foregroundStyle(.white).shadow(color: .black.opacity(0.7), radius: 3)
        .frame(width: w)
        .alignmentGuide(.top) { $0[.bottom] + 8 }
        .offset(x: min(max(0, width - w), max(0, x(s) - w / 2)))
    }
}

/// What's playing and how: the file, the player, the decoder, the connection.
private struct PlaybackInfo: View {
    var model: PlayerModel
    var onClose: () -> Void
    @State private var facts: [(String, String)] = []
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            HStack {
                Text("Playback info").font(.ui(.headline))
                Spacer()
                Button(action: onClose) { Image(systemName: "xmark").font(.system(size: 13, weight: .bold)).frame(width: 32, height: 32).contentShape(Rectangle()) }
                    .buttonStyle(.plain).accessibilityLabel("Close playback info")
            }
            ForEach(facts, id: \.0) { name, value in
                HStack(alignment: .firstTextBaseline, spacing: 12) {
                    Text(name).foregroundStyle(.white.opacity(0.6)).frame(width: 104, alignment: .leading)
                    Text(value).fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                }
                .font(.ui(.footnote).monospacedDigit())
            }
        }
        .foregroundStyle(.white)
        .padding(16).frame(maxWidth: 360)
        .background(.black.opacity(0.8), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .padding(20)
        .task {
            while !Task.isCancelled {
                facts = await model.facts()
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }
}
