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
    let downloads: DownloadManager
    var playing: DownloadRecord?
    var toast: String?
    private var started = false

    init() {
        downloads = DownloadManager(session: session, prefs: prefs)
    }

    func start() async {
        guard !started else { return }
        started = true
        URLCache.shared = URLCache(memoryCapacity: 16 << 20, diskCapacity: 100 << 20)
        if Demo.server != nil { Log.shared.enabled = true }
        await session.start()
        await downloads.start()
        Log.info("Siphon \(Device.appVersion) started on \(Device.platform) \(Device.osVersion)")
        if Demo.queue { await Demo.queueSamples(self) }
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
        BGTaskScheduler.shared.register(forTaskWithIdentifier: "com.au12.siphon.refresh", using: nil) { task in
            // Waking the app is enough: the download manager polls conversions and queues transfers when it runs.
            task.expirationHandler = { task.setTaskCompleted(success: false) }
            DispatchQueue.main.asyncAfter(deadline: .now() + 20) { task.setTaskCompleted(success: true) }
            AppDelegate.scheduleRefresh()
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
}
#endif

@main
struct SiphonApp: App {
    #if os(iOS)
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    #endif
    @State private var model = AppModel.shared
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .environment(model.session)
                .environment(model.downloads)
                .environment(model.prefs)
                .environment(\.theme, model.prefs.theme)
                .tint(model.prefs.theme.accent)
                .preferredColorScheme(model.prefs.theme.colorScheme)
                .task { await model.start() }
                .onChange(of: phase) { _, newPhase in
                    switch newPhase {
                    case .active:
                        model.downloads.appDidBecomeActive()
                        Task { await model.session.refresh() }
                    case .background:
                        model.downloads.appDidEnterBackground()
                        #if os(iOS)
                        if model.downloads.active.contains(where: { $0.state == .converting || $0.state == .waitingForServer }) {
                            AppDelegate.scheduleRefresh()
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
