import Foundation

/// The offline library on disk. Each download has its own folder holding its media, artwork, subtitles and a
/// `record.json`; there is no shared index file that one bad write could ruin. Every write is atomic.
public actor LibraryStore {
    public nonisolated let root: URL
    private var records: [String: DownloadRecord] = [:]
    private let encoder: JSONEncoder = {
        let e = JSONEncoder()
        e.outputFormatting = [.sortedKeys]
        e.dateEncodingStrategy = .iso8601
        return e
    }()
    private let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return d
    }()

    public init(root: URL) {
        self.root = root
    }

    /// Reads every record. Folders whose record can't be read are reported, not deleted: the user decides.
    public func load() -> (records: [DownloadRecord], unreadable: [String]) {
        let fm = FileManager.default
        try? fm.createDirectory(at: root, withIntermediateDirectories: true)
        #if os(iOS) || os(macOS) || os(tvOS) || os(visionOS)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var r = root
        try? r.setResourceValues(values)
        #endif
        var bad: [String] = []
        records = [:]
        let dirs = (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: [.isDirectoryKey])) ?? []
        for dir in dirs where (try? dir.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true {
            let file = dir.appendingPathComponent("record.json")
            guard let data = try? Data(contentsOf: file) else {
                if !fm.fileExists(atPath: file.path) { continue }
                bad.append(dir.lastPathComponent); continue
            }
            if let rec = try? decoder.decode(DownloadRecord.self, from: data) {
                records[rec.id] = rec
            } else {
                bad.append(dir.lastPathComponent)
            }
        }
        return (records.values.sorted { $0.order < $1.order }, bad)
    }

    public func all() -> [DownloadRecord] { records.values.sorted { $0.order < $1.order } }
    public func get(_ id: String) -> DownloadRecord? { records[id] }

    @discardableResult
    public func save(_ record: DownloadRecord) throws -> DownloadRecord {
        let dir = directory(record.id)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try encoder.encode(record).write(to: dir.appendingPathComponent("record.json"), options: .atomic)
        records[record.id] = record
        return record
    }

    /// Changes a record and saves it in one step. Returns nil when the record no longer exists.
    @discardableResult
    public func update(_ id: String, _ change: (inout DownloadRecord) -> Void) throws -> DownloadRecord? {
        guard var r = records[id] else { return nil }
        change(&r)
        return try save(r)
    }

    public func remove(_ id: String) {
        records[id] = nil
        try? FileManager.default.removeItem(at: directory(id))
    }

    public nonisolated func directory(_ id: String) -> URL { root.appendingPathComponent(id, isDirectory: true) }

    public nonisolated func fileURL(_ record: DownloadRecord, part: Int) -> URL {
        directory(record.id).appendingPathComponent(record.parts[part].fileName)
    }

    /// Bytes the files of a download take on disk.
    public nonisolated func diskUsage(_ id: String) -> Int64 {
        let fm = FileManager.default
        guard let e = fm.enumerator(at: directory(id), includingPropertiesForKeys: [.fileSizeKey]) else { return 0 }
        var total: Int64 = 0
        for case let url as URL in e {
            total += Int64((try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
        }
        return total
    }
}

public enum DiskSpace {
    /// Free space where downloads are kept, as the system counts it for user-initiated downloads.
    public static func available(at url: URL) -> Int64? {
        #if os(iOS) || os(macOS) || os(tvOS) || os(visionOS)
        if let v = try? url.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage {
            return v
        }
        #endif
        if let attrs = try? FileManager.default.attributesOfFileSystem(forPath: url.path),
           let free = attrs[.systemFreeSize] as? NSNumber {
            return free.int64Value
        }
        return nil
    }

    /// Leave this much free after a download so the device keeps working.
    public static let reserve: Int64 = 1_000_000_000
}

/// Keep-downloaded rules, one JSON file written atomically.
public actor RuleStore {
    public let file: URL

    public init(file: URL) { self.file = file }

    public func load() -> [KeepRule] {
        guard let data = try? Data(contentsOf: file) else { return [] }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        return (try? decoder.decode([KeepRule].self, from: data)) ?? []
    }

    public func save(_ rules: [KeepRule]) throws {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .secondsSince1970
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        try encoder.encode(rules).write(to: file, options: .atomic)
    }
}
