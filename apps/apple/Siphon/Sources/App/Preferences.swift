import SwiftUI
import Observation
import SiphonCore

/// Settings people change, stored in UserDefaults. Every theme and option is free.
@Observable
final class Preferences {
    private let d = UserDefaults.standard

    var defaultPreset: String { didSet { d.set(defaultPreset, forKey: "defaultPreset") } }
    var allowCellular: Bool { didSet { d.set(allowCellular, forKey: "allowCellular") } }
    var simultaneousDownloads: Int { didSet { d.set(simultaneousDownloads, forKey: "simultaneousDownloads") } }
    /// "auto", "mpv" or "native".
    var engine: String { didSet { d.set(engine, forKey: "engine") } }
    var preferNativeContainer: Bool { didSet { d.set(preferNativeContainer, forKey: "preferNativeContainer") } }
    var avoidSoftwareDecode: Bool { didSet { d.set(avoidSoftwareDecode, forKey: "avoidSoftwareDecode") } }
    var autoplayNext: Bool { didSet { d.set(autoplayNext, forKey: "autoplayNext") } }
    var showSkipButtons: Bool { didSet { d.set(showSkipButtons, forKey: "showSkipButtons") } }
    var subtitleScale: Double { didSet { d.set(subtitleScale, forKey: "subtitleScale") } }
    var themeId: String { didSet { d.set(themeId, forKey: "themeId") } }
    /// A custom accent colour as hex, or empty for the theme's own.
    var accentHex: String { didSet { d.set(accentHex, forKey: "accentHex") } }
    var debugLog: Bool { didSet { d.set(debugLog, forKey: "debugLog"); Log.shared.enabled = debugLog } }

    init() {
        d.register(defaults: ["defaultPreset": "original", "allowCellular": false, "simultaneousDownloads": 2, "engine": "auto",
                              "preferNativeContainer": false, "avoidSoftwareDecode": false, "autoplayNext": true,
                              "showSkipButtons": true, "subtitleScale": 1.0, "themeId": "forest", "accentHex": "", "debugLog": false])
        defaultPreset = d.string(forKey: "defaultPreset") ?? "original"
        allowCellular = d.bool(forKey: "allowCellular")
        simultaneousDownloads = min(4, max(1, d.integer(forKey: "simultaneousDownloads")))
        engine = d.string(forKey: "engine") ?? "auto"
        preferNativeContainer = d.bool(forKey: "preferNativeContainer")
        avoidSoftwareDecode = d.bool(forKey: "avoidSoftwareDecode")
        autoplayNext = d.bool(forKey: "autoplayNext")
        showSkipButtons = d.bool(forKey: "showSkipButtons")
        subtitleScale = d.double(forKey: "subtitleScale")
        themeId = d.string(forKey: "themeId") ?? "forest"
        accentHex = d.string(forKey: "accentHex") ?? ""
        debugLog = d.bool(forKey: "debugLog")
        Log.shared.enabled = debugLog
    }

    var policy: PlaybackPolicy {
        PlaybackPolicy(avoidSoftwareDecode: avoidSoftwareDecode, preferNativeContainer: preferNativeContainer, engine: engine)
    }

    var theme: Theme {
        var t = Theme.named(themeId)
        if let c = Color(hex: accentHex) { t = t.withAccent(c) }
        return t
    }
}

/// A plain-text log people can switch on in Settings and send as one file. Nothing leaves the device unless they share it.
final class Log: @unchecked Sendable {
    static let shared = Log()
    var enabled = false
    private let queue = DispatchQueue(label: "siphon.log")
    private var recent: [String] = []
    private let formatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd HH:mm:ss.SSS"
        f.locale = Locale(identifier: "en_US_POSIX")
        return f
    }()

    var fileURL: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Logs")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("siphon-log.txt")
    }

    static func info(_ message: @autoclosure () -> String) { shared.write("INFO", message()) }
    static func error(_ message: @autoclosure () -> String) { shared.write("ERROR", message()) }

    private func write(_ level: String, _ message: String) {
        let line = "\(formatter.string(from: Date())) \(level) \(Self.redact(message))"
        queue.async {
            self.recent.append(line)
            if self.recent.count > 400 { self.recent.removeFirst(self.recent.count - 400) }
            guard self.enabled else { return }
            let url = self.fileURL
            let data = Data((line + "\n").utf8)
            if let h = try? FileHandle(forWritingTo: url) {
                defer { try? h.close() }
                if let size = try? h.seekToEnd(), size > 4_000_000 {
                    try? h.truncate(atOffset: 0)
                }
                try? h.write(contentsOf: data)
            } else {
                try? data.write(to: url)
            }
        }
    }

    /// The log file with a header describing the device, ready to share.
    func export() -> URL {
        var text = "Siphon \(Device.appVersion) on \(Device.platform) \(Device.osVersion) (\(Device.model))\n\n"
        queue.sync {
            if let saved = try? String(contentsOf: fileURL, encoding: .utf8), !saved.isEmpty { text += saved } else { text += recent.joined(separator: "\n") }
        }
        let out = FileManager.default.temporaryDirectory.appendingPathComponent("Siphon log.txt")
        try? text.write(to: out, atomically: true, encoding: .utf8)
        return out
    }

    func clear() {
        queue.sync {
            recent = []
            try? FileManager.default.removeItem(at: fileURL)
        }
    }

    /// Tokens never reach the log.
    static func redact(_ s: String) -> String {
        guard let regex = try? NSRegularExpression(pattern: "(X-Plex-Token=|token=|\"authToken\":\")[A-Za-z0-9_\\-]+", options: [.caseInsensitive]) else { return s }
        return regex.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: "$1•••")
    }
}
