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
///
/// Screens read through `library`, which is there as soon as someone is signed in: with a connection it asks the
/// server, without one it answers from what's saved on the device. `client` is only there while the server answers.
/// Connecting and refreshing belong to the session, never to a screen, so a screen closing can't cancel them (that
/// is how signing in used to end with no servers).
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
    private(set) var client: PlexServerClient?
    /// Movie, TV and music libraries of the chosen server, from the device first.
    var sections: [PlexDirectory] = []
    /// The people in the account's Plex Home; empty when there's no Home.
    var homeUsers: [PlexHomeUser] = []
    /// plex.tv no longer accepts the saved sign-in. Everything saved still works; Home and Settings offer to sign in again.
    private(set) var needsSignIn = false
    /// Called each time a server connection comes up (after being down, or to a different server).
    var onConnect: (() -> Void)?

    let http = PlexHTTP(client: Device.clientInfo)
    private(set) var token: String?
    private var lastRefresh: Date?
    private var refreshing: Task<Void, Never>?
    private var connectingNow: Task<Void, Never>?
    /// Goes up on sign-out, a change of profile and a change of server, so work under way for the old one is dropped.
    private var epoch = 0
    private var lastFailure = Date.distantPast
    private var clients: [String: (client: PlexServerClient, at: Date)] = [:]
    private var connecting: [String: Task<PlexServerClient?, Never>] = [:]

    var tv: PlexTV {
        if let demo = Demo.server { return PlexTV(http: http, base: demo, clientsBase: demo) }
        return PlexTV(http: http)
    }
    var server: PlexServer? { servers.first { $0.id == serverId } ?? servers.first }
    var isOnline: Bool { client != nil }
    /// Owners may always download; shared users need the owner to allow downloads.
    var downloadsAllowed: Bool { server?.owned == true || info?.allowSync != false }
    /// Converting needs Plex Pass on the signed-in account (Plex's rule for its Downloads feature).
    var canConvert: Bool { (account?.hasPlexPass ?? false) && downloadsAllowed }
    var serverCaps: ServerCaps { ServerCaps(canConvert: canConvert, hevcEncoding: hevcEncoding) }

    /// Keeps each server's and each profile's saved library apart.
    func scope(for serverId: String) -> String { "\(serverId)|\(account?.id ?? 0)" }
    var scope: String { scope(for: server?.id ?? "") }

    /// For reading the library: the server when it answers, otherwise what's saved on the device.
    var library: PlexServerClient? {
        if let client { return client }
        guard phase == .signedIn, let server else { return nil }
        let base = Self.address(server.id) ?? server.connections.first.flatMap(URL.init(string:)) ?? URL(string: "http://127.0.0.1:32400")!
        return PlexServerClient(base: base, token: server.accessToken, http: http, cacheScope: scope(for: server.id), offline: true)
    }

    /// Changes when a screen should read the library again: another server or profile, or the connection coming or going.
    var readKey: String { "\(phase == .signedIn ? scope : "")|\(isOnline)" }

    /// The address that worked last time, per server: tried first, and used to name artwork saved on the device.
    private static func address(_ serverId: String) -> URL? {
        UserDefaults.standard.string(forKey: "address.\(serverId)").flatMap(URL.init(string:))
    }

    func start() async {
        // UI tests of the sign-in screen start signed out, whatever an earlier run left in the Keychain.
        if Demo.server != nil, UserDefaults.standard.bool(forKey: "demoSignInForm") { TokenStore.clear() }
        token = TokenStore.load()
        if token == nil, Demo.server != nil, !UserDefaults.standard.bool(forKey: "demoSignInForm") {
            // Screenshots and end-to-end runs against mock/server.py sign in by themselves.
            do { try await complete(token: "mock-token") } catch { phase = .signedOut }
            return
        }
        guard token != nil else { phase = .signedOut; return }
        let d = UserDefaults.standard
        if let data = d.data(forKey: "account"), let a = try? JSONDecoder().decode(PlexAccount.self, from: data) { account = a }
        if let data = d.data(forKey: "servers"), let s = try? JSONDecoder().decode([PlexServer].self, from: data) { servers = s }
        serverId = d.string(forKey: "serverId")
        phase = .signedIn
        await loadSavedSections()
        refreshSoon()
    }

    // MARK: Sign-in

    func createPin(strong: Bool) async throws -> PlexPin { try await tv.createPin(strong: strong) }

    /// Native sign-in: the account's email or username and password, plus the authenticator code when Plex asks.
    func signIn(login: String, password: String, code: String?) async throws {
        let token = try await tv.signIn(login: login.trimmingCharacters(in: .whitespacesAndNewlines), password: password, code: code)
        try await complete(token: token)
    }

    func waitForToken(_ pin: PlexPin) async throws -> String { try await tv.waitForToken(pin) }

    /// Signed in: keeps the token, opens the app, and finds the servers on the session's own time.
    func complete(token: String) async throws {
        let a = try await accountPatiently(token)
        TokenStore.save(token)
        drop()
        if account?.id != a.id { servers = []; serverId = nil; sections = [] }
        self.token = token
        account = a
        needsSignIn = false
        save()
        link = .connecting
        phase = .signedIn
        Log.info("Signed in, Plex Pass: \(a.hasPlexPass)")
        refreshSoon()
    }

    /// Plex has already accepted the sign-in, so a hiccup now is worth a few more tries before giving up.
    private func accountPatiently(_ token: String) async throws -> PlexAccount {
        for wait in [1, 3] as [UInt64] {
            do { return try await tv.account(token: token) } catch PlexError.unauthorized { throw PlexError.unauthorized } catch is CancellationError {
                throw CancellationError()
            } catch {
                Log.info("Reading the account failed, trying again: \(error.localizedDescription)")
                try await Task.sleep(nanoseconds: wait * 1_000_000_000)
            }
        }
        return try await tv.account(token: token)
    }

    func signOut() {
        drop()
        TokenStore.clear()
        TokenStore.saveHome(nil)
        for s in servers { UserDefaults.standard.removeObject(forKey: "address.\(s.id)") }
        homeUsers = []
        token = nil; account = nil; servers = []; serverId = nil; sections = []; needsSignIn = false
        UserDefaults.standard.removeObject(forKey: "account")
        UserDefaults.standard.removeObject(forKey: "servers")
        // The next account shouldn't see this one's library: drop saved library answers and artwork.
        PlexCache.store?.removeAll()
        ImageCache.shared.removeAll()
        link = .idle
        phase = .signedOut
    }

    /// Lets go of the connection and anything still under way for it.
    private func drop() {
        epoch += 1
        refreshing = nil; connectingNow = nil; lastRefresh = nil
        connecting = [:]; clients = [:]
        client = nil; info = nil; hevcEncoding = nil
    }

    // MARK: Servers

    /// Starts a refresh without waiting for it.
    func refreshSoon() { Task { await refresh(force: true) } }

    /// Refreshes the account and server list and checks the connection. The saved server is tried at once, without
    /// waiting for plex.tv, so home still opens when plex.tv is slow or down. Callers share one refresh.
    func refresh(force: Bool = false) async {
        guard token != nil else { return }
        if let running = refreshing { await running.value; return }
        // Launch and the app becoming active both ask; one refresh is enough.
        if !force, isOnline, let last = lastRefresh, Date().timeIntervalSince(last) < 5 { return }
        lastRefresh = Date()
        let mine = epoch
        let task = Task {
            await refreshNow()
            if epoch == mine { refreshing = nil }
        }
        refreshing = task
        await task.value
    }

    private func refreshNow() async {
        guard let token else { return }
        let mine = epoch
        let before = server
        let early = before == nil ? nil : Task { await connect() }
        do {
            async let a = tv.account(token: token)
            async let s = tv.servers(token: token)
            let (acct, list) = try await (a, s)
            guard epoch == mine else { return }
            account = acct
            servers = list
            needsSignIn = false
            if serverId == nil || !list.contains(where: { $0.id == serverId }) { serverId = list.first(where: \.owned)?.id ?? list.first?.id }
            save()
            await early?.value
            guard epoch == mine else { return }
            // New addresses or a new access token for the server: connect again. Otherwise what's up stays up.
            let now = server
            if !isOnline || now?.id != before?.id || now?.accessToken != before?.accessToken { await connect() }
        } catch PlexError.unauthorized {
            guard epoch == mine else { return }
            Log.error("plex.tv no longer accepts the sign-in")
            needsSignIn = true
            await early?.value
            if servers.isEmpty { link = .offline("Your Plex sign-in has expired. Sign in again.") }
        } catch {
            Log.info("Couldn't refresh servers: \(error.localizedDescription)")
            await early?.value
            guard epoch == mine else { return }
            if servers.isEmpty { link = .offline("Couldn't get your servers from plex.tv. \(error.localizedDescription)") }
        }
    }

    func select(_ id: String) async {
        epoch += 1
        refreshing = nil; connectingNow = nil
        serverId = id
        client = nil; info = nil; hevcEncoding = nil; sections = []
        link = .connecting
        await loadSavedSections()
        await connect()
    }

    /// Someone asked: show that Siphon is trying.
    func retry() {
        link = .connecting
        refreshSoon()
    }

    /// Finds the server, or checks it's still there. A working connection stays in use while it's checked.
    func connect() async {
        if let running = connectingNow { await running.value; return }
        let mine = epoch
        let task = Task {
            await connectNow()
            if epoch == mine { connectingNow = nil }
        }
        connectingNow = task
        await task.value
    }

    private func connectNow() async {
        guard let server else { link = .offline("There's no Plex server on this account."); return }
        let mine = epoch
        let was = client
        if link == .idle { link = .connecting }
        let found = await client(for: server.id, fresh: true)
        guard epoch == mine else { return }
        guard let c = found else {
            client = nil
            link = .offline(PlexError.noConnection(server.name).localizedDescription)
            return
        }
        if was?.base != c.base || was?.token != c.token { client = c }
        link = .online
        if was != nil && was?.base == c.base { return }
        UserDefaults.standard.set(c.base.absoluteString, forKey: "address.\(server.id)")
        if let fresh = try? await c.sections(), epoch == mine { sections = fresh.filter(Self.shown) }
        do {
            let i = try await c.info()
            let hevc = server.owned ? await c.hevcEncoding() : nil
            guard epoch == mine else { return }
            info = i
            hevcEncoding = hevc
            Log.info("Connected to the server \(ConnectionPicker.isLocal(c.base) ? "at home" : "remotely") (Plex Pass on server: \(i.myPlexSubscription ?? false), downloads: \(i.allowSync ?? false))")
        } catch {
            Log.error("Server info failed: \(error.localizedDescription)")
        }
        guard epoch == mine else { return }
        onConnect?()
    }

    /// A library read failed: the connection may be gone. Checks it, at most every ten seconds.
    func readFailed(_ error: Error) {
        guard case PlexError.unreachable = error, Date().timeIntervalSince(lastFailure) > 10 else { return }
        lastFailure = Date()
        Task { await connect() }
    }

    private static func shown(_ d: PlexDirectory) -> Bool { d.type == "movie" || d.type == "show" || (Features.music && d.type == "artist") }

    /// The libraries as they were last time, so the app opens complete without waiting.
    private func loadSavedSections() async {
        guard let library, let saved = await CacheFirst.saved({ try await library.sections() }) else { return }
        if sections.isEmpty { sections = saved.filter(Self.shown) }
    }

    // MARK: Plex Home

    func loadHomeUsers() async {
        guard let base = TokenStore.loadHome() ?? token else { return }
        if let users = try? await tv.homeUsers(token: base) { homeUsers = users }
    }

    /// Switches to another person in the Plex Home. Downloads stay; each syncs its watch state as the profile that made it.
    func switchUser(_ user: PlexHomeUser, pin: String?) async throws {
        guard let current = token else { return }
        let base = TokenStore.loadHome() ?? current
        let newToken = try await tv.switchUser(uuid: user.uuid, pin: pin, token: base)
        let newAccount = try await tv.account(token: newToken)
        if TokenStore.loadHome() == nil { TokenStore.saveHome(current) }
        TokenStore.save(newToken)
        drop()
        token = newToken
        account = newAccount
        // Each profile has its own access to the server; the old one's mustn't be used for it.
        servers = []; sections = []
        link = .connecting
        save()
        Log.info("Switched to another Plex Home profile")
        refreshSoon()
    }

    /// A working connection to any of the account's servers, reused for ten minutes.
    func client(for serverId: String, fresh: Bool = false) async -> PlexServerClient? {
        if !fresh, let cached = clients[serverId], Date().timeIntervalSince(cached.at) < 600 { return cached.client }
        if let running = connecting[serverId] { return await running.value }
        guard let server = servers.first(where: { $0.id == serverId }) else { return nil }
        let http = self.http, scope = scope(for: serverId), last = Self.address(serverId), mine = epoch
        let task = Task<PlexServerClient?, Never> {
            guard let url = await ConnectionPicker.pick(server, http: http, preferred: last) else { return nil }
            return PlexServerClient(base: url, token: server.accessToken, http: http, cacheScope: scope)
        }
        connecting[serverId] = task
        let c = await task.value
        guard epoch == mine else { return nil }
        connecting[serverId] = nil
        if let c { clients[serverId] = (c, Date()) } else { clients[serverId] = nil }
        return c
    }

    func forget(serverId: String) { clients[serverId] = nil }

    /// Artwork by its path on the server. Without a connection the request only finds what's saved on the device.
    func imageRequest(_ path: String?, width: Int, height: Int) -> URLRequest? {
        guard let path, !path.isEmpty, let library else { return nil }
        if path.hasPrefix("http") {
            return URL(string: path).map { URLRequest(url: $0, cachePolicy: library.offline ? .returnCacheDataDontLoad : .returnCacheDataElseLoad) }
        }
        var r = library.authorized(library.imageURL(path, width: width, height: height), timeout: 30)
        r.cachePolicy = library.offline ? .returnCacheDataDontLoad : .returnCacheDataElseLoad
        return r
    }

    // The few sizes artwork is asked for in, so one saved copy serves every screen.
    func poster(_ path: String?) -> URLRequest? { imageRequest(path, width: 360, height: 540) }
    func still(_ path: String?) -> URLRequest? { imageRequest(path, width: 640, height: 360) }
    func backdrop(_ path: String?) -> URLRequest? { imageRequest(path, width: 1280, height: 720) }
    func cover(_ path: String?) -> URLRequest? { imageRequest(path, width: 500, height: 500) }

    private func save() {
        let d = UserDefaults.standard
        if let account, let data = try? JSONEncoder().encode(account) { d.set(data, forKey: "account") }
        if let data = try? JSONEncoder().encode(servers) { d.set(data, forKey: "servers") }
    }
}
