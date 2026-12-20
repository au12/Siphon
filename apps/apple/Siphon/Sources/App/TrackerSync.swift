import Foundation
import Observation
import Security
import SiphonCore

/// Sends what you watch in Siphon (downloads and streams, offline watches once back online) to the trackers you
/// connect: Trakt, Simkl, AniList and MyAnimeList. Only watches made in Siphon; never anything from other apps.
@MainActor
@Observable
final class TrackerSync {
    static let shared = TrackerSync()

    /// A watch waiting to be sent, kept on disk until every connected tracker has it.
    struct Pending: Codable, Hashable {
        var serverId: String
        var ratingKey: String
        var watchedAt: Int64
        var kinds: [TrackerKind]
    }

    let client: TrackerClient
    private(set) var tokens: [TrackerKind: TrackerToken] = [:]
    private(set) var pending: [Pending] = []
    /// The last thing that happened with each tracker, for Settings.
    private(set) var status: [TrackerKind: String] = [:]
    private var flushing = false
    /// MyAnimeList's sign-in, between opening the page and the siphon://mal callback.
    private var malVerifier: String?

    private init() {
        if let demo = Demo.server {
            client = TrackerClient(credentials: TrackerCredentials(traktClientId: "demo", traktClientSecret: "demo", simklClientId: "demo",
                                                                    anilistClientId: "demo", malClientId: "demo"),
                                   endpoints: TrackerEndpoints(mock: demo))
        } else {
            let info = Bundle.main.infoDictionary ?? [:]
            func key(_ k: String) -> String {
                let v = (info[k] as? String ?? "").trimmingCharacters(in: .whitespaces)
                return v.hasPrefix("$(") ? "" : v
            }
            client = TrackerClient(credentials: TrackerCredentials(traktClientId: key("SiphonTraktClientID"), traktClientSecret: key("SiphonTraktClientSecret"),
                                                                    simklClientId: key("SiphonSimklClientID"), anilistClientId: key("SiphonAniListClientID"),
                                                                    malClientId: key("SiphonMALClientID")))
        }
        for kind in TrackerKind.allCases {
            if let data = Keychain.load("tracker-\(kind.rawValue)"), let t = try? JSONDecoder().decode(TrackerToken.self, from: data) { tokens[kind] = t }
        }
        if let data = try? Data(contentsOf: queueFile), let p = try? JSONDecoder().decode([Pending].self, from: data) { pending = p }
    }

    private var queueFile: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("tracker-queue.json")
    }

    func available(_ kind: TrackerKind) -> Bool { client.credentials.available(kind) }
    func connected(_ kind: TrackerKind) -> Bool { tokens[kind] != nil }

    // MARK: Connecting

    func save(_ token: TrackerToken, for kind: TrackerKind) {
        tokens[kind] = token
        if let data = try? JSONEncoder().encode(token) { Keychain.save("tracker-\(kind.rawValue)", data) }
        status[kind] = "Connected"
        Log.info("Trackers: connected \(kind.name)")
    }

    func disconnect(_ kind: TrackerKind) {
        tokens[kind] = nil
        Keychain.delete("tracker-\(kind.rawValue)")
        status[kind] = nil
        pending = pending.compactMap { p in
            var p = p
            p.kinds.removeAll { $0 == kind }
            return p.kinds.isEmpty ? nil : p
        }
        persist()
    }

    /// Trakt and Simkl: polls until the person approves the code, it expires, or the task is cancelled.
    func waitForApproval(_ kind: TrackerKind, code: DeviceCode) async throws {
        let deadline = Date().addingTimeInterval(TimeInterval(code.expiresIn))
        while Date() < deadline {
            try await Task.sleep(nanoseconds: UInt64(max(1, code.interval)) * 1_000_000_000)
            do {
                save(try await client.pollDevice(kind, code), for: kind)
                return
            } catch TrackerError.pending {
                continue
            }
        }
        throw TrackerError.expired
    }

    /// MyAnimeList: the sign-in page; `handleCallback` finishes it when siphon://mal comes back.
    func malSignInURL() -> URL? {
        let verifier = (0..<64).map { _ in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~".randomElement()! }.map(String.init).joined()
        malVerifier = verifier
        return client.malAuthorizeURL(verifier: verifier)
    }

    func handleCallback(_ url: URL) async {
        guard url.scheme == "siphon", url.host == "mal", let verifier = malVerifier,
              let code = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "code" })?.value else { return }
        malVerifier = nil
        do { save(try await client.malExchange(code: code, verifier: verifier), for: .mal) } catch { status[.mal] = error.localizedDescription }
    }

    // MARK: Watched

    /// Something was finished in Siphon. Sent now if the trackers and the server are reachable, otherwise later.
    func watched(serverId: String, ratingKey: String, at date: Date = Date()) {
        let kinds = TrackerKind.allCases.filter(connected)
        guard !kinds.isEmpty, !pending.contains(where: { $0.serverId == serverId && $0.ratingKey == ratingKey }) else { return }
        pending.append(Pending(serverId: serverId, ratingKey: ratingKey, watchedAt: Int64(date.timeIntervalSince1970), kinds: kinds))
        persist()
        Task { await flush() }
    }

    func flush() async {
        guard !flushing, !pending.isEmpty else { return }
        flushing = true
        defer { flushing = false }
        for p in pending {
            guard let server = await AppModel.shared.session.client(for: p.serverId),
                  let item = try? await server.metadata(p.ratingKey) else { continue }
            var show: PlexMetadata?
            if let key = item.grandparentRatingKey { show = try? await server.metadata(key) }
            let w = WatchedItem(item: item, show: show, watchedAt: p.watchedAt)
            var left = p.kinds
            for kind in p.kinds {
                guard let token = tokens[kind] else { left.removeAll { $0 == kind }; continue }
                do {
                    try await client.send(w, to: kind, token: token)
                    left.removeAll { $0 == kind }
                    status[kind] = "Sent \(w.showTitle.map { "\($0) · " } ?? "")\(w.title)"
                    Log.info("Trackers: \(kind.name) has \(item.title)")
                } catch TrackerError.notFound {
                    left.removeAll { $0 == kind }
                    status[kind] = "\(kind.name) doesn't know \(w.showTitle ?? w.title)"
                    Log.info("Trackers: \(kind.name) doesn't know \(w.showTitle ?? w.title)")
                } catch TrackerError.denied {
                    status[kind] = "Sign in to \(kind.name) again"
                    Log.error("Trackers: \(kind.name) refused the sign-in")
                } catch {
                    status[kind] = "Waiting to send: \(error.localizedDescription)"
                }
            }
            if let i = pending.firstIndex(of: p) {
                if left.isEmpty { pending.remove(at: i) } else { pending[i].kinds = left }
            }
        }
        persist()
    }

    private func persist() {
        if let data = try? JSONEncoder().encode(pending) { try? data.write(to: queueFile, options: .atomic) }
    }
}

/// Small Keychain helper for tracker sign-ins (this device only).
enum Keychain {
    private static let service = "com.au12.siphon.trackers"

    static func save(_ account: String, _ data: Data) {
        delete(account)
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account,
                                kSecValueData as String: data, kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        SecItemAdd(q as CFDictionary, nil)
    }

    static func load(_ account: String) -> Data? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account,
                                kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne]
        var out: AnyObject?
        return SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess ? out as? Data : nil
    }

    static func delete(_ account: String) {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
        SecItemDelete(q as CFDictionary)
    }
}
