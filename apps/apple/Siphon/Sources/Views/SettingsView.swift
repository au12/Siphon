import SwiftUI
import SiphonCore

struct SettingsView: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @State private var confirmSignOut = false
    @State private var confirmRemoveWatched = false
    @State private var importing = false
    @State private var switching = false

    var body: some View {
        @Bindable var prefs = prefs
        Form {
            Section("Plex") {
                LabeledContent("Account", value: session.account?.username ?? "—")
                LabeledContent("Plex Pass") {
                    Text(session.account?.hasPlexPass == true ? "Yes" : "No")
                        .foregroundStyle(session.account?.hasPlexPass == true ? theme.success : theme.text2)
                }
                if session.servers.count > 1 {
                    Picker("Server", selection: Binding(get: { session.server?.id ?? "" }, set: { id in Task { await session.select(id) } })) {
                        ForEach(session.servers) { Text($0.name).tag($0.id) }
                    }
                } else {
                    LabeledContent("Server", value: session.server?.name ?? "—")
                }
                if !session.homeUsers.isEmpty {
                    Button { switching = true } label: {
                        LabeledContent("Profile", value: session.account?.title ?? session.account?.username ?? "—")
                    }
                    .foregroundStyle(theme.text)
                }
                LabeledContent("Connection", value: connectionText)
                if session.isOnline {
                    LabeledContent("Downloads allowed", value: session.downloadsAllowed ? "Yes" : "No")
                    if session.server?.owned == true {
                        LabeledContent("HEVC encoding", value: session.hevcEncoding.map { $0 ? "On" : "Off" } ?? "Unknown")
                    }
                }
                Button("Sign out", role: .destructive) { confirmSignOut = true }
            }
            .listRowBackground(theme.surface)

            Section {
                Picker("Default quality", selection: $prefs.defaultPreset) {
                    ForEach(Spec.presets, id: \.id) { Text($0.name).tag($0.id) }
                }
                #if os(iOS)
                Toggle("Download over cellular", isOn: $prefs.allowCellular)
                #endif
                Toggle("Only while charging", isOn: $prefs.chargingOnly)
                Toggle("Tell me when downloads are ready", isOn: $prefs.notify)
                    .onChange(of: prefs.notify) { _, on in if on { Notifier.requestIfNeeded() } }
                Stepper("At once: \(prefs.simultaneousDownloads)", value: $prefs.simultaneousDownloads, in: 1...4)
            } header: {
                Text("Downloads")
            } footer: {
                Text("Without cellular, downloads wait for Wi-Fi (Low Data Mode and personal hotspots count as cellular). \"Download now\" on a waiting download skips these conditions for it. Converting needs Plex Pass on your Plex account; Plex converts one download at a time, on the server's hardware encoder when it has one.")
            }
            .listRowBackground(theme.surface)

            Section {
                Picker("Storage limit", selection: $prefs.storageLimitGB) {
                    Text("No limit").tag(0)
                    ForEach([8, 16, 32, 64, 128, 256], id: \.self) { Text("\($0) GB").tag($0) }
                }
                Picker("Keep free on this device", selection: $prefs.keepFreeGB) {
                    ForEach([1, 2, 5, 10, 20], id: \.self) { Text("\($0) GB").tag($0) }
                }
                Toggle("Remove watched to make room", isOn: $prefs.makeRoom)
                LabeledContent("Used", value: Format.bytes(downloads.usedBytes))
                Button("Remove watched downloads", role: .destructive) { confirmRemoveWatched = true }
                    .disabled(!downloads.ready.contains(where: \.watched))
            } header: {
                Text("Storage")
            } footer: {
                Text("When a new download needs room, Siphon can remove watched episodes that it downloaded to keep a show up to date, oldest first. Downloads you made yourself are never removed automatically.")
            }
            .listRowBackground(theme.surface)

            Section {
                Picker("At home", selection: $prefs.streamQualityHome) { streamingChoices }
                Picker("Away from home", selection: $prefs.streamQualityAway) { streamingChoices }
                #if os(iOS)
                Picker("On cellular", selection: $prefs.streamQualityCellular) { streamingChoices }
                #endif
                Toggle("Remember audio and subtitles", isOn: $prefs.rememberTracks)
                NavigationLink { TrackersView() } label: {
                    LabeledContent("Trackers", value: TrackerKind.allCases.filter { TrackerSync.shared.connected($0) }.map(\.name).joined(separator: ", ").ifEmpty("None"))
                }
            } header: {
                Text("Streaming")
            } footer: {
                Text("Original plays the file as it is. A lower quality asks your server to convert it as you watch, which uses its encoder; you can change the quality in the player at any time. Siphon remembers the audio and subtitle languages you pick for each show and movie.")
            }
            .listRowBackground(theme.surface)

            Section {
                Picker("Player", selection: $prefs.engine) {
                    Text("Automatic").tag("auto")
                    Text("mpv").tag("mpv")
                    Text("Built-in").tag("native")
                }
                Toggle("Prefer the built-in player", isOn: $prefs.preferNativeContainer)
                Toggle("Avoid software decoding", isOn: $prefs.avoidSoftwareDecode)
                Picker("Picture", selection: $prefs.videoScaling) {
                    ForEach(VideoScaling.allCases) { Text($0.label).tag($0.rawValue) }
                }
                Toggle("Play the next episode", isOn: $prefs.autoplayNext)
                Toggle("Skip intro and credits buttons", isOn: $prefs.showSkipButtons)
                NavigationLink { SubtitleStyleView() } label: {
                    LabeledContent("Subtitles", value: "\(prefs.subtitleStyle.clampedSize) %")
                }
            } header: {
                Text("Playback")
            } footer: {
                Text("Automatic uses the built-in player (picture in picture, AirPlay, longer battery) when it can play a file with hardware decoding, and mpv for everything else. \"Prefer the built-in player\" asks Plex to repackage MKV files as MP4 without re-encoding.")
            }

            .listRowBackground(theme.surface)

            Section("Appearance") {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 12) {
                        ForEach(themes) { t in
                            Button { prefs.themeId = t.id } label: {
                                VStack(spacing: 6) {
                                    ZStack {
                                        RoundedRectangle(cornerRadius: 12).fill(t.bg)
                                        DropShape().fill(t.brassGradient).padding(12)
                                    }
                                    .frame(width: 64, height: 64)
                                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(prefs.themeId == t.id ? theme.accent : theme.line, lineWidth: prefs.themeId == t.id ? 2 : 1))
                                    Text(t.name).font(.ui(.caption)).foregroundStyle(theme.text2)
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.vertical, 4)
                }
                if prefs.themeId != "custom" {
                    ColorPicker("Accent colour", selection: Binding(get: { prefs.theme.accent }, set: { prefs.accentHex = $0.hexString }), supportsOpacity: false)
                    if !prefs.accentHex.isEmpty { Button("Use the theme's accent") { prefs.accentHex = "" } }
                }
                NavigationLink { ThemeEditor() } label: { Label(prefs.customTheme == nil ? "Make your own theme" : "Edit your theme", systemImage: "paintpalette") }
                Button { importing = true } label: { Label("Add a shared theme", systemImage: "square.and.arrow.down") }
                Picker("Poster size", selection: $prefs.posterSize) {
                    Text("Small").tag("small")
                    Text("Medium").tag("medium")
                    Text("Large").tag("large")
                }
                Toggle("Show Continue Watching", isOn: $prefs.showContinueWatching)
            }

            .listRowBackground(theme.surface)

            Section {
                Toggle("Keep a debug log", isOn: $prefs.debugLog)
                ShareLink(item: Log.shared.export()) { Label("Share the log", systemImage: "square.and.arrow.up") }
                Button("Clear the log") { Log.shared.clear() }
            } header: {
                Text("Help")
            } footer: {
                Text("The log stays on this device unless you share it. It never contains your Plex sign-in.")
            }

            .listRowBackground(theme.surface)

            Section("About") {
                LabeledContent("Version", value: Device.appVersion)
                Link("Siphon on GitHub", destination: URL(string: "https://github.com/au12/Siphon")!)
                Text("Siphon is free and open source (MIT). It plays with mpv (LGPL) through MPVKit. Type: Fraunces and Radio Canada (SIL Open Font License). Not affiliated with Plex, Inc.")
                    .font(.ui(.caption)).foregroundStyle(theme.text3)
            }

            .listRowBackground(theme.surface)
        }
        .formStyle(.grouped)
        .scrollContentBackground(.hidden)
        .background(theme.bg.ignoresSafeArea())
        .navigationTitle("Settings")
        .sheet(isPresented: $importing) { ThemeImportView() }
        .sheet(isPresented: $switching) { ProfileSwitcher() }
        .task { if session.isOnline && session.homeUsers.isEmpty { await session.loadHomeUsers() } }
        .confirmationDialog("Sign out of Plex?", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button("Sign out", role: .destructive) { session.signOut() }
        } message: {
            Text("Your downloads stay on this device and keep playing.")
        }
        .confirmationDialog("Remove every watched download?", isPresented: $confirmRemoveWatched, titleVisibility: .visible) {
            Button("Remove watched", role: .destructive) {
                Task { for r in downloads.ready where r.watched { await downloads.remove(r.id) } }
            }
        }
    }

    @ViewBuilder private var streamingChoices: some View {
        ForEach(Spec.streaming, id: \.id) { Text($0.name).tag($0.id) }
    }

    /// The built-in themes, then the person's own if they made one.
    private var themes: [Theme] {
        var list = Theme.all
        if let custom = prefs.customTheme { list.append(Theme(palette: custom)) }
        return list
    }

    private var connectionText: String {
        switch session.link {
        case .online: return session.client?.base.host ?? "Online"
        case .connecting: return "Connecting…"
        case .idle: return "—"
        case .offline: return "Offline"
        }
    }
}

private extension String {
    func ifEmpty(_ other: String) -> String { isEmpty ? other : self }
}
