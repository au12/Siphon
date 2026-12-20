import SwiftUI
import SiphonCore

/// Settings › Trackers: connect Trakt, Simkl, AniList and MyAnimeList.
struct TrackersView: View {
    @Environment(\.theme) private var theme
    @Environment(\.openURL) private var openURL
    @State private var device: (TrackerKind, DeviceCode)?
    @State private var waiting: Task<Void, Never>?
    @State private var pasteFor: TrackerKind?
    @State private var pasted = ""
    @State private var error: String?
    private var sync: TrackerSync { TrackerSync.shared }

    var body: some View {
        Form {
            Section {
                ForEach(TrackerKind.allCases, id: \.self) { kind in row(kind) }
            } footer: {
                Text("Siphon sends what you finish in Siphon, downloads and streams alike; watches made offline go once you're back online. Trakt and Simkl match by IMDb, TMDB and TVDB IDs; AniList and MyAnimeList by title, so only anime they list is updated.")
            }
            .listRowBackground(theme.surface)
            if let error { Section { Text(error).foregroundStyle(theme.danger) }.listRowBackground(theme.surface) }
        }
        .formStyle(.grouped)
        .scrollContentBackground(.hidden)
        .background(theme.bg.ignoresSafeArea())
        .navigationTitle("Trackers")
        .sheet(isPresented: Binding(get: { device != nil }, set: { if !$0 { cancel() } })) { codeSheet }
        .alert("Paste the AniList token", isPresented: Binding(get: { pasteFor != nil }, set: { if !$0 { pasteFor = nil } })) {
            TextField("Token", text: $pasted)
            Button("Connect") { if !pasted.isEmpty { sync.save(TrackerToken(access: pasted.trimmingCharacters(in: .whitespacesAndNewlines)), for: .anilist) }; pasted = "" }
            Button("Cancel", role: .cancel) { pasted = "" }
        } message: { Text("AniList shows a token after you approve Siphon. Copy it and paste it here.") }
    }

    @ViewBuilder private func row(_ kind: TrackerKind) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(kind.name).foregroundStyle(theme.text)
                Spacer()
                if !sync.available(kind) {
                    Text("Not set up in this build").font(.ui(.caption)).foregroundStyle(theme.text3)
                } else if sync.connected(kind) {
                    Button("Disconnect", role: .destructive) { sync.disconnect(kind) }
                } else {
                    Button("Connect") { connect(kind) }
                }
            }
            if let s = sync.status[kind] { Text(s).font(.ui(.caption)).foregroundStyle(theme.text3) }
        }
    }

    private func connect(_ kind: TrackerKind) {
        error = nil
        switch kind {
        case .trakt, .simkl:
            Task {
                do {
                    let code = try await sync.client.startDevice(kind)
                    device = (kind, code)
                    waiting = Task {
                        do { try await sync.waitForApproval(kind, code: code); device = nil }
                        catch is CancellationError {} catch { self.error = error.localizedDescription; device = nil }
                    }
                } catch { self.error = error.localizedDescription }
            }
        case .anilist:
            if let url = sync.client.anilistAuthorizeURL() { openURL(url); pasteFor = .anilist }
        case .mal:
            if let url = sync.malSignInURL() { openURL(url) }
        }
    }

    private func cancel() {
        waiting?.cancel()
        waiting = nil
        device = nil
    }

    @ViewBuilder private var codeSheet: some View {
        if let d = device {
            let kind = d.0, code = d.1
            VStack(spacing: 18) {
                Text("Connect \(kind.name)").font(.display(24)).foregroundStyle(theme.text)
                Text("On any device, go to").foregroundStyle(theme.text2)
                Link(code.verificationURL.absoluteString.replacingOccurrences(of: "https://", with: ""), destination: code.verificationURL)
                    .font(.ui(.title3).weight(.semibold)).foregroundStyle(theme.accent)
                Text(code.userCode).font(.system(size: 40, weight: .bold, design: .monospaced)).kerning(6).foregroundStyle(theme.text).textSelection(.enabled)
                HStack(spacing: 8) { ProgressView(); Text("Waiting for \(kind.name)…").font(.ui(.footnote)).foregroundStyle(theme.text3) }
                Button("Cancel") { cancel() }.buttonStyle(SecondaryButtonStyle())
            }
            .padding(30)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(theme.bg.ignoresSafeArea())
        }
    }
}
