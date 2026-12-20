import Foundation
import UserNotifications
import SiphonCore

/// Local notifications when a download is ready or needs attention, while Siphon isn't on screen.
@MainActor
enum Notifier {
    private static var asked = false

    /// Asks once, the first time it could matter (a download queued, or the setting turned on).
    static func requestIfNeeded() {
        // Screenshot runs never ask: the system prompt would cover the app.
        guard !asked, Demo.server == nil else { return }
        asked = true
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { granted, _ in
            Log.info("Notifications \(granted ? "allowed" : "not allowed")")
        }
    }

    static func post(_ event: DownloadEvent, appActive: Bool, enabled: Bool) {
        guard enabled, !appActive else { return }
        let content = UNMutableNotificationContent()
        content.threadIdentifier = "siphon.downloads"
        switch event {
        case .ready(let r):
            content.title = "Ready to watch"
            content.body = "\(r.displayTitle) is downloaded and checked to play."
        case .failed(let r):
            content.title = "A download needs attention"
            content.body = "\(r.displayTitle): \(r.error ?? "it stopped.")"
            content.sound = .default
        case .watched:
            return
        }
        let request = UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request)
    }
}
