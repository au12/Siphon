#if os(iOS)
import ActivityKit
import Foundation

/// The Lock Screen and Dynamic Island download progress. Shared by the app and the SiphonWidgets extension.
struct DownloadActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        /// The download's title, or "3 downloads".
        var title: String
        /// "1.2 GB of 3.4 GB", "Converting on Home · 45 %", "Waiting for Wi-Fi".
        var detail: String
        /// 0…1, or -1 when there is no meaningful fraction (waiting for the server).
        var fraction: Double
        var count: Int
        /// Everything finished: the final state shown before the activity goes away.
        var done: Bool
    }
}
#endif
