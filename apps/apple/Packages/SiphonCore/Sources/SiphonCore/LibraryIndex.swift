import Foundation

// The library as this device knows it. Whole libraries and whole shows are kept on the device, so every screen opens
// from here at once, with or without a server, and is brought up to date behind the scenes.

// MARK: - Saving Plex items

extension PlexMetadata: Encodable {
    /// An item known only by its basics, for a download the saved library doesn't list.
    public init(ratingKey: String, type: String, title: String) {
        self = Self.blank
        self.ratingKey = ratingKey; self.type = type; self.title = title
    }

    private static let blank = try! JSONDecoder().decode(PlexMetadata.self, from: Data("{}".utf8))

    /// What lists and show pages need. Files, cast, markers and chapters stay out: they come with an item's own page.
    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(ratingKey, forKey: .ratingKey)
        try c.encode(type, forKey: .type)
        try c.encode(title, forKey: .title)
        try c.encodeIfPresent(key, forKey: .key)
        try c.encodeIfPresent(titleSort, forKey: .titleSort)
        try c.encodeIfPresent(summary, forKey: .summary)
        try c.encodeIfPresent(year, forKey: .year)
        try c.encodeIfPresent(duration, forKey: .duration)
        try c.encodeIfPresent(thumb, forKey: .thumb)
        try c.encodeIfPresent(art, forKey: .art)
        try c.encodeIfPresent(viewOffset, forKey: .viewOffset)
        try c.encodeIfPresent(viewCount, forKey: .viewCount)
        try c.encodeIfPresent(leafCount, forKey: .leafCount)
        try c.encodeIfPresent(viewedLeafCount, forKey: .viewedLeafCount)
        try c.encodeIfPresent(childCount, forKey: .childCount)
        try c.encodeIfPresent(index, forKey: .index)
        try c.encodeIfPresent(parentIndex, forKey: .parentIndex)
        try c.encodeIfPresent(parentTitle, forKey: .parentTitle)
        try c.encodeIfPresent(parentRatingKey, forKey: .parentRatingKey)
        try c.encodeIfPresent(parentThumb, forKey: .parentThumb)
        try c.encodeIfPresent(grandparentTitle, forKey: .grandparentTitle)
        try c.encodeIfPresent(grandparentRatingKey, forKey: .grandparentRatingKey)
        try c.encodeIfPresent(grandparentThumb, forKey: .grandparentThumb)
        try c.encodeIfPresent(grandparentArt, forKey: .grandparentArt)
        try c.encodeIfPresent(contentRating, forKey: .contentRating)
        try c.encodeIfPresent(rating, forKey: .rating)
        try c.encodeIfPresent(audienceRating, forKey: .audienceRating)
        try c.encodeIfPresent(userRating, forKey: .userRating)
        try c.encodeIfPresent(originallyAvailableAt, forKey: .originallyAvailableAt)
        try c.encodeIfPresent(addedAt, forKey: .addedAt)
        try c.encodeIfPresent(updatedAt, forKey: .updatedAt)
        try c.encodeIfPresent(lastViewedAt, forKey: .lastViewedAt)
        try c.encodeIfPresent(librarySectionID, forKey: .librarySectionID)
        try c.encodeIfPresent(studio, forKey: .studio)
        if !genres.isEmpty { try c.encode(genres.map { ["tag": $0] }, forKey: .genres) }
    }
}

// MARK: - Sorting and filtering on the device

/// What a library screen is showing. Applied to the saved library, so a change of sort or filter is instant and works
/// offline. The same rules are in spec/reference.py (`browse`) and the Kotlin core.
public struct LibraryQuery: Hashable, Sendable, Codable {
    public static let sorts = ["titleSort", "addedAt:desc", "originallyAvailableAt:desc", "year:desc", "rating:desc", "lastViewedAt:desc"]
    public var sort: String
    public var unwatched: Bool
    public var downloaded: Bool
    public var genre: String?
    public var text: String

    public init(sort: String = "titleSort", unwatched: Bool = false, downloaded: Bool = false, genre: String? = nil, text: String = "") {
        self.sort = sort; self.unwatched = unwatched; self.downloaded = downloaded; self.genre = genre; self.text = text
    }

    /// Lower case without accents, for sorting and matching.
    public static func fold(_ s: String) -> String {
        var out = String.UnicodeScalarView()
        for u in s.decomposedStringWithCompatibilityMapping.unicodeScalars where u.properties.generalCategory != .nonspacingMark { out.append(u) }
        return String(out).lowercased()
    }

    /// What a title sorts by: Plex's own sort title, else the title without a leading "The", "A" or "An".
    public static func titleKey(_ title: String, titleSort: String?) -> String {
        if let t = titleSort, !t.isEmpty { return fold(t) }
        let f = fold(title)
        for article in ["the ", "a ", "an "] where f.hasPrefix(article) && f.count > article.count { return String(f.dropFirst(article.count)) }
        return f
    }

    /// The heading an item falls under when sorted by title: "A" to "Z", or "#" for anything else.
    public static func letter(_ key: String) -> String {
        guard let c = key.unicodeScalars.first, ("a"..."z").contains(c) else { return "#" }
        return String(c).uppercased()
    }

    /// The matching items in order. `available` holds the rating keys of movies (and shows with an episode) on this device.
    public func apply(_ items: [PlexMetadata], available: Set<String> = []) -> [PlexMetadata] {
        let words = Self.fold(text).split(separator: " ").map(String.init)
        let picked: [(item: PlexMetadata, title: String)] = items.compactMap { item in
            if unwatched && item.isFullyWatched { return nil }
            if downloaded && !available.contains(item.ratingKey) { return nil }
            if let genre, !item.genres.contains(genre) { return nil }
            if !words.isEmpty {
                let title = Self.fold(item.title)
                if !words.allSatisfy({ title.contains($0) }) { return nil }
            }
            return (item, Self.titleKey(item.title, titleSort: item.titleSort))
        }
        func byTitle(_ a: (item: PlexMetadata, title: String), _ b: (item: PlexMetadata, title: String)) -> Bool {
            if a.title != b.title { return a.title.utf8.lexicographicallyPrecedes(b.title.utf8) }
            return a.item.ratingKey.utf8.lexicographicallyPrecedes(b.item.ratingKey.utf8)
        }
        func newest<V: Comparable>(_ value: @escaping (PlexMetadata) -> V?) -> [PlexMetadata] {
            picked.map { (entry: $0, value: value($0.item)) }.sorted { a, b in
                switch (a.value, b.value) {
                case let (x?, y?) where x != y: return x > y
                case (_?, nil): return true
                case (nil, _?): return false
                default: return byTitle(a.entry, b.entry)
                }
            }.map(\.entry.item)
        }
        switch sort {
        case "addedAt:desc": return newest(\.addedAt)
        case "originallyAvailableAt:desc": return newest(\.originallyAvailableAt)
        case "year:desc": return newest(\.year)
        case "rating:desc": return newest { $0.audienceRating ?? $0.rating }
        case "lastViewedAt:desc": return newest(\.lastViewedAt)
        default: return picked.sorted(by: byTitle).map(\.item)
        }
    }

    /// Where each letter starts in a list sorted by title, for the A to Z strip.
    public static func letters(_ items: [PlexMetadata]) -> [(letter: String, index: Int)] {
        var out: [(letter: String, index: Int)] = []
        var seen = Set<String>()
        for (i, item) in items.enumerated() {
            let l = letter(titleKey(item.title, titleSort: item.titleSort))
            if seen.insert(l).inserted { out.append((l, i)) }
        }
        return out
    }
}

extension PlexMetadata {
    /// Watched to the end: every episode for a show or season.
    public var isFullyWatched: Bool {
        if type == "show" || type == "season" { return (leafCount ?? 0) > 0 && (viewedLeafCount ?? 0) >= (leafCount ?? 0) }
        return isWatched
    }
}

// MARK: - What's on this device

/// How much of a movie, season or show is on this device.
public struct Availability: Hashable, Sendable {
    public var ready: Int
    public var total: Int
    public init(ready: Int, total: Int) { self.ready = ready; self.total = max(total, ready) }
    public var isNone: Bool { ready == 0 }
    public var isAll: Bool { ready > 0 && ready >= total }
}

/// A show with everything the server has: each season and episode, on this device or not.
public struct ShowPack: Codable, Hashable, Sendable {
    public var show: PlexMetadata
    public var seasons: [PlexMetadata]
    public var episodes: [PlexMetadata]
    public var savedAt: Date

    public init(show: PlexMetadata, seasons: [PlexMetadata], episodes: [PlexMetadata], savedAt: Date = Date()) {
        self.show = show; self.seasons = seasons; self.episodes = episodes; self.savedAt = savedAt
    }

    public func episodes(inSeason index: Int?) -> [PlexMetadata] {
        episodes.filter { $0.parentIndex == index }.sorted { ($0.index ?? .max) < ($1.index ?? .max) }
    }

    /// The episode to carry on with: one that's started, else the first unwatched (specials last), else the first.
    /// `among` limits it to what can play now (the downloaded ones, offline).
    public func nextUp(among playable: Set<String>? = nil) -> PlexMetadata? {
        let order = episodes.filter { playable?.contains($0.ratingKey) ?? true }.sorted {
            let a = ($0.parentIndex ?? 1) == 0 ? Int.max : ($0.parentIndex ?? 1), b = ($1.parentIndex ?? 1) == 0 ? Int.max : ($1.parentIndex ?? 1)
            return a != b ? a < b : ($0.index ?? .max) < ($1.index ?? .max)
        }
        let started = order.filter { ($0.viewOffset ?? 0) > 20_000 && !$0.isWatched }
        return started.max { ($0.lastViewedAt ?? 0) < ($1.lastViewedAt ?? 0) } ?? order.first { !$0.isWatched } ?? order.first
    }
}

/// Puts downloads and the saved library together, so what's on this device always shows, and shows the same way it does
/// when connected.
public enum DeviceLibrary {
    /// A library item for a download the saved library doesn't list.
    public static func item(for r: DownloadRecord) -> PlexMetadata {
        var m = PlexMetadata(ratingKey: r.ratingKey, type: r.type, title: r.title)
        m.year = r.year; m.summary = r.summary; m.contentRating = r.contentRating
        m.duration = r.source.durationMs
        m.viewOffset = r.viewOffsetMs > 0 ? r.viewOffsetMs : nil
        m.viewCount = r.watched ? 1 : 0
        if r.type == "episode" {
            m.grandparentTitle = r.showTitle; m.grandparentRatingKey = r.showRatingKey
            m.parentIndex = r.seasonIndex; m.index = r.episodeIndex
            m.parentTitle = r.seasonIndex.map(seasonTitle)
        }
        return m
    }

    static func seasonTitle(_ index: Int) -> String { index == 0 ? "Specials" : "Season \(index)" }

    /// Watching on this device counts at once, before the server hears about it.
    public static func withWatchState(_ item: PlexMetadata, _ r: DownloadRecord?) -> PlexMetadata {
        guard let r, r.watchDirty else { return item }
        var m = item
        m.viewCount = r.watched ? max(1, m.viewCount ?? 0) : 0
        m.viewOffset = r.viewOffsetMs > 0 ? r.viewOffsetMs : nil
        return m
    }

    /// A library's items plus any downloaded movie or show it's missing. `type` is "movie" or "show".
    public static func merge(_ items: [PlexMetadata], type: String, records: [DownloadRecord]) -> [PlexMetadata] {
        var known = Set(items.map(\.ratingKey))
        var out = items
        for r in records {
            if type == "movie", r.type == "movie", known.insert(r.ratingKey).inserted {
                out.append(item(for: r))
            } else if type == "show", r.type == "episode", let key = r.showRatingKey, known.insert(key).inserted {
                var show = PlexMetadata(ratingKey: key, type: "show", title: r.showTitle ?? r.title)
                let mine = records.filter { $0.type == "episode" && $0.showRatingKey == key }
                show.leafCount = mine.count
                show.viewedLeafCount = mine.filter(\.watched).count
                out.append(show)
            }
        }
        return out
    }

    /// A show's page: the saved copy with any downloaded episode it lacks, or one built from the downloads alone.
    public static func pack(_ saved: ShowPack?, showKey: String, records: [DownloadRecord]) -> ShowPack? {
        let mine = records.filter { $0.type == "episode" && $0.showRatingKey == showKey }
        guard var pack = saved ?? mine.first.map({ r in
            ShowPack(show: PlexMetadata(ratingKey: showKey, type: "show", title: r.showTitle ?? r.title), seasons: [], episodes: [], savedAt: .distantPast)
        }) else { return nil }
        let byKey = Dictionary(mine.map { ($0.ratingKey, $0) }, uniquingKeysWith: { a, _ in a })
        let known = Set(pack.episodes.map(\.ratingKey))
        pack.episodes = pack.episodes.map { withWatchState($0, byKey[$0.ratingKey]) }
            + mine.filter { !known.contains($0.ratingKey) }.map(item)
        let have = Set(pack.seasons.compactMap(\.index))
        for index in Set(pack.episodes.map { $0.parentIndex ?? 1 }).subtracting(have).sorted() {
            var season = PlexMetadata(ratingKey: "\(showKey)-season-\(index)", type: "season", title: seasonTitle(index))
            season.index = index; season.parentRatingKey = showKey; season.parentTitle = pack.show.title
            season.leafCount = pack.episodes.filter { ($0.parentIndex ?? 1) == index }.count
            pack.seasons.append(season)
        }
        // Specials go last, as in Plex's apps.
        pack.seasons.sort { ($0.index ?? 1) == 0 ? false : (($1.index ?? 1) == 0 ? true : ($0.index ?? 1) < ($1.index ?? 1)) }
        return pack
    }
}

// MARK: - Keeping it on disk

public struct LibrarySnapshot: Codable, Sendable {
    public var items: [PlexMetadata]
    public var syncedAt: Date
    public init(items: [PlexMetadata], syncedAt: Date) { self.items = items; self.syncedAt = syncedAt }
}

/// Whole libraries and shows in a folder, one JSON file each, written atomically. `scope` is the server and profile.
/// It belongs in Application Support, not Caches: the system may empty Caches, and offline browsing depends on this.
public actor LibraryIndex {
    private let root: URL
    private var snapshots: [String: LibrarySnapshot] = [:]
    private var packs: [String: ShowPack] = [:]
    private var running: [String: Task<LibrarySnapshot, Error>] = [:]
    /// Goes up when everything is removed, so a sync that was under way can't write the old account's library back.
    private var generation = 0

    public init(root: URL) {
        self.root = root
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    private func file(_ kind: String, _ scope: String, _ key: String) -> URL {
        root.appendingPathComponent("\(kind)-\(PlexCache.key([scope, key])).json")
    }

    private func read<T: Decodable>(_ type: T.Type, _ url: URL) -> T? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        let d = JSONDecoder()
        d.dateDecodingStrategy = .secondsSince1970
        return try? d.decode(type, from: data)
    }

    private func write<T: Encodable>(_ value: T, _ url: URL) {
        let e = JSONEncoder()
        e.dateEncodingStrategy = .secondsSince1970
        guard let data = try? e.encode(value) else { return }
        try? data.write(to: url, options: .atomic)
    }

    public func library(scope: String, section: String) -> LibrarySnapshot? {
        let id = scope + "/" + section
        if let hit = snapshots[id] { return hit }
        let s = read(LibrarySnapshot.self, file("library", scope, section))
        snapshots[id] = s
        return s
    }

    /// Reads the whole library from the server and saves it. Two screens asking at once share one read. A library is
    /// replaced only once every page has arrived, so a dropped connection never leaves half of one.
    public func sync(_ client: PlexServerClient, scope: String, section: String,
                     progress: (@Sendable ([PlexMetadata]) -> Void)? = nil) async throws -> LibrarySnapshot {
        let id = scope + "/" + section
        if let task = running[id] { return try await task.value }
        let first = library(scope: scope, section: section) == nil
        let started = generation
        let task = Task<LibrarySnapshot, Error> {
            var all: [PlexMetadata] = [], seen = Set<String>(), start = 0
            while true {
                let page = try await client.libraryPage(section: section, start: start, size: 300)
                all += page.items.filter { seen.insert($0.ratingKey).inserted }
                start += page.items.count
                if first { progress?(all) }
                if page.items.isEmpty || start >= page.total { break }
            }
            return LibrarySnapshot(items: all, syncedAt: Date())
        }
        running[id] = task
        defer { running[id] = nil }
        let snapshot = try await task.value
        guard generation == started else { return snapshot }
        snapshots[id] = snapshot
        write(snapshot, file("library", scope, section))
        return snapshot
    }

    public func show(scope: String, key: String) -> ShowPack? {
        let id = scope + "/" + key
        if let hit = packs[id] { return hit }
        let p = read(ShowPack.self, file("show", scope, key))
        packs[id] = p
        return p
    }

    /// Reads a show with all its seasons and episodes from the server and saves it. `open` keeps it in memory too, for a
    /// show on screen.
    @discardableResult
    public func syncShow(_ client: PlexServerClient, scope: String, key: String, open: Bool = true) async throws -> ShowPack {
        let started = generation
        async let show = client.metadata(key)
        async let children = client.children(key)
        async let leaves = client.allLeaves(key)
        let pack = try await ShowPack(show: show, seasons: children.filter { $0.type == "season" }, episodes: leaves)
        guard generation == started else { return pack }
        if open || packs[scope + "/" + key] != nil { packs[scope + "/" + key] = pack }
        write(pack, file("show", scope, key))
        return pack
    }

    /// Saves every show of a library with all its episodes, so any of them opens without a server. Only shows that are new
    /// or changed since they were saved are read, one after another; `may` is asked before each. Returns how many were read.
    @discardableResult
    public func saveShows(_ client: PlexServerClient, scope: String, section: String, shows: [PlexMetadata],
                          may: @Sendable () async -> Bool) async -> Int {
        let started = generation, url = file("saved", scope, section)
        var saved = read([String: String].self, url) ?? [:]
        var count = 0, failures = 0
        for show in shows {
            let state = "\(show.leafCount ?? 0)/\(show.viewedLeafCount ?? 0)/\(show.childCount ?? 0)/\(show.lastViewedAt ?? 0)"
            if saved[show.ratingKey] == state { continue }
            guard await may(), generation == started, !Task.isCancelled else { break }
            do {
                try await syncShow(client, scope: scope, key: show.ratingKey, open: false)
                saved[show.ratingKey] = state
                failures = 0
                count += 1
            } catch {
                // One show can fail on its own; three in a row means the server has gone.
                failures += 1
                if failures == 3 { break }
            }
            if count % 50 == 49, generation == started { write(saved, url) }
        }
        if count > 0, generation == started { write(saved, url) }
        return count
    }

    /// Changes one item everywhere it's saved (marked watched, rated), so every screen agrees at once.
    public func update(scope: String, ratingKey: String, _ change: @Sendable (inout PlexMetadata) -> Void) {
        for (id, var s) in snapshots where id.hasPrefix(scope + "/") {
            guard let i = s.items.firstIndex(where: { $0.ratingKey == ratingKey }) else { continue }
            change(&s.items[i])
            snapshots[id] = s
        }
        for (id, var p) in packs where id.hasPrefix(scope + "/") {
            guard let i = p.episodes.firstIndex(where: { $0.ratingKey == ratingKey }) else { continue }
            change(&p.episodes[i])
            packs[id] = p
        }
    }

    public func removeAll() {
        generation += 1
        for t in running.values { t.cancel() }
        running = [:]; snapshots = [:]; packs = [:]
        for f in (try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? [] {
            try? FileManager.default.removeItem(at: f)
        }
    }
}
