import SwiftUI
import SiphonCore

/// Finds subtitles through the server (OpenSubtitles and the other sources Plex uses), adds the chosen one to the
/// title on the server, and shows it at once. For a download, the file is saved with it, so it works offline too.
struct SubtitleSearchView: View {
    var model: PlayerModel
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @Environment(\.theme) private var theme
    @State private var language = SubtitleSearchView.defaultLanguage
    @State private var results: [PlexStream] = []
    @State private var searching = false
    @State private var adding: String?
    @State private var error: String?

    static var defaultLanguage: String { Languages.key(Locale.preferredLanguages.first) ?? "eng" }

    /// Languages offered: the device's own first, then the most common.
    private var languages: [(String, String)] {
        let common = ["eng", "spa", "fra", "deu", "ita", "por", "nld", "swe", "nor", "dan", "fin", "pol", "rus", "tur", "ara", "heb", "hin",
                      "jpn", "kor", "zho", "tha", "vie", "ind", "ell", "ces", "hun", "ron", "ukr"]
        var codes = Locale.preferredLanguages.compactMap { Languages.key($0) }
        for c in common where !codes.contains(c) { codes.append(c) }
        return codes.map { ($0, Locale.current.localizedString(forLanguageCode: $0) ?? $0) }
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Picker("Language", selection: $language) {
                        ForEach(languages, id: \.0) { Text($0.1).tag($0.0) }
                    }
                } footer: {
                    Text("Plex fetches the subtitles and adds them to this title on your server, so every app sees them.")
                }
                .listRowBackground(theme.surface)
                Section {
                    if searching {
                        HStack { ProgressView(); Text("Searching…").foregroundStyle(theme.text2) }
                    } else if results.isEmpty && error == nil {
                        Text("Nothing found in this language.").foregroundStyle(theme.text3)
                    }
                    ForEach(results, id: \.id) { r in
                        Button { Task { await add(r) } } label: {
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(r.displayTitle ?? r.title ?? "Subtitles").foregroundStyle(theme.text)
                                    Text([r.providerTitle, r.codec?.uppercased(), r.hearingImpaired == true ? "For the hard of hearing" : nil]
                                        .compactMap { $0 }.joined(separator: " · "))
                                        .font(.ui(.caption)).foregroundStyle(theme.text3)
                                }
                                Spacer()
                                if adding == r.key { ProgressView() } else if let score = r.score { Text("\(Int(score))").font(.ui(.caption).monospacedDigit()).foregroundStyle(theme.text2) }
                            }
                        }
                        .disabled(adding != nil)
                    }
                    if let error { Text(error).foregroundStyle(theme.danger).font(.ui(.footnote)) }
                }
                .listRowBackground(theme.surface)
            }
            .screenBackground(theme)
            .navigationTitle("Find subtitles")
            .inlineTitle()
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
            .task(id: language) { await search() }
        }
    }

    private func client() async -> PlexServerClient? {
        if let c = model.item.stream?.client { return c }
        return await app.session.client(for: model.item.serverId)
    }

    private func search() async {
        searching = true
        error = nil
        defer { searching = false }
        guard let client = await client() else { error = "Not connected to the server."; results = []; return }
        do {
            results = try await client.searchSubtitles(ratingKey: model.item.ratingKey, language: language)
        } catch {
            results = []
            self.error = "Couldn't search: \(error.localizedDescription)"
        }
    }

    private func add(_ result: PlexStream) async {
        guard let key = result.key, let client = await client() else { return }
        adding = key
        defer { adding = nil }
        do {
            let before = Set(model.item.source.subtitles.map(\.id))
            try await client.addSubtitle(ratingKey: model.item.ratingKey, key: key)
            // The server now lists the new file with the title's streams; fetch it like any subtitle file.
            let meta = try await client.metadata(model.item.ratingKey)
            guard let source = meta.sourceMedia(mediaIndex: model.item.stream?.mediaIndex ?? meta.bestMediaIndex),
                  let added = source.subtitles.last(where: { !before.contains($0.id) && $0.external && $0.isText && $0.key != nil }) ?? source.subtitles.last(where: { $0.external && $0.isText && $0.key != nil }),
                  let streamKey = added.key else {
                error = "The server added it, but didn't list a file Siphon can load."
                return
            }
            let (data, _) = try await client.http.send("GET", client.absolute(streamKey), token: client.token, timeout: 30)
            let ext = added.codec == "webvtt" ? "vtt" : added.codec
            let sub = LocalSubtitle(streamId: added.id, fileName: "sub-\(added.id).\(ext)", codec: added.codec, language: added.language ?? language,
                                    title: added.title ?? result.providerTitle, forced: added.forced)
            let url: URL
            if model.item.stream == nil, let saved = app.downloads.addSubtitle(model.item.id, sub: sub, data: data) {
                url = saved
            } else {
                url = FileManager.default.temporaryDirectory.appendingPathComponent("stream-subtitles/\(model.item.ratingKey)/\(sub.fileName)")
                try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
                try data.write(to: url, options: .atomic)
            }
            model.addSubtitleFile(sub, url: url)
            Log.info("Added subtitles from \(result.providerTitle ?? "search") to \(model.item.displayTitle)")
            dismiss()
        } catch {
            self.error = "Couldn't add them: \(error.localizedDescription)"
        }
    }
}
