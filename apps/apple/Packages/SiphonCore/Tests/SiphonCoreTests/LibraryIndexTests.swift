import XCTest
@testable import SiphonCore
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Offline browsing: downloads and the saved library shown as one.
final class DeviceLibraryTests: XCTestCase {
    static func meta(_ key: String, _ type: String, _ title: String, _ change: (inout PlexMetadata) -> Void = { _ in }) -> PlexMetadata {
        var m = PlexMetadata(ratingKey: key, type: type, title: title)
        change(&m)
        return m
    }

    static func episode(_ key: String, _ s: Int, _ e: Int, show: String = "show") -> PlexMetadata {
        meta(key, "episode", "Chapter \(e)") {
            $0.parentIndex = s; $0.index = e; $0.grandparentRatingKey = show; $0.grandparentTitle = "Harbor Lights"
        }
    }

    static func record(_ item: PlexMetadata, _ change: (inout DownloadRecord) -> Void = { _ in }) -> DownloadRecord {
        var r = DownloadRecord(serverId: "s", serverName: "S", item: item, presetId: "original",
                               plan: DownloadPlan(kind: .original, bytes: 1, exact: true, engine: "mpv", reasons: [], warning: false),
                               source: SourceMedia(container: "mkv", durationMs: 1000, bitrateKbps: nil, sizeBytes: nil, partCount: 1, video: nil,
                                                   audio: [], subtitles: [], markers: [], chapters: []), mediaIndex: 0, order: 0)
        r.state = .ready
        change(&r)
        return r
    }

    func testShowKeepsEverySeasonWithOnlySomeDownloaded() throws {
        let seasons = [0, 1, 2].map { i in Self.meta("s\(i)", "season", i == 0 ? "Specials" : "Season \(i)") { $0.index = i } }
        let episodes = [Self.episode("e1", 1, 1), Self.episode("e2", 1, 2), Self.episode("e3", 2, 1), Self.episode("sp", 0, 1)]
        let saved = ShowPack(show: Self.meta("show", "show", "Harbor Lights"), seasons: seasons, episodes: episodes)
        let pack = try XCTUnwrap(DeviceLibrary.pack(saved, showKey: "show", records: [Self.record(episodes[1])]))
        XCTAssertEqual(pack.seasons.map(\.title), ["Season 1", "Season 2", "Specials"])
        XCTAssertEqual(pack.episodes.count, 4)
        XCTAssertEqual(pack.nextUp()?.ratingKey, "e1")
        // Offline only what's here can play.
        XCTAssertEqual(pack.nextUp(among: ["e2"])?.ratingKey, "e2")
        XCTAssertNil(pack.nextUp(among: []))
    }

    func testShowNeverSavedIsBuiltFromItsDownloads() throws {
        let records = [Self.record(Self.episode("e9", 3, 9)), Self.record(Self.episode("x", 1, 1, show: "another"))]
        let pack = try XCTUnwrap(DeviceLibrary.pack(nil, showKey: "show", records: records))
        XCTAssertEqual(pack.show.title, "Harbor Lights")
        XCTAssertEqual(pack.seasons.map(\.index), [3])
        XCTAssertEqual(pack.episodes(inSeason: 3).map(\.ratingKey), ["e9"])
        XCTAssertNil(DeviceLibrary.pack(nil, showKey: "nothing", records: records))
    }

    func testDownloadsMissingFromTheSavedLibraryStillShow() {
        let movie = Self.record(Self.meta("m2", "movie", "Low Tide Radio"))
        let eps = [Self.record(Self.episode("e1", 1, 1)) { $0.watched = true }, Self.record(Self.episode("e2", 1, 2))]
        let movies = DeviceLibrary.merge([Self.meta("m1", "movie", "Northbound")], type: "movie", records: [movie] + eps)
        XCTAssertEqual(movies.map(\.ratingKey), ["m1", "m2"])
        let shows = DeviceLibrary.merge([], type: "show", records: [movie] + eps)
        XCTAssertEqual(shows.map(\.title), ["Harbor Lights"])
        XCTAssertEqual(shows.first?.leafCount, 2)
        XCTAssertEqual(shows.first?.viewedLeafCount, 1)
    }

    func testWatchingOfflineShowsAtOnce() throws {
        let e = Self.episode("e1", 1, 1)
        let r = Self.record(e) { $0.watched = true; $0.watchDirty = true }
        let pack = try XCTUnwrap(DeviceLibrary.pack(ShowPack(show: Self.meta("show", "show", "H"), seasons: [], episodes: [e]), showKey: "show", records: [r]))
        XCTAssertTrue(pack.episodes[0].isWatched)
        // Once synced, the server's copy is the truth again.
        let synced = Self.record(e) { $0.watched = true }
        XCTAssertFalse(DeviceLibrary.withWatchState(e, synced).isWatched)
    }

    func testAvailability() {
        XCTAssertTrue(Availability(ready: 0, total: 5).isNone)
        XCTAssertFalse(Availability(ready: 4, total: 5).isAll)
        XCTAssertTrue(Availability(ready: 6, total: 5).isAll)
    }

    /// 5,000 titles sort and filter fast enough to follow typing.
    func testBigLibraryIsQuick() {
        let items = (0..<5000).map { i in Self.meta("\(i)", "movie", "The Film \((i * 7919) % 5000)") { $0.addedAt = Int64(i % 97) } }
        let t = Date()
        XCTAssertEqual(LibraryQuery(sort: "addedAt:desc").apply(items).count, 5000)
        XCTAssertLessThan(Date().timeIntervalSince(t), 2)
    }
}

/// The saved library against the mock server.
extension MockServerTests {
    private func index() -> (LibraryIndex, URL) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        return (LibraryIndex(root: dir), dir)
    }

    func testLibraryAndShowsOpenWithNoServer() async throws {
        let (saving, dir) = index()
        let client = PlexServerClient(base: base, token: "mock-token", http: http, cacheScope: "mock|1")
        let synced = try await saving.sync(client, scope: "mock|1", section: "2")
        let show = try XCTUnwrap(synced.items.first)
        try await saving.syncShow(client, scope: "mock|1", key: show.ratingKey)

        // A new launch with no connection at all.
        let later = LibraryIndex(root: dir)
        let library = await later.library(scope: "mock|1", section: "2")
        XCTAssertEqual(library?.items.map(\.title), synced.items.map(\.title))
        let pack = await later.show(scope: "mock|1", key: show.ratingKey)
        XCTAssertEqual(pack?.seasons.count, show.childCount)
        XCTAssertEqual(pack?.episodes.count, show.leafCount)
        // Every show can be saved, and only what has changed is read again.
        let first = await saving.saveShows(client, scope: "mock|1", section: "2", shows: synced.items) { true }
        XCTAssertEqual(first, synced.items.count)
        let again = await LibraryIndex(root: dir).saveShows(client, scope: "mock|1", section: "2", shows: synced.items) { true }
        XCTAssertEqual(again, 0)
        var watched = synced.items
        watched[watched.count - 1].viewedLeafCount = 99
        let changed = await saving.saveShows(client, scope: "mock|1", section: "2", shows: watched) { true }
        XCTAssertEqual(changed, 1)
        let last = await LibraryIndex(root: dir).show(scope: "mock|1", key: watched[watched.count - 1].ratingKey)
        XCTAssertEqual(last?.episodes.count, watched.last?.leafCount)
        // Another profile doesn't see it, and signing out removes it.
        let other = await later.library(scope: "mock|2", section: "2")
        XCTAssertNil(other)
        await later.removeAll()
        let gone = await LibraryIndex(root: dir).library(scope: "mock|1", section: "2")
        XCTAssertNil(gone)
    }

    func testOfflineClientAnswersFromTheDeviceOnly() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        PlexCache.store = FileResponseStore(directory: dir)
        defer { PlexCache.store = nil }
        let online = PlexServerClient(base: base, token: "mock-token", http: http, cacheScope: "mock|1")
        _ = try await online.hubs()
        // A new address and a new token (Plex changes both) still find the saved answer.
        let offline = PlexServerClient(base: URL(string: "http://127.0.0.1:9")!, token: "newer-token", http: http, cacheScope: "mock|1", offline: true)
        let hubs = try await offline.hubs()
        XCTAssertEqual(hubs.first?.title, "Continue Watching")
        do { _ = try await offline.playlists(); XCTFail("nothing saved") } catch { XCTAssertEqual(error as? PlexError, .cacheMiss) }
    }

    func testDeadHomeAddressDoesNotHoldUpTheConnection() async throws {
        let machine = try await PlexTV(http: http, base: base, clientsBase: base).servers(token: "mock-token")[0].id
        func server(_ paths: [String]) -> PlexServer {
            PlexServer(id: machine, name: "Mock", owned: true, accessToken: "mock-token", version: nil, online: true, connections: paths.map { base.absoluteString + $0 })
        }
        var t = Date()
        let picked = await ConnectionPicker.pick(server(["/slow", ""]), http: http)
        XCTAssertEqual(picked, base)
        XCTAssertLessThan(Date().timeIntervalSince(t), 2)
        // Somebody else's server at the same address is never used.
        let wrong = await ConnectionPicker.pick(server(["/other"]), http: http)
        XCTAssertNil(wrong)
        // The address that worked last time wins without waiting for better ones.
        t = Date()
        let again = await ConnectionPicker.pick(server(["/slow", ""]), http: http, preferred: base, grace: 3)
        XCTAssertEqual(again, base)
        XCTAssertLessThan(Date().timeIntervalSince(t), 1.5)
    }
}
