import Foundation
import SiphonCore

/// What a transfer task is for, stored in the task itself so a relaunch (even into the background) knows.
struct TransferTag: Codable, Hashable, Sendable {
    enum Kind: String, Codable, Sendable { case chunk, probe }
    var kind: Kind
    var record: String
    var part: Int
    var chunk: Int
    var start: Int64
    var end: Int64
    /// The size the part is expected to have; a different Content-Range total means the file changed.
    var total: Int64?
    var file: String
    /// Which incarnation of the download this is for; a download removed and added again gets a new one.
    var nonce: String
    /// When the task was made, so that stopping a download never takes the tasks of one started again right after.
    var made: Date? = Date()

    var key: String { "\(record)|\(part)|\(kind == .probe ? -1 : chunk)" }
    var length: Int64 { end - start + 1 }
}

enum TransferFailure: Error, Sendable {
    case network(String)
    case http(Int)
    case notReady(TimeInterval)
    case totalChanged(Int64)
    case mismatch(String)
    case disk(String)
    case unauthorized
    case gone
}

enum TransferEvent: Sendable {
    case chunkDone(TransferTag, validator: String?)
    /// The server ignored the range and sent the whole file, which is now in place.
    case wholeFile(TransferTag, validator: String?)
    case chunkFailed(TransferTag, TransferFailure)
    case probe(TransferTag, total: Int64?, validator: String?)
    case progress(TransferTag, bytes: Int64)
}

/// The background URLSession that moves every byte. Each chunk is its own download task, so iOS keeps going
/// while the app is suspended, and each finished chunk is written straight into the media file at its offset.
final class TransferService: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    static let shared = TransferService()
    static let identifier = "com.au12.siphon.transfers"

    let root: URL
    private let lock = NSLock()
    private var handler: ((TransferEvent) -> Void)?
    private var pending: [TransferEvent] = []
    private var lastProgress: [Int: Date] = [:]
    var backgroundCompletion: (() -> Void)?

    override init() {
        root = TransferService.downloadsRoot
        super.init()
    }

    static var downloadsRoot: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Siphon", isDirectory: true).appendingPathComponent("Downloads", isDirectory: true)
    }

    private(set) lazy var session: URLSession = {
        let config = URLSessionConfiguration.background(withIdentifier: Self.identifier)
        config.sessionSendsLaunchEvents = true
        config.isDiscretionary = false
        config.httpMaximumConnectionsPerHost = 4
        config.timeoutIntervalForRequest = 90
        config.timeoutIntervalForResource = 7 * 24 * 3600
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        queue.name = "siphon.transfers"
        return URLSession(configuration: config, delegate: self, delegateQueue: queue)
    }()

    /// While the app is open, transfers use an ordinary session: faster, and it doesn't depend on the system's
    /// background transfer daemon (which refuses unsigned builds). Backgrounding moves them to `session`.
    private(set) lazy var foreground: URLSession = {
        let config = URLSessionConfiguration.default
        config.httpMaximumConnectionsPerHost = 4
        config.timeoutIntervalForRequest = 90
        config.timeoutIntervalForResource = 24 * 3600
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        queue.name = "siphon.transfers.foreground"
        return URLSession(configuration: config, delegate: self, delegateQueue: queue)
    }()

    /// Creates the session (reconnecting to tasks from before a relaunch) and starts delivering events.
    func activate(_ handler: @escaping (TransferEvent) -> Void) {
        _ = session
        lock.lock()
        self.handler = handler
        let queued = pending
        pending = []
        lock.unlock()
        for e in queued { DispatchQueue.main.async { handler(e) } }
    }

    private func emit(_ e: TransferEvent) {
        lock.lock()
        let h = handler
        if h == nil { pending.append(e) }
        lock.unlock()
        if let h { DispatchQueue.main.async { h(e) } }
    }

    func tags() async -> [TransferTag] {
        let tasks = await session.allTasks + foreground.allTasks
        return tasks.filter { $0.state == .running || $0.state == .suspended }.compactMap { Self.tag($0) }
    }

    func start(_ request: URLRequest, tag: TransferTag, background: Bool, begin: Date? = nil, priority: Float = URLSessionTask.defaultPriority) {
        let task = (background ? session : foreground).downloadTask(with: request)
        task.taskDescription = (try? JSONEncoder().encode(tag)).flatMap { String(data: $0, encoding: .utf8) }
        task.countOfBytesClientExpectsToReceive = tag.length
        task.countOfBytesClientExpectsToSend = 600
        task.priority = priority
        if let begin, begin > Date() { task.earliestBeginDate = begin }
        task.resume()
    }

    /// Cancels the tasks for a record (or one part of it) that were made before `before`. Listing the tasks takes a
    /// moment, and by then the download may be moving again (paused and resumed, say).
    func cancel(record: String, part: Int? = nil, before: Date) async {
        for t in await session.allTasks + foreground.allTasks {
            guard let tag = Self.tag(t), tag.record == record, part == nil || tag.part == part, (tag.made ?? .distantPast) <= before else { continue }
            t.cancel()
        }
    }

    func cancelAll() async {
        for t in await session.allTasks + foreground.allTasks { t.cancel() }
    }

    /// Stops the foreground transfers (when the app is about to be suspended) and returns their keys.
    func cancelForeground() async -> [String] {
        var keys: [String] = []
        for t in await foreground.allTasks {
            if let tag = Self.tag(t) { keys.append(tag.key) }
            t.cancel()
        }
        return keys
    }

    static func tag(_ task: URLSessionTask) -> TransferTag? {
        guard let s = task.taskDescription, let data = s.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode(TransferTag.self, from: data)
    }

    // MARK: Delegate

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        guard let tag = Self.tag(downloadTask) else { return }
        let http = downloadTask.response as? HTTPURLResponse
        let status = http?.statusCode ?? 0
        let validator = http?.value(forHTTPHeaderField: "ETag") ?? http?.value(forHTTPHeaderField: "Last-Modified")
        let received = (try? FileManager.default.attributesOfItem(atPath: location.path)[.size] as? NSNumber)?.int64Value ?? 0

        switch status {
        case 401, 403:
            emit(.chunkFailed(tag, .unauthorized)); return
        case 404, 410:
            emit(.chunkFailed(tag, .gone)); return
        case 503:
            let after = TimeInterval(http?.value(forHTTPHeaderField: "Retry-After") ?? "") ?? 15
            emit(.chunkFailed(tag, .notReady(max(2, after)))); return
        case 200, 206:
            break
        default:
            emit(.chunkFailed(tag, .http(status))); return
        }

        let range = ContentRange(http?.value(forHTTPHeaderField: "Content-Range"))
        if tag.kind == .probe {
            let total = range?.total ?? (status == 200 ? (http?.expectedContentLength).flatMap { $0 > 0 ? $0 : nil } : nil)
            emit(.probe(tag, total: total, validator: validator))
            return
        }

        let dest = root.appendingPathComponent(tag.file)
        // The record may have been deleted while this chunk was on its way.
        guard FileManager.default.fileExists(atPath: dest.deletingLastPathComponent().appendingPathComponent("record.json").path) else { return }

        if status == 200 {
            // A server that ignores Range sends everything; that's fine only if it is exactly the whole file.
            guard tag.start == 0, let total = tag.total, received == total else {
                emit(.chunkFailed(tag, .mismatch("The server ignored the byte range."))); return
            }
            do {
                try? FileManager.default.removeItem(at: dest)
                try FileManager.default.moveItem(at: location, to: dest)
                emit(.wholeFile(tag, validator: validator))
            } catch {
                emit(.chunkFailed(tag, .disk(error.localizedDescription)))
            }
            return
        }

        guard let range else { emit(.chunkFailed(tag, .mismatch("No Content-Range in the answer."))); return }
        if let expected = tag.total, let total = range.total, total != expected {
            emit(.chunkFailed(tag, .totalChanged(total))); return
        }
        guard range.start == tag.start, range.end == tag.end, received == tag.length else {
            emit(.chunkFailed(tag, .mismatch("Got bytes \(range.start)-\(range.end) (\(received)) for \(tag.start)-\(tag.end)."))); return
        }
        do {
            try Self.write(location, into: dest, at: tag.start)
            emit(.chunkDone(tag, validator: validator))
        } catch {
            emit(.chunkFailed(tag, .disk(error.localizedDescription)))
        }
    }

    static func write(_ source: URL, into dest: URL, at offset: Int64) throws {
        let fm = FileManager.default
        if !fm.fileExists(atPath: dest.path) { fm.createFile(atPath: dest.path, contents: nil) }
        let out = try FileHandle(forWritingTo: dest)
        defer { try? out.close() }
        let input = try FileHandle(forReadingFrom: source)
        defer { try? input.close() }
        try out.seek(toOffset: UInt64(offset))
        while true {
            let data = try input.read(upToCount: 4 << 20) ?? Data()
            if data.isEmpty { break }
            try out.write(contentsOf: data)
        }
        try out.synchronize()
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock(); lastProgress[task.taskIdentifier] = nil; lock.unlock()
        guard let error, let tag = Self.tag(task) else { return }
        let ns = error as NSError
        if ns.domain == NSURLErrorDomain && ns.code == NSURLErrorCancelled { return }
        var detail = "\(ns.localizedDescription) [\(ns.domain) \(ns.code)"
        if let under = ns.userInfo[NSUnderlyingErrorKey] as? NSError { detail += ", \(under.domain) \(under.code)" }
        if let reason = ns.userInfo["NSURLErrorBackgroundTaskCancelledReasonKey"] { detail += ", background reason \(reason)" }
        emit(.chunkFailed(tag, .network(detail + "]")))
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                    totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        let now = Date()
        lock.lock()
        let last = lastProgress[downloadTask.taskIdentifier] ?? .distantPast
        let due = now.timeIntervalSince(last) > 0.4
        if due { lastProgress[downloadTask.taskIdentifier] = now }
        lock.unlock()
        guard due, let tag = Self.tag(downloadTask), tag.kind == .chunk else { return }
        emit(.progress(tag, bytes: totalBytesWritten))
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        // Give the download manager a moment to record the finished chunks and queue the next ones
        // before iOS suspends the app again.
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
            self.backgroundCompletion?()
            self.backgroundCompletion = nil
        }
    }
}
