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
                    let q = Streaming.query(sp, ratingKey: "1234", mediaIndex: 0, network: c["network"] as! String).map { [$0.0, $0.1] }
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
