import SwiftUI
import SiphonCore
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// Posters and backdrops: memory, then Siphon's own copy on disk, then the server. Downloads use their saved copy.
/// The disk copy is keyed by the image's path on the server, not its address, so artwork saved at home still shows
/// when the server is reached remotely (or not at all).
final class ImageCache: @unchecked Sendable {
    static let shared = ImageCache()
    private let cache = NSCache<NSString, PlatformImage>()
    private let session: URLSession
    private let dir: URL = {
        let d = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("artwork", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }()

    init() {
        cache.countLimit = 800
        let config = URLSessionConfiguration.default
        config.urlCache = URLCache(memoryCapacity: 32 << 20, diskCapacity: 400 << 20)
        config.requestCachePolicy = .returnCacheDataElseLoad
        config.httpMaximumConnectionsPerHost = 6
        session = URLSession(configuration: config)
    }

    func cached(_ key: String) -> PlatformImage? { cache.object(forKey: key as NSString) }

    /// The memory key for a request: its path and query, whatever address the server was reached on.
    static func key(_ request: URLRequest?) -> String {
        guard let url = request?.url else { return "" }
        guard let c = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return url.absoluteString }
        return c.path + "?" + (c.percentEncodedQuery ?? "")
    }

    private func file(_ key: String) -> URL { dir.appendingPathComponent(PlexCache.key([key])) }

    func load(_ request: URLRequest) async -> PlatformImage? {
        let key = Self.key(request)
        if let hit = cache.object(forKey: key as NSString) { return hit }
        let disk = file(key)
        if let image = await Task.detached(priority: .userInitiated, operation: { () -> PlatformImage? in
            guard let data = try? Data(contentsOf: disk) else { return nil }
            return PlatformImage(data: data)
        }).value {
            cache.setObject(image, forKey: key as NSString)
            return image
        }
        guard let result = try? await session.data(for: request) else { return nil }
        let (data, response) = result
        guard ((response as? HTTPURLResponse)?.statusCode ?? 200) < 400 else { return nil }
        let image = await Task.detached(priority: .utility) { PlatformImage(data: data) }.value
        if let image {
            cache.setObject(image, forKey: key as NSString)
            Task.detached(priority: .background) { try? data.write(to: disk, options: .atomic) }
        }
        return image
    }

    /// Keeps the artwork folder under a size (oldest first), at launch.
    /// Everything saved, for signing out.
    func removeAll() {
        cache.removeAllObjects()
        session.configuration.urlCache?.removeAllCachedResponses()
        try? FileManager.default.removeItem(at: dir)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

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
        if let hit = cache.object(forKey: key as NSString) { return hit }
        let image = await Task.detached(priority: .utility) { () -> PlatformImage? in
            guard let data = try? Data(contentsOf: file) else { return nil }
            return PlatformImage(data: data)
        }.value
        if let image { cache.setObject(image, forKey: key as NSString) }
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

struct RemoteImage: View {
    var request: URLRequest?
    var file: URL?
    var fallbackTitle: String = ""
    @Environment(\.theme) private var theme
    @State private var image: PlatformImage?

    init(request: URLRequest?, file: URL? = nil, fallbackTitle: String = "") {
        self.request = request
        self.file = file
        self.fallbackTitle = fallbackTitle
        // Already in memory (scrolling back, coming back to a screen): draw it straight away, with no placeholder flash.
        let hit = file.flatMap { ImageCache.shared.cached($0.path) } ?? ImageCache.shared.cached(ImageCache.key(request))
        _image = State(initialValue: hit)
    }

    var body: some View {
        ZStack {
            if let image {
                Image(platformImage: image).resizable().scaledToFill().transition(.opacity)
            } else {
                LinearGradient(colors: [theme.surface3, theme.surface], startPoint: .top, endPoint: .bottom)
                    .overlay {
                        Text(fallbackTitle).font(.display(15)).foregroundStyle(theme.text3).multilineTextAlignment(.center).padding(10)
                    }
            }
        }
        .clipped()
        .task(id: (request?.url?.absoluteString ?? "") + (file?.path ?? "")) {
            if let file, FileManager.default.fileExists(atPath: file.path) {
                image = await ImageCache.shared.load(file: file)
                if image != nil { return }
            }
            if let request {
                if let hit = ImageCache.shared.cached(ImageCache.key(request)) { image = hit; return }
                let loaded = await ImageCache.shared.load(request)
                withAnimation(.easeOut(duration: 0.25)) { image = loaded }
            }
        }
    }
}
