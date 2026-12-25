import XCTest
@testable import SiphonCore

final class PlaybackTests: XCTestCase {
    private let chapters = [Chapter(title: "Opening", startMs: 0, endMs: 60_000), Chapter(title: "00:01:00.000", startMs: 60_000, endMs: 120_000),
                            Chapter(title: nil, startMs: 120_000, endMs: 180_000)]

    func testChapters() {
        XCTAssertEqual(PlayerRules.chapter(chapters, at: 59_999), 0)
        XCTAssertEqual(PlayerRules.chapter(chapters, at: 60_000), 1)
        XCTAssertNil(PlayerRules.chapter([], at: 5))
        XCTAssertEqual(PlayerRules.nextChapter(chapters, from: 60_000), 120_000)
        XCTAssertNil(PlayerRules.nextChapter(chapters, from: 130_000))
        XCTAssertEqual(PlayerRules.previousChapter(chapters, from: 70_000), 60_000)
        XCTAssertEqual(PlayerRules.previousChapter(chapters, from: 62_000), 0)
        XCTAssertEqual(PlayerRules.previousChapter(chapters, from: 1000), 0)
        XCTAssertEqual(chapters.enumerated().map { PlayerRules.chapterTitle($1, index: $0) }, ["Opening", "Chapter 2", "Chapter 3"])
    }

    func testSkipsAddUp() {
        XCTAssertEqual(PlayerRules.skipTarget(position: 100, pending: nil, delta: 10, duration: 600), 110)
        XCTAssertEqual(PlayerRules.skipTarget(position: 100, pending: 110, delta: 10, duration: 600), 120)
        XCTAssertEqual(PlayerRules.skipTarget(position: 4, pending: nil, delta: -10, duration: 600), 0)
        XCTAssertEqual(PlayerRules.skipTarget(position: 595, pending: nil, delta: 10, duration: 600), 599)
        XCTAssertEqual(PlayerRules.skipTarget(position: 5, pending: nil, delta: 10, duration: 0), 15)
    }

    func testMarkers() {
        let m = [Marker(type: "commercial", startMs: 0, endMs: 90_000), Marker(type: "intro", startMs: 10_000, endMs: 40_000)]
        XCTAssertNil(PlayerRules.marker(m, at: 9_999))
        XCTAssertEqual(PlayerRules.marker(m, at: 10_000)?.type, "intro")
        XCTAssertNil(PlayerRules.marker(m, at: 39_000))
    }

    static func bif(_ pictures: [[UInt8]], step: UInt32) -> Data {
        func u32(_ v: UInt32) -> [UInt8] { (0..<4).map { UInt8(truncatingIfNeeded: v >> (8 * $0)) } }
        var out: [UInt8] = [0x89, 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A] + u32(0) + u32(UInt32(pictures.count)) + u32(step) + [UInt8](repeating: 0, count: 44)
        var at = UInt32(64 + 8 * (pictures.count + 1))
        for (i, p) in pictures.enumerated() { out += u32(UInt32(i)) + u32(at); at += UInt32(p.count) }
        out += u32(.max) + u32(at)
        return Data(out + pictures.flatMap { $0 })
    }

    func testPreviewPictures() throws {
        let file = Self.bif([[1], [2, 2], [3, 3, 3]], step: 2000)
        let b = try XCTUnwrap(Bif(file))
        XCTAssertEqual(b.count, 3)
        XCTAssertEqual(b.picture(at: 0), Data([1]))
        XCTAssertEqual(b.picture(at: 3_999), Data([2, 2]))
        XCTAssertEqual(b.picture(at: 4_000), Data([3, 3, 3]))
        XCTAssertEqual(b.picture(at: 9_999_999), Data([3, 3, 3]))
        XCTAssertNotNil(Bif(Self.bif([[7]], step: 0))?.picture(at: 5))
        // A slice whose indices don't start at zero.
        XCTAssertEqual(Bif((Data([9, 9]) + file).dropFirst(2))?.picture(at: 0), Data([1]))
    }

    func testBrokenPreviewFiles() {
        let file = Self.bif([[1], [2, 2], [3, 3, 3]], step: 2000)
        for n in 0..<file.count { XCTAssertNil(Bif(file.prefix(n)), "cut at \(n)") }
        XCTAssertNil(Bif(Data(repeating: 0, count: 200)))
        var huge = file
        huge.replaceSubrange(12..<16, with: [0xFF, 0xFF, 0xFF, 0xFF])
        XCTAssertNil(Bif(huge))
    }
}
