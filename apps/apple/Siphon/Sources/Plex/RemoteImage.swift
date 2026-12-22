import SwiftUI
import SiphonCore
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// Posters and backdrops: memory, then Siphon's own copy on disk, then the server. Downloads use their saved copy.
/// The disk copy is keyed by the image's path on the server, not its address, so artwork saved at home still shows
/// when the server is reached remotely (or not at all). It's kept in Application Support (out of backups): the system
/// may empty Caches whenever it likes, and offline browsing needs its pictures.
final class ImageCache: @unchecked Sendable {
    static let shared = ImageCache()
    private let cache = NSCache<NSString, PlatformImage>()
    private let session: URLSession
    private let dir: URL = AppFolders.make("artwork")
    private let lock = NSLock()
    private var running: [String: Task<PlatformImage?, Never>] = [:]

    init() {
        cache.countLimit = 900
        cache.totalCostLimit = 220 << 20
        let config = URLSessionConfiguration.default
        config.urlCache = nil
        config.httpMaximumConnectionsPerHost = 8
        config.timeoutIntervalForRequest = 30
        session = URLSession(configuration: config)
    }

    func cached(_ key: String) -> PlatformImage? { key.isEmpty ? nil : cache.object(forKey: key as NSString) }

    /// The memory key for a request: its path and query, whatever address the server was reached on.
    static func key(_ request: URLRequest?) -> String {
        guard let url = request?.url else { return "" }
        guard let c = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return url.absoluteString }
        return c.path + "?" + (c.percentEncodedQuery ?? "")
    }

    private func file(_ key: String) -> URL { dir.appendingPathComponent(PlexCache.key([key])) }

    private func remember(_ image: PlatformImage, _ key: String) {
        let cost = Int(image.size.width * image.size.height * 4)
        cache.setObject(image, forKey: key as NSString, cost: cost)
    }

    /// Decoded ready to draw, off the main thread: a scroll through a library never waits for a JPEG.
    private static func decode(_ data: Data) -> PlatformImage? {
        guard let image = PlatformImage(data: data) else { return nil }
        #if os(iOS)
        return image.preparingForDisplay() ?? image
        #else
        return image
        #endif
    }

    /// Two cells wanting the same picture share one load, and a cell scrolling away doesn't throw it out half done.
    func load(_ request: URLRequest) async -> PlatformImage? {
        let key = Self.key(request)
        if let hit = cached(key) { return hit }
        let task: Task<PlatformImage?, Never> = lock.withLock {
            if let t = running[key] { return t }
            let t = Task.detached(priority: .userInitiated) { [self] in
                let image = await fetch(request, key: key)
                lock.withLock { running[key] = nil }
                return image
            }
            running[key] = t
            return t
        }
        return await task.value
    }

    private func fetch(_ request: URLRequest, key: String) async -> PlatformImage? {
        let disk = file(key)
        if let data = try? Data(contentsOf: disk), let image = Self.decode(data) {
            remember(image, key)
            return image
        }
        guard request.cachePolicy != .returnCacheDataDontLoad, let result = try? await session.data(for: request) else { return nil }
        let (data, response) = result
        guard ((response as? HTTPURLResponse)?.statusCode ?? 200) < 400, let image = Self.decode(data) else { return nil }
        remember(image, key)
        try? data.write(to: disk, options: .atomic)
        return image
    }

    /// Saves artwork for later without showing it. Already saved: nothing to do.
    func prefetch(_ request: URLRequest) async {
        let disk = file(Self.key(request))
        guard request.cachePolicy != .returnCacheDataDontLoad, !FileManager.default.fileExists(atPath: disk.path) else { return }
        await save(request, to: disk)
    }

    /// Everything saved, for signing out.
    func removeAll() {
        cache.removeAllObjects()
        for f in (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? [] { try? FileManager.default.removeItem(at: f) }
    }

    /// Space the saved artwork takes.
    func bytes() -> Int64 {
        let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return files.reduce(0) { $0 + Int64((try? $1.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0) }
    }

    /// Keeps the artwork folder under a size (oldest first), at launch.
    func prune(limit: Int = 600 << 20) {
        let keys: [URLResourceKey] = [.contentModificationDateKey, .fileSizeKey]
        guard let files = try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: keys) else { return }
        var entries = files.compactMap { url -> (URL, Date, Int)? in
            guard let v = try? url.resourceValues(forKeys: Set(keys)) else { return nil }
            return (url, v.contentModificationDate ?? .distantPast, v.fileSize ?? 0)
        }
        var total = entries.reduce(0) { $0 + $1.2 }
        guard total > limit else { return }
        entries.sort { $0.1 < $1.1 }
        for (url, _, size) in entries where total > limit * 3 / 4 { try? FileManager.default.removeItem(at: url); total -= size }
    }

    func load(file: URL) async -> PlatformImage? {
        let key = file.path
        if let hit = cached(key) { return hit }
        let image = await Task.detached(priority: .userInitiated) { () -> PlatformImage? in
            guard let data = try? Data(contentsOf: file) else { return nil }
            return Self.decode(data)
        }.value
        if let image { remember(image, key) }
        return image
    }

    /// Saves artwork next to a download so it shows offline.
    func save(_ request: URLRequest, to file: URL) async {
        guard let result = try? await session.data(for: request) else { return }
        let (data, response) = result
        guard ((response as? HTTPURLResponse)?.statusCode ?? 200) < 400, !data.isEmpty else { return }
        try? data.write(to: file, options: .atomic)
    }
}

/// Folders Siphon keeps for itself in Application Support, left out of backups.
enum AppFolders {
    static func make(_ name: String) -> URL {
        var url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent(name, isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? url.setResourceValues(values)
        return url
    }

    /// Earlier versions kept artwork and saved answers in Caches; nothing reads them there now.
    static func removeOld() {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        for name in ["artwork", "plex-responses"] { try? FileManager.default.removeItem(at: caches.appendingPathComponent(name)) }
    }
}

struct RemoteImage: View {
    var request: URLRequest?
    /// A copy on this device (a download's own artwork), used when the server's isn't saved or can't be fetched.
    var file: URL?
    var fallbackTitle: String = ""
    /// Another picture to show when neither can be had, such as the poster (always saved) for a wide one that never was.
    var backup: URLRequest?
    @Environment(\.theme) private var theme
    @State private var image: PlatformImage?

    init(request: URLRequest?, file: URL? = nil, fallbackTitle: String = "", backup: URLRequest? = nil) {
        self.request = request
        self.file = file
        self.fallbackTitle = fallbackTitle
        self.backup = backup
        // Already in memory (scrolling back, coming back to a screen): draw it straight away, with no placeholder flash.
        let hit = ImageCache.shared.cached(ImageCache.key(request)) ?? file.flatMap { ImageCache.shared.cached($0.path) }
        _image = State(initialValue: hit)
    }

    private var id: String { ImageCache.key(request) + "|" + (file?.path ?? "") + (request?.cachePolicy == .returnCacheDataDontLoad ? "|saved" : "") }

    var body: some View {
        ZStack {
            if let image {
                Image(platformImage: image).resizable().scaledToFill().transition(.opacity)
            } else {
                LinearGradient(colors: [theme.surface3, theme.surface2], startPoint: .top, endPoint: .bottom)
                    .overlay {
                        Text(fallbackTitle).font(.display(15)).foregroundStyle(theme.text2).multilineTextAlignment(.center)
                            .minimumScaleFactor(0.7).padding(10)
                    }
            }
        }
        .clipped()
        .task(id: id) {
            if let request {
                if let hit = ImageCache.shared.cached(ImageCache.key(request)) { image = hit; return }
                if let loaded = await ImageCache.shared.load(request) {
                    guard !Task.isCancelled else { return }
                    withAnimation(.easeOut(duration: 0.2)) { image = loaded }
                    return
                }
            }
            if let file, let loaded = await ImageCache.shared.load(file: file) {
                if !Task.isCancelled { image = loaded }
                return
            }
            if let backup, image == nil, let loaded = await ImageCache.shared.load(backup), !Task.isCancelled { image = loaded }
        }
    }
}
