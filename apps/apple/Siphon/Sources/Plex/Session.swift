import SwiftUI
import Observation
import Security
import SiphonCore

/// The Plex account token. Keychain first ("after first unlock", so background downloads can read it while the
/// phone is locked); a private file in the app's container when the Keychain refuses (unsigned Mac builds).
enum TokenStore {
    private static let service = "com.au12.siphon"
    private static let account = "plex-account-token"
    /// The token of the account that signed in, kept while another Plex Home profile is in use (switching starts from it).
    private static let homeAccount = "plex-home-token"
    private static var fallback: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent(".token")
    }

    static func loadHome() -> String? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: homeAccount, kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne]
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    static func saveHome(_ token: String?) {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: homeAccount]
        SecItemDelete(q as CFDictionary)
        guard let token else { return }
        let add: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                  kSecAttrAccount as String: homeAccount, kSecValueData as String: Data(token.utf8),
                                  kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        SecItemAdd(add as CFDictionary, nil)
    }

    static func load() -> String? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: account, kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne]
        var out: AnyObject?
        if SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data, let s = String(data: data, encoding: .utf8) {
            return s
        }
        return (try? String(contentsOf: fallback, encoding: .utf8)).flatMap { $0.isEmpty ? nil : $0 }
    }

    static func save(_ token: String) {
        clear()
        let add: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                  kSecAttrAccount as String: account, kSecValueData as String: Data(token.utf8),
                                  kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        if SecItemAdd(add as CFDictionary, nil) != errSecSuccess {
            try? Data(token.utf8).write(to: fallback, options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: fallback.path)
        }
    }

    static func clear() {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
        SecItemDelete(q as CFDictionary)
        try? FileManager.default.removeItem(at: fallback)
    }
}

/// Sign-in, the account's servers, and the connection to the chosen one.
@MainActor
@Observable
final class Session {
    enum Phase: Equatable { case loading, signedOut, signedIn }
    enum Link: Equatable { case idle, connecting, online, offline(String) }

    var phase: Phase = .loading
    var account: PlexAccount?
    var servers: [PlexServer] = []
    var serverId: String? { didSet { UserDefaults.standard.set(serverId, forKey: "serverId") } }
    var link: Link = .idle
    var info: PlexServerInfo?
    var hevcEncoding: Bool?
    var client: PlexServerClient?
    /// Movie, TV and music libraries of the connected server.
    var sections: [PlexDirectory] = []
    /// The people in the account's Plex Home; empty when there's no Home.
    var homeUsers: [PlexHomeUser] = []

    let http = PlexHTTP(client: Device.clientInfo)
    private(set) var token: String?
    private var lastRefresh: Date?
    private var clients: [String: (client: PlexServerClient, at: Date)] = [:]
    private var connecting: [String: Task<PlexServerClient?, Never>] = [:]

    var tv: PlexTV {
        if let demo = Demo.server { return PlexTV(http: http, base: demo, clientsBase: demo) }
        return PlexTV(http: http)
    }
    var server: PlexServer? { servers.first { $0.id == serverId } ?? servers.first }
    var isOnline: Bool { link == .online }
    /// Owners may always download; shared users need the owner to allow downloads.
    var downloadsAllowed: Bool { server?.owned == true || info?.allowSync != false }
    /// Converting needs Plex Pass on the signed-in account (Plex's rule for its Downloads feature).
    var canConvert: Bool { (account?.hasPlexPass ?? false) && downloadsAllowed }
    var serverCaps: ServerCaps { ServerCaps(canConvert: canConvert, hevcEncoding: hevcEncoding) }

    func start() async {
        // UI tests of the sign-in screen start signed out, whatever an earlier run left in the Keychain.
        if Demo.server != nil, UserDefaults.standard.bool(forKey: "demoSignInForm") { TokenStore.clear() }
        token = TokenStore.load()
        if token == nil, Demo.server != nil, !UserDefaults.standard.bool(forKey: "demoSignInForm") {
            // Screenshots and end-to-end runs against mock/server.py sign in by themselves.
            try? await complete(token: "mock-token")
            return
        }
        guard token != nil else { phase = .signedOut; return }
        let d = UserDefaults.standard
        if let data = d.data(forKey: "account"), let a = try? JSONDecoder().decode(PlexAccount.self, from: data) { account = a }
        if let data = d.data(forKey: "servers"), let s = try? JSONDecoder().decode([PlexServer].self, from: data) { servers = s }
        serverId = d.string(forKey: "serverId")
        phase = .signedIn
        Task { await refresh() }
    }

    // MARK: Sign-in

    func createPin(strong: Bool) async throws -> PlexPin { try await tv.createPin(strong: strong) }

    /// Native sign-in: the account's email or username and password, plus the authenticator code when Plex asks.
    func signIn(login: String, password: String, code: String?) async throws {
        let token = try await tv.signIn(login: login.trimmingCharacters(in: .whitespacesAndNewlines), password: password, code: code)
        try await complete(token: token)
    }

    func waitForToken(_ pin: PlexPin) async throws -> String { try await tv.waitForToken(pin) }

    func complete(token: String) async throws {
        let a = try await tv.account(token: token)
        TokenStore.save(token)
        self.token = token
        lastRefresh = nil
        account = a
        save()
        phase = .signedIn
        Log.info("Signed in as \(a.username), Plex Pass: \(a.hasPlexPass)")
        await refresh()
    }

    func signOut() {
        TokenStore.clear()
        TokenStore.saveHome(nil)
        homeUsers = []
        token = nil; account = nil; servers = []; serverId = nil; client = nil; info = nil; clients = [:]; sections = []
        UserDefaults.standard.removeObject(forKey: "account")
        UserDefaults.standard.removeObject(forKey: "servers")
        // The next account shouldn't see this one's library: drop saved library answers and artwork.
        PlexCache.store?.removeAll()
        ImageCache.shared.removeAll()
        link = .idle
        phase = .signedOut
    }

    // MARK: Servers

    /// Refreshes the account and server list, then connects to the chosen server. Quietly stays offline without a network.
    func refresh() async {
        guard let token else { return }
        // Launch and the app becoming active both ask; one refresh is enough.
        if let last = lastRefresh, Date().timeIntervalSince(last) < 5 { return }
        lastRefresh = Date()
        do {
            async let a = tv.account(token: token)
            async let s = tv.servers(token: token)
            let (acct, list) = try await (a, s)
            account = acct
            servers = list
            if serverId == nil || !list.contains(where: { $0.id == serverId }) { serverId = list.first(where: \.owned)?.id ?? list.first?.id }
            save()
        } catch PlexError.unauthorized {
            Log.error("plex.tv no longer accepts the token")
            link = .offline("Your Plex sign-in has expired. Sign in again in Settings.")
            return
        } catch {
            Log.info("Couldn't refresh servers: \(error.localizedDescription)")
        }
        await connect()
    }

    // MARK: Plex Home

    func loadHomeUsers() async {
        guard let base = TokenStore.loadHome() ?? token else { return }
        homeUsers = (try? await tv.homeUsers(token: base)) ?? []
    }

    /// Switches to another person in the Plex Home. Downloads stay; each syncs its watch state as the profile that made it.
    func switchUser(_ user: PlexHomeUser, pin: String?) async throws {
        guard let current = token else { return }
        let base = TokenStore.loadHome() ?? current
        let newToken = try await tv.switchUser(uuid: user.uuid, pin: pin, token: base)
        if TokenStore.loadHome() == nil { TokenStore.saveHome(current) }
        TokenStore.save(newToken)
        token = newToken
        clients = [:]
        client = nil
        lastRefresh = nil
        account = try await tv.account(token: newToken)
        save()
        Log.info("Switched to the Plex Home profile \(user.title)")
        await refresh()
    }

    func select(_ id: String) async {
        serverId = id
        client = nil; info = nil; hevcEncoding = nil; sections = []
        await connect()
    }

    func connect() async {
        guard let server else { link = .offline("No Plex server on this account."); return }
        link = .connecting
        if let c = await client(for: server.id, fresh: true) {
            client = c
            link = .online
            sections = ((try? await c.sections()) ?? []).filter { $0.type == "movie" || $0.type == "show" || (Features.music && $0.type == "artist") }
            do {
                info = try await c.info()
                hevcEncoding = server.owned ? await c.hevcEncoding() : nil
                Log.info("Connected to \(server.name) at \(c.base.host ?? "?") (Plex Pass on server: \(info?.myPlexSubscription ?? false), downloads: \(info?.allowSync ?? false))")
            } catch {
                Log.error("Server info failed: \(error.localizedDescription)")
            }
        } else {
            client = nil
            link = .offline(PlexError.noConnection(server.name).localizedDescription)
        }
    }

    /// A working connection to any of the account's servers, reused for ten minutes.
    func client(for serverId: String, fresh: Bool = false) async -> PlexServerClient? {
        if !fresh, let cached = clients[serverId], Date().timeIntervalSince(cached.at) < 600 { return cached.client }
        if let running = connecting[serverId] { return await running.value }
        guard let server = servers.first(where: { $0.id == serverId }) else { return nil }
        let http = self.http
        let task = Task<PlexServerClient?, Never> {
            guard let url = await ConnectionPicker.pick(server, http: http) else { return nil }
            return PlexServerClient(base: url, token: server.accessToken, http: http, cacheScope: server.id)
        }
        connecting[serverId] = task
        let c = await task.value
        connecting[serverId] = nil
        if let c { clients[serverId] = (c, Date()) } else { clients[serverId] = nil }
        return c
    }

    func forget(serverId: String) { clients[serverId] = nil }

    func imageRequest(_ path: String?, width: Int, height: Int) -> URLRequest? {
        guard let path, !path.isEmpty, let client else { return nil }
        if path.hasPrefix("http") { return URL(string: path).map { URLRequest(url: $0) } }
        var r = client.authorized(client.imageURL(path, width: width, height: height), timeout: 30)
        r.cachePolicy = .returnCacheDataElseLoad
        return r
    }

    private func save() {
        let d = UserDefaults.standard
        if let account, let data = try? JSONEncoder().encode(account) { d.set(data, forKey: "account") }
        if let data = try? JSONEncoder().encode(servers) { d.set(data, forKey: "servers") }
    }
}
