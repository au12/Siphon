import Foundation

/// Library responses kept on the device, so a screen shows what it showed last time at once and refreshes behind it
/// (stale-while-revalidate). Only library reads go through it (`PlexServerClient.container`); nothing that changes
/// anything on the server.
public protocol ResponseStore: AnyObject, Sendable {
    func get(_ key: String) -> Data?
    func put(_ key: String, _ data: Data)
    func removeAll()
}

public enum PlexCache {
    /// Set for a read that should come only from the device (`PlexCache.$cacheOnly.withValue(true) { ... }`): it
    /// throws `PlexError.cacheMiss` instead of asking the server.
    @TaskLocal public static var cacheOnly = false

    private static let lock = NSLock()
    nonisolated(unsafe) private static var _store: ResponseStore?

    /// Where responses are kept; nil keeps nothing (the default, and in tests unless they set one).
    public static var store: ResponseStore? {
        get { lock.lock(); defer { lock.unlock() }; return _store }
        set { lock.lock(); _store = newValue; lock.unlock() }
    }

    /// A short stable key: FNV-1a over the parts, so the token in a scope is never written out.
    public static func key(_ parts: [String]) -> String {
        var hash: UInt64 = 0xcbf2_9ce4_8422_2325
        for part in parts {
            for byte in part.utf8 { hash ^= UInt64(byte); hash = hash &* 0x0000_0100_0000_01B3 }
            hash ^= 0x1F; hash = hash &* 0x0000_0100_0000_01B3
        }
        return String(format: "%016llx", hash)
    }
}

/// A store in a folder (Caches on Apple devices), with the newest answers also kept in memory. Old files are pruned
/// past a size limit, oldest first.
public final class FileResponseStore: ResponseStore, @unchecked Sendable {
    private let dir: URL
    private let limit: Int
    private let memory = NSCache<NSString, NSData>()
    private let queue = DispatchQueue(label: "siphon.response-cache", qos: .utility)

    public init(directory: URL, limitBytes: Int = 150 << 20) {
        dir = directory
        limit = limitBytes
        memory.countLimit = 300
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        queue.async { [weak self] in self?.prune() }
    }

    public func get(_ key: String) -> Data? {
        if let hit = memory.object(forKey: key as NSString) { return hit as Data }
        guard let data = try? Data(contentsOf: dir.appendingPathComponent(key)) else { return nil }
        memory.setObject(data as NSData, forKey: key as NSString)
        return data
    }

    public func put(_ key: String, _ data: Data) {
        memory.setObject(data as NSData, forKey: key as NSString)
        let url = dir.appendingPathComponent(key)
        queue.async { try? data.write(to: url, options: .atomic) }
    }

    public func removeAll() {
        memory.removeAllObjects()
        queue.sync {
            try? FileManager.default.removeItem(at: dir)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        }
    }

    private func prune() {
        let keys: [URLResourceKey] = [.contentModificationDateKey, .fileSizeKey]
        guard let files = try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: keys) else { return }
        var entries = files.compactMap { url -> (URL, Date, Int)? in
            guard let v = try? url.resourceValues(forKeys: Set(keys)) else { return nil }
            return (url, v.contentModificationDate ?? .distantPast, v.fileSize ?? 0)
        }
        var total = entries.reduce(0) { $0 + $1.2 }
        guard total > limit else { return }
        entries.sort { $0.1 < $1.1 }
        for (url, _, size) in entries where total > limit * 3 / 4 {
            try? FileManager.default.removeItem(at: url)
            total -= size
        }
    }
}
