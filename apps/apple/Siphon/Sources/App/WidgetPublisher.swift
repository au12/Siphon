import Foundation
import ImageIO
import UniformTypeIdentifiers
import SiphonCore
#if os(iOS)
import WidgetKit
#endif

/// Keeps the Home Screen widgets' snapshot current: after the library is saved, at most every few seconds, and only
/// when something they show has changed.
@MainActor
enum WidgetPublisher {
    private static var pending: Task<Void, Never>?
    private static var last: WidgetSnapshot?

    static func schedule(_ downloads: DownloadManager) {
        #if os(iOS)
        guard pending == nil else { return }
        pending = Task {
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            pending = nil
            publish(downloads)
        }
        #endif
    }

    static func publish(_ downloads: DownloadManager) {
        #if os(iOS)
        guard let folder = WidgetSnapshot.folder else { return }
        let videos = downloads.ready.filter { !$0.isTrack }
        let resuming = videos.filter { $0.viewOffsetMs > 0 && !$0.watched }
            .sorted { ($0.lastPlayedAt ?? .distantPast) > ($1.lastPlayedAt ?? .distantPast) }
        let fresh = videos.filter { $0.viewOffsetMs == 0 && !$0.watched }
            .sorted { ($0.completedAt ?? $0.addedAt) > ($1.completedAt ?? $1.addedAt) }
        let picks = Array((resuming + fresh).prefix(4))
        let active = downloads.records.filter { $0.state.isActive && !$0.isTrack }
        let total = active.reduce(Int64(0)) { $0 + $1.bytesTotal }
        let done = active.reduce(Int64(0)) { $0 + downloads.bytesDone($1) }
        var snap = WidgetSnapshot(
            items: picks.map { r in
                let duration = Double(r.source.durationMs)
                return WidgetSnapshot.Item(id: r.id, title: r.isEpisode ? (r.showTitle ?? r.title) : r.title,
                                           subtitle: r.isEpisode ? r.episodeLabel : r.year.map(String.init),
                                           progress: duration > 0 ? min(1, Double(r.viewOffsetMs) / duration) : 0,
                                           poster: r.posterFile == nil ? nil : "\(r.id.replacingOccurrences(of: "/", with: "_")).jpg")
            },
            readyCount: videos.filter { !$0.watched }.count,
            downloadingCount: active.count,
            downloadingFraction: total > 0 ? min(1, Double(done) / Double(total)) : nil)
        snap.updatedAt = last?.updatedAt ?? Date()
        // Progress inside a download changes constantly; round it so the widget isn't reloaded for every byte.
        if let f = snap.downloadingFraction { snap.downloadingFraction = (f * 20).rounded() / 20 }
        guard snap != last else { return }
        snap.updatedAt = Date()
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for (item, r) in zip(snap.items, picks) {
            guard let name = item.poster, let file = r.posterFile else { continue }
            let target = folder.appendingPathComponent(name)
            if !FileManager.default.fileExists(atPath: target.path) {
                shrink(downloads.directory(r).appendingPathComponent(file), to: target)
            }
        }
        let keep = Set(snap.items.compactMap(\.poster) + ["snapshot.json"])
        for f in (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? [] where !keep.contains(f) {
            try? FileManager.default.removeItem(at: folder.appendingPathComponent(f))
        }
        let e = JSONEncoder()
        e.dateEncodingStrategy = .iso8601
        if let data = try? e.encode(snap) { try? data.write(to: folder.appendingPathComponent("snapshot.json"), options: .atomic) }
        last = snap
        WidgetCenter.shared.reloadAllTimelines()
        #endif
    }

    /// A poster small enough for a widget (widgets have little memory): 360 px on the long side.
    private static func shrink(_ source: URL, to target: URL) {
        guard let src = CGImageSourceCreateWithURL(source as CFURL, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(src, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceThumbnailMaxPixelSize: 360,
                kCGImageSourceCreateThumbnailWithTransform: true] as CFDictionary),
              let dest = CGImageDestinationCreateWithURL(target as CFURL, UTType.jpeg.identifier as CFString, 1, nil) else { return }
        CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: 0.8] as CFDictionary)
        CGImageDestinationFinalize(dest)
    }
}
