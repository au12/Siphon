import SwiftUI
import SiphonCore

/// Settings: one short list where every row says how things stand, and a page behind each.
struct SettingsView: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme

    private enum Page: Hashable { case account, server, trackers, downloads, storage, streaming, player, subtitles, look, help, about }
    @State private var page: Page?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                StatusNotices()
                group("Connections") {
                    row(.account, "person.crop.circle", "Plex account", accountStatus, dot: session.needsSignIn ? theme.danger : theme.success)
                    row(.server, "server.rack", "Server", serverStatus, dot: session.isOnline ? theme.success : theme.text3)
                    row(.trackers, "checklist", "Trackers", trackers)
                }
                group("Watching") {
                    row(.streaming, "antenna.radiowaves.left.and.right", "Streaming quality", "\(name(prefs.streamQualityHome)) at home, \(name(prefs.streamQualityAway)) away")
                    row(.player, "play.rectangle", "Player", ["auto": "Picks the best player for each file", "mpv": "Always mpv", "native": "Always the built-in player"][prefs.engine] ?? "")
                    row(.subtitles, "captions.bubble", "Subtitles", "\(prefs.subtitleStyle.clampedSize) % size")
                }
                group("This \(Device.model)") {
                    row(.downloads, "arrow.down.circle", "Downloads", "\(Spec.preset(prefs.defaultPreset)?.name ?? "Original") quality, \(prefs.allowCellular || !Device.hasCellular ? "any network" : "Wi-Fi only")")
                    row(.storage, "internaldrive", "Storage", "\(Format.bytes(downloads.usedBytes)) used\(prefs.storageLimitGB > 0 ? " of \(prefs.storageLimitGB) GB" : ""), \(Format.bytes(DiskSpace.available(at: downloads.root) ?? 0)) free")
                    row(.look, "paintpalette", "Look", "\(prefs.theme.name) theme, \(prefs.posterSize) posters")
                }
                group("Help") {
                    row(.help, "lifepreserver", "Help and support", prefs.debugLog ? "Debug mode is on" : "Check everything, or make a report", dot: prefs.debugLog ? theme.accent : nil)
                    row(.about, "info.circle", "About", "Version \(Device.appVersion)")
                }
                Text("Siphon \(Device.appVersion) · free and open source").font(.ui(.footnote)).foregroundStyle(theme.text3).frame(maxWidth: .infinity)
            }
            .padding(Screen.margin)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .screenBackground(theme)
        .navigationTitle("Settings")
        .navigationDestination(item: $page) { p in
            switch p {
            case .account: AccountSettings()
            case .server: ServerSettings()
            case .trackers: TrackersView()
            case .downloads: DownloadSettings()
            case .storage: StorageSettingsView()
            case .streaming: StreamingSettings()
            case .player: PlayerSettings()
            case .subtitles: SubtitleStyleView()
            case .look: LookSettings()
            case .help: HelpSettings()
            case .about: AboutSettings()
            }
        }
    }

    private func group<V: View>(_ title: String, @ViewBuilder _ rows: () -> V) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title.uppercased()).font(.ui(.caption).weight(.semibold)).kerning(0.8).foregroundStyle(theme.text3).padding(.leading, 6)
            VStack(spacing: 0) { rows() }
                .background(theme.surface, in: RoundedRectangle(cornerRadius: theme.radius, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: theme.radius, style: .continuous).stroke(theme.line))
        }
    }

    private func row(_ p: Page, _ icon: String, _ title: String, _ status: String, dot: Color? = nil) -> some View {
        Button { page = p } label: {
            HStack(spacing: 13) {
                Image(systemName: icon).font(.system(size: 15, weight: .semibold)).foregroundStyle(theme.accent)
                    .frame(width: 34, height: 34).background(theme.surface3, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.ui(.body).weight(.medium)).foregroundStyle(theme.text)
                    HStack(spacing: 6) {
                        if let dot { Circle().fill(dot).frame(width: 7, height: 7) }
                        Text(status).font(.ui(.footnote)).foregroundStyle(theme.text2).lineLimit(1)
                    }
                }
                Spacer(minLength: 6)
                Image(systemName: "chevron.right").font(.system(size: 12, weight: .bold)).foregroundStyle(theme.text3)
            }
            .padding(.horizontal, 13).padding(.vertical, 10)
        }
        .buttonStyle(PressStyle())
    }

    private func name(_ quality: String) -> String { Spec.streamQuality(quality)?.name ?? quality }
    private var accountStatus: String {
        if session.needsSignIn { return "Sign in again" }
        return "\(session.account?.title ?? session.account?.username ?? "Signed in")\(session.account?.hasPlexPass == true ? ", Plex Pass" : "")"
    }
    private var serverStatus: String {
        let name = session.server?.name ?? "No server"
        switch session.link {
        case .online: return "Connected to \(name)"
        case .connecting, .idle: return "Connecting to \(name)…"
        case .offline: return "\(name) is out of reach"
        }
    }
    private var trackers: String {
        let on = TrackerKind.allCases.filter { TrackerSync.shared.connected($0) }.map(\.name)
        return on.isEmpty ? "None connected" : on.joined(separator: ", ")
    }
}

/// A settings page: what it's for in a sentence, then its controls. Everything saves as it changes.
struct SettingsPage<Content: View>: View {
    var title: String
    var about: String
    @ViewBuilder var content: () -> Content
    @Environment(\.theme) private var theme
    var body: some View {
        Form {
            Section { Text(about).font(.ui(.subheadline)).foregroundStyle(theme.text2) }
                .listRowBackground(Color.clear).listRowInsets(EdgeInsets(top: 4, leading: 4, bottom: 4, trailing: 4))
            Group { content() }.listRowBackground(theme.surface)
        }
        .formStyle(.grouped)
        .font(.ui(.body))
        .screenBackground(theme)
        .navigationTitle(title)
        .inlineTitle()
    }
}

/// How something stands now, with a light, a bold line and a plain one.
struct StateLine: View {
    var color: Color
    var title: String
    var text: String
    @Environment(\.theme) private var theme
    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Circle().fill(color).frame(width: 11, height: 11).padding(.top, 5)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.ui(.body).weight(.semibold)).foregroundStyle(theme.text)
                Text(text).font(.ui(.footnote)).foregroundStyle(theme.text2).fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.vertical, 3)
    }
}

// MARK: - Connections

struct AccountSettings: View {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @State private var switching = false
    @State private var confirming = false

    var body: some View {
        let pass = session.account?.hasPlexPass == true
        SettingsPage(title: "Plex account", about: "Siphon signs in to Plex as you, straight from this \(Device.model). Only Plex's sign-in token is kept, in the Keychain.") {
            Section {
                if session.needsSignIn {
                    StateLine(color: theme.danger, title: "Plex wants you to sign in again", text: "Downloads and your saved library keep working until you do.")
                    Button("Sign in again") { app.showSignIn = true }
                } else {
                    StateLine(color: theme.success, title: "Signed in as \(session.account?.username ?? "you")",
                              text: pass ? "Plex Pass is active, so downloads can be converted to smaller sizes." : "No Plex Pass. Downloads are the original files; converting to smaller sizes needs Plex Pass.")
                }
            }
            if !session.homeUsers.isEmpty {
                Section {
                    Button { switching = true } label: { LabeledContent("Who's watching") { Text(session.account?.title ?? session.account?.username ?? "") } }.foregroundStyle(theme.text)
                } footer: { Text("Everyone in your Plex Home has their own watch history. Downloads stay on this \(Device.model) for everyone.") }
            }
            Section {
                if confirming {
                    Text("Signing out clears the saved library and the queue. Your \(app.downloads.ready.count) downloads stay and can be watched after signing in again.")
                        .font(.ui(.footnote)).foregroundStyle(theme.text2)
                    HStack {
                        Button("Sign out", role: .destructive) { app.signOut() }.buttonStyle(.borderless)
                        Spacer()
                        Button("Stay signed in") { confirming = false }.buttonStyle(.borderless)
                    }
                } else {
                    Button("Sign out", role: .destructive) { withAnimation { confirming = true } }
                }
            }
        }
        .sheet(isPresented: $switching) { ProfileSwitcher() }
        .task { if session.homeUsers.isEmpty { await session.loadHomeUsers() } }
    }
}

struct ServerSettings: View {
    @Environment(Session.self) private var session
    @Environment(LibraryModel.self) private var library
    @Environment(\.theme) private var theme
    var body: some View {
        SettingsPage(title: "Server", about: "The Plex server Siphon shows. At home it connects over your own network; away, the way Plex sets up.") {
            Section {
                switch session.link {
                case .online:
                    StateLine(color: theme.success, title: "Connected", text: session.client.map { ConnectionPicker.isLocal($0.base) ? "Over your home network." : "Over the internet." } ?? "")
                case .connecting, .idle:
                    StateLine(color: theme.accent, title: "Connecting…", text: "Trying every address Plex has for this server.")
                case .offline(let why):
                    StateLine(color: theme.text3, title: "Out of reach", text: why + " Siphon keeps trying while it's open.")
                }
                Button("Check the connection") { session.retry() }
            }
            if session.servers.count > 1 {
                Section("Your servers") {
                    ForEach(session.servers) { s in
                        Button { Task { await session.select(s.id); await library.open(); await library.loadHome() } } label: {
                            HStack {
                                VStack(alignment: .leading) {
                                    Text(s.name).foregroundStyle(theme.text)
                                    Text(s.owned ? "Yours" : "Shared with you").font(.ui(.footnote)).foregroundStyle(theme.text3)
                                }
                                Spacer()
                                if s.id == session.server?.id { Image(systemName: "checkmark").foregroundStyle(theme.accent) }
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            if session.isOnline {
                Section("What it allows") {
                    LabeledContent("Downloads", value: session.downloadsAllowed ? "Allowed" : "Not allowed by the owner")
                    if session.server?.owned == true { LabeledContent("HEVC when converting", value: session.hevcEncoding.map { $0 ? "On" : "Off" } ?? "Unknown") }
                }
            }
        }
    }
}

// MARK: - Watching

struct StreamingSettings: View {
    @Environment(Preferences.self) private var prefs
    var body: some View {
        @Bindable var prefs = prefs
        SettingsPage(title: "Streaming quality", about: "Used when something isn't downloaded. Original plays the file as it is; anything lower asks your server to convert it as you watch. You can change it in the player at any time.") {
            Section {
                Picker("At home", selection: $prefs.streamQualityHome) { choices }
                Picker("Away from home", selection: $prefs.streamQualityAway) { choices }
                if Device.hasCellular { Picker("On cellular", selection: $prefs.streamQualityCellular) { choices } }
            }
        }
    }
    @ViewBuilder private var choices: some View { ForEach(Spec.streaming, id: \.id) { Text($0.name).tag($0.id) } }
}

struct PlayerSettings: View {
    @Environment(Preferences.self) private var prefs
    var body: some View {
        @Bindable var prefs = prefs
        SettingsPage(title: "Player", about: "Siphon has two players. The built-in one brings picture in picture, AirPlay and longer battery life; mpv plays every format. Automatic uses the built-in player whenever it can play the file.") {
            Section {
                Picker("Player", selection: $prefs.engine) {
                    Text("Automatic").tag("auto")
                    Text("mpv").tag("mpv")
                    Text("Built-in").tag("native")
                }
                Picker("Picture", selection: $prefs.videoScaling) { ForEach(VideoScaling.allCases) { Text($0.label).tag($0.rawValue) } }
            }
            Section {
                Toggle("Play the next episode", isOn: $prefs.autoplayNext)
                Toggle("Show skip intro and credits", isOn: $prefs.showSkipButtons)
                Toggle("Skip intros by itself", isOn: $prefs.autoSkipIntro)
                Toggle("Skip credits by itself", isOn: $prefs.autoSkipCredits)
                Toggle("Remember audio and subtitles", isOn: $prefs.rememberTracks)
            } footer: { Text("Siphon remembers the languages you pick for each show and movie.") }
            Section("Files") {
                Toggle("Prefer the built-in player", isOn: $prefs.preferNativeContainer)
                Toggle("Avoid software decoding", isOn: $prefs.avoidSoftwareDecode)
            }
            Section { } footer: { Text("Preferring the built-in player asks Plex to repackage MKV downloads as MP4, without re-encoding. Avoiding software decoding converts formats this \(Device.model)'s chip can't play itself, which saves battery.") }
        }
    }
}

// MARK: - This device

struct DownloadSettings: View {
    @Environment(Preferences.self) private var prefs
    var body: some View {
        @Bindable var prefs = prefs
        SettingsPage(title: "Downloads", about: "How new downloads are made. Smaller qualities are converted by your server first, which needs Plex Pass.") {
            Section {
                Picker("Quality to start with", selection: $prefs.defaultPreset) { ForEach(Spec.presets, id: \.id) { Text($0.name).tag($0.id) } }
                Stepper("Download \(prefs.simultaneousDownloads) at once", value: $prefs.simultaneousDownloads, in: 1...4)
            }
            Section {
                if Device.hasCellular { Toggle("Use cellular data", isOn: $prefs.allowCellular) }
                Toggle("Only while charging", isOn: $prefs.chargingOnly)
            } footer: {
                Text("\(Device.hasCellular ? "Without cellular, downloads wait for Wi-Fi. Low Data Mode and hotspots count as cellular. " : "")\"Download now\" on a waiting download skips these for that one.")
            }
            Section {
                Toggle("Tell me when downloads are ready", isOn: $prefs.notify).onChange(of: prefs.notify) { _, on in if on { Notifier.requestIfNeeded() } }
            }
        }
    }
}

struct StorageSettingsView: View {
    @Environment(DownloadManager.self) private var downloads
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @State private var confirming = false
    @State private var artwork: Int64?
    var body: some View {
        @Bindable var prefs = prefs
        let watched = downloads.ready.filter(\.watched)
        SettingsPage(title: "Storage", about: "How much room Siphon may use. Downloads you made yourself are never removed on their own.") {
            Section { StorageMeter() }.listRowInsets(EdgeInsets())
            Section {
                Picker("Most downloads may use", selection: $prefs.storageLimitGB) {
                    Text("No limit").tag(0)
                    ForEach([8, 16, 32, 64, 128, 256, 512], id: \.self) { Text("\($0) GB").tag($0) }
                }
                Picker("Always keep free", selection: $prefs.keepFreeGB) { ForEach([1, 2, 5, 10, 20], id: \.self) { Text("\($0) GB").tag($0) } }
                Toggle("Remove watched episodes to make room", isOn: $prefs.makeRoom)
            } footer: { Text("Only episodes Siphon downloaded to keep a show topped up, oldest first.") }
            Section {
                Toggle("Save posters for offline", isOn: $prefs.saveArtwork)
                LabeledContent("Saved artwork", value: artwork.map { Format.bytes($0) } ?? "…")
            } footer: { Text("Saves the posters of your whole library on Wi-Fi, so it looks complete without a connection.") }
            if !watched.isEmpty {
                Section {
                    if confirming {
                        Text("\(Format.bytes(watched.reduce(0) { $0 + $1.bytesDone })) will be freed. The titles stay on your server.").font(.ui(.footnote)).foregroundStyle(theme.text2)
                        HStack {
                            Button("Remove \(watched.count) downloads", role: .destructive) { confirming = false; Task { for r in watched { await downloads.remove(r.id) } } }.buttonStyle(.borderless)
                            Spacer()
                            Button("Keep") { confirming = false }.buttonStyle(.borderless)
                        }
                    } else {
                        Button("Remove watched downloads", role: .destructive) { withAnimation { confirming = true } }
                    }
                }
            }
        }
        .task { artwork = await Task.detached { ImageCache.shared.bytes() }.value }
    }
}

struct LookSettings: View {
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @State private var importing = false
    var body: some View {
        @Bindable var prefs = prefs
        SettingsPage(title: "Look", about: "Colours and poster sizes. Every theme is free, and you can make your own.") {
            Section("Theme") {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 92), spacing: 12)], spacing: 14) {
                    ForEach(Theme.all + (prefs.customTheme.map { [Theme(palette: $0)] } ?? [])) { t in
                        let on = prefs.themeId == t.id
                        Button { prefs.themeId = t.id } label: {
                            VStack(spacing: 7) {
                                VStack(alignment: .leading, spacing: 6) {
                                    HStack(spacing: 5) {
                                        ForEach(0..<3, id: \.self) { _ in RoundedRectangle(cornerRadius: 3).fill(t.surface3) }
                                    }
                                    .frame(height: 26)
                                    RoundedRectangle(cornerRadius: 3).fill(t.accent).frame(width: 38, height: 9)
                                }
                                .padding(9).frame(maxWidth: .infinity, alignment: .leading)
                                .background(t.bg, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 11, style: .continuous).stroke(on ? theme.accent : theme.line, lineWidth: on ? 2.5 : 1))
                                Text(t.name).font(.ui(.footnote).weight(on ? .semibold : .regular)).foregroundStyle(on ? theme.text : theme.text2).lineLimit(1)
                            }
                        }
                        .buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
                    }
                }
                .padding(.vertical, 6)
                if prefs.themeId != "custom" {
                    ColorPicker("Accent colour", selection: Binding(get: { prefs.theme.accent }, set: { prefs.accentHex = $0.hexString }), supportsOpacity: false)
                    if !prefs.accentHex.isEmpty { Button("Use the theme's own accent") { prefs.accentHex = "" } }
                }
                NavigationLink { ThemeEditor() } label: { Text(prefs.customTheme == nil ? "Make your own theme" : "Edit your theme") }
                Button("Add a shared theme") { importing = true }
            }
            Section("Library") {
                Picker("Posters", selection: $prefs.posterSize) {
                    Text("Small").tag("small")
                    Text("Medium").tag("medium")
                    Text("Large").tag("large")
                }
                Toggle("Continue watching on Home", isOn: $prefs.showContinueWatching)
            }
        }
        .sheet(isPresented: $importing) { ThemeImportView() }
    }
}

// MARK: - Help

/// Walks the things Siphon depends on, one after the other, and says what to do about any that fail.
struct HelpSettings: View {
    @Environment(AppModel.self) private var app
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @State private var checks: [Checkup.Result] = []
    @State private var checking = false
    @State private var report: URL?
    @State private var marked = false

    var body: some View {
        @Bindable var prefs = prefs
        SettingsPage(title: "Help and support", about: "If something isn't working, check everything first. If that doesn't settle it, a report shows what happened.") {
            Section {
                ForEach(checks) { c in
                    VStack(alignment: .leading, spacing: 6) {
                        StateLine(color: c.ok ? theme.success : theme.danger, title: c.title, text: c.detail)
                        if let fix = c.fix { Button(fix.label) { fix.run(app); checks = [] }.font(.ui(.subheadline).weight(.semibold)).padding(.leading, 23) }
                    }
                }
                Button { Task { await check() } } label: {
                    HStack { Text(checking ? "Checking…" : (checks.isEmpty ? "Check everything" : "Check again")); if checking { Spacer(); ProgressView() } }
                }
                .disabled(checking)
            }
            Section {
                if let report { ShareLink(item: report) { Label("Share the report", systemImage: "square.and.arrow.up") } }
                Button(report == nil ? "Make a report" : "Make it again") { Task { report = await Checkup.report(app) } }
            } header: { Text("Report") } footer: {
                Text("One text file with what Siphon has been doing. Your sign-in, email, server address and people's names are left out. Titles of movies and shows are in it. It goes nowhere unless you share it.")
            }
            Section {
                Toggle("Debug mode", isOn: $prefs.debugLog)
                if prefs.debugLog { Button(marked ? "Marked" : "Mark this moment") { Log.info("===== Marked by the person ====="); marked = true } }
                Button("Delete the log", role: .destructive) { Log.shared.clear(); report = nil }
            } footer: { Text("Records in more detail for a week, then turns itself off. Turn it on, make the problem happen, mark the moment, and make a report.") }
        }
    }

    private func check() async {
        checking = true
        checks = []
        for step in Checkup.steps { checks.append(await step(app)) }
        checking = false
    }
}

struct AboutSettings: View {
    @Environment(\.theme) private var theme
    var body: some View {
        SettingsPage(title: "About", about: "Your Plex library on iPhone, iPad, Mac and Android, online and off.") {
            Section {
                LabeledContent("Version", value: Device.appVersion)
                LabeledContent("\(Device.platform)", value: Device.osVersion)
                Link("Siphon on GitHub", destination: URL(string: "https://github.com/au12/Siphon")!)
            }
            Section {
                Text("Free and open source under the MIT licence. It plays with mpv (LGPL) through MPVKit. Type: Fraunces and Radio Canada (SIL Open Font License). Not affiliated with Plex, Inc.")
                    .font(.ui(.footnote)).foregroundStyle(theme.text2)
            }
        }
    }
}
