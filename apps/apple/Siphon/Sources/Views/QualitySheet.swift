import SwiftUI
import SiphonCore

/// Choose a quality for one item or a batch: every option shows what will happen and how big it will be.
struct QualitySheet: View {
    var items: [PlexMetadata]
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(DownloadManager.self) private var downloads
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss

    @State private var full: [PlexMetadata] = []
    @State private var mediaIndex: Int?
    @State private var selected: String = ""
    @State private var loading = true
    @State private var error: String?
    @State private var adding = false
    /// The person chose to go past their storage limit for this download.
    @State private var pastLimit = false

    private struct Option: Identifiable {
        var preset: Preset
        var plans: [(PlexMetadata, Int, SourceMedia, DownloadPlan)]
        var id: String { preset.id }
        var bytes: Int64 { plans.reduce(0) { $0 + $1.3.bytes } }
        var exact: Bool { plans.allSatisfy { $0.3.exact } }
        var unavailable: Bool { plans.contains { $0.3.kind == .unavailable } }
        var first: DownloadPlan? { plans.first?.3 }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    header
                    if !session.canConvert {
                        Banner(kind: .warning, icon: "sparkles",
                               text: "Converting downloads uses Plex's Downloads feature, which needs Plex Pass on your Plex account. Without it, Siphon downloads the original file, which plays here as long as this device supports it.")
                    }
                    if loading {
                        ProgressView().frame(maxWidth: .infinity).padding(30)
                    } else if let error {
                        Banner(kind: .error, icon: "exclamationmark.triangle", text: error)
                    } else {
                        if items.count == 1, let m = full.first, m.media.count > 1 { versionPicker(m) }
                        VStack(spacing: 10) {
                            ForEach(options) { option in row(option) }
                        }
                        if let option = options.first(where: { $0.id == selected }), let plan = option.first {
                            Text(Format.explanation(plan, serverName: session.server?.name ?? "your server", hardware: nil))
                                .font(.ui(.footnote)).foregroundStyle(theme.text2).fixedSize(horizontal: false, vertical: true)
                            spaceNote(option)
                        }
                    }
                }
                .padding(20)
            }
            .screenBackground(theme)
            .safeAreaInset(edge: .bottom) {
                Button {
                    Task { await add() }
                } label: {
                    if adding { ProgressView().tint(theme.onAccent) } else { Text(buttonTitle) }
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(loading || error != nil || adding || selectedOption?.unavailable ?? true || !session.downloadsAllowed
                          || selectedOption.map { storagePlan($0).blocked != nil } ?? true)
                .padding(20)
                .background(theme.bg.opacity(0.95))
            }
            .navigationTitle("Download")
            .inlineTitle()
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.large])
        .frame(minWidth: 440, minHeight: 560)
        .task { await load() }
    }

    private var header: some View {
        HStack(spacing: 12) {
            if let m = items.first {
                PosterView(request: session.poster(m.type == "episode" ? (m.grandparentThumb ?? m.thumb) : m.thumb), title: m.title)
                    .frame(width: 54)
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(items.count == 1 ? (items[0].type == "episode" ? "\(items[0].grandparentTitle ?? "") · \(items[0].episodeLabel ?? "")" : items[0].title)
                                      : "\(items.count) episodes")
                    .font(.display(20)).foregroundStyle(theme.text).lineLimit(2)
                Text(items.count == 1 ? (items[0].type == "episode" ? items[0].title : items[0].year.map(String.init) ?? "")
                                      : (items.first?.grandparentTitle ?? ""))
                    .font(.ui(.caption)).foregroundStyle(theme.text3)
            }
        }
    }

    private func versionPicker(_ m: PlexMetadata) -> some View {
        Picker("Version", selection: Binding(get: { mediaIndex ?? m.bestMediaIndex }, set: { mediaIndex = $0 })) {
            ForEach(m.media.indices, id: \.self) { i in
                let media = m.media[i]
                Text([media.videoResolution.map { $0.uppercased() == "4K" ? "4K" : "\($0)p" }, media.videoCodec?.uppercased(),
                      media.parts.first?.size.map(Format.bytes)].compactMap { $0 }.joined(separator: " · ")).tag(i)
            }
        }
        .pickerStyle(.menu)
    }

    private func row(_ option: Option) -> some View {
        let isSelected = option.id == selected
        let plan = option.first
        return Button { if !option.unavailable { withAnimation(.snappy) { selected = option.id } } } label: {
            HStack(spacing: 12) {
                Image(systemName: isSelected ? "largecircle.fill.circle" : "circle")
                    .font(.ui(.title3)).foregroundStyle(isSelected ? theme.accent : theme.text3)
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text(option.preset.name).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text)
                        if option.id == recommended { Pill(text: "Recommended", tint: theme.accent) }
                        if plan?.kind == .remux { Pill(text: "Repackaged") }
                        if plan?.warning == true && !option.unavailable { Pill(text: "May stutter", tint: theme.danger) }
                    }
                    if let plan, let source = option.plans.first?.2 {
                        Text(option.unavailable ? "Needs Plex Pass" : Format.detail(plan, source: source))
                            .font(.ui(.caption)).foregroundStyle(theme.text2).lineLimit(2)
                    }
                }
                Spacer()
                Text(option.unavailable ? "—" : (option.exact ? "" : "≈") + Format.bytes(option.bytes))
                    .font(.ui(.subheadline).monospacedDigit().weight(.semibold)).foregroundStyle(option.unavailable ? theme.text3 : theme.text)
            }
            .padding(14)
            .background(isSelected ? theme.surface3 : theme.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(isSelected ? theme.accent.opacity(0.7) : theme.line))
            .opacity(option.unavailable ? 0.55 : 1)
        }
        .buttonStyle(.plain)
    }

    private func storagePlan(_ option: Option) -> StoragePlan {
        downloads.storagePlan(option.plans.map { StorageAdd(id: $0.0.ratingKey, bytes: $0.3.bytes, ignoreLimit: pastLimit) }, playing: app.playingId ?? app.playing?.id)
    }

    @ViewBuilder private func spaceNote(_ option: Option) -> some View {
        let free = DiskSpace.available(at: downloads.root) ?? 0
        let plan = storagePlan(option)
        if let blocked = plan.blocked, blocked.reason == "limit" {
            VStack(alignment: .leading, spacing: 8) {
                Label("This goes past your storage limit by \(Format.bytes(blocked.shortBytes)).", systemImage: "exclamationmark.triangle")
                    .font(.ui(.caption)).foregroundStyle(theme.danger)
                Button("Download anyway") { pastLimit = true }.buttonStyle(SecondaryButtonStyle())
            }
        } else if let blocked = plan.blocked {
            Label("Needs \(Format.bytes(blocked.shortBytes)) more free space on this device (\(Format.bytes(free)) free, \(prefs.keepFreeGB) GB kept free).",
                  systemImage: "exclamationmark.triangle")
                .font(.ui(.caption)).foregroundStyle(theme.danger)
        } else if !plan.evict.isEmpty {
            Label("Makes room by removing \(plan.evict.count) watched episode\(plan.evict.count == 1 ? "" : "s") that Siphon kept downloaded.",
                  systemImage: "arrow.3.trianglepath")
                .font(.ui(.caption)).foregroundStyle(theme.text2)
        } else {
            Label("\(Format.bytes(free)) free on this device.", systemImage: "internaldrive")
                .font(.ui(.caption)).foregroundStyle(theme.text3)
        }
    }

    private var options: [Option] {
        let caps = DeviceProfile.current()
        let server = session.serverCaps
        let all = Spec.presets.map { preset in
            Option(preset: preset, plans: full.compactMap { m in
                let index = items.count == 1 ? (mediaIndex ?? m.bestMediaIndex) : m.bestMediaIndex
                guard let source = m.sourceMedia(mediaIndex: index) else { return nil }
                return (m, index, source, Planner.plan(source, preset: preset, caps: caps, server: server, policy: prefs.policy))
            })
        }
        // A quality above the file's own would only download the original again, so it isn't offered twice.
        guard let original = all.first(where: { $0.id == "original" }) else { return all }
        return all.filter { o in o.id == "original" || o.bytes != original.bytes || o.plans.contains { $0.3.kind != .original } }
    }

    private var selectedOption: Option? { options.first { $0.id == selected } }

    /// Original when it plays as-is; otherwise the closest conversion.
    private var recommended: String {
        let opts = options
        if let o = opts.first(where: { $0.id == "original" }), o.plans.allSatisfy({ $0.3.reasons.contains("plays-as-is") }) { return "original" }
        return opts.first(where: { $0.id != "original" && !$0.unavailable })?.id ?? "original"
    }

    private var buttonTitle: String {
        guard let o = selectedOption else { return "Download" }
        let size = o.unavailable ? "" : " · \(o.exact ? "" : "≈")\(Format.bytes(o.bytes))"
        return (items.count == 1 ? "Download" : "Download \(items.count)") + size
    }

    private func load() async {
        guard let client = session.client else { error = "Not connected to your server."; loading = false; return }
        do {
            let needFetch = items.filter { $0.media.first?.parts.first?.streams.isEmpty ?? true }
            var byKey = Dictionary(items.map { ($0.ratingKey, $0) }, uniquingKeysWith: { a, _ in a })
            if !needFetch.isEmpty {
                for m in try await client.metadata(needFetch.map(\.ratingKey)) { byKey[m.ratingKey] = m }
            }
            full = items.compactMap { byKey[$0.ratingKey] }.filter(\.isPlayable)
            if full.isEmpty { error = "Nothing here can be downloaded." }
            let preferred = prefs.defaultPreset
            selected = options.first(where: { $0.id == preferred && !$0.unavailable })?.id ?? recommended
        } catch {
            self.error = "Couldn't read the file details from Plex: \(error.localizedDescription)"
        }
        loading = false
    }

    private func add() async {
        guard let option = selectedOption, let server = session.server else { return }
        let plan = storagePlan(option)
        guard plan.blocked == nil else { return }
        adding = true
        Notifier.requestIfNeeded()
        for id in plan.evict {
            if let r = downloads.record(id) { Log.info("Making room: removing watched \(r.displayTitle)") }
            await downloads.remove(id)
        }
        var added = 0
        for (m, index, source, plan) in option.plans {
            if await downloads.add(item: m, presetId: option.id, plan: plan, source: source, mediaIndex: index, server: server) != nil { added += 1 }
        }
        adding = false
        app.show(added == 1 ? "Added to Downloads" : "\(added) added to Downloads")
        dismiss()
    }
}
