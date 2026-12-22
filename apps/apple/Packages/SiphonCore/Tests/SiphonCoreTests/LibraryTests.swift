import Foundation
import XCTest
@testable import SiphonCore

/// Every case in spec/library-cases.json and spec/style-cases.json, compared exactly with what reference.py computed.
final class LibraryTests: XCTestCase {
    private func cases(_ file: String) throws -> [[String: Any]] {
        (try json(file) as! [String: Any])["cases"] as! [[String: Any]]
    }

    func testEveryLibraryCase() throws {
        let all = try cases("library-cases.json")
        XCTAssertGreaterThan(all.count, 30)
        for c in all {
            let name = c["name"] as! String
            let expect = c["expect"] as! [String: Any]
            switch c["kind"] as! String {
            case "browse":
                // Written the way it's saved (genres as tags), so the round trip to disk is covered too.
                let items = try (c["items"] as! [[String: Any]]).map { raw -> PlexMetadata in
                    var o = raw
                    let genres: [String] = (raw["genres"] as? [String]) ?? []
                    o["Genre"] = genres.map { ["tag": $0] } as [[String: String]]
                    let item = try decode(PlexMetadata.self, o)
                    return try JSONDecoder().decode(PlexMetadata.self, from: JSONEncoder().encode(item))
                }
                let q = c["query"] as! [String: Any]
                let query = LibraryQuery(sort: q["sort"] as? String ?? "titleSort", unwatched: q["unwatched"] as? Bool ?? false,
                                         downloaded: q["downloaded"] as? Bool ?? false, genre: q["genre"] as? String, text: q["text"] as? String ?? "")
                let out = query.apply(items, available: Set(c["available"] as! [String]))
                XCTAssertEqual(out.map(\.ratingKey), expect["keys"] as? [String], "\(name) keys")
                if query.sort == "titleSort" {
                    let letters = (expect["letters"] as! [[Any]]).map { "\($0[0])\(($0[1] as! NSNumber).intValue)" }
                    XCTAssertEqual(LibraryQuery.letters(out).map { "\($0.letter)\($0.index)" }, letters, "\(name) letters")
                }
            case "rule":
                let rule = try decode(RuleSpec.self, c["rule"]!)
                let episodes = try decode([RuleEpisode].self, c["episodes"]!)
                let records = try decode([RuleRecord].self, c["records"]!)
                let plan = RulePlanner.plan(rule, episodes: episodes, records: records, now: (c["now"] as! NSNumber).int64Value)
                XCTAssertEqual(plan.add, expect["add"] as? [String], "\(name) add")
                XCTAssertEqual(plan.remove, expect["remove"] as? [String], "\(name) remove")
            case "storage":
                let plan = StoragePlanner.plan(try decode(StorageSettings.self, c["settings"]!), disk: try decode(DiskState.self, c["disk"]!),
                                               adds: try decode([StorageAdd].self, c["adds"]!), evictable: try decode([Evictable].self, c["evictable"]!))
                XCTAssertEqual(plan.accept, expect["accept"] as? [String], "\(name) accept")
                XCTAssertEqual(plan.evict, expect["evict"] as? [String], "\(name) evict")
                if let b = expect["blocked"] as? [String: Any] {
                    XCTAssertEqual(plan.blocked?.id, b["id"] as? String, "\(name) blocked id")
                    XCTAssertEqual(plan.blocked?.shortBytes, (b["shortBytes"] as! NSNumber).int64Value, "\(name) shortBytes")
                    XCTAssertEqual(plan.blocked?.reason, b["reason"] as? String, "\(name) reason")
                } else {
                    XCTAssertNil(plan.blocked, "\(name) blocked")
                }
            case "gate":
                let reason = TransferGate.check(try decode(DownloadConditions.self, c["settings"]!), try decode(DeviceConditions.self, c["env"]!),
                                                override: c["override"] as? Bool ?? false)
                XCTAssertEqual(reason == nil, expect["allowed"] as? Bool, "\(name) allowed")
                XCTAssertEqual(reason?.rawValue, expect["reason"] as? String, "\(name) reason")
            default:
                XCTFail("unknown kind in \(name)")
            }
        }
    }

    func testEveryStyleCase() throws {
        let all = try cases("style-cases.json")
        XCTAssertGreaterThan(all.count, 20)
        for c in all {
            let name = c["name"] as! String
            let expect = c["expect"] as! [String: Any]
            switch c["kind"] as! String {
            case "derive":
                let base = c["base"] as! [String: String]
                let theme = ThemeMath.derive(name: c["themeName"] as? String, bg: ThemeMath.parseHex(base["bg"])!, surface: ThemeMath.parseHex(base["surface"])!,
                                             text: ThemeMath.parseHex(base["text"])!, accent: ThemeMath.parseHex(base["accent"])!)
                compare(theme, expect["theme"] as! [String: Any], name)
                let (checks, warnings) = ThemeMath.checks(theme.colors)
                let expectedChecks = (expect["checks"] as! [String: NSNumber]).mapValues { $0.doubleValue }
                XCTAssertEqual(checks, expectedChecks, "\(name) checks")
                XCTAssertEqual(warnings, expect["warnings"] as? [String], "\(name) warnings")
                XCTAssertEqual(ThemeMath.json(theme), expect["json"] as? String, "\(name) json")
                XCTAssertEqual(ThemeMath.link(theme), expect["link"] as? String, "\(name) link")
            case "parse":
                switch ThemeMath.parse(c["text"] as! String) {
                case .success(let theme):
                    XCTAssertNil(expect["error"], "\(name) should fail")
                    if let t = expect["theme"] as? [String: Any] { compare(theme, t, name) }
                    XCTAssertEqual(ThemeMath.json(theme), expect["json"] as? String, "\(name) json")
                case .failure(let error):
                    XCTAssertEqual(error.rawValue, expect["error"] as? String, "\(name) error")
                }
            case "subtitle":
                let style = try decode(SubtitleStyle.self, c["style"]!)
                XCTAssertEqual(style.mpvOptions.map { [$0.0, $0.1] }, expect["mpv"] as? [[String]], "\(name) mpv")
            case "cues":
                let cues = SubtitleCues.parse(c["text"] as! String, format: c["format"] as! String)
                let expected = (expect["cues"] as! [[Any]]).map { SubtitleCue(startMs: ($0[0] as! NSNumber).int64Value, endMs: ($0[1] as! NSNumber).int64Value, text: $0[2] as! String) }
                XCTAssertEqual(cues, expected, "\(name) cues")
                for at in expect["at"] as! [[Any]] {
                    let t = (at[0] as! NSNumber).int64Value, d = (at[1] as! NSNumber).int64Value
                    XCTAssertEqual(SubtitleCues.activeText(cues, timeMs: t, delayMs: d), at[2] as? String, "\(name) at \(t) delay \(d)")
                }
            default:
                XCTFail("unknown kind in \(name)")
            }
        }
    }

    private func compare(_ theme: ThemePalette, _ e: [String: Any], _ name: String) {
        XCTAssertEqual(theme.name, e["name"] as? String, "\(name) name")
        XCTAssertEqual(theme.light, e["light"] as? Bool, "\(name) light")
        XCTAssertEqual(theme.colors, e["colors"] as? [String: String], "\(name) colors")
    }

    func testBuiltInThemesReadAsFiles() {
        // A shared theme survives the round trip through its link unchanged.
        let t = ThemeMath.derive(name: "Round Trip", bg: RGB(10, 20, 30), surface: RGB(20, 30, 40), text: RGB(240, 240, 230), accent: RGB(200, 160, 90))
        XCTAssertEqual(try ThemeMath.parse(ThemeMath.link(t)).get(), t)
        XCTAssertEqual(try ThemeMath.parse(ThemeMath.json(t)).get(), t)
    }
}

final class RuleStoreTests: XCTestCase {
    func testRulesRoundTripAndMissingFile() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let store = RuleStore(file: dir.appendingPathComponent("rules.json"))
        let empty = await store.load()
        XCTAssertEqual(empty, [])
        var rule = KeepRule(serverId: "s1", serverName: "Home", ratingKey: "42", title: "Harbor Lights", thumb: nil, limit: 3,
                            presetId: "720", removeWatched: .day)
        rule.note = "Storage limit reached"
        try await store.save([rule])
        let loaded = await store.load()
        XCTAssertEqual(loaded.count, 1)
        XCTAssertEqual(loaded.first?.id, rule.id)
        XCTAssertEqual(loaded.first?.spec, rule.spec)
        XCTAssertEqual(loaded.first?.note, "Storage limit reached")
        XCTAssertEqual(loaded.first?.createdAt.timeIntervalSince1970 ?? 0, rule.createdAt.timeIntervalSince1970, accuracy: 0.001)
    }
}
