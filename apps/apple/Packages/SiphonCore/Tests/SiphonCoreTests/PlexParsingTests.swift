import Foundation
import XCTest
@testable import SiphonCore

final class PlexParsingTests: XCTestCase {
    private func metadata(_ file: String) throws -> PlexMetadata {
        let data = try Data(contentsOf: specURL("plex/\(file)"))
        return try JSONDecoder().decode(PlexContainer<PlexMetadataContainer>.self, from: data).mediaContainer.metadata[0]
    }

    private func check(_ media: SourceMedia, against file: String) throws {
        let e = try json("plex/\(file)") as! [String: Any]
        XCTAssertEqual(media.container, e["container"] as? String)
        XCTAssertEqual(media.durationMs, (e["durationMs"] as! NSNumber).int64Value)
        XCTAssertEqual(media.bitrateKbps, e["bitrateKbps"] as? Int)
        XCTAssertEqual(media.sizeBytes, (e["sizeBytes"] as? NSNumber)?.int64Value)
        XCTAssertEqual(media.partCount, e["partCount"] as? Int)
        let ev = e["video"] as! [String: Any]
        let v = try XCTUnwrap(media.video)
        XCTAssertEqual(v.codec, ev["codec"] as? String)
        XCTAssertEqual(v.width, ev["width"] as? Int)
        XCTAssertEqual(v.height, ev["height"] as? Int)
        XCTAssertEqual(v.bitDepth, ev["bitDepth"] as? Int)
        XCTAssertEqual(v.frameRate, ev["frameRate"] as? Double)
        XCTAssertEqual(v.bitrateKbps, ev["bitrateKbps"] as? Int)
        XCTAssertEqual(v.hdr.rawValue, ev["hdr"] as? String)
        XCTAssertEqual(v.dvProfile, ev["dvProfile"] as? Int)
        XCTAssertEqual(v.dvCompat, ev["dvCompat"] as? Int)
        let ea = e["audio"] as! [[String: Any]]
        XCTAssertEqual(media.audio.count, ea.count)
        for (a, x) in zip(media.audio, ea) {
            XCTAssertEqual(a.id, x["id"] as? Int)
            XCTAssertEqual(a.codec, x["codec"] as? String)
            XCTAssertEqual(a.channels, x["channels"] as? Int)
            XCTAssertEqual(a.bitrateKbps, x["bitrateKbps"] as? Int)
            XCTAssertEqual(a.isDefault, x["default"] as? Bool)
            XCTAssertEqual(a.language, x["language"] as? String)
            XCTAssertEqual(a.title, x["title"] as? String)
        }
        let es = e["subtitles"] as! [[String: Any]]
        XCTAssertEqual(media.subtitles.count, es.count)
        for (s, x) in zip(media.subtitles, es) {
            XCTAssertEqual(s.id, x["id"] as? Int)
            XCTAssertEqual(s.codec, x["codec"] as? String)
            XCTAssertEqual(s.forced, x["forced"] as? Bool)
            XCTAssertEqual(s.isDefault, x["default"] as? Bool)
            XCTAssertEqual(s.external, x["external"] as? Bool)
            XCTAssertEqual(s.key, x["key"] as? String)
            XCTAssertEqual(s.language, x["language"] as? String)
            XCTAssertEqual(s.title, x["title"] as? String)
        }
        let em = e["markers"] as! [[String: Any]]
        XCTAssertEqual(media.markers.map { [$0.type, String($0.startMs), String($0.endMs)] },
                       em.map { [$0["type"] as! String, "\($0["startMs"]!)", "\($0["endMs"]!)"] })
        let ec = e["chapters"] as! [[String: Any]]
        XCTAssertEqual(media.chapters.map { $0.title }, ec.map { $0["title"] as? String })
    }

    func testMovie() throws {
        let m = try metadata("movie.json")
        XCTAssertEqual(m.ratingKey, "1234")
        XCTAssertEqual(m.title, "The Quiet Meridian")
        XCTAssertEqual(m.viewOffset, 1_200_000)
        XCTAssertEqual(m.genres, ["Drama"])
        XCTAssertEqual(m.media[0].parts[0].fileExtension, "mkv")
        try check(XCTUnwrap(m.sourceMedia(mediaIndex: 0)), against: "movie.expected.json")
    }

    func testEpisodeVersions() throws {
        let m = try metadata("episode-versions.json")
        XCTAssertEqual(m.episodeLabel, "S2 E4")
        XCTAssertEqual(m.bestMediaIndex, 1)
        try check(XCTUnwrap(m.sourceMedia(mediaIndex: 0)), against: "episode-versions.media0.expected.json")
        try check(XCTUnwrap(m.sourceMedia(mediaIndex: 1)), against: "episode-versions.media1.expected.json")
        XCTAssertNil(m.sourceMedia(mediaIndex: 2))
    }

    func testResourcesAndConnectionOrder() throws {
        let data = try Data(contentsOf: specURL("plex/resources.json"))
        let resources = try JSONDecoder().decode([PlexResource].self, from: data)
        let servers = PlexServer.from(resources: resources, accountToken: "account")
        let expected = (try json("plex/resources.expected.json") as! [String: Any])["servers"] as! [[String: Any]]
        XCTAssertEqual(servers.count, expected.count)
        for (s, e) in zip(servers, expected) {
            XCTAssertEqual(s.id, e["id"] as? String)
            XCTAssertEqual(s.name, e["name"] as? String)
            XCTAssertEqual(s.owned, e["owned"] as? Bool)
            XCTAssertEqual(s.accessToken, e["accessToken"] as? String)
            XCTAssertEqual(s.version, e["version"] as? String)
            XCTAssertEqual(s.online, e["online"] as? Bool)
            XCTAssertEqual(s.connections, e["connectionOrder"] as? [String])
        }
    }

    func testNetworkPolicy() {
        XCTAssertTrue(NetworkPolicy.isPrivate(host: "10.0.10.20"))
        XCTAssertTrue(NetworkPolicy.isPrivate(host: "192.168.1.5"))
        XCTAssertTrue(NetworkPolicy.isPrivate(host: "172.20.0.1"))
        XCTAssertTrue(NetworkPolicy.isPrivate(host: "100.101.102.103"))
        XCTAssertTrue(NetworkPolicy.isPrivate(host: "unraid.local"))
        XCTAssertTrue(NetworkPolicy.isPrivate(host: "tower"))
        XCTAssertFalse(NetworkPolicy.isPrivate(host: "203.0.113.7"))
        XCTAssertFalse(NetworkPolicy.isPrivate(host: "172.32.0.1"))
        XCTAssertFalse(NetworkPolicy.isPrivate(host: "plex.example.com"))
        XCTAssertEqual(NetworkPolicy.secured(URL(string: "http://plex.example.com:32400/x")!).absoluteString, "https://plex.example.com:32400/x")
        XCTAssertEqual(NetworkPolicy.secured(URL(string: "http://10.0.0.2:32400/x")!).absoluteString, "http://10.0.0.2:32400/x")
    }

    func testCodecNormalization() {
        XCTAssertEqual(PlexCodec.normalize("DCA"), "dts")
        XCTAssertEqual(PlexCodec.normalize("h265"), "hevc")
        XCTAssertEqual(PlexCodec.normalize("pcm_s24le"), "pcm")
        XCTAssertEqual(PlexCodec.normalize("hdmv_pgs_subtitle"), "pgs")
        XCTAssertEqual(PlexCodec.container("Matroska"), "mkv")
    }
}
