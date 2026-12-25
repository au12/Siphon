import Foundation
import XCTest
@testable import SiphonCore

/// Every case in spec/client-cases.json (streaming, languages, remembered tracks, lyrics), compared exactly.
final class ClientTests: XCTestCase {
    func testConstantsMatchTheSpec() throws {
        let presets = try json("presets.json") as! [String: Any]
        XCTAssertEqual(try decode([StreamQuality].self, presets["streaming"]!), Spec.streaming)
        XCTAssertEqual(presets["streamingAuto"] as? [String: String], Spec.streamingAuto)
        let langs = try json("languages.json") as! [String: Any]
        XCTAssertEqual(langs["twoLetter"] as? [String: String], Languages.twoLetter)
        XCTAssertEqual(langs["bibliographic"] as? [String: String], Languages.bibliographic)
    }

    func testEveryClientCase() throws {
        let devices = try decode([String: DeviceCaps].self, try json("devices.json"))
        let media = try decode([String: SourceMedia].self, try json("media.json"))
        let cases = (try json("client-cases.json") as! [String: Any])["cases"] as! [[String: Any]]
        XCTAssertGreaterThan(cases.count, 20)
        for c in cases {
            let name = c["name"] as! String
            let expect = c["expect"] as! [String: Any]
            switch c["kind"] as! String {
            case "stream":
                let m = media[c["media"] as! String]!
                let policy = try c["policy"].map { try decode(PlaybackPolicy.self, $0) } ?? PlaybackPolicy()
                let sp = Streaming.plan(m, caps: devices[c["device"] as! String]!, policy: policy, quality: c["quality"] as! String,
                                        network: c["network"] as! String, hlsEngine: c["hlsEngine"] as? String ?? "mpv")
                let e = expect["plan"] as! [String: Any]
                XCTAssertEqual(sp.kind.rawValue, e["kind"] as? String, "\(name) kind")
                XCTAssertEqual(sp.engine, e["engine"] as? String, "\(name) engine")
                XCTAssertEqual(sp.kbps, e["kbps"] as? Int, "\(name) kbps")
                XCTAssertEqual(sp.width, e["width"] as? Int, "\(name) width")
                XCTAssertEqual(sp.height, e["height"] as? Int, "\(name) height")
                XCTAssertEqual(sp.reasons, e["reasons"] as? [String], "\(name) reasons")
                if sp.kind == .transcode {
                    let q = Streaming.query(sp, ratingKey: "1234", mediaIndex: 0, network: c["network"] as! String, burn: c["burn"] as? Bool ?? false).map { [$0.0, $0.1] }
                    XCTAssertEqual(q, expect["query"] as? [[String]], "\(name) query")
                    XCTAssertEqual(Streaming.profileExtra(sp), expect["profileExtra"] as? String, "\(name) profile")
                } else {
                    XCTAssertNil(expect["query"], "\(name) query")
                }
            case "lang":
                let codes = (c["codes"] as! [Any]).map { $0 as? String }
                let keys = (expect["keys"] as! [Any]).map { $0 as? String }
                XCTAssertEqual(codes.map { Languages.key($0) }, keys, name)
            case "tracks":
                let streams = c["streams"] as! [String: Any]
                let audio = try decode([TrackOptionInfo].self, streams["audio"] ?? [Any]())
                let subs = try decode([TrackOptionInfo].self, streams["subtitles"] ?? [Any]())
                let memory = try c["memory"].map { try decode(TrackMemory.self, $0) }
                let picked = TrackPicker.pick(audio: audio, subtitles: subs, memory: memory)
                XCTAssertEqual(picked.audio, expect["audio"] as? Int, "\(name) audio")
                XCTAssertEqual(picked.subtitles, expect["subtitles"] as? Int, "\(name) subtitles")
            case "lrc":
                let lyrics = LyricsParser.parse(c["text"] as! String)
                let e = expect["lyrics"] as! [String: Any]
                let lines = (e["synced"] as! [[Any]]).map { LyricLine(ms: ($0[0] as! NSNumber).int64Value, text: $0[1] as! String) }
                XCTAssertEqual(lyrics.synced, lines, "\(name) synced")
                XCTAssertEqual(lyrics.plain, e["plain"] as? [String], "\(name) plain")
                if let times = c["times"] as? [NSNumber] {
                    XCTAssertEqual(times.map { LyricsParser.index(lyrics.synced, at: $0.int64Value) }, expect["index"] as? [Int], "\(name) index")
                }
            default:
                XCTFail("unknown kind in \(name)")
            }
        }
    }
}

final class TogetherTests: XCTestCase {
    func testMessagesRoundTrip() {
        let m = Together.Message(t: "hello", name: "iPad", title: "Northbound", serverId: "s1", ratingKey: "1005", playing: true, pos: 12.3456)
        let wire = Together.encode(m)
        XCTAssertEqual(wire.last, 0x0A)
        XCTAssertEqual(Together.decode(wire), m)
        XCTAssertNil(Together.decode(Data("not json\n".utf8)))
        XCTAssertEqual(Together.Message.state(playing: false, pos: 1.23456).pos, 1.235)
    }

    func testLineSplitting() {
        var buffer = Data()
        let a = Together.encode(.state(playing: true, pos: 1))
        let b = Together.encode(.cmd("pause"))
        let joined = a + b
        XCTAssertEqual(Together.lines(&buffer, adding: joined.prefix(a.count + 3)).count, 1)
        let rest = Together.lines(&buffer, adding: joined.dropFirst(a.count + 3))
        XCTAssertEqual(rest.compactMap(Together.decode), [.cmd("pause")])
        XCTAssertTrue(buffer.isEmpty)
    }

    func testAdjust() {
        XCTAssertEqual(Together.adjust(localPosition: 10, localPlaying: true, remotePosition: 10.2, remotePlaying: true, age: 0.1), .none)
        XCTAssertEqual(Together.adjust(localPosition: 10, localPlaying: true, remotePosition: 20, remotePlaying: true, age: 0.5), .seek(20.5, play: true))
        XCTAssertEqual(Together.adjust(localPosition: 10, localPlaying: true, remotePosition: 10, remotePlaying: false, age: 0.5), .pause)
        XCTAssertEqual(Together.adjust(localPosition: 10, localPlaying: false, remotePosition: 10.3, remotePlaying: true, age: 0.2), .play)
        XCTAssertEqual(Together.adjust(localPosition: 50, localPlaying: false, remotePosition: 5, remotePlaying: false, age: 3), .seek(5, play: false))
    }
}

final class QueueTests: XCTestCase {
    private func item(_ k: String) -> QueueItem { QueueItem(serverId: "s", ratingKey: k, type: "movie", title: k) }

    func testAddAndPlayNext() {
        let q = PlaybackQueue.add([item("a"), item("b")], to: [], next: false)
        XCTAssertEqual(q.map(\.ratingKey), ["a", "b"])
        XCTAssertEqual(PlaybackQueue.add([item("c")], to: q, next: true).map(\.ratingKey), ["c", "a", "b"])
        // Already queued: moves instead of appearing twice; duplicates in what's added count once.
        XCTAssertEqual(PlaybackQueue.add([item("a"), item("a")], to: q, next: false).map(\.ratingKey), ["b", "a"])
        XCTAssertEqual(PlaybackQueue.add([item("b")], to: q, next: true).map(\.ratingKey), ["b", "a"])
    }

    func testShuffleIsTheSameEverywhere() {
        XCTAssertEqual(PlaybackQueue.shuffled(Array(0..<10), seed: 42), [0, 9, 5, 8, 6, 4, 7, 2, 1, 3])
        XCTAssertEqual(PlaybackQueue.shuffled(Array(0..<5), seed: 7), [4, 1, 3, 0, 2])
        XCTAssertEqual(PlaybackQueue.shuffled([Int](), seed: 1), [])
    }

    func testMove() {
        let q = ["a", "b", "c", "d"].map(item)
        XCTAssertEqual(PlaybackQueue.move(q, from: [0], to: 3).map(\.ratingKey), ["b", "c", "a", "d"])
        XCTAssertEqual(PlaybackQueue.move(q, from: [3], to: 0).map(\.ratingKey), ["d", "a", "b", "c"])
        XCTAssertEqual(PlaybackQueue.move(q, from: [1], to: 4).map(\.ratingKey), ["a", "c", "d", "b"])
    }

    func testEpisodeOrder() throws {
        let json = """
        [{"ratingKey":"3","type":"episode","title":"S2E1","parentIndex":2,"index":1},
         {"ratingKey":"1","type":"episode","title":"S1E2","parentIndex":1,"index":2},
         {"ratingKey":"0","type":"episode","title":"Special","parentIndex":0,"index":1},
         {"ratingKey":"2","type":"episode","title":"S1E1","parentIndex":1,"index":1}]
        """
        let eps = try JSONDecoder().decode([PlexMetadata].self, from: Data(json.utf8))
        XCTAssertEqual(PlaybackQueue.episodesInOrder(eps, includeSpecials: false).map(\.ratingKey), ["2", "1", "3"])
        XCTAssertEqual(PlaybackQueue.episodesInOrder(eps, includeSpecials: true).map(\.ratingKey), ["0", "2", "1", "3"])
    }
}

/// A store in memory, for the cache tests.
final class MemoryStore: ResponseStore, @unchecked Sendable {
    var saved: [String: Data] = [:]
    func get(_ key: String) -> Data? { saved[key] }
    func put(_ key: String, _ data: Data) { saved[key] = data }
    func removeAll() { saved = [:] }
}

final class CacheTests: XCTestCase {
    func testKeysAreStableAndDistinct() {
        XCTAssertEqual(PlexCache.key(["a", "b"]), PlexCache.key(["a", "b"]))
        XCTAssertNotEqual(PlexCache.key(["a", "b"]), PlexCache.key(["ab", ""]))
        XCTAssertEqual(PlexCache.key(["server", "token", "/hubs"]).count, 16)
    }

    func testFileStoreRoundTrip() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("siphon-cache-\(UUID().uuidString)")
        let store = FileResponseStore(directory: dir)
        store.put("k1", Data("hello".utf8))
        XCTAssertEqual(store.get("k1"), Data("hello".utf8))
        let fresh = FileResponseStore(directory: dir)
        for _ in 0..<50 where fresh.get("k1") == nil { Thread.sleep(forTimeInterval: 0.02) }
        XCTAssertEqual(fresh.get("k1"), Data("hello".utf8), "kept on disk for the next launch")
        store.removeAll()
        XCTAssertNil(store.get("k1"))
    }
}
