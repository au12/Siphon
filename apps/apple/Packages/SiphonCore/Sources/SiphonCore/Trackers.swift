import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// Watch-history sync with Trakt, Simkl, AniList and MyAnimeList. Siphon talks to each service directly with the
// person's own account; nothing goes through a server of ours. Client IDs are build settings (empty: not set up).

public enum TrackerKind: String, Codable, CaseIterable, Sendable {
    case trakt, simkl, anilist, mal

    public var name: String {
        switch self { case .trakt: "Trakt"; case .simkl: "Simkl"; case .anilist: "AniList"; case .mal: "MyAnimeList" }
    }
    /// Anime services: matched by title (they don't know Plex's IDs), and only shows and films marked as anime there.
    public var isAnime: Bool { self == .anilist || self == .mal }
}

/// Where each service lives; the end-to-end runs point these at the mock server.
public struct TrackerEndpoints: Sendable {
    public var trakt = URL(string: "https://api.trakt.tv")!
    public var simkl = URL(string: "https://api.simkl.com")!
    public var anilist = URL(string: "https://graphql.anilist.co")!
    public var malAPI = URL(string: "https://api.myanimelist.net/v2")!
    public var malAuth = URL(string: "https://myanimelist.net/v1/oauth2")!
    public init() {}
    public init(mock base: URL) {
        trakt = base.appendingPathComponent("trakt"); simkl = base.appendingPathComponent("simkl")
        anilist = base.appendingPathComponent("anilist/graphql"); malAPI = base.appendingPathComponent("mal/v2")
        malAuth = base.appendingPathComponent("mal/oauth2")
    }
}

public struct TrackerCredentials: Sendable {
    public var traktClientId = "", traktClientSecret = "", simklClientId = "", anilistClientId = "", malClientId = ""
    public init(traktClientId: String = "", traktClientSecret: String = "", simklClientId: String = "", anilistClientId: String = "", malClientId: String = "") {
        self.traktClientId = traktClientId; self.traktClientSecret = traktClientSecret; self.simklClientId = simklClientId
        self.anilistClientId = anilistClientId; self.malClientId = malClientId
    }
    public func available(_ kind: TrackerKind) -> Bool {
        switch kind {
        case .trakt: !traktClientId.isEmpty && !traktClientSecret.isEmpty
        case .simkl: !simklClientId.isEmpty
        case .anilist: !anilistClientId.isEmpty
        case .mal: !malClientId.isEmpty
        }
    }
}

public struct TrackerToken: Codable, Hashable, Sendable {
    public var access: String
    public var refresh: String?
    public var expiresAt: Int64?
    public init(access: String, refresh: String? = nil, expiresAt: Int64? = nil) { self.access = access; self.refresh = refresh; self.expiresAt = expiresAt }
}

/// A code the person enters on the service's site (Trakt, Simkl).
public struct DeviceCode: Sendable {
    public var userCode: String
    public var verificationURL: URL
    public var deviceCode: String
    public var interval: Int
    public var expiresIn: Int
}

/// Something watched, as the trackers need it.
public struct WatchedItem: Codable, Hashable, Sendable {
    public var type: String           // "movie" or "episode"
    public var title: String
    public var year: Int?
    public var showTitle: String?
    public var season: Int?
    public var episode: Int?
    public var ids: [String: String]  // the item's own IMDb/TMDB/TVDB IDs
    public var showIds: [String: String]
    public var watchedAt: Int64       // seconds since 1970

    public init(type: String, title: String, year: Int?, showTitle: String?, season: Int?, episode: Int?, ids: [String: String],
                showIds: [String: String], watchedAt: Int64) {
        self.type = type; self.title = title; self.year = year; self.showTitle = showTitle; self.season = season; self.episode = episode
        self.ids = ids; self.showIds = showIds; self.watchedAt = watchedAt
    }

    public init(item: PlexMetadata, show: PlexMetadata?, watchedAt: Int64) {
        self.init(type: item.type == "episode" ? "episode" : "movie", title: item.title, year: item.year ?? show?.year,
                  showTitle: item.grandparentTitle ?? show?.title, season: item.parentIndex, episode: item.index,
                  ids: item.externalIds, showIds: show?.externalIds ?? [:], watchedAt: watchedAt)
    }
}

/// The JSON bodies each service expects. Pure, so the tests can check them.
public enum TrackerPayloads {
    static func iso(_ seconds: Int64) -> String {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f.string(from: Date(timeIntervalSince1970: TimeInterval(seconds)))
    }

    static func ids(_ ids: [String: String], numeric: Set<String> = ["tmdb", "tvdb"]) -> [String: Any] {
        var out: [String: Any] = [:]
        for key in ["imdb", "tmdb", "tvdb"] {
            guard let v = ids[key], !v.isEmpty else { continue }
            out[key] = numeric.contains(key) ? (Int(v).map { $0 as Any } ?? v) : v
        }
        return out
    }

    /// Trakt's /sync/history: a film by its IDs; an episode by its own IDs, or by its show's IDs and numbers.
    public static func trakt(_ w: WatchedItem) -> [String: Any] {
        let at = iso(w.watchedAt)
        if w.type == "movie" {
            var m: [String: Any] = ["watched_at": at, "title": w.title, "ids": ids(w.ids)]
            if let y = w.year { m["year"] = y }
            return ["movies": [m]]
        }
        if !ids(w.ids).isEmpty { return ["episodes": [["watched_at": at, "ids": ids(w.ids)]]] }
        return ["shows": [["title": w.showTitle ?? w.title, "ids": ids(w.showIds),
                           "seasons": [["number": w.season ?? 1, "episodes": [["number": w.episode ?? 1, "watched_at": at]]]]]]]
    }

    /// Simkl's /sync/history: a film by its IDs; an episode by its show and numbers.
    public static func simkl(_ w: WatchedItem) -> [String: Any] {
        let at = iso(w.watchedAt)
        if w.type == "movie" {
            var m: [String: Any] = ["title": w.title, "ids": ids(w.ids), "watched_at": at]
            if let y = w.year { m["year"] = y }
            return ["movies": [m]]
        }
        return ["shows": [["title": w.showTitle ?? w.title, "ids": ids(w.showIds),
                           "seasons": [["number": w.season ?? 1, "episodes": [["number": w.episode ?? 1, "watched_at": at]]]]]]]
    }

    /// What the anime services are searched for: the show (with "Season N" past the first) or the film.
    public static func animeSearch(_ w: WatchedItem) -> String {
        guard w.type == "episode" else { return w.title }
        let show = w.showTitle ?? w.title
        if let s = w.season, s > 1 { return "\(show) Season \(s)" }
        return show
    }

    /// The episode count to save, and whether that finishes it.
    public static func animeProgress(_ w: WatchedItem, episodes: Int?) -> (progress: Int, completed: Bool) {
        let progress = w.type == "movie" ? 1 : max(1, w.episode ?? 1)
        return (progress, episodes.map { $0 > 0 && progress >= $0 } ?? (w.type == "movie"))
    }

    static let anilistSearch = "query ($search: String) { Media(search: $search, type: ANIME) { id episodes mediaListEntry { progress } } }"
    static let anilistSave = "mutation ($mediaId: Int, $progress: Int, $status: MediaListStatus) { SaveMediaListEntry(mediaId: $mediaId, progress: $progress, status: $status) { id progress status } }"
}

public enum TrackerError: Error, LocalizedError, Equatable {
    case notSetUp, pending, expired, denied, notFound, http(Int), unreachable
    public var errorDescription: String? {
        switch self {
        case .notSetUp: "This build of Siphon has no key for this service."
        case .pending: "Waiting for you to approve Siphon."
        case .expired: "The code expired. Try again."
        case .denied: "The service turned the sign-in down."
        case .notFound: "The service doesn't know this title."
        case .http(let c): "The service answered with an error (\(c))."
        case .unreachable: "Couldn't reach the service."
        }
    }
}

/// Signs in and sends watched items to one service at a time.
public final class TrackerClient: @unchecked Sendable {
    public let credentials: TrackerCredentials
    public let endpoints: TrackerEndpoints
    private let session: URLSession

    public init(credentials: TrackerCredentials, endpoints: TrackerEndpoints = TrackerEndpoints(), session: URLSession = .shared) {
        self.credentials = credentials; self.endpoints = endpoints; self.session = session
    }

    @discardableResult
    func call(_ method: String, _ url: URL, json: Any? = nil, form: [String: String]? = nil, headers: [String: String] = [:],
              accept: Set<Int> = []) async throws -> (Any?, Int) {
        var r = URLRequest(url: url, timeoutInterval: 20)
        r.httpMethod = method
        r.setValue("application/json", forHTTPHeaderField: "Accept")
        r.setValue("Siphon", forHTTPHeaderField: "User-Agent")
        for (k, v) in headers { r.setValue(v, forHTTPHeaderField: k) }
        if let json {
            r.httpBody = try JSONSerialization.data(withJSONObject: json)
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        } else if let form {
            var c = URLComponents()
            c.queryItems = form.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
            r.httpBody = (c.percentEncodedQuery ?? "").replacingOccurrences(of: "+", with: "%2B").data(using: .utf8)
            r.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        }
        let data: Data, response: URLResponse
        do { (data, response) = try await session.data(for: r) } catch { throw TrackerError.unreachable }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        let body = data.isEmpty ? nil : try? JSONSerialization.jsonObject(with: data)
        guard (200..<300).contains(status) || accept.contains(status) else {
            if status == 401 || status == 403 { throw TrackerError.denied }
            if status == 404 { throw TrackerError.notFound }
            throw TrackerError.http(status)
        }
        return (body, status)
    }

    // MARK: Signing in

    /// Trakt and Simkl: a code to enter on their site.
    public func startDevice(_ kind: TrackerKind) async throws -> DeviceCode {
        guard credentials.available(kind) else { throw TrackerError.notSetUp }
        switch kind {
        case .trakt:
            let (b, _) = try await call("POST", endpoints.trakt.appendingPathComponent("oauth/device/code"), json: ["client_id": credentials.traktClientId])
            guard let o = b as? [String: Any], let user = o["user_code"] as? String, let dev = o["device_code"] as? String,
                  let url = (o["verification_url"] as? String).flatMap(URL.init(string:)) else { throw TrackerError.http(0) }
            return DeviceCode(userCode: user, verificationURL: url, deviceCode: dev, interval: o["interval"] as? Int ?? 5, expiresIn: o["expires_in"] as? Int ?? 600)
        case .simkl:
            var c = URLComponents(url: endpoints.simkl.appendingPathComponent("oauth/pin"), resolvingAgainstBaseURL: false)!
            c.queryItems = [URLQueryItem(name: "client_id", value: credentials.simklClientId)]
            let (b, _) = try await call("GET", c.url!)
            guard let o = b as? [String: Any], let user = o["user_code"] as? String,
                  let url = (o["verification_url"] as? String).flatMap(URL.init(string:)) else { throw TrackerError.http(0) }
            return DeviceCode(userCode: user, verificationURL: url, deviceCode: o["device_code"] as? String ?? user,
                              interval: o["interval"] as? Int ?? 5, expiresIn: o["expires_in"] as? Int ?? 900)
        default:
            throw TrackerError.notSetUp
        }
    }

    /// One check whether the person has approved the code; `TrackerError.pending` until they have.
    public func pollDevice(_ kind: TrackerKind, _ code: DeviceCode) async throws -> TrackerToken {
        switch kind {
        case .trakt:
            let (b, status) = try await call("POST", endpoints.trakt.appendingPathComponent("oauth/device/token"),
                                             json: ["code": code.deviceCode, "client_id": credentials.traktClientId, "client_secret": credentials.traktClientSecret],
                                             accept: [400, 404, 409, 410, 418, 429])
            switch status {
            case 400, 429: throw TrackerError.pending
            case 404, 410: throw TrackerError.expired
            case 409, 418: throw TrackerError.denied
            default: break
            }
            guard let o = b as? [String: Any], let access = o["access_token"] as? String else { throw TrackerError.http(status) }
            let created = (o["created_at"] as? NSNumber)?.int64Value ?? Int64(Date().timeIntervalSince1970)
            return TrackerToken(access: access, refresh: o["refresh_token"] as? String, expiresAt: (o["expires_in"] as? NSNumber).map { created + $0.int64Value })
        case .simkl:
            var c = URLComponents(url: endpoints.simkl.appendingPathComponent("oauth/pin/\(code.userCode)"), resolvingAgainstBaseURL: false)!
            c.queryItems = [URLQueryItem(name: "client_id", value: credentials.simklClientId)]
            let (b, _) = try await call("GET", c.url!)
            guard let o = b as? [String: Any], (o["result"] as? String) == "OK", let access = o["access_token"] as? String else { throw TrackerError.pending }
            return TrackerToken(access: access)
        default:
            throw TrackerError.notSetUp
        }
    }

    /// AniList: the page that shows a token to paste back into Siphon.
    public func anilistAuthorizeURL() -> URL? {
        guard credentials.available(.anilist) else { return nil }
        return URL(string: "https://anilist.co/api/v2/oauth/authorize?client_id=\(credentials.anilistClientId)&response_type=token")
    }

    /// MyAnimeList: the sign-in page (PKCE, plain), which returns to siphon://mal with a code.
    public func malAuthorizeURL(verifier: String) -> URL? {
        guard credentials.available(.mal) else { return nil }
        var c = URLComponents(url: endpoints.malAuth.appendingPathComponent("authorize"), resolvingAgainstBaseURL: false)!
        c.queryItems = [URLQueryItem(name: "response_type", value: "code"), URLQueryItem(name: "client_id", value: credentials.malClientId),
                        URLQueryItem(name: "code_challenge", value: verifier), URLQueryItem(name: "code_challenge_method", value: "plain"),
                        URLQueryItem(name: "redirect_uri", value: "siphon://mal")]
        return c.url
    }

    public func malExchange(code: String, verifier: String) async throws -> TrackerToken {
        let (b, _) = try await call("POST", endpoints.malAuth.appendingPathComponent("token"), form: [
            "client_id": credentials.malClientId, "code": code, "code_verifier": verifier, "grant_type": "authorization_code", "redirect_uri": "siphon://mal"])
        guard let o = b as? [String: Any], let access = o["access_token"] as? String else { throw TrackerError.denied }
        return TrackerToken(access: access, refresh: o["refresh_token"] as? String,
                            expiresAt: (o["expires_in"] as? NSNumber).map { Int64(Date().timeIntervalSince1970) + $0.int64Value })
    }

    // MARK: Watched

    /// Sends one watched item to one service.
    public func send(_ w: WatchedItem, to kind: TrackerKind, token: TrackerToken) async throws {
        let bearer = ["Authorization": "Bearer \(token.access)"]
        switch kind {
        case .trakt:
            try await call("POST", endpoints.trakt.appendingPathComponent("sync/history"), json: TrackerPayloads.trakt(w),
                           headers: bearer.merging(["trakt-api-version": "2", "trakt-api-key": credentials.traktClientId]) { a, _ in a })
        case .simkl:
            try await call("POST", endpoints.simkl.appendingPathComponent("sync/history"), json: TrackerPayloads.simkl(w),
                           headers: bearer.merging(["simkl-api-key": credentials.simklClientId]) { a, _ in a })
        case .anilist:
            let (found, _) = try await call("POST", endpoints.anilist, json: ["query": TrackerPayloads.anilistSearch, "variables": ["search": TrackerPayloads.animeSearch(w)]], headers: bearer)
            guard let media = ((found as? [String: Any])?["data"] as? [String: Any])?["Media"] as? [String: Any], let id = media["id"] as? Int else { throw TrackerError.notFound }
            let (progress, done) = TrackerPayloads.animeProgress(w, episodes: media["episodes"] as? Int)
            let already = ((media["mediaListEntry"] as? [String: Any])?["progress"] as? Int) ?? 0
            guard progress > already else { return }
            try await call("POST", endpoints.anilist, json: ["query": TrackerPayloads.anilistSave,
                                                             "variables": ["mediaId": id, "progress": progress, "status": done ? "COMPLETED" : "CURRENT"]], headers: bearer)
        case .mal:
            var c = URLComponents(url: endpoints.malAPI.appendingPathComponent("anime"), resolvingAgainstBaseURL: false)!
            c.queryItems = [URLQueryItem(name: "q", value: String(TrackerPayloads.animeSearch(w).prefix(64))), URLQueryItem(name: "limit", value: "5"),
                            URLQueryItem(name: "fields", value: "num_episodes")]
            let (found, _) = try await call("GET", c.url!, headers: bearer)
            guard let node = (((found as? [String: Any])?["data"] as? [[String: Any]])?.first)?["node"] as? [String: Any],
                  let id = node["id"] as? Int else { throw TrackerError.notFound }
            let (progress, done) = TrackerPayloads.animeProgress(w, episodes: node["num_episodes"] as? Int)
            try await call("PATCH", endpoints.malAPI.appendingPathComponent("anime/\(id)/my_list_status"),
                           form: ["num_watched_episodes": String(progress), "status": done ? "completed" : "watching"], headers: bearer)
        }
    }
}
