import XCTest
@testable import SiphonCore

final class DownloadTests: XCTestCase {
    func testChunkSizes() {
        XCTAssertEqual(Chunking.chunkSize(total: 500_000_000), 32 << 20)
        XCTAssertEqual(Chunking.chunkSize(total: 55_300_000_000), 207 << 20)
        XCTAssertEqual(Chunking.chunkSize(total: 400_000_000_000), 256 << 20)
        let r = Chunking.ranges(total: 100, chunk: 30)
        XCTAssertEqual(r.map(\.start), [0, 30, 60, 90])
        XCTAssertEqual(r.last?.end, 99)
        XCTAssertEqual(r.reduce(0) { $0 + $1.length }, 100)
        XCTAssertEqual(r[1].header, "bytes=30-59")
        XCTAssertTrue(Chunking.ranges(total: 0, chunk: 30).isEmpty)
        let big = Chunking.ranges(total: 55_300_000_000, chunk: Chunking.chunkSize(total: 55_300_000_000))
        XCTAssertLessThanOrEqual(big.count, 256)
        XCTAssertEqual(big.reduce(0) { $0 + $1.length }, 55_300_000_000)
    }

    func testPartProgress() {
        var p = DownloadPart(index: 0, fileName: "media.mkv")
        XCTAssertFalse(p.isComplete)
        p.reset(total: 100_000_000)
        XCTAssertEqual(p.chunkSize, 32 << 20)
        XCTAssertEqual(p.missing, [0, 1, 2])
        p.markDone(2); p.markDone(0); p.markDone(0)
        XCTAssertEqual(p.done, [0, 2])
        XCTAssertEqual(p.missing, [1])
        XCTAssertEqual(p.bytesDone, Int64(32 << 20) + (100_000_000 - 2 * Int64(32 << 20)))
        p.markDone(1)
        XCTAssertTrue(p.isComplete)
        XCTAssertEqual(p.bytesDone, 100_000_000)
    }

    func testContentRange() {
        XCTAssertEqual(ContentRange("bytes 0-99/1000"), ContentRange("Bytes 0-99/1000"))
        let c = ContentRange("bytes 10-19/*")
        XCTAssertEqual(c?.start, 10); XCTAssertEqual(c?.end, 19); XCTAssertNil(c?.total)
        XCTAssertNil(ContentRange("bytes */1000"))
        XCTAssertNil(ContentRange("bytes 9-1/100"))
        XCTAssertNil(ContentRange(nil))
        XCTAssertEqual(ContentRange("bytes 0-0/55300000000")?.total, 55_300_000_000)
    }

    func testContainerSignatures() {
        XCTAssertTrue(ContainerSignature.matches(Data([0x1A, 0x45, 0xDF, 0xA3, 1, 2]), container: "mkv"))
        XCTAssertFalse(ContainerSignature.matches(Data("<html>nope</html>".utf8), container: "mkv"))
        XCTAssertTrue(ContainerSignature.matches(Data([0, 0, 0, 0x20] + Array("ftypisom".utf8)), container: "mp4"))
        XCTAssertTrue(ContainerSignature.matches(Data([0, 0, 0, 0x20] + Array("ftypM4A ".utf8)), container: "m4a"))
        XCTAssertTrue(ContainerSignature.matches(Data(Array("fLaC".utf8) + [0, 0, 0, 0x22]), container: "flac"))
        XCTAssertTrue(ContainerSignature.matches(Data(Array("ID3".utf8) + [4, 0, 0]), container: "mp3"))
        XCTAssertTrue(ContainerSignature.matches(Data([0xFF, 0xFB, 0x90, 0x64]), container: "mp3"))
        XCTAssertFalse(ContainerSignature.matches(Data("<html><body>Not found</body></html>".utf8), container: "flac"))
        XCTAssertFalse(ContainerSignature.matches(Data("<html><body>Not found</body></html>".utf8), container: "mp3"))
        XCTAssertFalse(ContainerSignature.matches(Data("{\"error\":1}".utf8), container: "mp4"))
        var ts = [UInt8](repeating: 0, count: 400); ts[0] = 0x47; ts[188] = 0x47
        XCTAssertTrue(ContainerSignature.matches(Data(ts), container: "ts"))
        XCTAssertFalse(ContainerSignature.matches(Data("<!DOCTYPE html>".utf8), container: "ogm"))
    }

    func testQueueReorder() {
        struct Row { var id: String; var order: Double }
        let rows = [Row(id: "a", order: 0), Row(id: "b", order: 1), Row(id: "c", order: 2), Row(id: "d", order: 3)]
        let moved = QueueOrder.move(rows, order: \.order, id: \.id, from: IndexSet(integer: 3), to: 0)
        XCTAssertEqual(moved.map(\.0), ["d", "a", "b", "c"])
        let down = QueueOrder.move(rows, order: \.order, id: \.id, from: IndexSet(integer: 0), to: 3)
        XCTAssertEqual(down.map(\.0), ["b", "c", "a", "d"])
        XCTAssertEqual(down.map(\.1), [0, 1, 2, 3])
    }

    func testStoreRoundTrip() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("siphon-store-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let item = try JSONDecoder().decode(PlexContainer<PlexMetadataContainer>.self,
                                            from: Data(contentsOf: specURL("plex/movie.json"))).mediaContainer.metadata[0]
        let source = item.sourceMedia(mediaIndex: 0)!
        let plan = DownloadPlan(kind: .original, bytes: source.sizeBytes ?? 0, exact: true, engine: "mpv", reasons: ["plays-as-is"], warning: false)
        var rec = DownloadRecord(serverId: "srv:1", serverName: "Unraid", item: item, presetId: "original", plan: plan, source: source, mediaIndex: 0, order: 3)
        XCTAssertEqual(rec.id, "srv_1-1234")
        XCTAssertEqual(rec.parts.map(\.fileName), ["media.mkv"])
        XCTAssertEqual(rec.parts[0].remotePath, "/library/parts/9012/1700000000/file.mkv")
        XCTAssertEqual(rec.parts[0].total, 55_300_000_000)
        rec.parts[0].reset(total: 1000)
        let store = LibraryStore(root: root)
        _ = await store.load()
        try await store.save(rec)
        try await store.update(rec.id) { $0.state = .downloading; $0.parts[0].markDone(0) }
        // Junk in another folder is reported, not fatal.
        try FileManager.default.createDirectory(at: root.appendingPathComponent("broken"), withIntermediateDirectories: true)
        try Data("{".utf8).write(to: root.appendingPathComponent("broken/record.json"))
        let fresh = LibraryStore(root: root)
        let (records, bad) = await fresh.load()
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(bad, ["broken"])
        XCTAssertEqual(records[0].state, .downloading)
        XCTAssertTrue(records[0].parts[0].isComplete)
        XCTAssertEqual(records[0].source, source)
        await fresh.remove(rec.id)
        let (after, _) = await LibraryStore(root: root).load()
        XCTAssertTrue(after.isEmpty)
    }

    func testTrackerPayloads() throws {
        let movie = WatchedItem(type: "movie", title: "Northbound", year: 2026, showTitle: nil, season: nil, episode: nil,
                                ids: ["imdb": "tt91005", "tmdb": "91005"], showIds: [:], watchedAt: 1_800_000_000)
        let t = TrackerPayloads.trakt(movie)
        let m = try XCTUnwrap((t["movies"] as? [[String: Any]])?.first)
        XCTAssertEqual(m["watched_at"] as? String, "2027-01-15T08:00:00Z")
        XCTAssertEqual((m["ids"] as? [String: Any])?["tmdb"] as? Int, 91005)
        XCTAssertEqual((m["ids"] as? [String: Any])?["imdb"] as? String, "tt91005")
        let ep = WatchedItem(type: "episode", title: "Steam", year: 2024, showTitle: "Kitchen Physics", season: 2, episode: 3,
                             ids: [:], showIds: ["tvdb": "71010"], watchedAt: 1_800_000_000)
        let shows = try XCTUnwrap(TrackerPayloads.trakt(ep)["shows"] as? [[String: Any]])
        let season = try XCTUnwrap((shows.first?["seasons"] as? [[String: Any]])?.first)
        XCTAssertEqual(season["number"] as? Int, 2)
        XCTAssertEqual(((season["episodes"] as? [[String: Any]])?.first)?["number"] as? Int, 3)
        XCTAssertNotNil(TrackerPayloads.simkl(ep)["shows"])
        XCTAssertEqual(TrackerPayloads.animeSearch(ep), "Kitchen Physics Season 2")
        XCTAssertEqual(TrackerPayloads.animeProgress(ep, episodes: 12).progress, 3)
        XCTAssertFalse(TrackerPayloads.animeProgress(ep, episodes: 12).completed)
        XCTAssertTrue(TrackerPayloads.animeProgress(ep, episodes: 3).completed)
        XCTAssertTrue(TrackerPayloads.animeProgress(movie, episodes: nil).completed)
    }
}
