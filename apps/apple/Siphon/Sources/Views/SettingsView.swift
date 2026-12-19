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
                Stepper("At once: \(prefs.simultaneousDownloads)", value: $prefs.simultaneousDownloads, in: 1...4)
                LabeledContent("Used", value: Format.bytes(downloads.usedBytes))
                Button("Remove watched downloads", role: .destructive) { confirmRemoveWatched = true }
                    .disabled(!downloads.ready.contains(where: \.watched))
            } header: {
                Text("Downloads")
            } footer: {
                Text("Converting needs Plex Pass on your Plex account. Plex converts one download at a time, using the server's hardware encoder when it has one.")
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
                Toggle("Play the next episode", isOn: $prefs.autoplayNext)
                Toggle("Skip intro and credits buttons", isOn: $prefs.showSkipButtons)
                HStack {
                    Text("Subtitle size")
                    Slider(value: $prefs.subtitleScale, in: 0.6...1.8, step: 0.1)
                    Text(String(format: "%.0f%%", prefs.subtitleScale * 100)).monospacedDigit().foregroundStyle(theme.text2).frame(width: 48)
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
                        ForEach(Theme.all) { t in
                            Button { prefs.themeId = t.id } label: {
                                VStack(spacing: 6) {
                                    ZStack {
                                        RoundedRectangle(cornerRadius: 12).fill(t.bg)
                                        DropShape().fill(t.brassGradient).padding(12)
                                    }
                                    .frame(width: 64, height: 64)
                                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(prefs.themeId == t.id ? theme.accent : theme.line, lineWidth: prefs.themeId == t.id ? 2 : 1))
                                    Text(t.name).font(.caption).foregroundStyle(theme.text2)
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.vertical, 4)
                }
                ColorPicker("Accent colour", selection: Binding(get: { prefs.theme.accent }, set: { prefs.accentHex = $0.hexString }), supportsOpacity: false)
                if !prefs.accentHex.isEmpty { Button("Use the theme's accent") { prefs.accentHex = "" } }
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
                Text("Siphon is free and open source (MIT). It plays with mpv (LGPL) through MPVKit. Not affiliated with Plex, Inc.")
                    .font(.caption).foregroundStyle(theme.text3)
            }

            .listRowBackground(theme.surface)
        }
        .formStyle(.grouped)
        .scrollContentBackground(.hidden)
        .background(theme.bg.ignoresSafeArea())
        .navigationTitle("Settings")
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

    private var connectionText: String {
        switch session.link {
        case .online: return session.client?.base.host ?? "Online"
        case .connecting: return "Connecting…"
        case .idle: return "—"
        case .offline: return "Offline"
        }
    }
}
