import SwiftUI
import SiphonCore

/// One navigation stack's path, so a context menu (or anything else) can open a screen: "Go to show", "Go to season".
@MainActor
@Observable
final class Router {
    var path = NavigationPath()
    func push<V: Hashable>(_ value: V) { path.append(value) }
}

/// A navigation stack with its own router and every browse screen registered. Recreate it (with `.id`) to start a
/// section again from the top.
struct RoutedStack<Root: View>: View {
    @ViewBuilder var root: () -> Root
    @State private var router = Router()

    var body: some View {
        NavigationStack(path: $router.path) {
            root().withBrowseDestinations()
        }
        .environment(router)
    }
}

/// A show (or one of its seasons) opened by key: from an episode, a download, or a context menu.
struct ShowRoute: Hashable {
    var showKey: String
    var seasonKey: String?
    /// For a download, which knows its season's number but not the season's key.
    var seasonIndex: Int?
}

/// Any library item opened by key (a download's movie or episode page, for example).
struct ItemRoute: Hashable {
    var ratingKey: String
}

/// Loads an item for an `ItemRoute` (saved copy first) and shows its page.
struct ItemRouteView: View {
    var route: ItemRoute
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @State private var item: PlexMetadata?
    @State private var error: String?

    var body: some View {
        Group {
            if let item {
                ItemRouter(item: item)
            } else if let error {
                EmptyState(icon: "exclamationmark.triangle", title: "Couldn't open this", message: error)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .screenBackground(theme)
        .task(id: route) {
            guard let client = session.client else { error = "The server isn't reachable right now."; return }
            if let e = await CacheFirst.load({ try await client.metadata(route.ratingKey) }, apply: { item = $0 }) {
                error = e.localizedDescription
            }
        }
    }
}

/// Loads the show for a `ShowRoute` (from the device first when it's saved) and shows it.
struct ShowRouteView: View {
    var route: ShowRoute
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @State private var show: PlexMetadata?
    @State private var error: String?

    var body: some View {
        Group {
            if let show {
                ShowView(show: show, initialSeason: route.seasonKey, initialSeasonIndex: route.seasonIndex)
            } else if let error {
                EmptyState(icon: "exclamationmark.triangle", title: "Couldn't open the show", message: error)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .screenBackground(theme)
        .task(id: route) {
            guard let client = session.client else { error = "The server isn't reachable right now."; return }
            if let e = await CacheFirst.load({ try await client.metadata(route.showKey) }, apply: { show = $0 }) {
                error = e.localizedDescription
            }
        }
    }
}

/// Library reads, fast: what's saved on the device is shown at once, then what the server says now replaces it.
enum CacheFirst {
    /// Calls `apply` with the saved answer (if any) and then the fresh one. Returns an error only when neither came,
    /// so a screen that showed its saved copy stays quiet when the server can't be reached.
    @MainActor
    @discardableResult
    static func load<T: Sendable>(_ fetch: @escaping @Sendable () async throws -> T, apply: (T) -> Void) async -> Error? {
        var shown = false
        if let saved = try? await PlexCache.$cacheOnly.withValue(true, operation: fetch) {
            apply(saved)
            shown = true
        }
        do {
            let fresh = try await fetch()
            try Task.checkCancellation()
            apply(fresh)
            return nil
        } catch is CancellationError {
            return nil
        } catch {
            return shown ? nil : error
        }
    }

    /// Only what's saved on the device, or nil.
    static func saved<T: Sendable>(_ fetch: @escaping @Sendable () async throws -> T) async -> T? {
        try? await PlexCache.$cacheOnly.withValue(true, operation: fetch)
    }
}

/// Remembers small per-library choices across launches (the tab, sort and filter), keyed by server and library.
enum LibraryMemory {
    static func key(_ section: PlexDirectory, _ name: String) -> String { "library.\(section.uuid ?? section.key).\(name)" }

    static func string(_ section: PlexDirectory, _ name: String, default value: String) -> String {
        UserDefaults.standard.string(forKey: key(section, name)) ?? value
    }

    static func set(_ section: PlexDirectory, _ name: String, _ value: String) {
        UserDefaults.standard.set(value, forKey: key(section, name))
    }
}
