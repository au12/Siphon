import SwiftUI
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// Posters and backdrops: memory cache, then the URL cache on disk, then the server. Downloads use their saved copy.
final class ImageCache: @unchecked Sendable {
    static let shared = ImageCache()
    private let cache = NSCache<NSString, PlatformImage>()
    private let session: URLSession

    init() {
        cache.countLimit = 400
        let config = URLSessionConfiguration.default
        config.urlCache = URLCache(memoryCapacity: 32 << 20, diskCapacity: 400 << 20)
        config.requestCachePolicy = .returnCacheDataElseLoad
        config.httpMaximumConnectionsPerHost = 6
        session = URLSession(configuration: config)
    }

    func cached(_ key: String) -> PlatformImage? { cache.object(forKey: key as NSString) }

    func load(_ request: URLRequest) async -> PlatformImage? {
        let key = request.url?.absoluteString ?? ""
        if let hit = cache.object(forKey: key as NSString) { return hit }
        guard let result = try? await session.data(for: request) else { return nil }
        let (data, response) = result
        guard ((response as? HTTPURLResponse)?.statusCode ?? 200) < 400 else { return nil }
        let image = await Task.detached(priority: .utility) { PlatformImage(data: data) }.value
        if let image { cache.setObject(image, forKey: key as NSString) }
        return image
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
                if let hit = ImageCache.shared.cached(request.url?.absoluteString ?? "") { image = hit; return }
                let loaded = await ImageCache.shared.load(request)
                withAnimation(.easeOut(duration: 0.25)) { image = loaded }
            }
        }
    }
}
