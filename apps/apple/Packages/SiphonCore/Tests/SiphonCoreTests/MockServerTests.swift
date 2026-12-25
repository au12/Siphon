import XCTest
@testable import SiphonCore
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Runs the client against mock/server.py: sign-in, browsing, a conversion through the Downloads queue, and
/// watch-state sync. Skipped when python3 isn't available or SIPHON_MOCK=0.
final class MockServerTests: XCTestCase {
    static var process: Process?
    static var port = 0

    override class func setUp() {
        super.setUp()
        guard ProcessInfo.processInfo.environment["SIPHON_MOCK"] != "0" else { return }
        let script = specURL("presets.json").deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("mock/server.py")
        port = Int.random(in: 41000...48000)
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        p.arguments = ["python3", script.path, "--port", String(port), "--host", "127.0.0.1", "--convert-seconds", "1", "--pin-polls", "1"]
        p.standardOutput = FileHandle.nullDevice
        p.standardError = FileHandle.nullDevice
        do { try p.run() } catch { return }
        process = p
        let deadline = Date().addingTimeInterval(180)
        while Date() < deadline {
            if let data = try? Data(contentsOf: URL(string: "http://127.0.0.1:\(port)/identity")!), !data.isEmpty { return }
            Thread.sleep(forTimeInterval: 0.25)
        }
    }

    override class func tearDown() {
        process?.terminate()
        process = nil
        super.tearDown()
    }

    var base: URL { URL(string: "http://127.0.0.1:\(Self.port)")! }
    lazy var http = PlexHTTP(client: ClientInfo(version: "0.1.0", identifier: "test-client", platform: "Linux",
                                                platformVersion: "1", device: "Test", deviceName: "Tests"))

    override func setUpWithError() throws {
        try XCTSkipIf(Self.process == nil, "mock server not running")
    }

    func testSignInAndBrowse() async throws {
        let tv = PlexTV(http: http, base: base, clientsBase: base)
        let pin = try await tv.createPin(strong: true)
        XCTAssertEqual(pin.code.count, 25)
        XCTAssertTrue(tv.authURL(pin: pin, forward: "siphon://auth").absoluteString.contains("forwardUrl=siphon%3A%2F%2Fauth"))
        let token = try await tv.waitForToken(pin, every: 0.1, timeout: 10)
        XCTAssertEqual(token, "mock-token")
        let account = try await tv.account(token: token)
        XCTAssertTrue(account.hasPlexPass)
        let servers = try await tv.servers(token: token)
        XCTAssertEqual(servers.count, 1)
        let url = await ConnectionPicker.pick(servers[0], http: http)
        XCTAssertEqual(url?.port, Self.port)
        let server = PlexServerClient(base: try XCTUnwrap(url), token: token, http: http)
        let info = try await server.info()
        XCTAssertEqual(info.myPlexSubscription, true)
        XCTAssertEqual(info.allowSync, true)
        let hevc = await server.hevcEncoding()
        XCTAssertEqual(hevc, true)
        let sections = try await server.sections()
        XCTAssertEqual(sections.map(\.title), ["Movies", "TV Shows", "Music"])
        let page = try await server.items(section: "1", start: 2, size: 3)
        XCTAssertEqual(page.total, 8)
        XCTAssertEqual(page.items.count, 3)
        let hubs = try await server.hubs()
        XCTAssertEqual(hubs.first?.title, "Continue Watching")
        let shows = try await server.items(section: "2", start: 0, size: 50).items
        let seasons = try await server.children(shows[0].ratingKey)
        let episodes = try await server.children(seasons[0].ratingKey)
        XCTAssertEqual(episodes.first?.episodeLabel, "S1 E1")
        let found = try await server.search("comet")
        XCTAssertEqual(found.first?.title, "Paper Comets")
    }

    func testConversionThroughDownloadsQueue() async throws {
        let server = PlexServerClient(base: base, token: "mock-token", http: http)
        let movies = try await server.items(section: "1", start: 0, size: 50).items
        let meta = try await server.metadata(try XCTUnwrap(movies.first { $0.title == "The Quiet Meridian" }).ratingKey)
        let source = try XCTUnwrap(meta.sourceMedia(mediaIndex: 0))
        XCTAssertEqual(source.video?.hdr, .hdr10)
        let devices = try JSONDecoder().decode([String: DeviceCaps].self, from: Data(contentsOf: specURL("devices.json")))
        let plan = try XCTUnwrap(Planner.plan(source, presetId: "720", caps: devices["iphone-11"]!, server: ServerCaps(canConvert: true, hevcEncoding: true), policy: PlaybackPolicy()))
        XCTAssertEqual(plan.kind, .convert)

        let queue = try await server.createDownloadQueue()
        let item = try await server.addToQueue(queue: queue, plan: plan, ratingKey: meta.ratingKey, mediaIndex: 0, partIndex: nil,
                                               location: "lan", session: "test-session")
        var status = PlexQueueItem.Status.unknown
        var sawProgress = false
        for _ in 0..<60 where status != .available {
            let items = try await server.queueItems(queue: queue)
            let mine = try XCTUnwrap(items.first { $0.id == item })
            status = mine.status
            if mine.status == .processing { sawProgress = sawProgress || mine.progress != nil; XCTAssertEqual(mine.hardware, true) }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        XCTAssertEqual(status, .available)
        XCTAssertTrue(sawProgress)

        // Probe the size with a one-byte range, then fetch the file in chunks and check the signature.
        let mediaURL = server.queueMediaURL(queue: queue, item: item)
        let (_, probe) = try await http.send("GET", mediaURL, token: "mock-token", headers: ["Range": "bytes=0-0"])
        XCTAssertEqual(probe.statusCode, 206)
        let total = try XCTUnwrap(ContentRange(probe.value(forHTTPHeaderField: "Content-Range"))?.total)
        var file = Data()
        for r in Chunking.ranges(total: total, chunk: 1 << 20) {
            let (data, resp) = try await http.send("GET", mediaURL, token: "mock-token", headers: ["Range": r.header])
            XCTAssertEqual(ContentRange(resp.value(forHTTPHeaderField: "Content-Range"))?.start, r.start)
            XCTAssertEqual(Int64(data.count), r.length)
            file.append(data)
        }
        XCTAssertEqual(Int64(file.count), total)
        XCTAssertEqual(plan.container, "mkv")
        XCTAssertTrue(ContainerSignature.matches(file, container: plan.container ?? "mkv"))
        try await server.removeQueueItem(queue: queue, item: item)
        let after = try await server.queueItems(queue: queue)
        XCTAssertFalse(after.contains { $0.id == item })
    }

    func testKeepRuleAgainstTheServer() async throws {
        let server = PlexServerClient(base: base, token: "mock-token", http: http)
        let shows = try await server.items(section: "2", start: 0, size: 50).items
        let show = try XCTUnwrap(shows.first { $0.title == "Kitchen Physics" })
        func episodes() async throws -> [RuleEpisode] {
            try await server.allLeaves(show.ratingKey).map { RuleEpisode(ratingKey: $0.ratingKey, season: $0.parentIndex ?? 1, episode: $0.index ?? 0, watched: $0.isWatched) }
        }
        let rule = RuleSpec(id: "r1", limit: 3, removeWatched: .now)
        let first = RulePlanner.plan(rule, episodes: try await episodes(), records: [], now: 0)
        XCTAssertEqual(first.add.count, 3)
        XCTAssertEqual(first.remove, [])

        // The batch fetch brings markers, so a download keeps skip intro and credits.
        let items = try await server.metadata(first.add)
        XCTAssertEqual(items.map(\.ratingKey), first.add)
        let markers = try XCTUnwrap(items.first?.sourceMedia(mediaIndex: 0)?.markers)
        XCTAssertEqual(markers.map(\.type), ["intro", "credits"])

        // The first kept episode is watched somewhere: it goes, and the next one comes.
        try await server.scrobble(ratingKey: first.add[0])
        let records = first.add.map { RuleRecord(id: "srv-\($0)", ratingKey: $0, ruleId: "r1", state: "ready", watched: $0 == first.add[0], watchedAt: 0) }
        let second = RulePlanner.plan(rule, episodes: try await episodes(), records: records, now: 10)
        XCTAssertEqual(second.remove, ["srv-\(first.add[0])"])
        XCTAssertEqual(second.add.count, 1)
        XCTAssertFalse(first.add.contains(second.add[0]))
        try await server.unscrobble(ratingKey: first.add[0])
    }

    func testOriginalDownloadRangesAndWatchState() async throws {
        let server = PlexServerClient(base: base, token: "mock-token", http: http)
        let movies = try await server.items(section: "1", start: 0, size: 50).items
        let meta = try await server.metadata(movies[0].ratingKey)
        let part = try XCTUnwrap(meta.media.first?.parts.first)
        let (head, resp) = try await http.send("GET", server.partURL(try XCTUnwrap(part.key)), token: "mock-token", headers: ["Range": "bytes=0-1023"])
        XCTAssertEqual(resp.statusCode, 206)
        XCTAssertEqual(ContentRange(resp.value(forHTTPHeaderField: "Content-Range"))?.total, part.size)
        XCTAssertTrue(ContainerSignature.matches(head, container: meta.sourceMedia(mediaIndex: 0)!.container))

        try await server.setProgress(ratingKey: meta.ratingKey, timeMs: 12_000)
        try await server.scrobble(ratingKey: meta.ratingKey)
        let log = try JSONSerialization.jsonObject(with: try await http.send("GET", PlexHTTP.url(base, "/mock/timeline"), token: "mock-token").0) as? [[String: String]]
        XCTAssertTrue(log?.contains { $0["path"] == "/:/progress" && $0["time"] == "12000" && $0["key"] == meta.ratingKey } ?? false)
        let fresh = try await server.metadata(meta.ratingKey)
        XCTAssertTrue(fresh.isWatched)
        do {
            _ = try await PlexServerClient(base: base, token: "wrong", http: http).sections()
            XCTFail("expected unauthorized")
        } catch let e as PlexError {
            XCTAssertEqual(e, .unauthorized)
        }
    }

    /// v0.4: tracker sign-in (device codes, MyAnimeList's exchange) and history updates to all four services.
    func testTrackers() async throws {
        let creds = TrackerCredentials(traktClientId: "id", traktClientSecret: "secret", simklClientId: "id", anilistClientId: "id", malClientId: "id")
        let trackers = TrackerClient(credentials: creds, endpoints: TrackerEndpoints(mock: base))
        // Trakt: a code, one "pending" poll, then the token.
        let code = try await trackers.startDevice(.trakt)
        XCTAssertEqual(code.userCode, "MOCK1234")
        do { _ = try await trackers.pollDevice(.trakt, code); XCTFail("first poll should be pending") } catch let e as TrackerError { XCTAssertEqual(e, .pending) }
        let trakt = try await trackers.pollDevice(.trakt, code)
        XCTAssertEqual(trakt.access, "trakt-token")
        let pin = try await trackers.startDevice(.simkl)
        do { _ = try await trackers.pollDevice(.simkl, pin); XCTFail("first poll should be pending") } catch let e as TrackerError { XCTAssertEqual(e, .pending) }
        let simkl = try await trackers.pollDevice(.simkl, pin)
        let mal = try await trackers.malExchange(code: "mock-code", verifier: "verifier")
        // An episode from the mock library, with its show for the show's IDs.
        let client = PlexServerClient(base: base, token: "mock-token", http: http)
        let shows = try await client.items(section: "2", start: 0, size: 5).items
        let episode = try await client.allLeaves(shows[0].ratingKey)[2]
        let full = try await client.metadata(episode.ratingKey)
        let show = try await client.metadata(shows[0].ratingKey)
        XCTAssertNotNil(full.externalIds["tvdb"])
        let w = WatchedItem(item: full, show: show, watchedAt: 1_800_000_000)
        try await trackers.send(w, to: .trakt, token: trakt)
        try await trackers.send(w, to: .simkl, token: simkl)
        try await trackers.send(w, to: .anilist, token: TrackerToken(access: "anilist-token"))
        try await trackers.send(w, to: .mal, token: mal)
        let (data, _) = try await URLSession.shared.data(from: base.appendingPathComponent("mock/trackers"))
        let log = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [[String: Any]])
        XCTAssertEqual(log.map { $0["tracker"] as? String }, ["trakt", "simkl", "anilist", "mal"])
        let episodes = (log[0]["body"] as? [String: Any])?["episodes"] as? [[String: Any]]
        XCTAssertEqual((episodes?.first?["ids"] as? [String: Any])?["tvdb"] as? Int, Int(full.externalIds["tvdb"] ?? ""))
        XCTAssertEqual(((log[2]["body"] as? [String: Any])?["variables"] as? [String: Any])?["progress"] as? Int, full.index)
    }

    /// v0.5: native sign-in with a password, and two-step verification.
    func testPasswordSignIn() async throws {
        let tv = PlexTV(http: http, base: base, clientsBase: base)
        let token = try await tv.signIn(login: "demo", password: "siphon-demo")
        XCTAssertEqual(token, "mock-token")
        do { _ = try await tv.signIn(login: "demo", password: "wrong"); XCTFail("wrong password must fail") }
        catch let e as PlexError { XCTAssertEqual(e, .badCredentials("That email, username or password isn't right.")) }
        do { _ = try await tv.signIn(login: "twostep", password: "siphon-demo"); XCTFail("needs a code") }
        catch let e as PlexError { XCTAssertEqual(e, .verificationRequired) }
        do { _ = try await tv.signIn(login: "twostep", password: "siphon-demo", code: "000000"); XCTFail("wrong code") }
        catch let e as PlexError { if case .badCredentials = e {} else { XCTFail("\(e)") } }
        let twoStep = try await tv.signIn(login: "twostep", password: "siphon-demo", code: "123456")
        XCTAssertEqual(twoStep, "mock-token")
        // A password with characters that need escaping still goes through as typed.
        XCTAssertEqual(PlexTV.formEncode("a&b=c d+é"), "a%26b%3Dc%20d%2B%C3%A9")
    }

    /// v0.5: library reads are saved and can be read back from the device alone; a library filters by title.
    func testCacheAndLibraryFilter() async throws {
        let store = MemoryStore()
        PlexCache.store = store
        defer { PlexCache.store = nil }
        let client = PlexServerClient(base: base, token: "mock-token", http: http, cacheScope: "server-1|1")
        do {
            _ = try await PlexCache.$cacheOnly.withValue(true) { try await client.hubs() }
            XCTFail("nothing saved yet, so a device-only read must miss")
        } catch let e as PlexError { XCTAssertEqual(e, .cacheMiss) }
        let fresh = try await client.items(section: "2", start: 0, size: 20)
        let cached = try await PlexCache.$cacheOnly.withValue(true) { try await client.items(section: "2", start: 0, size: 20) }
        XCTAssertEqual(cached.items.map(\.ratingKey), fresh.items.map(\.ratingKey))
        XCTAssertEqual(cached.total, fresh.total)
        // Another profile on the same server keeps its own saved answers.
        let other = PlexServerClient(base: base, token: "other-token", http: http, cacheScope: "server-1|2")
        do {
            _ = try await PlexCache.$cacheOnly.withValue(true) { try await other.items(section: "2", start: 0, size: 20) }
            XCTFail("one profile must not read another profile's saved answers")
        } catch let e as PlexError { XCTAssertEqual(e, .cacheMiss) }
        // Searching inside a library: Plex's title filter, on the server.
        let all = try await client.items(section: "1", start: 0, size: 50)
        let word = String(all.items[0].title.split(separator: " ").last ?? "")
        let found = try await client.items(section: "1", start: 0, size: 50, title: word.lowercased())
        XCTAssertFalse(found.items.isEmpty)
        XCTAssertTrue(found.items.allSatisfy { $0.title.lowercased().contains(word.lowercased()) })
        XCTAssertLessThanOrEqual(found.total, all.total)
    }

    /// v0.3: music with lyrics, collections, playlists, search, Home profiles, subtitle search, streaming and ratings.
    func testFullClient() async throws {
        let tv = PlexTV(http: http, base: base, clientsBase: base)
        let server = PlexServerClient(base: base, token: "mock-token", http: http)

        // Music: artists, albums, tracks, and LRC lyrics that parse into timed lines.
        let artists = try await server.items(section: "3", start: 0, size: 50).items
        XCTAssertEqual(artists.map(\.type), ["artist", "artist"])
        let albums = try await server.children(artists[0].ratingKey)
        XCTAssertEqual(albums.first?.type, "album")
        let tracks = try await server.children(albums[0].ratingKey)
        XCTAssertEqual(tracks.count, 4)
        XCTAssertTrue(tracks.allSatisfy(\.isTrack))
        let lyricsKey = try XCTUnwrap(tracks[0].lyricsKey)
        XCTAssertNil(tracks[1].lyricsKey)
        let lyrics = LyricsParser.parse(try await server.lyrics(lyricsKey))
        XCTAssertEqual(lyrics.synced.first, LyricLine(ms: 1000, text: "The ferry leaves at six"))
        XCTAssertEqual(LyricsParser.index(lyrics.synced, at: 9000), 2)
        let allAlbums = try await server.music(section: "3", type: 9, start: 0, size: 50)
        XCTAssertEqual(allAlbums.total, 4)

        // Collections, playlists and a library's rows.
        let collections = try await server.collections(section: "1")
        XCTAssertEqual(collections.map(\.title), ["Lighthouses & Trains"])
        let inCollection = try await server.collectionItems(collections[0].ratingKey)
        XCTAssertEqual(inCollection.count, 3)
        let audioLists = try await server.playlists(type: "audio")
        XCTAssertEqual(audioLists.map(\.playlistType), ["audio"])
        let mix = try await server.playlistItems(audioLists[0].ratingKey)
        XCTAssertEqual(mix.count, 5)
        XCTAssertTrue(mix.allSatisfy(\.isTrack))
        let allLists = try await server.playlists()
        XCTAssertEqual(allLists.count, 2)
        let rows = try await server.sectionHubs("3")
        XCTAssertEqual(rows.map(\.title), ["Recently Added", "Recently Added Albums"])

        // Search: one row per kind.
        let found = try await server.searchHubs("the")
        XCTAssertEqual(found.map(\.type), ["movie", "artist", "track"])

        // Plex Home: a protected profile needs its PIN.
        let users = try await tv.homeUsers(token: "mock-token")
        XCTAssertEqual(users.map(\.title), ["Siphon Demo", "Robin"])
        XCTAssertTrue(users[1].protected)
        do {
            _ = try await tv.switchUser(uuid: users[1].uuid, pin: "0000", token: "mock-token")
            XCTFail("a wrong PIN switched profiles")
        } catch PlexError.wrongPin {}
        let kidToken = try await tv.switchUser(uuid: users[1].uuid, pin: "1234", token: "mock-token")
        XCTAssertEqual(kidToken, "mock-token-kid")
        let kid = try await tv.account(token: kidToken)
        XCTAssertEqual(kid.title, "Robin")
        let kidServers = try await tv.servers(token: kidToken)
        XCTAssertEqual(kidServers.first?.accessToken, kidToken)

        // Subtitle search: results best first, and an added one shows up on the title.
        let movie = try await server.items(section: "1", start: 0, size: 1).items[0]
        let subs = try await server.searchSubtitles(ratingKey: movie.ratingKey, language: "eng")
        XCTAssertEqual(subs.count, 3)
        XCTAssertEqual(subs.map { $0.score ?? 0 }, subs.map { $0.score ?? 0 }.sorted(by: >))
        try await server.addSubtitle(ratingKey: movie.ratingKey, key: try XCTUnwrap(subs[0].key))
        let after = try await server.metadata(movie.ratingKey)
        XCTAssertTrue(after.media[0].parts[0].streams.contains { $0.displayTitle?.contains("OpenSubtitles") == true })

        // Streaming: the decision, then the HLS playlist the player opens, then stopping the session.
        let source = try XCTUnwrap(after.sourceMedia(mediaIndex: 0))
        let sp = StreamPlan(kind: .transcode, engine: "native", kbps: 2000, width: 1280, height: 720, reasons: ["over-bitrate"])
        let decision = try await server.streamDecision(sp, ratingKey: movie.ratingKey, mediaIndex: 0, network: "remote", session: "test-session-1", offsetMs: 5000)
        XCTAssertTrue(decision.allowed)
        XCTAssertEqual(decision.generalDecisionCode, 1001)
        let playlistURL = server.streamURL(sp, ratingKey: movie.ratingKey, mediaIndex: 0, network: "remote", session: "test-session-1", offsetMs: 5000)
        let query = URLComponents(url: playlistURL, resolvingAgainstBaseURL: false)?.queryItems ?? []
        XCTAssertEqual(query.first { $0.name == "offset" }?.value, "5.000")
        XCTAssertEqual(query.first { $0.name == "X-Plex-Client-Profile-Extra" }?.value, Streaming.profileExtra(sp))
        XCTAssertNotNil(query.first { $0.name == "X-Plex-Client-Identifier" })
        let (master, _) = try await http.send("GET", playlistURL, token: nil)
        let text = String(decoding: master, as: UTF8.self)
        XCTAssertTrue(text.contains("#EXT-X-STREAM-INF:BANDWIDTH=2000000"))
        XCTAssertTrue(text.contains("session/test-session-1/base/index.m3u8"))
        let (logData, _) = try await http.send("GET", PlexHTTP.url(base, "/mock/streams"), token: "mock-token")
        let log = try JSONSerialization.jsonObject(with: logData) as! [[String: Any]]
        XCTAssertEqual(log.last?["maxVideoBitrate"] as? String, "2000")
        XCTAssertEqual(log.last?["videoResolution"] as? String, "1280x720")
        XCTAssertEqual(log.last?["protocol"] as? String, "hls")
        await server.pingStream(session: "test-session-1")
        await server.stopStream(session: "test-session-1")

        // What the player shows on its timeline: chapters and preview pictures; and picking a track for a conversion.
        XCTAssertEqual(after.sourceMedia(mediaIndex: 0)?.chapters.count, 4)
        let part = after.media[0].parts[0]
        XCTAssertTrue(part.hasPreviews)
        let (packed, _) = try await http.send("GET", server.previewsURL(partId: part.id), token: server.token)
        let (single, _) = try await http.send("GET", server.previewURL(partId: part.id, ms: 4_500), token: server.token)
        XCTAssertEqual(try XCTUnwrap(Bif(packed)).picture(at: 4_500), single)
        try await server.selectStreams(partId: part.id, audio: 2, subtitle: 0)
        XCTAssertNotNil(source.video)
        let direct = server.directPlayURL(try XCTUnwrap(after.media[0].parts[0].key))
        XCTAssertTrue(direct.absoluteString.contains("X-Plex-Token=mock-token"))

        // Ratings.
        try await server.rate(ratingKey: movie.ratingKey, rating: 8)
        let rated = try await server.metadata(movie.ratingKey)
        XCTAssertEqual(rated.userRating, 8)
        try await server.rate(ratingKey: movie.ratingKey, rating: nil)
        let cleared = try await server.metadata(movie.ratingKey)
        XCTAssertNil(cleared.userRating)
    }
}
