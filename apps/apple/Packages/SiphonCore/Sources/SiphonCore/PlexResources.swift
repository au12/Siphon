import Foundation

/// One entry of plex.tv's /api/v2/resources: a server, player or other device on the account.
public struct PlexResource: Decodable, Hashable, Sendable {
    public var name: String
    public var product: String?
    public var productVersion: String?
    public var platform: String?
    public var clientIdentifier: String
    public var provides: String
    public var owned: Bool
    public var accessToken: String?
    public var httpsRequired: Bool
    public var presence: Bool
    public var publicAddressMatches: Bool
    public var connections: [PlexConnection]

    enum CodingKeys: String, CodingKey {
        case name, product, productVersion, platform, clientIdentifier, provides, owned, accessToken
        case httpsRequired, presence, publicAddressMatches, connections
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        name = c.flexString(.name) ?? "Plex"
        product = c.flexString(.product)
        productVersion = c.flexString(.productVersion)
        platform = c.flexString(.platform)
        clientIdentifier = c.flexString(.clientIdentifier) ?? ""
        provides = c.flexString(.provides) ?? ""
        owned = c.flexBool(.owned) ?? false
        accessToken = c.flexString(.accessToken)
        httpsRequired = c.flexBool(.httpsRequired) ?? false
        presence = c.flexBool(.presence) ?? false
        publicAddressMatches = c.flexBool(.publicAddressMatches) ?? false
        connections = (try? c.decodeIfPresent([PlexConnection].self, forKey: .connections)) ?? []
    }

    public var isServer: Bool { provides.split(separator: ",").contains("server") }
}

public struct PlexConnection: Decodable, Hashable, Sendable {
    public var `protocol`: String
    public var address: String
    public var port: Int
    public var uri: String
    public var local: Bool
    public var relay: Bool
    public var ipv6: Bool

    enum CodingKeys: String, CodingKey { case `protocol`, address, port, uri, local, relay, ipv6 = "IPv6" }

    public init(protocol: String, address: String, port: Int, uri: String, local: Bool, relay: Bool, ipv6: Bool) {
        self.protocol = `protocol`; self.address = address; self.port = port; self.uri = uri
        self.local = local; self.relay = relay; self.ipv6 = ipv6
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.protocol = c.flexString(.protocol) ?? "https"
        address = c.flexString(.address) ?? ""
        port = c.flexInt(.port) ?? 32400
        uri = c.flexString(.uri) ?? ""
        local = c.flexBool(.local) ?? false
        relay = c.flexBool(.relay) ?? false
        ipv6 = c.flexBool(.ipv6) ?? false
    }

    /// Lower is tried first: on the home network over HTTPS, then plain HTTP at home, then remote, relay last.
    public var rank: Int {
        let base: Int
        if relay { base = 4 } else if local { base = `protocol` == "https" ? 0 : 1 } else { base = `protocol` == "https" ? 2 : 3 }
        return base * 2 + (ipv6 ? 1 : 0)
    }
}

/// A Plex Media Server the account can use, with its connections in the order to try them.
public struct PlexServer: Codable, Hashable, Sendable, Identifiable {
    public var id: String
    public var name: String
    public var owned: Bool
    public var accessToken: String
    public var version: String?
    public var online: Bool
    public var connections: [String]

    public init(id: String, name: String, owned: Bool, accessToken: String, version: String?, online: Bool, connections: [String]) {
        self.id = id; self.name = name; self.owned = owned; self.accessToken = accessToken
        self.version = version; self.online = online; self.connections = connections
    }

    public static func from(resources: [PlexResource], accountToken: String) -> [PlexServer] {
        resources.filter { $0.isServer }.map { r in
            var conns = r.connections.filter { !$0.uri.isEmpty }
            // Plain HTTP only when the server allows it and only on the home network (never over the internet).
            conns = conns.filter { $0.protocol == "https" || (!r.httpsRequired && ($0.local || NetworkPolicy.isPrivate(host: $0.address))) }
            let ordered = conns.enumerated().sorted { a, b in
                a.element.rank != b.element.rank ? a.element.rank < b.element.rank : a.offset < b.offset
            }.map { $0.element.uri }
            return PlexServer(id: r.clientIdentifier, name: r.name, owned: r.owned, accessToken: r.accessToken ?? accountToken,
                              version: r.productVersion, online: r.presence, connections: ordered)
        }
    }
}

/// Which hosts may be reached over plain HTTP: home networks, Tailscale and local names only.
public enum NetworkPolicy {
    public static func isPrivate(host: String) -> Bool {
        let h = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if h == "localhost" || h.hasSuffix(".local") || h.hasSuffix(".lan") || h.hasSuffix(".home.arpa") || !h.contains(".") && !h.contains(":") {
            return true
        }
        let parts = h.split(separator: ".").compactMap { Int($0) }
        if parts.count == 4 && parts.allSatisfy({ (0...255).contains($0) }) {
            switch (parts[0], parts[1]) {
            case (10, _), (127, _), (192, 168), (169, 254): return true
            case (172, 16...31): return true
            case (100, 64...127): return true // Tailscale / CGNAT
            default: return false
            }
        }
        if h.contains(":") { return h.hasPrefix("fd") || h.hasPrefix("fc") || h.hasPrefix("fe80") || h == "::1" }
        return false
    }

    /// Rewrites http:// to https:// for anything that isn't on the home network.
    public static func secured(_ url: URL) -> URL {
        guard url.scheme == "http", let host = url.host, !isPrivate(host: host),
              var c = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return url }
        c.scheme = "https"
        return c.url ?? url
    }
}
