import Foundation

// Keep-downloaded rules, the storage limit and download conditions. These follow spec/reference.py
// exactly (rule_plan, storage_plan, transfer_gate); spec/library-cases.json holds the shared cases.

// MARK: - Keep-downloaded rules

public enum RemoveWatched: String, Codable, Sendable, CaseIterable {
    /// Remove a watched download straight away.
    case now
    /// Keep it a day after it was watched, then remove it.
    case day
    /// Never remove it automatically.
    case never
}

/// A show that Siphon keeps downloaded: the next `limit` unwatched episodes, refreshed automatically.
public struct KeepRule: Codable, Hashable, Sendable, Identifiable {
    public var id: String
    public var serverId: String
    public var serverName: String
    /// The show's rating key.
    public var ratingKey: String
    public var title: String
    public var thumb: String?
    /// How many unwatched episodes to keep; 0 keeps all of them.
    public var limit: Int
    public var presetId: String
    public var removeWatched: RemoveWatched
    public var includeSpecials: Bool
    public var enabled: Bool
    public var createdAt: Date
    public var lastChecked: Date?
    /// Why the rule couldn't do everything last time (storage, server unreachable), shown under it.
    public var note: String?

    public init(id: String = UUID().uuidString, serverId: String, serverName: String, ratingKey: String, title: String, thumb: String?,
                limit: Int, presetId: String, removeWatched: RemoveWatched, includeSpecials: Bool = false) {
        self.id = id; self.serverId = serverId; self.serverName = serverName; self.ratingKey = ratingKey; self.title = title
        self.thumb = thumb; self.limit = limit; self.presetId = presetId; self.removeWatched = removeWatched
        self.includeSpecials = includeSpecials; enabled = true; createdAt = Date()
    }

    public var spec: RuleSpec { RuleSpec(id: id, limit: limit, removeWatched: removeWatched, includeSpecials: includeSpecials) }
}

/// The parts of a rule the planner uses.
public struct RuleSpec: Codable, Hashable, Sendable {
    public var id: String
    public var limit: Int
    public var removeWatched: RemoveWatched
    public var includeSpecials: Bool

    public init(id: String, limit: Int, removeWatched: RemoveWatched, includeSpecials: Bool = false) {
        self.id = id; self.limit = limit; self.removeWatched = removeWatched; self.includeSpecials = includeSpecials
    }

    enum CodingKeys: String, CodingKey { case id, limit, removeWatched, includeSpecials }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        limit = try c.decodeIfPresent(Int.self, forKey: .limit) ?? 0
        removeWatched = try c.decodeIfPresent(RemoveWatched.self, forKey: .removeWatched) ?? .now
        includeSpecials = try c.decodeIfPresent(Bool.self, forKey: .includeSpecials) ?? false
    }
}

/// An episode as the server lists it.
public struct RuleEpisode: Codable, Hashable, Sendable {
    public var ratingKey: String
    public var season: Int
    public var episode: Int
    public var watched: Bool
    public init(ratingKey: String, season: Int, episode: Int, watched: Bool) {
        self.ratingKey = ratingKey; self.season = season; self.episode = episode; self.watched = watched
    }
}

/// A download of one of the show's episodes, as the planner sees it.
public struct RuleRecord: Codable, Hashable, Sendable {
    public var id: String
    public var ratingKey: String
    /// The rule that added it, or nil for a download the person made.
    public var ruleId: String?
    public var state: String
    public var watched: Bool
    /// When it became watched, in seconds since 1970.
    public var watchedAt: Int64?
    public var playing: Bool

    public init(id: String, ratingKey: String, ruleId: String?, state: String, watched: Bool, watchedAt: Int64?, playing: Bool = false) {
        self.id = id; self.ratingKey = ratingKey; self.ruleId = ruleId; self.state = state; self.watched = watched
        self.watchedAt = watchedAt; self.playing = playing
    }

    enum CodingKeys: String, CodingKey { case id, ratingKey, ruleId, state, watched, watchedAt, playing }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        ratingKey = try c.decode(String.self, forKey: .ratingKey)
        ruleId = try c.decodeIfPresent(String.self, forKey: .ruleId)
        state = try c.decode(String.self, forKey: .state)
        watched = try c.decode(Bool.self, forKey: .watched)
        watchedAt = try c.decodeIfPresent(Int64.self, forKey: .watchedAt)
        playing = try c.decodeIfPresent(Bool.self, forKey: .playing) ?? false
    }
}

public struct RulePlan: Equatable, Sendable {
    /// Episodes to download, in viewing order.
    public var add: [String]
    /// Download ids to remove.
    public var remove: [String]
}

public enum RulePlanner {
    public static let day: Int64 = 86_400

    /// The next unwatched episodes in order, minus what is already downloaded; the rule's own watched downloads to
    /// remove; and its unfinished downloads that are no longer wanted. Ready, unwatched downloads always stay.
    public static func plan(_ rule: RuleSpec, episodes: [RuleEpisode], records: [RuleRecord], now: Int64) -> RulePlan {
        var eps = episodes.sorted { ($0.season, $0.episode, $0.ratingKey) < ($1.season, $1.episode, $1.ratingKey) }
        if !rule.includeSpecials { eps = eps.filter { $0.season != 0 } }
        var byKey: [String: RuleRecord] = [:]
        for r in records { byKey[r.ratingKey] = r }
        let unwatched = eps.filter { !(byKey[$0.ratingKey]?.watched ?? $0.watched) }
        let wanted = rule.limit > 0 ? Array(unwatched.prefix(rule.limit)) : unwatched
        let wantedKeys = Set(wanted.map(\.ratingKey))
        let add = wanted.filter { byKey[$0.ratingKey] == nil }.map(\.ratingKey)
        var remove: [String] = []
        for r in records.sorted(by: { $0.id < $1.id }) {
            guard r.ruleId == rule.id, !r.playing else { continue }
            if r.watched {
                switch rule.removeWatched {
                case .now: remove.append(r.id)
                case .day: if let at = r.watchedAt, now - at >= day { remove.append(r.id) }
                case .never: break
                }
            } else if !wantedKeys.contains(r.ratingKey) && r.state != "ready" {
                remove.append(r.id)
            }
        }
        return RulePlan(add: add, remove: remove)
    }
}

// MARK: - Storage limit

public struct StorageSettings: Codable, Hashable, Sendable {
    /// Most Siphon's downloads may take, or nil for no limit.
    public var limitBytes: Int64?
    /// Space always left free on the device.
    public var keepFreeBytes: Int64
    /// Remove watched downloads (oldest first) to make room for new ones.
    public var makeRoom: Bool

    public init(limitBytes: Int64?, keepFreeBytes: Int64, makeRoom: Bool) {
        self.limitBytes = limitBytes; self.keepFreeBytes = keepFreeBytes; self.makeRoom = makeRoom
    }

    enum CodingKeys: String, CodingKey { case limitBytes, keepFreeBytes, makeRoom }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        limitBytes = try c.decodeIfPresent(Int64.self, forKey: .limitBytes)
        keepFreeBytes = try c.decode(Int64.self, forKey: .keepFreeBytes)
        makeRoom = try c.decodeIfPresent(Bool.self, forKey: .makeRoom) ?? false
    }
}

public struct DiskState: Codable, Hashable, Sendable {
    public var freeBytes: Int64
    /// What Siphon's downloads already take on disk.
    public var usedBytes: Int64
    /// What queued and running downloads still have to bring.
    public var pendingBytes: Int64
    public init(freeBytes: Int64, usedBytes: Int64, pendingBytes: Int64) {
        self.freeBytes = freeBytes; self.usedBytes = usedBytes; self.pendingBytes = pendingBytes
    }
}

public struct StorageAdd: Codable, Hashable, Sendable {
    public var id: String
    public var bytes: Int64
    /// The person chose to download past the limit (the device's free-space reserve still holds).
    public var ignoreLimit: Bool
    public init(id: String, bytes: Int64, ignoreLimit: Bool = false) { self.id = id; self.bytes = bytes; self.ignoreLimit = ignoreLimit }

    enum CodingKeys: String, CodingKey { case id, bytes, ignoreLimit }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        bytes = try c.decode(Int64.self, forKey: .bytes)
        ignoreLimit = try c.decodeIfPresent(Bool.self, forKey: .ignoreLimit) ?? false
    }
}

/// A watched download that may be removed to make room.
public struct Evictable: Codable, Hashable, Sendable {
    public var id: String
    public var bytes: Int64
    public var watchedAt: Int64?
    public init(id: String, bytes: Int64, watchedAt: Int64?) { self.id = id; self.bytes = bytes; self.watchedAt = watchedAt }
}

public struct StoragePlan: Equatable, Sendable {
    public struct Blocked: Equatable, Sendable {
        public var id: String
        public var shortBytes: Int64
        /// "disk" (the device would run out) or "limit" (Siphon's limit).
        public var reason: String
    }
    public var accept: [String]
    public var evict: [String]
    public var blocked: Blocked?
}

public enum StoragePlanner {
    public static func plan(_ settings: StorageSettings, disk: DiskState, adds: [StorageAdd], evictable: [Evictable]) -> StoragePlan {
        var free = disk.freeBytes - disk.pendingBytes
        var used = disk.usedBytes + disk.pendingBytes
        var pool = settings.makeRoom
            ? evictable.sorted { ($0.watchedAt ?? 0, $0.id) < ($1.watchedAt ?? 0, $1.id) }
            : []
        var accept: [String] = [], evict: [String] = []
        for a in adds {
            let shortDisk = max(0, settings.keepFreeBytes + a.bytes - free)
            var shortLimit: Int64 = 0
            if let limit = settings.limitBytes, !a.ignoreLimit { shortLimit = max(0, used + a.bytes - limit) }
            let short = max(shortDisk, shortLimit)
            var chosen = 0
            var freed: Int64 = 0
            while chosen < pool.count && freed < short {
                freed += pool[chosen].bytes
                chosen += 1
            }
            if freed < short {
                return StoragePlan(accept: accept, evict: evict,
                                   blocked: .init(id: a.id, shortBytes: short - freed, reason: shortDisk >= shortLimit ? "disk" : "limit"))
            }
            for e in pool.prefix(chosen) {
                evict.append(e.id)
                free += e.bytes
                used -= e.bytes
            }
            pool.removeFirst(chosen)
            accept.append(a.id)
            free -= a.bytes
            used += a.bytes
        }
        return StoragePlan(accept: accept, evict: evict, blocked: nil)
    }
}

// MARK: - Download conditions

public struct DownloadConditions: Codable, Hashable, Sendable {
    public var wifiOnly: Bool
    public var chargingOnly: Bool
    public init(wifiOnly: Bool, chargingOnly: Bool) { self.wifiOnly = wifiOnly; self.chargingOnly = chargingOnly }

    enum CodingKeys: String, CodingKey { case wifiOnly, chargingOnly }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        wifiOnly = try c.decodeIfPresent(Bool.self, forKey: .wifiOnly) ?? false
        chargingOnly = try c.decodeIfPresent(Bool.self, forKey: .chargingOnly) ?? false
    }
}

/// What the device is doing right now.
public struct DeviceConditions: Codable, Hashable, Sendable {
    public var online: Bool
    /// Cellular or a personal hotspot (or a network marked metered).
    public var metered: Bool
    /// Low Data Mode.
    public var constrained: Bool
    public var charging: Bool
    public init(online: Bool, metered: Bool, constrained: Bool, charging: Bool) {
        self.online = online; self.metered = metered; self.constrained = constrained; self.charging = charging
    }

    enum CodingKeys: String, CodingKey { case online, metered, constrained, charging }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        online = try c.decode(Bool.self, forKey: .online)
        metered = try c.decodeIfPresent(Bool.self, forKey: .metered) ?? false
        constrained = try c.decodeIfPresent(Bool.self, forKey: .constrained) ?? false
        charging = try c.decodeIfPresent(Bool.self, forKey: .charging) ?? false
    }
}

public enum TransferGate {
    public enum Reason: String, Sendable {
        case offline, metered, lowData = "low-data", charging
    }

    /// nil when bytes may move; otherwise why they wait. `override` is the person's "download now" for one item.
    public static func check(_ settings: DownloadConditions, _ env: DeviceConditions, override: Bool = false) -> Reason? {
        if !env.online { return .offline }
        if override { return nil }
        if settings.wifiOnly {
            if env.metered { return .metered }
            if env.constrained { return .lowData }
        }
        if settings.chargingOnly && !env.charging { return .charging }
        return nil
    }

    /// What the person sees while a download waits.
    public static func message(_ reason: Reason) -> String {
        switch reason {
        case .offline: return "Waiting for a connection"
        case .metered: return "Waiting for Wi-Fi"
        case .lowData: return "Waiting: Low Data Mode is on"
        case .charging: return "Waiting for a charger"
        }
    }
}
