import Foundation
import Network
import Observation
import SiphonCore
#if os(iOS)
import UIKit
#endif

/// A session nearby that can be joined: found on the network (Bonjour) or typed as an address.
struct TogetherPeer: Identifiable, Hashable {
    var id: String { name + endpointDescription }
    var name: String
    var endpoint: NWEndpoint
    var endpointDescription: String { "\(endpoint)" }
}

/// Watch Together on Apple devices: hosting (a TCP listener advertised over Bonjour) and joining, and keeping the
/// player in step. Each person plays their own copy; only positions and play/pause go over the network.
@MainActor
@Observable
final class WatchTogether {
    static let shared = WatchTogether()

    enum Role: Equatable { case off, hosting, joined(String) }

    private(set) var role: Role = .off
    /// Who's connected (host) or who's hosting (guest), for the player's banner.
    private(set) var people: [String] = []
    private(set) var nearby: [TogetherPeer] = []
    private(set) var status: String?
    struct HostItem: Equatable { var serverId: String; var ratingKey: String; var title: String }
    /// What the host is playing, for a guest to open.
    private(set) var hostItem: HostItem?
    /// The host's last play state and position, and when it arrived, for a player that opens after it.
    private var lastState: (playing: Bool, pos: Double, at: Date)?
    /// Messages a guest received, for the demo check.
    private(set) var received = 0

    /// The player being kept in step.
    weak var player: PlayerModel?
    /// The player that opened last, whether or not Watch Together is on (the demo hosts from it).
    weak var lastOpened: PlayerModel?
    private var title = ""
    private var serverId = ""
    private var ratingKey = ""

    private var listener: NWListener?
    private var guests: [ObjectIdentifier: (conn: NWConnection, name: String, buffer: Data)] = [:]
    private var host: NWConnection?
    private var hostBuffer = Data()
    private var browser: NWBrowser?
    private var heartbeat: Task<Void, Never>?
    private var pingSent: [Int: Date] = [:]
    private var halfTrip: Double = 0.05
    /// Set while a remote change is applied, so the player's own callbacks don't send it back.
    private var applyingRemote = false
    private let queue = DispatchQueue(label: "siphon.together")

    init() {}

    var isActive: Bool { role != .off }

    static var deviceName: String {
        #if os(iOS)
        UIDevice.current.name
        #else
        Host.current().localizedName ?? "Mac"
        #endif
    }

    /// Called when a player opens while Watch Together is on: a host tells guests about a new title (the next episode),
    /// a guest catches up with the host.
    func attach(_ model: PlayerModel) {
        lastOpened = model
        guard role != .off, player !== model else { return }
        player = model
        switch role {
        case .hosting:
            let t = model.item.displayTitle.isEmpty ? model.item.title : model.item.displayTitle
            if model.item.ratingKey != ratingKey || model.item.serverId != serverId {
                title = t; serverId = model.item.serverId; ratingKey = model.item.ratingKey
                for g in guests.values { send(g.conn, hello()) }
            }
        case .joined:
            if let s = lastState {
                follow(playing: s.playing, pos: s.playing ? s.pos + Date().timeIntervalSince(s.at) : s.pos)
            }
        case .off: break
        }
    }

    private func hello() -> Together.Message {
        Together.Message(t: "hello", name: Self.deviceName, title: title, serverId: serverId, ratingKey: ratingKey,
                         playing: !(player?.paused ?? true), pos: player?.now)
    }

    // MARK: Hosting

    func startHosting(_ item: PlaybackItem, player: PlayerModel) {
        stop()
        self.player = player
        title = item.displayTitle.isEmpty ? item.title : item.displayTitle
        serverId = item.serverId
        ratingKey = item.ratingKey
        do {
            let params = NWParameters.tcp
            params.includePeerToPeer = true
            let l = try NWListener(using: params, on: NWEndpoint.Port(rawValue: Together.port) ?? .any)
            l.service = NWListener.Service(name: "\(Self.deviceName) · \(title)", type: Together.serviceType)
            l.newConnectionHandler = { [weak self] conn in Task { @MainActor in self?.accept(conn) } }
            l.stateUpdateHandler = { [weak self] state in
                Task { @MainActor in
                    if case .failed(let e) = state { self?.status = "Couldn't host: \(e.localizedDescription)"; self?.stop() }
                }
            }
            l.start(queue: queue)
            listener = l
            role = .hosting
            status = "Others on this network can join from Watch Together."
            startHeartbeat()
            Log.info("Watch Together: hosting \(title)")
        } catch {
            status = "Couldn't host: \(error.localizedDescription)"
        }
    }

    private func accept(_ conn: NWConnection) {
        let key = ObjectIdentifier(conn)
        guests[key] = (conn, "Someone", Data())
        conn.stateUpdateHandler = { [weak self] state in
            Task { @MainActor in
                switch state {
                case .ready:
                    if let self { self.send(conn, self.hello()) }
                case .failed, .cancelled:
                    self?.dropGuest(key)
                default: break
                }
            }
        }
        receive(conn) { [weak self] m in self?.hostReceived(m, from: key) }
        conn.start(queue: queue)
    }

    private func hostReceived(_ m: Together.Message, from key: ObjectIdentifier) {
        switch m.t {
        case "hello":
            guests[key]?.name = m.name ?? "Someone"
            people = guests.values.map(\.name)
            Log.info("Watch Together: \(m.name ?? "someone") joined")
        case "cmd":
            guard let p = player else { return }
            applyingRemote = true
            switch m.op {
            case "play": p.play()
            case "pause": p.pause()
            case "seek": if let pos = m.pos { p.seek(to: pos) }
            default: break
            }
            applyingRemote = false
            broadcastState()
        case "ping":
            if let conn = guests[key]?.conn { send(conn, Together.Message(t: "pong", id: m.id)) }
        case "bye":
            dropGuest(key)
        default: break
        }
    }

    private func dropGuest(_ key: ObjectIdentifier) {
        guard let g = guests.removeValue(forKey: key) else { return }
        g.conn.cancel()
        people = guests.values.map(\.name)
        Log.info("Watch Together: \(g.name) left")
    }

    func broadcastState() {
        guard role == .hosting, let p = player else { return }
        let m = Together.Message.state(playing: !p.paused, pos: p.now)
        for g in guests.values { send(g.conn, m) }
    }

    // MARK: Joining

    func browse() {
        browser?.cancel()
        nearby = []
        let params = NWParameters()
        params.includePeerToPeer = true
        let b = NWBrowser(for: .bonjour(type: Together.serviceType, domain: nil), using: params)
        b.browseResultsChangedHandler = { [weak self] results, _ in
            Task { @MainActor in
                self?.nearby = results.compactMap { r in
                    guard case .service(let name, _, _, _) = r.endpoint else { return nil }
                    return TogetherPeer(name: name, endpoint: r.endpoint)
                }
            }
        }
        b.start(queue: queue)
        browser = b
    }

    func stopBrowsing() {
        browser?.cancel()
        browser = nil
    }

    /// Joins a session found nearby, or typed as "address" or "address:port" (for a tailnet, where Bonjour doesn't reach).
    func join(_ peer: TogetherPeer) { connect(to: peer.endpoint, name: peer.name) }

    func join(address: String) {
        let parts = address.trimmingCharacters(in: .whitespaces).split(separator: ":", maxSplits: 1).map(String.init)
        guard let hostPart = parts.first, !hostPart.isEmpty else { status = "Type the host's address."; return }
        let port = parts.count > 1 ? UInt16(parts[1]) ?? Together.port : Together.port
        connect(to: .hostPort(host: NWEndpoint.Host(hostPart), port: NWEndpoint.Port(rawValue: port)!), name: hostPart)
    }

    private func connect(to endpoint: NWEndpoint, name: String) {
        stop()
        let params = NWParameters.tcp
        params.includePeerToPeer = true
        let conn = NWConnection(to: endpoint, using: params)
        host = conn
        status = "Joining \(name)…"
        conn.stateUpdateHandler = { [weak self] state in
            Task { @MainActor in
                switch state {
                case .ready:
                    self?.send(conn, Together.Message(t: "hello", name: Self.deviceName))
                    self?.startHeartbeat()
                case .failed(let e):
                    self?.status = "Lost the session: \(e.localizedDescription)"
                    self?.stop(keepStatus: true)
                case .cancelled:
                    if self?.role != .off { self?.stop(keepStatus: true) }
                default: break
                }
            }
        }
        receive(conn) { [weak self] m in self?.guestReceived(m) }
        conn.start(queue: queue)
    }

    private func guestReceived(_ m: Together.Message) {
        received += 1
        switch m.t {
        case "hello":
            role = .joined(m.name ?? "host")
            people = [m.name ?? "host"]
            if let s = m.serverId, let r = m.ratingKey { hostItem = HostItem(serverId: s, ratingKey: r, title: m.title ?? "") }
            status = "Watching with \(m.name ?? "the host")"
            Log.info("Watch Together: joined \(m.name ?? "host") for \(m.title ?? "?")")
            if let playing = m.playing, let pos = m.pos { lastState = (playing, pos, Date()); follow(playing: playing, pos: pos) }
        case "state":
            if let playing = m.playing, let pos = m.pos { lastState = (playing, pos, Date()); follow(playing: playing, pos: pos) }
        case "pong":
            if let id = m.id, let sent = pingSent.removeValue(forKey: id) { halfTrip = min(1, Date().timeIntervalSince(sent) / 2) }
        case "bye":
            status = "The host ended Watch Together."
            stop(keepStatus: true)
        default: break
        }
    }

    /// Brings the guest's player to the host's position and play state.
    private func follow(playing: Bool, pos: Double) {
        guard let p = player else { return }
        // A seek on its way counts as done, and a stream still filling its buffer is left to it: correcting either would
        // only start it over. A seek in a conversion starts a new one on the server, so that takes a bigger gap.
        if p.isSettling || p.buffering {
            if playing == p.paused { applyingRemote = true; playing ? p.play() : p.pause(); applyingRemote = false }
            return
        }
        let action = Together.adjust(localPosition: p.now, localPlaying: !p.paused, remotePosition: pos, remotePlaying: playing, age: halfTrip,
                                     tolerance: p.isTranscode ? 6 : 1)
        applyingRemote = true
        switch action {
        case .none: break
        case .play: p.play()
        case .pause: p.pause()
        case .seek(let to, let play):
            p.seek(to: to)
            if play { p.play() } else { p.pause() }
        }
        applyingRemote = false
    }

    // MARK: The player's own changes

    /// Called by the player after the person plays, pauses or seeks.
    func localChange(_ op: String, pos: Double? = nil) {
        guard !applyingRemote else { return }
        switch role {
        case .hosting: broadcastState()
        case .joined: if let h = host { send(h, .cmd(op, pos: pos)) }
        case .off: break
        }
    }

    /// A guest asks the host to play, pause or seek (the demo uses this without a player).
    func command(_ op: String, pos: Double? = nil) {
        if let h = host { send(h, .cmd(op, pos: pos)) }
    }

    // MARK: Plumbing

    private func startHeartbeat() {
        heartbeat?.cancel()
        heartbeat = Task { [weak self] in
            var n = 0
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                guard let self else { return }
                n += 1
                switch self.role {
                case .hosting: self.broadcastState()
                case .joined:
                    self.pingSent = self.pingSent.filter { $0.key > n - 5 }
                    if let h = self.host { self.pingSent[n] = Date(); self.send(h, Together.Message(t: "ping", id: n)) }
                case .off: return
                }
            }
        }
    }

    private nonisolated func send(_ conn: NWConnection, _ m: Together.Message) {
        conn.send(content: Together.encode(m), completion: .contentProcessed { _ in })
    }

    /// The goodbye goes out before the connection closes; closing at once could cut it off.
    private nonisolated func sayBye(_ conn: NWConnection) {
        conn.send(content: Together.encode(Together.Message(t: "bye")), completion: .contentProcessed { _ in conn.cancel() })
        DispatchQueue.global().asyncAfter(deadline: .now() + 2) { conn.cancel() }
    }

    private func receive(_ conn: NWConnection, _ handle: @escaping @MainActor (Together.Message) -> Void) {
        var buffer = Data()
        func next() {
            conn.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { data, _, done, error in
                if let data, !data.isEmpty {
                    let messages = Together.lines(&buffer, adding: data).compactMap(Together.decode)
                    Task { @MainActor in messages.forEach(handle) }
                }
                if done || error != nil { conn.cancel(); return }
                next()
            }
        }
        next()
    }

    func stop(keepStatus: Bool = false) {
        heartbeat?.cancel()
        heartbeat = nil
        for g in guests.values { sayBye(g.conn) }
        guests = [:]
        if let h = host { h.stateUpdateHandler = nil; sayBye(h) }
        pingSent = [:]
        host = nil
        listener?.cancel()
        listener = nil
        if role != .off { Log.info("Watch Together: ended") }
        role = .off
        people = []
        hostItem = nil
        lastState = nil
        player = nil
        if !keepStatus { status = nil }
    }
}
