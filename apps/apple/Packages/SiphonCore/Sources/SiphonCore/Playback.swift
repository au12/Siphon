import Foundation

/// The player's own rules, shared by both apps: chapters, what a skip lands on, and what skips by itself.
public enum PlayerRules {
    /// The chapter playing at `ms`.
    public static func chapter(_ chapters: [Chapter], at ms: Int64) -> Int? { chapters.lastIndex { $0.startMs <= ms } }

    /// Where "previous chapter" goes: the start of this one, or of the one before in its first three seconds.
    public static func previousChapter(_ chapters: [Chapter], from ms: Int64) -> Int64 {
        guard let i = chapter(chapters, at: ms) else { return 0 }
        if ms - chapters[i].startMs > 3000 || i == 0 { return chapters[i].startMs }
        return chapters[i - 1].startMs
    }

    public static func nextChapter(_ chapters: [Chapter], from ms: Int64) -> Int64? { chapters.first { $0.startMs > ms }?.startMs }

    /// The intro or credits at `ms`, until a second before they end.
    public static func marker(_ markers: [Marker], at ms: Int64) -> Marker? {
        markers.first { ($0.type == "intro" || $0.type == "credits") && ms >= $0.startMs && ms < $0.endMs - 1000 }
    }

    /// A chapter's name in a list: its own title, unless that's missing or only a time.
    public static func chapterTitle(_ chapter: Chapter, index: Int) -> String {
        let t = (chapter.title ?? "").trimmingCharacters(in: .whitespaces)
        return t.contains(where: \.isLetter) ? t : "Chapter \(index + 1)"
    }

    /// Where a skip of `delta` lands. Quick taps add up: while an earlier skip is still on its way (`pending`), the next
    /// one counts from there, not from where the picture still is.
    public static func skipTarget(position: Double, pending: Double?, delta: Double, duration: Double) -> Double {
        let t = max(0, (pending ?? position) + delta)
        return duration > 0 ? min(t, max(0, duration - 1)) : t
    }
}

/// Plex's video preview thumbnails: many small pictures in one file (Roku's BIF format). Keep the file mapped rather
/// than read; a long movie's is over 10 MB.
public struct Bif: Sendable {
    private let data: Data
    /// Start time and byte range of each picture.
    private let frames: [(ms: Int64, range: Range<Int>)]

    public var count: Int { frames.count }

    public init?(_ data: Data) {
        let magic: [UInt8] = [0x89, 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A]
        guard data.count >= 72, Array(data.prefix(8)) == magic else { return nil }
        let base = data.startIndex
        func u32(_ at: Int) -> Int { (0..<4).reduce(0) { $0 | Int(data[base + at + $1]) << (8 * $1) } }
        let count = u32(12)
        let step = u32(16) == 0 ? 1000 : u32(16)
        guard count > 0, count <= (data.count - 72) / 8 else { return nil }
        var out: [(Int64, Range<Int>)] = []
        out.reserveCapacity(count)
        for i in 0..<count {
            let start = u32(64 + i * 8 + 4), end = u32(64 + (i + 1) * 8 + 4)
            guard start < end, end <= data.count else { return nil }
            out.append((Int64(u32(64 + i * 8)) * Int64(step), start..<end))
        }
        self.data = data
        frames = out.map { (ms: $0.0, range: $0.1) }
    }

    /// The picture showing at `ms`: the last one at or before it.
    public func picture(at ms: Int64) -> Data? {
        guard !frames.isEmpty else { return nil }
        var low = 0, high = frames.count - 1
        while low < high {
            let mid = (low + high + 1) / 2
            if frames[mid].ms <= ms { low = mid } else { high = mid - 1 }
        }
        let r = frames[low].range
        return data.subdata(in: data.startIndex + r.lowerBound..<data.startIndex + r.upperBound)
    }
}
