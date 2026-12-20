import Foundation

/// What the Home Screen widgets show, written by the app into the shared App Group container. The widget extension
/// can't read the app's own files, so the app copies a small poster for each item next to this JSON.
struct WidgetSnapshot: Codable, Equatable {
    struct Item: Codable, Equatable, Identifiable {
        var id: String
        var title: String
        var subtitle: String?
        /// How far into it the person is, 0 to 1 (0 for not started).
        var progress: Double
        /// A poster file in the shared container's widget folder.
        var poster: String?
    }

    /// In progress first (most recently played), then unwatched ready downloads (newest first).
    var items: [Item] = []
    var readyCount = 0
    var downloadingCount = 0
    /// Of everything downloading, how much has arrived (0 to 1), or nil when nothing is downloading.
    var downloadingFraction: Double?
    var updatedAt = Date()

    static let appGroup = "group.com.au12.siphon"

    static var folder: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup)?.appendingPathComponent("widget", isDirectory: true)
    }

    static func load() -> WidgetSnapshot? {
        guard let url = folder?.appendingPathComponent("snapshot.json"), let data = try? Data(contentsOf: url) else { return nil }
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return try? d.decode(WidgetSnapshot.self, from: data)
    }

    func posterURL(_ item: Item) -> URL? { item.poster.flatMap { Self.folder?.appendingPathComponent($0) } }

    /// A made-up snapshot for the widget gallery.
    static let placeholder = WidgetSnapshot(items: [
        Item(id: "a", title: "Northbound", subtitle: "Movie", progress: 0.4),
        Item(id: "b", title: "Kitchen Physics", subtitle: "S1 · E3", progress: 0),
        Item(id: "c", title: "Low Tide Radio", subtitle: "Movie", progress: 0),
    ], readyCount: 7, downloadingCount: 2, downloadingFraction: 0.62)
}
