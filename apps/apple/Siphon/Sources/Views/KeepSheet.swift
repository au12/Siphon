import SwiftUI
import SiphonCore

/// "Keep downloaded" for a show: the next few unwatched episodes stay on the device, refreshed automatically.
struct KeepSheet: View {
    var showKey: String
    var title: String
    var thumb: String?
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss

    @State private var limit = 3
    @State private var presetId = "original"
    @State private var removeWatched: RemoveWatched = .day
    @State private var includeSpecials = false
    @State private var confirmStop = false
    @State private var loaded = false
    @State private var fill = 0.0

    private var existing: KeepRule? {
        session.server.flatMap { app.rules.rule(serverId: $0.id, showKey: showKey) }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack(spacing: 14) {
                        DropFill(fraction: fill).frame(width: 44, height: 56)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(title).font(.display(20)).foregroundStyle(theme.text).lineLimit(2)
                            Text(existing == nil ? "Siphon keeps the next episodes downloaded and removes the ones you've watched."
                                                 : statusText(existing!))
                                .font(.ui(.caption)).foregroundStyle(theme.text2).fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .padding(.vertical, 4)
                }
                .listRowBackground(theme.surface)

                Section {
                    Picker("Keep", selection: $limit) {
                        ForEach([1, 2, 3, 5, 10], id: \.self) { n in Text("Next \(n)").tag(n) }
                        Text("All unwatched").tag(0)
                    }
                    Picker("Quality", selection: $presetId) {
                        ForEach(Spec.presets, id: \.id) { Text($0.name).tag($0.id) }
                    }
                    Picker("When one is watched", selection: $removeWatched) {
                        Text("Remove it right away").tag(RemoveWatched.now)
                        Text("Remove it after a day").tag(RemoveWatched.day)
                        Text("Keep it").tag(RemoveWatched.never)
                    }
                    Toggle("Include specials", isOn: $includeSpecials)
                } footer: {
                    Text("Siphon checks for new episodes when it opens and in the background. Downloads follow your download settings (Wi-Fi only, charging, storage limit). Episodes you download yourself are never removed.")
                }
                .listRowBackground(theme.surface)

                if let rule = existing, let note = rule.note {
                    Section { Label(note, systemImage: "exclamationmark.circle").font(.ui(.footnote)).foregroundStyle(theme.danger) }
                        .listRowBackground(theme.surface)
                }

                if existing != nil {
                    Section {
                        Button("Stop keeping downloaded", role: .destructive) { confirmStop = true }
                    }
                    .listRowBackground(theme.surface)
                }
            }
            .formStyle(.grouped)
            .scrollContentBackground(.hidden)
            .background(theme.bg.ignoresSafeArea())
            .navigationTitle("Keep downloaded")
            .inlineTitle()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button(existing == nil ? "Keep" : "Save") { save() }.disabled(session.server == nil) }
            }
            .confirmationDialog("Stop keeping \(title) downloaded?", isPresented: $confirmStop, titleVisibility: .visible) {
                Button("Stop, keep the downloads") { stop(remove: false) }
                Button("Stop and remove its downloads", role: .destructive) { stop(remove: true) }
            } message: {
                Text("Downloads you keep become ordinary downloads.")
            }
        }
        .frame(minWidth: 420, minHeight: 520)
        .onAppear(perform: load)
    }

    private func statusText(_ rule: KeepRule) -> String {
        let mine = app.rules.downloads(of: rule)
        let ready = mine.filter { $0.state == .ready && !$0.watched }.count
        let coming = mine.filter { $0.state.isActive }.count
        var parts = ["\(ready) ready"]
        if coming > 0 { parts.append("\(coming) on the way") }
        if let checked = rule.lastChecked { parts.append("checked \(checked.formatted(.relative(presentation: .named)))") }
        return parts.joined(separator: " · ")
    }

    private func load() {
        guard !loaded else { return }
        loaded = true
        if let r = existing {
            limit = r.limit; presetId = r.presetId; removeWatched = r.removeWatched; includeSpecials = r.includeSpecials
            let mine = app.rules.downloads(of: r)
            let ready = mine.filter { $0.state == .ready && !$0.watched }.count
            withAnimation(.easeInOut(duration: 0.9)) { fill = r.limit > 0 ? min(1, Double(ready) / Double(r.limit)) : (ready > 0 ? 1 : 0) }
        } else {
            presetId = prefs.defaultPreset
            withAnimation(.easeInOut(duration: 1.2).delay(0.2)) { fill = 0.6 }
        }
    }

    private func save() {
        guard let server = session.server else { return }
        var rule = existing ?? KeepRule(serverId: server.id, serverName: server.name, ratingKey: showKey, title: title,
                                        thumb: thumb, limit: limit, presetId: presetId, removeWatched: removeWatched)
        rule.limit = limit
        rule.presetId = presetId
        rule.removeWatched = removeWatched
        rule.includeSpecials = includeSpecials
        rule.enabled = true
        Notifier.requestIfNeeded()
        withAnimation(.spring(response: 0.5, dampingFraction: 0.7)) { fill = 1 }
        let isNew = existing == nil
        Task {
            await app.rules.save(rule)
            app.show(isNew ? "Keeping \(title) downloaded" : "Saved")
        }
        dismiss()
    }

    private func stop(remove: Bool) {
        guard let rule = existing else { return }
        Task { await app.rules.stop(rule, removeDownloads: remove) }
        dismiss()
    }
}

/// The brand's drop with liquid at `fraction`, and a gentle wave on top.
struct DropFill: View {
    var fraction: Double
    @Environment(\.theme) private var theme

    var body: some View {
        TimelineView(.animation(minimumInterval: 1 / 30, paused: fraction <= 0 || fraction >= 1)) { context in
            let phase = context.date.timeIntervalSinceReferenceDate
            ZStack {
                DropShape().fill(theme.surface3)
                Wave(level: fraction, phase: phase * 2.2)
                    .fill(theme.brassGradient)
                    .clipShape(DropShape())
                DropShape().stroke(theme.accent.opacity(0.7), lineWidth: 1.5)
            }
        }
        .animation(.easeInOut(duration: 0.8), value: fraction)
        .accessibilityLabel("\(Int(fraction * 100)) percent")
    }
}

/// A liquid surface at `level` (0 empty, 1 full).
struct Wave: Shape {
    var level: Double
    var phase: Double

    var animatableData: Double {
        get { level }
        set { level = newValue }
    }

    func path(in rect: CGRect) -> Path {
        var p = Path()
        let y = rect.maxY - rect.height * level
        let amplitude = level <= 0 || level >= 1 ? 0 : rect.height * 0.035
        p.move(to: CGPoint(x: rect.minX, y: rect.maxY))
        p.addLine(to: CGPoint(x: rect.minX, y: y))
        let steps = 24
        for i in 0...steps {
            let x = rect.minX + rect.width * Double(i) / Double(steps)
            let angle = Double(i) / Double(steps) * .pi * 2 + phase
            p.addLine(to: CGPoint(x: x, y: y + sin(angle) * amplitude))
        }
        p.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
        p.closeSubpath()
        return p
    }
}
