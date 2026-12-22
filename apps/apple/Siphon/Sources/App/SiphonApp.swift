import SwiftUI
import SiphonCore
#if os(iOS)
import UIKit
import BackgroundTasks
#endif

/// Shared app state: the Plex session, the downloads, settings, and what's playing.
@MainActor
@Observable
final class AppModel {
    /// One per process: a background relaunch for finished transfers starts it before any window exists.
    static let shared = AppModel()

    let prefs = Preferences()
    let session = Session()
    let conditions = ConditionsMonitor()
    let downloads: DownloadManager
    let rules: RuleEngine
    let library: LibraryModel
    private let reporter: ProgressReporter
    var playing: DownloadRecord?
    /// A title playing straight from the server.
    var streaming: StreamRequest?
    var toast: String?
    /// A theme link opened from outside (siphon://theme/…), waiting to be previewed.
    var themeLink: String?
    /// The Watch Together sheet (join someone nearby).
    var showTogether = false
    /// Signing in again over the app, when Plex no longer accepts the saved sign-in.
    var showSignIn = false
    /// A tab to switch to, from a widget, a shortcut or a link ("home", "library", "search", "downloads", "queue").
    var openTab: String?
    /// Titles to download, from a context menu: the quality sheet opens for them.
    var downloadSheet: [PlexMetadata]?
    /// Goes up when watch state changes from a menu, so screens showing it read it again.
    var libraryVersion = 0
    private var started = false

    init() {
        #if os(iOS)
        // The queue's count on its tab is a fact, not an alarm: the theme's accent, not the system's red.
        let look = UITabBarAppearance()
        for item in [look.stackedLayoutAppearance, look.inlineLayoutAppearance, look.compactInlineLayoutAppearance] {
            for state in [item.normal, item.selected] {
                state.badgeBackgroundColor = UIColor(prefs.theme.accent)
                state.badgeTextAttributes = [.foregroundColor: UIColor(prefs.theme.onAccent)]
            }
        }
        UITabBar.appearance().standardAppearance = look
        UITabBarItem.appearance().badgeColor = UIColor(prefs.theme.accent)
        UITabBarItem.appearance().setBadgeTextAttributes([.foregroundColor: UIColor(prefs.theme.onAccent)], for: .normal)
        #endif
        // Library answers kept on the device, so screens open instantly (with or without a connection) and refresh behind.
        PlexCache.store = FileResponseStore(directory: AppFolders.make("responses"))
        downloads = DownloadManager(session: session, prefs: prefs, conditions: conditions)
        rules = RuleEngine(session: session, downloads: downloads, prefs: prefs)
        library = LibraryModel(session: session, downloads: downloads, prefs: prefs, conditions: conditions)
        reporter = ProgressReporter(downloads: downloads)
    }

    func start() async {
        guard !started else { return }
        started = true
        URLCache.shared = URLCache(memoryCapacity: 16 << 20, diskCapacity: 100 << 20)
        Task.detached(priority: .background) { ImageCache.shared.prune(); AppFolders.removeOld() }
        if Demo.server != nil { Log.shared.enabled = true }
        conditions.onChange = { [weak self] in
            guard let self else { return }
            downloads.pump()
            networkChanged()
        }
        session.onConnect = { [weak self] in self?.connected() }
        conditions.start()
        downloads.events = { [weak self] event in self?.handle(event) }
        rules.playingId = { [weak self] in self?.playing?.id }
        // Downloads first: they're what works everywhere. Neither waits for a server.
        await downloads.start()
        await session.start()
        Task { await library.open() }
        keepTrying()
        await rules.start()
        reporter.start()
        Log.info("Siphon \(Device.appVersion) started on \(Device.platform) \(Device.osVersion)")
        if Demo.queue { await Demo.queueSamples(self) }
        if Demo.rule { await Demo.keepShow(self) }
        if await waitForConnection() {
            await rules.refresh(force: true, reason: "launch")
            await downloads.repairExtras()
            await TrackerSync.shared.flush()
        } else {
            await rules.tidyOffline()
        }
    }

    /// True once a server answers, waiting up to `seconds`.
    func waitForConnection(seconds: Int = 20) async -> Bool {
        for _ in 0..<(seconds * 2) where session.client == nil { try? await Task.sleep(nanoseconds: 500_000_000) }
        return session.client != nil
    }

    /// A server answered: bring what's saved up to date, most useful first.
    private func connected() {
        Task {
            await library.loadHome()
            await library.open(maxAge: 300)
            await library.keepShows()
            library.saveArtwork()
            await library.saveShows()
        }
    }

    private var lastNetwork: DeviceConditions?
    private func networkChanged() {
        let now = conditions.current
        defer { lastNetwork = now }
        guard let last = lastNetwork, last.online != now.online || last.metered != now.metered else { return }
        // Home to away, or signal gone: find out now which address works, if any.
        Task { try? await Task.sleep(nanoseconds: 500_000_000); await session.connect() }
    }

    /// While the app is open without a connection, tries the server again every 20 seconds.
    private func keepTrying() {
        Task { [weak self] in
            while true {
                try? await Task.sleep(nanoseconds: 20_000_000_000)
                guard let self else { return }
                guard downloads.appActive, session.phase == .signedIn, !session.isOnline, conditions.current.online else { continue }
                if session.servers.isEmpty { await session.refresh(force: true) } else { await session.connect() }
            }
        }
    }

    func signOut() {
        session.signOut()
        PlayQueue.shared.clear()
        Task { await library.signedOut() }
    }

    private func handle(_ event: DownloadEvent) {
        Notifier.post(event, appActive: downloads.appActive, enabled: prefs.notify)
        if case .ready(let r) = event, r.type == "episode" { Task { await library.keepShows() } }
        if case .watched(let r) = event, r.ruleId != nil || rules.rule(serverId: r.serverId, showKey: r.showRatingKey ?? "") != nil {
            Task { await rules.refresh(force: true, reason: "\(r.displayTitle) \(r.watched ? "watched" : "unwatched")") }
        }
    }

    /// Background refresh and processing: sync watch state, check keep-downloaded rules, let downloads move.
    func backgroundWork() async {
        await start()
        downloads.pump()
        if await waitForConnection(seconds: 10) {
            await downloads.syncWatchState()
            await rules.refresh(force: true, reason: "background")
        }
        try? await Task.sleep(nanoseconds: 8_000_000_000)
    }

    func show(_ message: String) {
        toast = message
        Task {
            try? await Task.sleep(nanoseconds: 2_600_000_000)
            if toast == message { toast = nil }
        }
    }
}

/// Hooks for screenshots and end-to-end runs against mock/server.py, used only when SIPHON_DEMO is set.
enum Demo {
    static var server: URL? { ProcessInfo.processInfo.environment["SIPHON_DEMO"].flatMap(URL.init(string:)) }
    static var screen: String? { UserDefaults.standard.string(forKey: "screen") }
    static var queue: Bool { server != nil && UserDefaults.standard.bool(forKey: "demoQueue") }
    static var rule: Bool { server != nil && UserDefaults.standard.bool(forKey: "demoRule") }

    /// Keeps the next three unwatched episodes of a mock show downloaded, then marks the first one watched once it's
    /// ready, so the run shows a rule adding, removing and adding the next episode.
    @MainActor static func keepShow(_ app: AppModel) async {
        guard await app.waitForConnection(), let client = app.session.client, let server = app.session.server,
              let shows = try? await client.items(section: "2", start: 0, size: 20).items,
              let show = shows.first(where: { $0.title == "Kitchen Physics" }) else {
            Log.error("Demo: no show to keep")
            return
        }
        if app.rules.rule(serverId: server.id, showKey: show.ratingKey) == nil {
            await app.rules.save(KeepRule(serverId: server.id, serverName: server.name, ratingKey: show.ratingKey, title: show.title,
                                          thumb: show.thumb, limit: 3, presetId: "original", removeWatched: .now))
        }
        guard UserDefaults.standard.bool(forKey: "demoWatch") else { return }
        // With demoTrackers, wait for the trackers to connect so the watch below reaches them.
        if UserDefaults.standard.bool(forKey: "demoTrackers") {
            for _ in 0..<30 where !TrackerSync.shared.connected(.mal) { try? await Task.sleep(nanoseconds: 500_000_000) }
        }
        for _ in 0..<120 {
            if let first = app.downloads.records.filter({ $0.ruleId != nil && $0.state == .ready && !$0.watched })
                .min(by: { ($0.seasonIndex ?? 0, $0.episodeIndex ?? 0) < ($1.seasonIndex ?? 0, $1.episodeIndex ?? 0) }) {
                Log.info("Demo: marking \(first.displayTitle) watched")
                app.downloads.setWatched(first.id, true)
                return
            }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
        }
    }

    /// Queues a few downloads with different qualities so the Downloads screen has something in every state.
    @MainActor static func queueSamples(_ app: AppModel) async {
        for _ in 0..<40 where app.session.client == nil { try? await Task.sleep(nanoseconds: 500_000_000) }
        guard let client = app.session.client, let server = app.session.server,
              let movies = try? await client.items(section: "1", start: 0, size: 20).items else {
            Log.error("Demo: no connection to queue samples")
            return
        }
        let caps = DeviceProfile.current()
        for (title, preset) in [("Field Notes", "original"), ("Low Tide Radio", "original"), ("The Quiet Meridian", "720"), ("Northbound", "1080"), ("Paper Comets", "480")] {
            guard let m = movies.first(where: { $0.title == title }), let full = try? await client.metadata(m.ratingKey),
                  let source = full.sourceMedia(mediaIndex: full.bestMediaIndex) else { continue }
            let plan = Planner.plan(source, presetId: preset, caps: caps, server: app.session.serverCaps, policy: app.prefs.policy)
            if let plan { await app.downloads.add(item: full, presetId: preset, plan: plan, source: source, mediaIndex: full.bestMediaIndex, server: server) }
        }
    }
}

#if os(iOS)
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        _ = TransferService.shared.session
        Task { await AppModel.shared.start() }
        for id in ["com.au12.siphon.refresh", "com.au12.siphon.verify"] {
            BGTaskScheduler.shared.register(forTaskWithIdentifier: id, using: nil) { task in
                // Sync watch state, check keep-downloaded rules and let downloads move (charging-only ones too).
                let work = Task { @MainActor in
                    await AppModel.shared.backgroundWork()
                    if !Task.isCancelled { task.setTaskCompleted(success: true) }
                }
                task.expirationHandler = { work.cancel(); task.setTaskCompleted(success: false) }
                if id == "com.au12.siphon.refresh" { AppDelegate.scheduleRefresh() }
            }
        }
        return true
    }

    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String, completionHandler: @escaping () -> Void) {
        guard identifier == TransferService.identifier else { completionHandler(); return }
        TransferService.shared.backgroundCompletion = completionHandler
        _ = TransferService.shared.session
    }

    static func scheduleRefresh() {
        let request = BGAppRefreshTaskRequest(identifier: "com.au12.siphon.refresh")
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }

    /// Wakes Siphon once the device is charging and online: charging-only downloads start then.
    static func scheduleChargingWork() {
        let request = BGProcessingTaskRequest(identifier: "com.au12.siphon.verify")
        request.requiresExternalPower = true
        request.requiresNetworkConnectivity = true
        try? BGTaskScheduler.shared.submit(request)
    }
}
#endif

@main
struct SiphonApp: App {
    #if os(iOS)
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    #endif
    @State private var model = AppModel.shared
    @Environment(\.scenePhase) private var phase

    init() {
        #if os(iOS)
        SiphonFont.styleNavigationBars()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .environment(model.session)
                .environment(model.downloads)
                .environment(model.prefs)
                .environment(model.library)
                .environment(\.theme, model.prefs.theme)
                .tint(model.prefs.theme.accent)
                .font(.ui(.body))
                .preferredColorScheme(model.prefs.theme.colorScheme)
                .task { await model.start() }
                .onChange(of: phase) { _, newPhase in
                    switch newPhase {
                    case .active:
                        model.downloads.appDidBecomeActive()
                        Task {
                            await model.session.refresh()
                            await model.library.loadHome()
                            await model.library.open(maxAge: 600)
                            await model.rules.refresh(reason: "app opened")
                        }
                    case .background:
                        model.downloads.appDidEnterBackground()
                        #if os(iOS)
                        if !model.rules.rules.isEmpty || model.downloads.active.contains(where: { $0.state == .converting || $0.state == .waitingForServer }) {
                            AppDelegate.scheduleRefresh()
                        }
                        if model.downloads.holds.values.contains(.charging) || model.downloads.records.contains(where: { $0.state == .verifying }) {
                            AppDelegate.scheduleChargingWork()
                        }
                        #endif
                    default:
                        break
                    }
                }
        }
        #if os(macOS)
        .defaultSize(width: 1180, height: 780)
        .windowToolbarStyle(.unified)
        .commands {
            CommandGroup(replacing: .newItem) {}
        }
        #endif
    }
}
