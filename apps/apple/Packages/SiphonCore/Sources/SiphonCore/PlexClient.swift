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
    /// A protected Plex Home profile refused the PIN.
    case wrongPin
    /// The server won't stream this (for example remote streaming without the owner's Plex Pass or Remote Watch Pass).
    case streamRefused(String)
    /// A device-only read found nothing saved (see `PlexCache`).
    case cacheMiss
    /// Sign-in: the account uses two-step verification and needs the code from its authenticator app.
    case verificationRequired
    /// Sign-in: the email, username, password or code wasn't right.
    case badCredentials(String)
    /// Plex is refusing for a while after too many tries.
    case tooManyTries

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
        case .wrongPin: return "That PIN isn't right for this profile."
        case .streamRefused(let why): return "The server won't stream this: \(why)"
        case .cacheMiss: return "This isn't saved on this device yet."
        case .verificationRequired: return "Enter the 6-digit code from your authenticator app."
        case .badCredentials(let why): return why
        case .tooManyTries: return "Plex has paused sign-ins after too many tries. Wait a few minutes and try again."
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
                        timeout: TimeInterval = 20, body: Data? = nil) -> URLRequest {
        var r = URLRequest(url: NetworkPolicy.secured(url), timeoutInterval: timeout)
        r.httpMethod = method
        r.httpBody = body
        for (k, v) in client.headers { r.setValue(v, forHTTPHeaderField: k) }
        if let token { r.setValue(token, forHTTPHeaderField: "X-Plex-Token") }
        for (k, v) in headers { r.setValue(v, forHTTPHeaderField: k) }
        return r
    }

    @discardableResult
    public func send(_ method: String = "GET", _ url: URL, token: String?, headers: [String: String] = [:],
                     timeout: TimeInterval = 20, accept: Set<Int> = [], body: Data? = nil) async throws -> (Data, HTTPURLResponse) {
        let req = request(method, url, token: token, headers: headers, timeout: timeout, body: body)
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

    /// plex.tv's answer. Only what's needed, and a field in an unexpected shape is left out rather than failing the
    /// whole sign-in.
    struct Wire: Decodable {
        var id: Int?
        var uuid: String?
        var username: String?
        var title: String?
        var email: String?
        var thumb: String?
        var subscribed = false
        var roles: [String] = []

        enum CodingKeys: String, CodingKey { case id, uuid, username, title, email, thumb, subscription, roles }
        enum SubKeys: String, CodingKey { case active }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            id = c.flexInt(.id)
            uuid = c.flexString(.uuid)
            username = c.flexString(.username)
            title = c.flexString(.title)
            email = c.flexString(.email)
            thumb = c.flexString(.thumb)
            subscribed = (try? c.nestedContainer(keyedBy: SubKeys.self, forKey: .subscription))?.flexBool(.active) ?? false
            roles = (try? c.decodeIfPresent([String].self, forKey: .roles)) ?? []
        }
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

    /// Signs in with the account's email or username and password (and the authenticator code, when the account uses
    /// two-step verification), the way Plex's own apps do, and returns the account's token. Nothing is kept but the
    /// token.
    public func signIn(login: String, password: String, code: String? = nil) async throws -> String {
        var form = [("login", login), ("password", password), ("rememberMe", "true")]
        if let code, !code.isEmpty { form.append(("verificationCode", code)) }
        let body = Data(form.map { "\(Self.formEncode($0.0))=\(Self.formEncode($0.1))" }.joined(separator: "&").utf8)
        let (data, response) = try await http.send("POST", PlexHTTP.url(base, "/api/v2/users/signin"), token: nil,
                                                   headers: ["Content-Type": "application/x-www-form-urlencoded"],
                                                   accept: [400, 401, 422, 429], body: body)
        let text = String(decoding: data, as: UTF8.self)
        switch response.statusCode {
        case 200..<300:
            struct Signed: Decodable { var authToken: String? }
            guard let token = (try? JSONDecoder().decode(Signed.self, from: data))?.authToken, !token.isEmpty else { throw PlexError.badResponse }
            return token
        case 429:
            throw PlexError.tooManyTries
        default:
            if text.lowercased().contains("verification code") {
                // Asked for a code without one: two-step verification. With one: the code was wrong or expired.
                if code?.isEmpty ?? true { throw PlexError.verificationRequired }
                throw PlexError.badCredentials("That code isn't right, or it expired. Enter the newest one from your authenticator app.")
            }
            throw PlexError.badCredentials(Self.signInMessage(text) ?? "That email, username or password isn't right.")
        }
    }

    /// Plex's own reason, when it gives one ({"errors":[{"message": ...}]}).
    static func signInMessage(_ text: String) -> String? {
        struct Errors: Decodable { struct E: Decodable { var code: Int?; var message: String? }; var errors: [E]? }
        guard let e = try? JSONDecoder().decode(Errors.self, from: Data(text.utf8)), let first = e.errors?.first else { return nil }
        // 1001 is Plex's "couldn't be authenticated": say it plainly.
        if first.code == 1001 { return "That email, username or password isn't right." }
        return first.message.map { $0.hasSuffix(".") ? $0 : $0 + "." }
    }

    static func formEncode(_ s: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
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
        let pass = w.subscribed || w.roles.contains("plexpass")
        return PlexAccount(id: w.id ?? 0, uuid: w.uuid, username: w.username ?? w.title ?? "Plex user", title: w.title,
                           email: w.email, thumb: w.thumb, hasPlexPass: pass)
    }

    /// The people in the account's Plex Home (just the account itself when there is no Home).
    public func homeUsers(token: String) async throws -> [PlexHomeUser] {
        try await http.json(PlexHomeUsers.self, PlexHTTP.url(base, "/api/v2/home/users"), token: token).users
    }

    /// Switches to another Home member and returns their token. A protected profile needs its PIN.
    public func switchUser(uuid: String, pin: String?, token: String) async throws -> String {
        var q: [(String, String)] = []
        if let pin, !pin.isEmpty { q.append(("pin", pin)) }
        do {
            let user = try await http.json(PlexHomeUser.self, PlexHTTP.url(base, "/api/v2/home/users/\(uuid)/switch", q), method: "POST", token: token)
            guard let t = user.authToken, !t.isEmpty else { throw PlexError.badResponse }
            return t
        } catch PlexError.forbidden {
            throw PlexError.wrongPin
        } catch PlexError.unauthorized where pin != nil {
            throw PlexError.wrongPin
        }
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

// MARK: - Plex Home

/// One person in the account's Plex Home.
public struct PlexHomeUser: Decodable, Sendable, Hashable, Identifiable {
    public var id: Int
    public var uuid: String
    public var title: String
    public var username: String?
    public var thumb: String?
    public var admin: Bool
    public var restricted: Bool
    /// Needs a PIN to switch to.
    public var protected: Bool
    public var authToken: String?

    enum CodingKeys: String, CodingKey { case id, uuid, title, username, thumb, admin, restricted, protected, authToken }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.flexInt(.id) ?? 0
        uuid = c.flexString(.uuid) ?? ""
        username = c.flexString(.username)
        title = c.flexString(.title) ?? username ?? "Plex user"
        thumb = c.flexString(.thumb)
        admin = c.flexBool(.admin) ?? false
        restricted = c.flexBool(.restricted) ?? false
        protected = c.flexBool(.protected) ?? false
        authToken = c.flexString(.authToken)
    }
}

struct PlexHomeUsers: Decodable {
    var users: [PlexHomeUser]
    enum CodingKeys: String, CodingKey { case users }
    init(from decoder: Decoder) throws {
        users = (try? decoder.container(keyedBy: CodingKeys.self).decodeIfPresent([PlexHomeUser].self, forKey: .users)) ?? []
    }
}

// MARK: - Picking a connection

public enum ConnectionPicker {
    private enum Event: Sendable { case probe(Int, Bool), grace }

    /// Tries every connection at once. Connections are sorted best first; once one answers, the better ones get only
    /// `grace` more seconds, so an address that never answers (home, while away) can't hold everything up. The one that
    /// worked last time (`preferred`) wins at once when it's on the home network.
    public static func pick(_ server: PlexServer, http: PlexHTTP, preferred: URL? = nil, timeout: TimeInterval = 8,
                            grace: TimeInterval = 0.6) async -> URL? {
        let urls = server.connections.compactMap { URL(string: $0) }
        guard !urls.isEmpty else { return nil }
        return await withTaskGroup(of: Event.self) { group in
            for (i, url) in urls.enumerated() {
                group.addTask { .probe(i, await answers(url, server: server, http: http, timeout: timeout)) }
            }
            var state = Array(repeating: 0, count: urls.count) // 0 pending, 1 ok, -1 failed
            var waiting = false
            func best() -> URL? { state.firstIndex(of: 1).map { urls[$0] } }
            for await event in group {
                switch event {
                case .grace:
                    group.cancelAll()
                    return best()
                case .probe(let i, let ok):
                    state[i] = ok ? 1 : -1
                    if ok, urls[i] == preferred, isLocal(urls[i]) { group.cancelAll(); return urls[i] }
                    if let first = state.firstIndex(where: { $0 != -1 }), state[first] == 1 { group.cancelAll(); return urls[first] }
                    if ok, !waiting {
                        waiting = true
                        group.addTask { try? await Task.sleep(nanoseconds: UInt64(grace * 1_000_000_000)); return .grace }
                    }
                    if !state.contains(0) { group.cancelAll(); return best() }
                }
            }
            return best()
        }
    }

    /// On the home network, including Plex's names for a home address (192-168-1-20.….plex.direct).
    public static func isLocal(_ url: URL) -> Bool {
        guard let host = url.host else { return false }
        if host.hasSuffix(".plex.direct"), let first = host.split(separator: ".").first {
            return NetworkPolicy.isPrivate(host: first.replacingOccurrences(of: "-", with: "."))
        }
        return NetworkPolicy.isPrivate(host: host)
    }

    /// Answers, and is this server: at someone else's house the same home address can belong to a different one.
    static func answers(_ url: URL, server: PlexServer, http: PlexHTTP, timeout: TimeInterval) async -> Bool {
        guard let (data, _) = try? await http.send("GET", PlexHTTP.url(url, "/identity"), token: nil,
                                                   timeout: isLocal(url) ? min(4, timeout) : timeout) else { return false }
        guard let id = (try? JSONDecoder().decode(PlexContainer<PlexServerInfo>.self, from: data))?.mediaContainer.machineIdentifier else { return true }
        return id == server.id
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

/// What the server will do with a stream. Plex's codes: 1000 plays directly, 1001 converts, 2000 and up won't play.
public struct PlexStreamDecision: Decodable, Sendable {
    public var generalDecisionCode: Int?
    public var generalDecisionText: String?
    public var transcodeDecisionCode: Int?
    public var transcodeDecisionText: String?
    public var metadata: [PlexMetadata]

    public var allowed: Bool { (generalDecisionCode ?? 1000) < 2000 }

    enum CodingKeys: String, CodingKey {
        case generalDecisionCode, generalDecisionText, transcodeDecisionCode, transcodeDecisionText, metadata = "Metadata"
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        generalDecisionCode = c.flexInt(.generalDecisionCode)
        generalDecisionText = c.flexString(.generalDecisionText)
        transcodeDecisionCode = c.flexInt(.transcodeDecisionCode)
        transcodeDecisionText = c.flexString(.transcodeDecisionText)
        metadata = (try? c.decodeIfPresent([PlexMetadata].self, forKey: .metadata)) ?? []
    }
}

public struct PlexServerClient: Sendable {
    public let base: URL
    public let token: String
    public let http: PlexHTTP
    /// Keeps saved responses apart per server and profile (the server's id); the same on every connection to it.
    public var cacheScope: String
    /// No connection: library reads come only from what's saved on the device.
    public var offline: Bool

    public init(base: URL, token: String, http: PlexHTTP, cacheScope: String = "", offline: Bool = false) {
        self.base = base; self.token = token; self.http = http; self.cacheScope = cacheScope; self.offline = offline
    }

    func url(_ path: String, _ query: [(String, String)] = []) -> URL { PlexHTTP.url(base, path, query) }

    /// Library reads: from the server (saving the answer for next time), or with `PlexCache.cacheOnly` set, only
    /// from what's saved on the device.
    func container(_ path: String, _ query: [(String, String)] = [], headers: [String: String] = [:]) async throws -> PlexMetadataContainer {
        let key = PlexCache.key((cacheScope.isEmpty ? [base.absoluteString, token] : [cacheScope]) + [path]
            + query.map { "\($0.0)=\($0.1)" } + headers.sorted { $0.key < $1.key }.map { "\($0.key):\($0.value)" })
        if offline || PlexCache.cacheOnly {
            guard let data = PlexCache.store?.get(key) else { throw PlexError.cacheMiss }
            return try Self.decode(data)
        }
        let (data, _) = try await http.send("GET", url(path, query), token: token, headers: headers)
        let c = try Self.decode(data)
        PlexCache.store?.put(key, data)
        return c
    }

    static func decode(_ data: Data) throws -> PlexMetadataContainer {
        do { return try JSONDecoder().decode(PlexContainer<PlexMetadataContainer>.self, from: data).mediaContainer } catch { throw PlexError.badResponse }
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

    /// A page of a library, optionally only titles containing `title` (Plex's own filter, on the server).
    public func items(section: String, start: Int, size: Int, sort: String = "titleSort", unwatched: Bool = false,
                      title: String? = nil) async throws -> (items: [PlexMetadata], total: Int) {
        var q: [(String, String)] = [("sort", sort), ("includeGuids", "1")]
        if unwatched { q.append(("unwatched", "1")) }
        if let title, !title.isEmpty { q.append(("title", title)) }
        let c = try await container("/library/sections/\(section)/all", q,
                                    headers: ["X-Plex-Container-Start": String(start), "X-Plex-Container-Size": String(size)])
        return (c.metadata, c.totalSize ?? c.metadata.count)
    }

    /// A page of everything in a library with only what lists need, for the copy kept on the device (`LibraryIndex`),
    /// which has its own place on disk.
    public func libraryPage(section: String, start: Int, size: Int) async throws -> (items: [PlexMetadata], total: Int) {
        let q = [("sort", "titleSort"), ("excludeElements", "Media,Role,Director,Writer,Producer,Country,Collection,Guid,Rating,Image,UltraBlurColors,Label"),
                 ("excludeFields", "tagline,file")]
        let (data, _) = try await http.send("GET", url("/library/sections/\(section)/all", q), token: token,
                                            headers: ["X-Plex-Container-Start": String(start), "X-Plex-Container-Size": String(size)], timeout: 60)
        let c = try Self.decode(data)
        return (c.metadata, c.totalSize ?? c.metadata.count)
    }

    public func metadata(_ ratingKey: String) async throws -> PlexMetadata {
        let c = try await container("/library/metadata/\(ratingKey)", [("includeMarkers", "1"), ("includeChapters", "1"), ("includeGuids", "1")])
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
            out += try await container("/library/metadata/\(batch.joined(separator: ","))", [("includeMarkers", "1"), ("includeChapters", "1"), ("includeGuids", "1")]).metadata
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

    /// A library's own rows (recently added, unwatched, and so on).
    public func sectionHubs(_ section: String) async throws -> [PlexHub] {
        try await container("/hubs/sections/\(section)", [("count", "16")]).hubs
    }

    /// Everything in a row that shows only its first few ("See all"), by the row's own key.
    public func hubItems(_ key: String) async throws -> [PlexMetadata] {
        let parts = key.split(separator: "?", maxSplits: 1).map(String.init)
        let query: [(String, String)] = parts.count < 2 ? [] : parts[1].split(separator: "&").map {
            let kv = $0.split(separator: "=", maxSplits: 1).map(String.init)
            return (kv[0].removingPercentEncoding ?? kv[0], kv.count > 1 ? (kv[1].removingPercentEncoding ?? kv[1]) : "")
        }
        return try await container(parts.first ?? key, query, headers: ["X-Plex-Container-Start": "0", "X-Plex-Container-Size": "200"]).metadata
    }

    /// Search across the server: one row per kind (movies, shows, episodes, collections, artists, albums, tracks).
    public func searchHubs(_ query: String, limit: Int = 12) async throws -> [PlexHub] {
        let hubs = try await container("/hubs/search", [("query", query), ("limit", String(limit)), ("includeCollections", "1")]).hubs
        return hubs.filter { !$0.metadata.isEmpty }
    }

    public func collections(section: String) async throws -> [PlexMetadata] {
        try await container("/library/sections/\(section)/collections").metadata
    }

    public func collectionItems(_ ratingKey: String) async throws -> [PlexMetadata] {
        try await container("/library/collections/\(ratingKey)/children").metadata
    }

    /// Playlists: "video", "audio", or nil for both.
    public func playlists(type: String? = nil) async throws -> [PlexMetadata] {
        try await container("/playlists", type.map { [("playlistType", $0)] } ?? []).metadata
    }

    public func playlistItems(_ ratingKey: String) async throws -> [PlexMetadata] {
        try await container("/playlists/\(ratingKey)/items").metadata
    }

    /// A music library's albums (type 9) or tracks (type 10); artists are the default listing.
    public func music(section: String, type: Int, start: Int, size: Int) async throws -> (items: [PlexMetadata], total: Int) {
        let c = try await container("/library/sections/\(section)/all", [("type", String(type)), ("sort", "titleSort")],
                                    headers: ["X-Plex-Container-Start": String(start), "X-Plex-Container-Size": String(size)])
        return (c.metadata, c.totalSize ?? c.metadata.count)
    }

    /// A track's lyrics as text (LRC or plain).
    public func lyrics(_ key: String) async throws -> String {
        let (data, _) = try await http.send("GET", url(key), token: token, timeout: 20)
        return String(decoding: data, as: UTF8.self)
    }

    // MARK: Subtitle search

    /// Subtitles Plex can fetch for this title (from OpenSubtitles and the like), best match first.
    public func searchSubtitles(ratingKey: String, language: String, hearingImpaired: Bool = false, forced: Bool = false) async throws -> [PlexStream] {
        let c = try await container("/library/metadata/\(ratingKey)/subtitles",
                                    [("language", language), ("hearingImpaired", hearingImpaired ? "1" : "0"), ("forced", forced ? "1" : "0")])
        return c.streams.sorted { ($0.score ?? 0) > ($1.score ?? 0) }
    }

    /// Has the server fetch one result and add it to the title's subtitles.
    public func addSubtitle(ratingKey: String, key: String) async throws {
        try await http.send("PUT", url("/library/metadata/\(ratingKey)/subtitles", [("key", key)]), token: token, timeout: 60)
    }

    // MARK: Streaming

    /// The file itself, for direct play. The token rides in the URL because the player fetches it, not Siphon.
    public func directPlayURL(_ partKey: String) -> URL { url(partKey, [("X-Plex-Token", token)]) }

    private func transcodeQuery(_ q: [(String, String)], session: String, offsetMs: Int64, profile: String) -> [(String, String)] {
        var out = q
        out += [("offset", String(format: "%.3f", Double(offsetMs) / 1000)), ("session", session),
                ("X-Plex-Session-Identifier", session), ("X-Plex-Client-Profile-Name", "Generic"),
                ("X-Plex-Client-Profile-Extra", profile)]
        for (k, v) in http.client.headers where k.hasPrefix("X-Plex-") && k != "X-Plex-Session-Identifier" { out.append((k, v)) }
        out.append(("X-Plex-Token", token))
        return out
    }

    /// Asks the server what it will do with this stream (and whether it's allowed), before playing it.
    public func streamDecision(_ sp: StreamPlan, ratingKey: String, mediaIndex: Int, network: String, session: String, offsetMs: Int64, burn: Bool = false) async throws -> PlexStreamDecision {
        let q = transcodeQuery(Streaming.query(sp, ratingKey: ratingKey, mediaIndex: mediaIndex, network: network, burn: burn), session: session,
                               offsetMs: offsetMs, profile: Streaming.profileExtra(sp))
        let decision: PlexStreamDecision
        do {
            decision = try await http.json(PlexContainer<PlexStreamDecision>.self, url("/video/:/transcode/universal/decision", q), method: "GET",
                                           token: token).mediaContainer
        } catch PlexError.forbidden {
            throw PlexError.streamRefused("this account isn't allowed to stream from the server.")
        } catch PlexError.http(let status) where status == 400 {
            throw PlexError.streamRefused("it turned the request down.")
        }
        guard decision.allowed else {
            throw PlexError.streamRefused(decision.generalDecisionText ?? decision.transcodeDecisionText ?? "no reason given.")
        }
        return decision
    }

    /// The HLS playlist of a transcoded stream, starting at `offsetMs`.
    public func streamURL(_ sp: StreamPlan, ratingKey: String, mediaIndex: Int, network: String, session: String, offsetMs: Int64, burn: Bool = false) -> URL {
        url("/video/:/transcode/universal/start.m3u8",
            transcodeQuery(Streaming.query(sp, ratingKey: ratingKey, mediaIndex: mediaIndex, network: network, burn: burn), session: session,
                           offsetMs: offsetMs, profile: Streaming.profileExtra(sp)))
    }

    /// Tells the server a conversion is still being watched: it ends one that nobody has asked for in a few minutes, which a
    /// long pause would otherwise do.
    public func pingStream(session: String) async {
        _ = try? await http.send("GET", url("/video/:/transcode/universal/ping", [("session", session)]), token: token, timeout: 8, accept: [400, 404])
    }

    /// Picks the audio or subtitle track of a file on the server (0 turns subtitles off), as Plex's own apps do: a
    /// conversion uses the tracks picked there.
    public func selectStreams(partId: Int, audio: Int? = nil, subtitle: Int? = nil) async throws {
        var q: [(String, String)] = [("allParts", "1")]
        if let audio { q.append(("audioStreamID", String(audio))) }
        if let subtitle { q.append(("subtitleStreamID", String(subtitle))) }
        guard q.count > 1 else { return }
        try await http.send("PUT", url("/library/parts/\(partId)", q), token: token, timeout: 10)
    }

    /// The preview picture nearest `ms` (Plex's video preview thumbnails, when the server has made them).
    public func previewURL(partId: Int, ms: Int64) -> URL { url("/library/parts/\(partId)/indexes/sd/\(ms)") }
    /// Every preview picture of a file in one (`Bif`), saved with a download.
    public func previewsURL(partId: Int) -> URL { url("/library/parts/\(partId)/indexes/sd") }

    /// Ends a transcode session so the server stops converting.
    public func stopStream(session: String) async {
        _ = try? await http.send("GET", url("/video/:/transcode/universal/stop", [("session", session)]), token: token, timeout: 8, accept: [404])
    }

    // MARK: Ratings

    /// The person's rating, 0 to 10 (five stars are 10), or nil to clear it.
    public func rate(ratingKey: String, rating: Double?) async throws {
        try await http.send("PUT", url("/:/rate", [("key", ratingKey), ("identifier", "com.plexapp.plugins.library"),
                                                    ("rating", rating.map { String(format: "%.1f", $0) } ?? "-1")]), token: token, timeout: 10)
    }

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

    public func timeline(ratingKey: String, state: String, timeMs: Int64, durationMs: Int64, session: String? = nil) async throws {
        var headers: [String: String] = [:]
        if let session { headers["X-Plex-Session-Identifier"] = session }
        try await http.send("GET", url("/:/timeline", [("ratingKey", ratingKey), ("key", "/library/metadata/\(ratingKey)"),
                                                        ("state", state), ("time", String(timeMs)), ("duration", String(durationMs))]),
                            token: token, headers: headers, timeout: 10)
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
