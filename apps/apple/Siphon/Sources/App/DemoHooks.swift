import SwiftUI
import SiphonCore

/// End-to-end runs and screenshots against mock/server.py: each hook runs only with SIPHON_DEMO set and its own switch.
struct DemoHooks: ViewModifier {
    @Environment(AppModel.self) private var app
    @Environment(Session.self) private var session
    /// Screenshot runs open one of these over the app ("theme", "subtitles", "keep").
    @State private var demoSheet: String?
    @State private var together = WatchTogether.shared

    func body(content: Content) -> some View {
        content
        .task {
            // End-to-end runs: open a ready download in the player ("native", "mpv" or "any").
            guard Demo.server != nil, let which = UserDefaults.standard.string(forKey: "demoPlay") else { return }
            for _ in 0..<60 where !app.downloads.ready.contains(where: { which == "any" || $0.engine == which }) {
                try? await Task.sleep(nanoseconds: 500_000_000)
            }
            app.playing = app.downloads.ready.first { which == "any" || $0.engine == which }
        }
        .task {
            // Leak check: open and close the player this many times with each engine, some before the picture is there,
            // then rest, so that `heap` can count what's still alive.
            let times = UserDefaults.standard.integer(forKey: "demoReopen")
            guard Demo.server != nil, times > 0 else { return }
            for _ in 0..<60 where app.downloads.ready.isEmpty { try? await Task.sleep(nanoseconds: 500_000_000) }
            for i in 0..<times {
                for engine in ["native", "mpv"] {
                    app.playing = app.downloads.ready.first { $0.engine == engine }
                    try? await Task.sleep(nanoseconds: i % 2 == 0 ? 2_500_000_000 : 300_000_000)
                    app.playing = nil
                    try? await Task.sleep(nanoseconds: 700_000_000)
                }
            }
            Log.info("Demo: opened and closed the player \(times * 2) times")
        }
        .task {
            // End-to-end runs: connect every tracker to the mock (device codes, a pasted token, MyAnimeList's exchange).
            guard Demo.server != nil, UserDefaults.standard.bool(forKey: "demoTrackers") else { return }
            let sync = TrackerSync.shared
            for kind in [TrackerKind.trakt, .simkl] {
                if let code = try? await sync.client.startDevice(kind) { try? await sync.waitForApproval(kind, code: code) }
            }
            sync.save(TrackerToken(access: "anilist-token"), for: .anilist)
            if let token = try? await sync.client.malExchange(code: "mock-code", verifier: "demo") { sync.save(token, for: .mal) }
            Log.info("Demo: trackers connected: \(TrackerKind.allCases.filter(sync.connected).map(\.name).joined(separator: ", "))")
        }
        .task {
            // End-to-end runs: play (and download) the first album of the mock music library.
            guard Demo.server != nil, UserDefaults.standard.bool(forKey: "demoMusic") else { return }
            guard await app.waitForConnection(), let client = app.session.client, let server = app.session.server,
                  let album = try? await client.music(section: "3", type: 9, start: 0, size: 5).items.first,
                  let tracks = try? await client.children(album.ratingKey), !tracks.isEmpty else {
                Log.error("Demo: no music to play")
                return
            }
            let added = await MusicDownloads.add(tracks)
            Log.info("Demo: playing \(album.title) (\(added) tracks queued for download)")
            MusicPlayer.shared.play(tracks.compactMap { MusicTrack.make($0, serverId: server.id, client: client) }, from: 0)
        }
        .task {
            // End-to-end runs: stream a mock movie, at a quality that makes the server convert it ("4m") or as it is.
            guard Demo.server != nil, let title = UserDefaults.standard.string(forKey: "demoStream") else { return }
            guard await app.waitForConnection(), let client = app.session.client, let server = app.session.server,
                  let movie = try? await client.items(section: "1", start: 0, size: 20).items.first(where: { $0.title == title }) else {
                Log.error("Demo: nothing to stream")
                return
            }
            app.streaming = StreamRequest(serverId: server.id, ratingKey: movie.ratingKey, title: movie.title,
                                          quality: UserDefaults.standard.string(forKey: "demoStreamQuality"))
        }
        .task {
            // End-to-end runs: queue two movies and a shuffled season, show the queue, then play it.
            guard Demo.server != nil, UserDefaults.standard.bool(forKey: "demoPlayQueue") else { return }
            guard await app.waitForConnection(), let client = app.session.client,
                  let movies = try? await client.items(section: "1", start: 0, size: 5).items,
                  let show = try? await client.items(section: "2", start: 0, size: 20).items.first(where: { $0.title == "Kitchen Physics" }),
                  let season = try? await client.children(show.ratingKey).first(where: { $0.type == "season" }) else {
                Log.error("Demo: nothing to queue")
                return
            }
            let q = PlayQueue.shared
            q.clear()
            for m in movies.prefix(2) { _ = await q.add(m, scope: .items, app: app) }
            let n = await q.add(season, scope: .season, shuffle: true, app: app)
            _ = await q.add(movies[2], scope: .items, next: true, app: app)
            Log.info("Demo: queue has \(q.items.count) (\(n) shuffled episodes): \(q.items.map(\.displayTitle).joined(separator: " | "))")
            app.openTab = "queue"
            try? await Task.sleep(nanoseconds: 8_000_000_000)
            app.playQueue()
            Log.info("Demo: playing the queue, \(q.items.count) left")
        }
        .task {
            // End-to-end runs: host Watch Together from the player, join it from a second session on this device over
            // the loopback address, pause from the guest and check that the host's player paused.
            guard Demo.server != nil, UserDefaults.standard.bool(forKey: "demoTogether") else { return }
            for _ in 0..<80 where together.player == nil {
                try? await Task.sleep(nanoseconds: 500_000_000)
                if let p = together.lastOpened, together.role == .off, p.duration > 0 { together.startHosting(p.item, player: p) }
            }
            guard let host = together.player else { Log.error("Demo: Watch Together had no player to host"); return }
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            let guest = WatchTogether()
            guest.join(address: "127.0.0.1")
            for _ in 0..<20 where guest.hostItem == nil { try? await Task.sleep(nanoseconds: 500_000_000) }
            guard guest.hostItem != nil else { Log.error("Demo: Watch Together guest couldn't join"); guest.stop(); return }
            guest.command("pause")
            for _ in 0..<20 where !host.paused { try? await Task.sleep(nanoseconds: 250_000_000) }
            Log.info("Demo: Watch Together guest saw \(guest.hostItem?.title ?? "?"), \(together.people.count) joined, host \(host.paused ? "paused" : "still playing") after the guest paused")
            guest.command("play")
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            Log.info("Demo: Watch Together guest got \(guest.received) messages; host \(host.paused ? "paused" : "playing")")
            guest.stop()
        }
        .task(id: session.phase) {
            guard session.phase == .signedIn, let screen = Demo.screen, ["theme", "subtitles", "keep"].contains(screen) else { return }
            if screen == "keep" { for _ in 0..<40 where app.rules.rules.isEmpty { try? await Task.sleep(nanoseconds: 500_000_000) } }
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            demoSheet = screen
        }
        .sheet(item: Binding(get: { demoSheet.map(DemoSheet.init) }, set: { demoSheet = $0?.id })) { sheet in
            switch sheet.id {
            case "theme": NavigationStack { ThemeEditor() }
            case "subtitles": NavigationStack { SubtitleStyleView() }
            default:
                if let rule = app.rules.rules.first { KeepSheet(showKey: rule.ratingKey, title: rule.title, thumb: rule.thumb) }
            }
        }
    }
}

struct DemoSheet: Identifiable { var id: String }
