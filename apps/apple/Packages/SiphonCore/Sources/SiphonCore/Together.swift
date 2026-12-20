import Foundation

/// Watch Together: one person hosts, others on the same network (home Wi-Fi, a phone's hotspot or a tailnet) join,
/// and everyone plays their own copy (a download, or a stream from the server) in step. Peer to peer: no server of
/// ours relays anything. Messages are JSON, one per line, over TCP.
public enum Together {
    public static let serviceType = "_siphon-wt._tcp"
    public static let port: UInt16 = 47300

    public struct Message: Codable, Equatable, Sendable {
        /// "hello" (host to a new guest: what's playing), "state" (host: position and play/pause), "cmd" (guest asks the
        /// host to play, pause or seek), "ping"/"pong" (round trip, to allow for the delay), "bye".
        public var t: String
        public var name: String?
        public var title: String?
        public var serverId: String?
        public var ratingKey: String?
        public var playing: Bool?
        public var pos: Double?
        public var op: String?
        public var id: Int?

        public init(t: String, name: String? = nil, title: String? = nil, serverId: String? = nil, ratingKey: String? = nil,
                    playing: Bool? = nil, pos: Double? = nil, op: String? = nil, id: Int? = nil) {
            self.t = t; self.name = name; self.title = title; self.serverId = serverId; self.ratingKey = ratingKey
            self.playing = playing; self.pos = pos; self.op = op; self.id = id
        }

        public static func state(playing: Bool, pos: Double) -> Message { Message(t: "state", playing: playing, pos: rounded(pos)) }
        public static func cmd(_ op: String, pos: Double? = nil) -> Message { Message(t: "cmd", pos: pos.map(rounded), op: op) }
        static func rounded(_ v: Double) -> Double { (v * 1000).rounded() / 1000 }
    }

    /// One line on the wire.
    public static func encode(_ m: Message) -> Data {
        let e = JSONEncoder()
        e.outputFormatting = [.sortedKeys]
        var d = (try? e.encode(m)) ?? Data()
        d.append(0x0A)
        return d
    }

    public static func decode(_ line: Data) -> Message? {
        let trimmed = line.filter { $0 != 0x0A && $0 != 0x0D }
        guard !trimmed.isEmpty, trimmed.count < 4096 else { return nil }
        return try? JSONDecoder().decode(Message.self, from: trimmed)
    }

    /// Splits a byte stream into lines; returns the complete ones and keeps the rest in `buffer`.
    public static func lines(_ buffer: inout Data, adding data: Data) -> [Data] {
        buffer.append(data)
        var out: [Data] = []
        while let i = buffer.firstIndex(of: 0x0A) {
            out.append(Data(buffer[buffer.startIndex..<i]))
            buffer = Data(buffer[buffer.index(after: i)...])
        }
        if buffer.count > 65_536 { buffer.removeAll() }
        return out
    }

    public enum Action: Equatable, Sendable {
        case none, play, pause
        case seek(Double, play: Bool)
    }

    /// What a guest does to match the host's state, received `age` seconds ago (half the round trip). It seeks only when
    /// more than `tolerance` apart, so small drift doesn't make it stutter.
    public static func adjust(localPosition: Double, localPlaying: Bool, remotePosition: Double, remotePlaying: Bool,
                              age: Double, tolerance: Double = 1.0) -> Action {
        let target = remotePlaying ? remotePosition + max(0, age) : remotePosition
        if abs(localPosition - target) > tolerance { return .seek(Message.rounded(target), play: remotePlaying) }
        if remotePlaying != localPlaying { return remotePlaying ? .play : .pause }
        return .none
    }
}
