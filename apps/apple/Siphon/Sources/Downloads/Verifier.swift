import Foundation
import AVFoundation
import SiphonCore

/// Decides whether a finished download really plays. Nothing is marked Ready any other way.
enum Verifier {
    static func verify(_ record: DownloadRecord, root: URL) async -> VerifyResult {
        let files = record.parts.map { root.appendingPathComponent(record.id).appendingPathComponent($0.fileName) }
        let container = record.plan.kind == .original ? record.source.container : (record.plan.container ?? record.source.container)

        // 1. Every byte, and the right kind of file.
        for (part, file) in zip(record.parts, files) {
            let size = (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? NSNumber)?.int64Value ?? -1
            guard size >= 0 else { return fail(record, "The file is missing.") }
            if let total = part.total, size != total {
                return fail(record, "The file is \(Format.bytes(size)) but should be \(Format.bytes(total)).")
            }
            guard let h = try? FileHandle(forReadingFrom: file) else { return fail(record, "The file can't be opened.") }
            let head = (try? h.read(upToCount: 512)) ?? Data()
            try? h.close()
            if !ContainerSignature.matches(head, container: part.index == 0 || record.plan.kind != .original ? container : record.source.container) {
                return fail(record, "The file isn't a valid \(container.uppercased()) file (the server may have sent an error page).")
            }
        }

        // 2. A test decode on the player that will play it.
        let expectVideo = record.source.video != nil
        let expectAudio = !record.source.audio.isEmpty
        if record.engine == "native" && files.count == 1 {
            return await native(record, file: files[0], expectVideo: expectVideo, expectAudio: expectAudio)
        }
        let outcome = await MPVProbe.run(files, expectVideo: expectVideo, expectAudio: expectAudio)
        guard outcome.ok else { return fail(record, outcome.detail, engine: "mpv") }
        if let short = truncated(record, seconds: outcome.duration) { return fail(record, short, engine: "mpv") }
        return VerifyResult(ok: true, engine: "mpv", detail: outcome.detail)
    }

    private static func native(_ record: DownloadRecord, file: URL, expectVideo: Bool, expectAudio: Bool) async -> VerifyResult {
        let asset = AVURLAsset(url: file)
        do {
            let (playable, duration, tracks) = try await asset.load(.isPlayable, .duration, .tracks)
            guard playable else { return fail(record, "The built-in player can't play this file.", engine: "native") }
            if expectVideo && !tracks.contains(where: { $0.mediaType == .video }) { return fail(record, "No video track.", engine: "native") }
            if expectAudio && !tracks.contains(where: { $0.mediaType == .audio }) { return fail(record, "No audio track.", engine: "native") }
            let seconds = duration.seconds
            guard seconds.isFinite, seconds > 0 else { return fail(record, "The file reports no length.", engine: "native") }
            if let short = truncated(record, seconds: seconds) { return fail(record, short, engine: "native") }
            if expectVideo {
                let gen = AVAssetImageGenerator(asset: asset)
                gen.maximumSize = CGSize(width: 320, height: 320)
                gen.requestedTimeToleranceBefore = CMTime(seconds: 3, preferredTimescale: 600)
                gen.requestedTimeToleranceAfter = CMTime(seconds: 3, preferredTimescale: 600)
                for f in [0.02, 0.5, 0.95] {
                    _ = try await gen.image(at: CMTime(seconds: seconds * f, preferredTimescale: 600))
                }
            }
            return VerifyResult(ok: true, engine: "native", detail: "Decoded at 2 %, 50 % and 95 % in the built-in player")
        } catch {
            return fail(record, "The built-in player couldn't decode it: \(error.localizedDescription)", engine: "native")
        }
    }

    /// A conversion that stops early is the classic "downloaded but won't play to the end" failure.
    private static func truncated(_ record: DownloadRecord, seconds: Double) -> String? {
        let expected = Double(record.source.durationMs) / 1000
        guard expected > 60, seconds < expected * 0.97 else { return nil }
        return "The file is \(Format.duration(ms: Int64(seconds * 1000))) long but should be \(Format.duration(ms: record.source.durationMs))."
    }

    private static func fail(_ record: DownloadRecord, _ detail: String, engine: String? = nil) -> VerifyResult {
        VerifyResult(ok: false, engine: engine ?? record.engine, detail: detail)
    }
}
