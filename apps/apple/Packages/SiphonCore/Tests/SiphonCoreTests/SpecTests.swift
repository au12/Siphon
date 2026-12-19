import Foundation
import XCTest
@testable import SiphonCore

/// The repo's spec/ folder, found by walking up from this file.
func specURL(_ name: String) -> URL {
    var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
    while dir.path != "/" {
        let candidate = dir.appendingPathComponent("spec/presets.json")
        if FileManager.default.fileExists(atPath: candidate.path) { return dir.appendingPathComponent("spec").appendingPathComponent(name) }
        dir = dir.deletingLastPathComponent()
    }
    fatalError("spec folder not found")
}

func json(_ name: String) throws -> Any { try JSONSerialization.jsonObject(with: Data(contentsOf: specURL(name))) }

func decode<T: Decodable>(_ type: T.Type, _ value: Any) throws -> T {
    try JSONDecoder().decode(T.self, from: JSONSerialization.data(withJSONObject: value))
}

final class SpecTests: XCTestCase {
    func testConstantsMatchPresetsJSON() throws {
        let spec = try json("presets.json") as! [String: Any]
        XCTAssertEqual(spec["overhead"] as? Double, Spec.overhead)
        XCTAssertEqual(spec["fitTolerance"] as? Double, Spec.fitTolerance)
        XCTAssertEqual(spec["efficiency"] as? [String: Double], Spec.efficiency)
        XCTAssertEqual(spec["bitrateBounds"] as? [String: [[Int]]], Spec.bitrateBounds)
        XCTAssertEqual(spec["stereoKbps"] as? [String: Int], Spec.stereoKbps)
        XCTAssertEqual(spec["audioKbpsGuess"] as? [String: Int], Spec.audioKbpsGuess)
        let budget = (spec["softwareBudget"] as! [String: NSNumber]).mapValues { $0.int64Value }
        XCTAssertEqual(budget, Spec.softwareBudget)
        let presets = try decode([Preset].self, spec["presets"]!)
        XCTAssertEqual(presets, Spec.presets)
    }

    func testEverySharedCase() throws {
        let devices = try decode([String: DeviceCaps].self, try json("devices.json"))
        let media = try decode([String: SourceMedia].self, try json("media.json"))
        let cases = (try json("cases.json") as! [String: Any])["cases"] as! [[String: Any]]
        XCTAssertGreaterThan(cases.count, 20)
        for c in cases {
            let name = c["name"] as! String
            let caps = devices[c["device"] as! String]!
            let m = media[c["media"] as! String]!
            let server = try c["server"].map { try decode(ServerCaps.self, $0) } ?? ServerCaps(canConvert: true, hevcEncoding: true)
            let policy = try c["policy"].map { try decode(PlaybackPolicy.self, $0) } ?? PlaybackPolicy()
            let expect = c["expect"] as! [String: Any]

            let verdicts = Compatibility.evaluateAll(m, caps: caps, policy: policy)
            let expectedVerdicts = expect["verdicts"] as! [[String: Any]]
            XCTAssertEqual(verdicts.count, expectedVerdicts.count, name)
            for (v, e) in zip(verdicts, expectedVerdicts) {
                XCTAssertEqual(v.engine, e["engine"] as? String, name)
                XCTAssertEqual(v.playable, e["playable"] as? Bool, "\(name) \(v.engine) playable")
                XCTAssertEqual(v.decode, e["decode"] as? String, "\(name) \(v.engine) decode")
                XCTAssertEqual(v.issues, e["issues"] as? [String], "\(name) \(v.engine) issues")
                XCTAssertEqual(v.notes, e["notes"] as? [String], "\(name) \(v.engine) notes")
            }

            let plan = Planner.plan(m, presetId: c["preset"] as! String, caps: caps, server: server, policy: policy)!
            let ep = expect["plan"] as! [String: Any]
            XCTAssertEqual(plan.kind.rawValue, ep["kind"] as? String, "\(name) kind")
            XCTAssertEqual(plan.bytes, (ep["bytes"] as! NSNumber).int64Value, "\(name) bytes")
            XCTAssertEqual(plan.exact, ep["exact"] as? Bool, "\(name) exact")
            XCTAssertEqual(plan.engine, ep["engine"] as? String, "\(name) engine")
            XCTAssertEqual(plan.reasons, ep["reasons"] as? [String], "\(name) reasons")
            XCTAssertEqual(plan.warning, ep["warning"] as? Bool, "\(name) warning")
            if plan.kind == .convert || plan.kind == .remux {
                XCTAssertEqual(plan.container, ep["container"] as? String, "\(name) container")
                XCTAssertEqual(plan.videoCodec, ep["videoCodec"] as? String, "\(name) videoCodec")
                XCTAssertEqual(plan.width, ep["width"] as? Int, "\(name) width")
                XCTAssertEqual(plan.height, ep["height"] as? Int, "\(name) height")
                XCTAssertEqual(plan.videoKbps, ep["videoKbps"] as? Int, "\(name) videoKbps")
                XCTAssertEqual(plan.hdr, ep["hdr"] as? Bool, "\(name) hdr")
                XCTAssertEqual(plan.audioCodec, ep["audioCodec"] as? String, "\(name) audioCodec")
                XCTAssertEqual(plan.audioChannels, ep["audioChannels"] as? Int, "\(name) audioChannels")
                XCTAssertEqual(plan.audioKbps, ep["audioKbps"] as? Int, "\(name) audioKbps")
                XCTAssertEqual(plan.audioCopy, ep["audioCopy"] as? Bool, "\(name) audioCopy")
                let q = PlexDownloadRequest.query(plan, ratingKey: "1234", mediaIndex: 0, location: "lan").map { [$0.0, $0.1] }
                XCTAssertEqual(q, expect["plexQuery"] as? [[String]], "\(name) plexQuery")
                XCTAssertEqual(PlexDownloadRequest.profileExtra(plan), expect["profileExtra"] as? String, "\(name) profileExtra")
            }
        }
    }

    func testFormatting() {
        XCTAssertEqual(Format.bytes(19_390_000_000), "19.4 GB")
        XCTAssertEqual(Format.bytes(563_040_000), "563 MB")
        XCTAssertEqual(Format.duration(ms: 7_440_000), "2h 4m")
        XCTAssertEqual(Format.duration(ms: 2_880_000), "48m")
        XCTAssertEqual(Format.clock(seconds: 3723), "1:02:03")
        XCTAssertEqual(Format.clock(seconds: 123), "2:03")
    }
}
