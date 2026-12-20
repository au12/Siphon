import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// MARK: - Identity and errors

/// Who we are to Plex. Sent on every request as X-Plex-* headers.
public struct ClientInfo: Sendable, Hashable {
    public var product: String
    public var version: String
    public var identifier: String
    public var platform: String
    public var platformVersion: String
    public var device: String
    public var deviceName: String

    public init(product: String = "Siphon", version: String, identifier: String, platform: String, platformVersion: String,
                device: String, deviceName: String) {
        self.product = product; self.version = version; self.identifier = identifier; self.platform = platform
        self.platformVersion = platformVersion; self.device = device; self.deviceName = deviceName
    }

    public var headers: [String: String] {
        ["X-Plex-Product": product, "X-Plex-Version": version, "X-Plex-Client-Identifier": identifier,
         "X-Plex-Platform": platform, "X-Plex-Platform-Version": platformVersion, "X-Plex-Device": device,
         "X-Plex-Device-Name": deviceName, "X-Plex-Model": device, "X-Plex-Provides": "player", "Accept": "application/json"]
    }
}

public enum PlexError: Error, Equatable, Sendable, LocalizedError {
    case unauthorized
    case forbidden
    case notFound
    case http(Int)
    case unreachable(String)
    case badResponse
    case pinExpired
    case noConnection(String)

    public var errorDescription: String? {
        switch self {
        case .unauthorized: return "Plex didn't accept the sign-in. Sign in again in Settings."
        case .forbidden: return "This Plex account isn't allowed to do that on this server."
        case .notFound: return "Plex couldn't find that item. It may have been removed from the library."
        case .http(let code): return "Plex answered with an error (\(code))."
        case .unreachable(let why): return "Couldn't reach Plex: \(why)"
        case .badResponse: return "Plex sent an answer Siphon couldn't read."
        case .pinExpired: return "The sign-in code expired. Try again."
        case .noConnection(let name): return "\(name) isn't reachable from this network right now."
        }
    }
}

// MARK: - HTTP

/// A thin layer over URLSession that adds Plex headers, enforces the network policy and maps errors.
public final class PlexHTTP: @unchecked Sendable {
    public let session: URLSession
    public let client: ClientInfo

    public init(client: ClientInfo, session: URLSession? = nil) {
        self.client = client
        if let session {
            self.session = session
        } else {
            let config = URLSessionConfiguration.default
            config.timeoutIntervalForRequest = 20
            config.timeoutIntervalForResource = 120
            config.httpMaximumConnectionsPerHost = 6
            config.requestCachePolicy = .reloadIgnoringLocalCacheData
            self.session = URLSession(configuration: config)
        }
    }

    public static func url(_ base: URL, _ path: String, _ query: [(String, String)] = []) -> URL {
        var s = base.absoluteString
        while s.hasSuffix("/") { s.removeLast() }
        var c = URLComponents(string: s + (path.hasPrefix("/") ? path : "/" + path)) ?? URLComponents()
        if !query.isEmpty {
            c.queryItems = (c.queryItems ?? []) + query.map { URLQueryItem(name: $0.0, value: $0.1) }
            // URLComponents leaves '+' alone, which servers read as a space.
            c.percentEncodedQuery = c.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        }
        return c.url ?? base
    }

    public func request(_ method: String, _ url: URL, token: String?, headers: [String: String] = [:],
                        timeout: TimeInterval = 20) -> URLRequest {
        var r = URLRequest(url: NetworkPolicy.secured(url), timeoutInterval: timeout)
        r.httpMethod = method
        for (k, v) in client.headers { r.setValue(v, forHTTPHeaderField: k) }
        if let token { r.setValue(token, forHTTPHeaderField: "X-Plex-Token") }
        for (k, v) in headers { r.setValue(v, forHTTPHeaderField: k) }
        return r
    }

    @discardableResult
    public func send(_ method: String = "GET", _ url: URL, token: String?, headers: [String: String] = [:],
                     timeout: TimeInterval = 20, accept: Set<Int> = []) async throws -> (Data, HTTPURLResponse) {
        let req = request(method, url, token: token, headers: headers, timeout: timeout)
        let data: Data, response: URLResponse
        do {
            (data, response) = try await session.data(for: req)
        } catch is CancellationError {
            throw CancellationError()
        } catch let e as URLError where e.code == .cancelled {
            throw CancellationError()
        } catch {
            throw PlexError.unreachable((error as? URLError).map(Self.describe) ?? error.localizedDescription)
        }
        guard let http = response as? HTTPURLResponse else { throw PlexError.badResponse }
        if (200..<300).contains(http.statusCode) || accept.contains(http.statusCode) { return (data, http) }
        switch http.statusCode {
        case 401: throw PlexError.unauthorized
        case 403: throw PlexError.forbidden
        case 404: throw PlexError.notFound
        default: throw PlexError.http(http.statusCode)
        }
    }

    public func json<T: Decodable>(_ type: T.Type, _ url: URL, method: String = "GET", token: String?,
                                   headers: [String: String] = [:], timeout: TimeInterval = 20) async throws -> T {
        let (data, _) = try await send(method, url, token: token, headers: headers, timeout: timeout)
        do {
            return try JSONDecoder().decode(T.self, from: data)
        } catch {
            throw PlexError.badResponse
        }
    }

    static func describe(_ e: URLError) -> String {
        switch e.code {
        case .notConnectedToInternet: return "no internet connection."
        case .timedOut: return "it took too long to answer."
        case .cannotFindHost, .dnsLookupFailed: return "the address couldn't be found."
        case .cannotConnectToHost: return "the server refused the connection."
        case .secureConnectionFailed, .serverCertificateUntrusted, .serverCertificateHasBadDate:
            return "the secure connection failed."
        case .networkConnectionLost: return "the connection dropped."
        default: return e.localizedDescription
        }
    }
}

// MARK: - plex.tv

public struct PlexPin: Decodable, Sendable, Hashable {
    public var id: Int
    public var code: String
    public var authToken: String?
    public var expiresIn: Int?
}

public struct PlexAccount: Codable, Sendable, Hashable {
    public var id: Int
    public var uuid: String?
    public var username: String
    public var title: String?
    public var email: String?
    public var thumb: String?
    public var hasPlexPass: Bool

    public init(id: Int, uuid: String?, username: String, title: String?, email: String?, thumb: String?, hasPlexPass: Bool) {
        self.id = id; self.uuid = uuid; self.username = username; self.title = title; self.email = email
        self.thumb = thumb; self.hasPlexPass = hasPlexPass
    }

    struct Wire: Decodable {
        var id: Int?
        var uuid: String?
        var username: String?
        var title: String?
        var email: String?
        var thumb: String?
        var subscription: Sub?
        var roles: [String]?
        struct Sub: Decodable { var active: Bool? }
    }
}

public struct PlexTV: Sendable {
    public var base: URL
    public var clientsBase: URL
    public let http: PlexHTTP

    public init(http: PlexHTTP, base: URL = URL(string: "https://plex.tv")!, clientsBase: URL = URL(string: "https://clients.plex.tv")!) {
        self.http = http; self.base = base; self.clientsBase = clientsBase
    }

    /// A strong PIN for the browser flow, or a four-character code for plex.tv/link.
    public func createPin(strong: Bool) async throws -> PlexPin {
        try await http.json(PlexPin.self, PlexHTTP.url(base, "/api/v2/pins", [("strong", strong ? "true" : "false")]), method: "POST", token: nil)
    }

    public func checkPin(_ id: Int) async throws -> PlexPin {
        try await http.json(PlexPin.self, PlexHTTP.url(base, "/api/v2/pins/\(id)"), token: nil)
    }

    /// The page that signs in and approves the PIN. `forward` brings the browser back to the app afterwards.
    public func authURL(pin: PlexPin, forward: String? = nil) -> URL {
        var fragment = "?clientID=\(enc(http.client.identifier))&code=\(enc(pin.code))"
            + "&context%5Bdevice%5D%5Bproduct%5D=\(enc(http.client.product))"
        if let forward { fragment += "&forwardUrl=\(enc(forward))" }
        return URL(string: "https://app.plex.tv/auth#" + fragment)!
    }

    /// Polls until the PIN is approved. Cancel the task to stop.
    public func waitForToken(_ pin: PlexPin, every interval: TimeInterval = 1.5, timeout: TimeInterval = 900) async throws -> String {
        let deadline = Date().addingTimeInterval(min(timeout, TimeInterval(pin.expiresIn ?? 900)))
        while Date() < deadline {
            try Task.checkCancellation()
            do {
                let p = try await checkPin(pin.id)
                if let t = p.authToken, !t.isEmpty { return t }
            } catch PlexError.notFound {
                throw PlexError.pinExpired
            } catch PlexError.unreachable {
                // Keep trying through a brief network blip.
            }
            try await Task.sleep(nanoseconds: UInt64(interval * 1_000_000_000))
        }
        throw PlexError.pinExpired
    }

    public func account(token: String) async throws -> PlexAccount {
        let w = try await http.json(PlexAccount.Wire.self, PlexHTTP.url(base, "/api/v2/user"), token: token)
        let pass = (w.subscription?.active ?? false) || (w.roles ?? []).contains("plexpass")
        return PlexAccount(id: w.id ?? 0, uuid: w.uuid, username: w.username ?? w.title ?? "Plex user", title: w.title,
                           email: w.email, thumb: w.thumb, hasPlexPass: pass)
    }

    public func servers(token: String) async throws -> [PlexServer] {
        let url = PlexHTTP.url(clientsBase, "/api/v2/resources", [("includeHttps", "1"), ("includeRelay", "1"), ("includeIPv6", "1")])
        let resources = try await http.json([PlexResource].self, url, token: token)
        return PlexServer.from(resources: resources, accountToken: token)
    }

    private func enc(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? s
    }
}

// MARK: - Picking a connection

public enum ConnectionPicker {
    /// Tries every connection at once and returns the best-ranked one that answers. Connections are already
    /// sorted best first, so an answer from a worse one is held until every better one has failed.
    public static func pick(_ server: PlexServer, http: PlexHTTP, timeout: TimeInterval = 8) async -> URL? {
        let urls = server.connections.compactMap { URL(string: $0) }
        guard !urls.isEmpty else { return nil }
        return await withTaskGroup(of: (Int, Bool).self) { group in
            for (i, url) in urls.enumerated() {
                group.addTask {
                    let local = url.host.map { NetworkPolicy.isPrivate(host: $0) } ?? false
                    let probe = PlexHTTP.url(url, "/identity")
                    do {
                        _ = try await http.send("GET", probe, token: server.accessToken, timeout: local ? min(4, timeout) : timeout)
                        return (i, true)
                    } catch {
                        return (i, false)
                    }
                }
            }
            var state = Array(repeating: 0, count: urls.count) // 0 pending, 1 ok, -1 failed
            for await (i, ok) in group {
                state[i] = ok ? 1 : -1
                for j in 0..<state.count {
                    if state[j] == 1 { group.cancelAll(); return urls[j] }
                    if state[j] == 0 { break }
                }
            }
            return nil
        }
    }
}

// MARK: - A Plex Media Server

public struct PlexServerInfo: Decodable, Sendable, Hashable {
    public var friendlyName: String?
    public var machineIdentifier: String?
    public var version: String?
    public var myPlexSubscription: Bool?
    public var allowSync: Bool?
    public var transcoderVideo: Bool?
    public var platform: String?

    enum CodingKeys: String, CodingKey { case friendlyName, machineIdentifier, version, myPlexSubscription, allowSync, transcoderVideo, platform }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        friendlyName = c.flexString(.friendlyName)
        machineIdentifier = c.flexString(.machineIdentifier)
        version = c.flexString(.version)
        myPlexSubscription = c.flexBool(.myPlexSubscription)
        allowSync = c.flexBool(.allowSync)
        transcoderVideo = c.flexBool(.transcoderVideo)
        platform = c.flexString(.platform)
    }
}

/// One entry of a Downloads queue.
public struct PlexQueueItem: Decodable, Sendable, Hashable {
    public enum Status: String, Sendable { case deciding, waiting, processing, available, error, expired, unknown }
    public var id: Int
    public var key: String?
    public var status: Status
    public var progress: Double?
    public var bytesSoFar: Int64?
    public var fileSize: Int64?
    public var speed: Double?
    public var hardware: Bool?
    public var error: String?

    enum CodingKeys: String, CodingKey { case id, key, status, error, fileSize, TranscodeSession, DecisionResult }
    enum TS: String, CodingKey { case progress, size, speed, transcodeHwRequested, transcodeHwFullPipeline, transcodeHwEncoding }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.flexInt(.id) ?? 0
        key = c.flexString(.key)
        status = Status(rawValue: (c.flexString(.status) ?? "").lowercased()) ?? .unknown
        error = c.flexString(.error)
        fileSize = c.flexInt64(.fileSize)
        if let t = try? c.nestedContainer(keyedBy: TS.self, forKey: .TranscodeSession) {
            progress = t.flexDouble(.progress)
            bytesSoFar = t.flexInt64(.size)
            speed = t.flexDouble(.speed)
            hardware = t.flexBool(.transcodeHwFullPipeline) ?? t.flexBool(.transcodeHwEncoding) ?? t.flexBool(.transcodeHwRequested)
        }
    }
}

struct QueueContainer: Decodable {
    var queues: [IDOnly]
    var added: [IDOnly]
    var items: [PlexQueueItem]
    struct IDOnly: Decodable {
        var id: Int
        enum K: String, CodingKey { case id }
        init(from decoder: Decoder) throws { id = try decoder.container(keyedBy: K.self).flexInt(.id) ?? 0 }
    }
    enum K: String, CodingKey { case DownloadQueue, AddedQueueItems, DownloadQueueItem, Item }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        queues = (try? c.decodeIfPresent([IDOnly].self, forKey: .DownloadQueue)) ?? []
        added = (try? c.decodeIfPresent([IDOnly].self, forKey: .AddedQueueItems)) ?? []
        items = (try? c.decodeIfPresent([PlexQueueItem].self, forKey: .DownloadQueueItem))
            ?? (try? c.decodeIfPresent([PlexQueueItem].self, forKey: .Item)) ?? []
    }
}

struct SettingsContainer: Decodable {
    var settings: [Setting]
    struct Setting: Decodable {
        var id: String
        var value: String
        enum K: String, CodingKey { case id, value }
        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: K.self)
            id = c.flexString(.id) ?? ""
            value = c.flexString(.value) ?? (c.flexBool(.value).map { $0 ? "1" : "0" } ?? "")
        }
    }
    enum K: String, CodingKey { case Setting }
    init(from decoder: Decoder) throws {
        settings = (try? decoder.container(keyedBy: K.self).decodeIfPresent([Setting].self, forKey: .Setting)) ?? []
    }
}

public struct PlexServerClient: Sendable {
    public let base: URL
    public let token: String
    public let http: PlexHTTP

    public init(base: URL, token: String, http: PlexHTTP) {
        self.base = base; self.token = token; self.http = http
    }

    func url(_ path: String, _ query: [(String, String)] = []) -> URL { PlexHTTP.url(base, path, query) }

    func container(_ path: String, _ query: [(String, String)] = [], headers: [String: String] = [:]) async throws -> PlexMetadataContainer {
        try await http.json(PlexContainer<PlexMetadataContainer>.self, url(path, query), method: "GET", token: token, headers: headers).mediaContainer
    }

    public func info() async throws -> PlexServerInfo {
        try await http.json(PlexContainer<PlexServerInfo>.self, url("/"), method: "GET", token: token).mediaContainer
    }

    /// Whether the server will encode HEVC for downloads: true, false, or nil when it can't be read (shared servers).
    public func hevcEncoding() async -> Bool? {
        guard let s = try? await http.json(PlexContainer<SettingsContainer>.self, url("/:/prefs"), method: "GET", token: token).mediaContainer
        else { return nil }
        guard let setting = s.settings.first(where: { $0.id.lowercased().contains("hevc") && $0.id.lowercased().contains("encod") })
        else { return nil }
        let v = setting.value.lowercased()
        return !(v == "0" || v == "false" || v == "never" || v.isEmpty)
    }

    public func sections() async throws -> [PlexDirectory] { try await container("/library/sections").directories }

    public func items(section: String, start: Int, size: Int, sort: String = "titleSort", unwatched: Bool = false) async throws -> (items: [PlexMetadata], total: Int) {
        var q: [(String, String)] = [("sort", sort), ("includeGuids", "1")]
        if unwatched { q.append(("unwatched", "1")) }
        let c = try await container("/library/sections/\(section)/all", q,
                                    headers: ["X-Plex-Container-Start": String(start), "X-Plex-Container-Size": String(size)])
        return (c.metadata, c.totalSize ?? c.metadata.count)
    }

    public func metadata(_ ratingKey: String) async throws -> PlexMetadata {
        let c = try await container("/library/metadata/\(ratingKey)", [("includeMarkers", "1"), ("includeChapters", "1")])
        guard let m = c.metadata.first else { throw PlexError.notFound }
        return m
    }

    /// Several items in one request (Plex accepts comma-separated keys), in batches of 40.
    public func metadata(_ ratingKeys: [String]) async throws -> [PlexMetadata] {
        var out: [PlexMetadata] = []
        var i = 0
        while i < ratingKeys.count {
            let batch = ratingKeys[i..<min(ratingKeys.count, i + 40)]
            // Markers and chapters too: a download keeps them, so skip intro works offline.
            out += try await container("/library/metadata/\(batch.joined(separator: ","))", [("includeMarkers", "1"), ("includeChapters", "1")]).metadata
            i += 40
        }
        return out
    }

    public func children(_ ratingKey: String) async throws -> [PlexMetadata] {
        try await container("/library/metadata/\(ratingKey)/children").metadata
    }

    public func allLeaves(_ ratingKey: String) async throws -> [PlexMetadata] {
        try await container("/library/metadata/\(ratingKey)/allLeaves").metadata
    }

    public func hubs() async throws -> [PlexHub] { try await container("/hubs", [("count", "16")]).hubs }

    public func search(_ query: String) async throws -> [PlexMetadata] {
        let hubs = try await container("/hubs/search", [("query", query), ("limit", "20")]).hubs
        var seen = Set<String>()
        return hubs.flatMap(\.metadata).filter { ["movie", "show", "episode", "season"].contains($0.type) && seen.insert($0.ratingKey).inserted }
    }

    /// Artwork, resized by the server. Load with `request(for:)` so the token travels in a header.
    public func imageURL(_ path: String, width: Int, height: Int) -> URL {
        url("/photo/:/transcode", [("url", path), ("width", String(width)), ("height", String(height)), ("minSize", "1"), ("upscale", "1")])
    }

    public func partURL(_ key: String) -> URL { url(key, [("download", "1")]) }

    /// An absolute URL for a path on this server (subtitle streams and the like).
    public func absolute(_ path: String) -> URL { url(path) }

    public func authorized(_ url: URL, timeout: TimeInterval = 60) -> URLRequest {
        http.request("GET", url, token: token, timeout: timeout)
    }

    // MARK: Downloads queue (Plex Pass)

    public func createDownloadQueue() async throws -> Int {
        let c = try await http.json(PlexContainer<QueueContainer>.self, url("/downloadQueue"), method: "POST", token: token).mediaContainer
        guard let id = c.queues.first?.id, id > 0 else { throw PlexError.badResponse }
        return id
    }

    /// Adds one item (or one part of a multi-part item) to the queue and returns the queue item id.
    public func addToQueue(queue: Int, plan: DownloadPlan, ratingKey: String, mediaIndex: Int, partIndex: Int?,
                           location: String, session: String) async throws -> Int {
        var q = PlexDownloadRequest.query(plan, ratingKey: ratingKey, mediaIndex: mediaIndex, location: location)
        if let partIndex { q.append(("partIndex", String(partIndex))) }
        let headers = ["X-Plex-Client-Profile-Extra": PlexDownloadRequest.profileExtra(plan),
                       "X-Plex-Client-Profile-Name": "Generic", "X-Plex-Session-Identifier": session]
        let c = try await http.json(PlexContainer<QueueContainer>.self, url("/downloadQueue/\(queue)/add", q), method: "POST",
                                    token: token, headers: headers).mediaContainer
        guard let id = c.added.first?.id, id > 0 else { throw PlexError.badResponse }
        return id
    }

    public func queueItems(queue: Int) async throws -> [PlexQueueItem] {
        try await http.json(PlexContainer<QueueContainer>.self, url("/downloadQueue/\(queue)/items"), method: "GET", token: token).mediaContainer.items
    }

    public func queueMediaURL(queue: Int, item: Int) -> URL { url("/downloadQueue/\(queue)/item/\(item)/media") }

    public func removeQueueItem(queue: Int, item: Int) async throws {
        try await http.send("DELETE", url("/downloadQueue/\(queue)/items/\(item)"), token: token, accept: [404])
    }

    public func restartQueueItem(queue: Int, item: Int) async throws {
        try await http.send("POST", url("/downloadQueue/\(queue)/items/\(item)/restart"), token: token)
    }

    // MARK: Watch state

    public func timeline(ratingKey: String, state: String, timeMs: Int64, durationMs: Int64) async throws {
        try await http.send("GET", url("/:/timeline", [("ratingKey", ratingKey), ("key", "/library/metadata/\(ratingKey)"),
                                                        ("state", state), ("time", String(timeMs)), ("duration", String(durationMs))]),
                            token: token, timeout: 10)
    }

    /// Sets the resume point directly; used when syncing progress that was watched offline.
    public func setProgress(ratingKey: String, timeMs: Int64) async throws {
        try await http.send("GET", url("/:/progress", [("key", ratingKey), ("identifier", "com.plexapp.plugins.library"),
                                                        ("time", String(timeMs)), ("state", "stopped")]), token: token, timeout: 10)
    }

    public func scrobble(ratingKey: String) async throws {
        try await http.send("GET", url("/:/scrobble", [("key", ratingKey), ("identifier", "com.plexapp.plugins.library")]), token: token, timeout: 10)
    }

    public func unscrobble(ratingKey: String) async throws {
        try await http.send("GET", url("/:/unscrobble", [("key", ratingKey), ("identifier", "com.plexapp.plugins.library")]), token: token, timeout: 10)
    }
}
