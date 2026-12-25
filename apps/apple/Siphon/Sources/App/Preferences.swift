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
    /// How the picture sits on screen: fit, fill or stretch (`VideoScaling`).
    var videoScaling: String { didSet { d.set(videoScaling, forKey: "videoScaling") } }
    var showSkipButtons: Bool { didSet { d.set(showSkipButtons, forKey: "showSkipButtons") } }
    /// Skip intros and credits without a tap.
    var autoSkipIntro: Bool { didSet { d.set(autoSkipIntro, forKey: "autoSkipIntro") } }
    var autoSkipCredits: Bool { didSet { d.set(autoSkipCredits, forKey: "autoSkipCredits") } }
    /// How subtitles look on every player (size, colour, edge, position).
    var subtitleStyle: SubtitleStyle { didSet { save(subtitleStyle, "subtitleStyle") } }
    var themeId: String { didSet { d.set(themeId, forKey: "themeId") } }
    /// The theme made in the theme editor; used when `themeId` is "custom".
    var customTheme: ThemePalette? { didSet { save(customTheme, "customTheme") } }
    /// Only download while the device is charging.
    var chargingOnly: Bool { didSet { d.set(chargingOnly, forKey: "chargingOnly") } }
    /// Most Siphon's downloads may take, in GB; 0 is no limit.
    var storageLimitGB: Int { didSet { d.set(storageLimitGB, forKey: "storageLimitGB") } }
    /// Space always left free on the device, in GB.
    var keepFreeGB: Int { didSet { d.set(keepFreeGB, forKey: "keepFreeGB") } }
    /// Remove watched episodes that a keep-downloaded rule added when a new download needs the room.
    var makeRoom: Bool { didSet { d.set(makeRoom, forKey: "makeRoom") } }
    /// Tell me when a download is ready or needs attention.
    var notify: Bool { didSet { d.set(notify, forKey: "notify") } }
    /// "small", "medium" or "large" posters in library grids.
    var posterSize: String { didSet { d.set(posterSize, forKey: "posterSize") } }
    var showContinueWatching: Bool { didSet { d.set(showContinueWatching, forKey: "showContinueWatching") } }
    /// A custom accent colour as hex, or empty for the theme's own.
    var accentHex: String { didSet { d.set(accentHex, forKey: "accentHex") } }
    /// Debug mode: a detailed log on this device, off again by itself after a week.
    var debugLog: Bool {
        didSet {
            d.set(debugLog, forKey: "debugLog")
            d.set(debugLog ? Date().timeIntervalSince1970 : 0, forKey: "debugSince")
            Log.shared.enabled = debugLog
        }
    }
    /// Streaming quality on the home network, away from home, and on mobile data (an id from `Spec.streaming`).
    var streamQualityHome: String { didSet { d.set(streamQualityHome, forKey: "streamQualityHome") } }
    var streamQualityAway: String { didSet { d.set(streamQualityAway, forKey: "streamQualityAway") } }
    var streamQualityCellular: String { didSet { d.set(streamQualityCellular, forKey: "streamQualityCellular") } }
    /// Save the posters of the whole library on Wi-Fi, so it looks complete offline and never waits for a picture.
    var saveArtwork: Bool { didSet { d.set(saveArtwork, forKey: "saveArtwork") } }
    /// Start each episode with the audio and subtitle language last chosen for its show.
    var rememberTracks: Bool { didSet { d.set(rememberTracks, forKey: "rememberTracks") } }

    init() {
        d.register(defaults: ["defaultPreset": "original", "allowCellular": false, "simultaneousDownloads": 2, "engine": "auto",
                              "preferNativeContainer": false, "avoidSoftwareDecode": false, "autoplayNext": true,
                              "showSkipButtons": true, "subtitleScale": 1.0, "themeId": "forest", "accentHex": "", "debugLog": false,
                              "chargingOnly": false, "storageLimitGB": 0, "keepFreeGB": 2, "makeRoom": true, "notify": true,
                              "posterSize": "medium", "showContinueWatching": true, "streamQualityHome": "original",
                              "streamQualityAway": "12m", "streamQualityCellular": "4m", "rememberTracks": true, "saveArtwork": true, "videoScaling": "fit"])
        defaultPreset = d.string(forKey: "defaultPreset") ?? "original"
        allowCellular = d.bool(forKey: "allowCellular")
        simultaneousDownloads = min(4, max(1, d.integer(forKey: "simultaneousDownloads")))
        engine = d.string(forKey: "engine") ?? "auto"
        preferNativeContainer = d.bool(forKey: "preferNativeContainer")
        avoidSoftwareDecode = d.bool(forKey: "avoidSoftwareDecode")
        autoplayNext = d.bool(forKey: "autoplayNext")
        videoScaling = d.string(forKey: "videoScaling") ?? "fit"
        showSkipButtons = d.bool(forKey: "showSkipButtons")
        autoSkipIntro = d.bool(forKey: "autoSkipIntro")
        autoSkipCredits = d.bool(forKey: "autoSkipCredits")
        subtitleStyle = Preferences.load(SubtitleStyle.self, "subtitleStyle", from: d)
            ?? SubtitleStyle(size: Int((d.double(forKey: "subtitleScale") * 100).rounded()))
        themeId = d.string(forKey: "themeId") ?? "forest"
        customTheme = Preferences.load(ThemePalette.self, "customTheme", from: d)
        chargingOnly = d.bool(forKey: "chargingOnly")
        storageLimitGB = max(0, d.integer(forKey: "storageLimitGB"))
        keepFreeGB = max(1, d.integer(forKey: "keepFreeGB"))
        makeRoom = d.bool(forKey: "makeRoom")
        notify = d.bool(forKey: "notify")
        posterSize = d.string(forKey: "posterSize") ?? "medium"
        showContinueWatching = d.bool(forKey: "showContinueWatching")
        accentHex = d.string(forKey: "accentHex") ?? ""
        let since = d.double(forKey: "debugSince")
        debugLog = d.bool(forKey: "debugLog") && (since == 0 || Date().timeIntervalSince1970 - since < 7 * 86_400)
        streamQualityHome = d.string(forKey: "streamQualityHome") ?? "original"
        streamQualityAway = d.string(forKey: "streamQualityAway") ?? "12m"
        streamQualityCellular = d.string(forKey: "streamQualityCellular") ?? "4m"
        rememberTracks = d.bool(forKey: "rememberTracks")
        saveArtwork = d.bool(forKey: "saveArtwork")
        Log.shared.enabled = debugLog
    }

    /// The streaming quality for a kind of network ("lan", "remote" or "cellular").
    func streamQuality(for network: String) -> String {
        switch network {
        case "lan": return streamQualityHome
        case "cellular": return streamQualityCellular
        default: return streamQualityAway
        }
    }

    var policy: PlaybackPolicy {
        PlaybackPolicy(avoidSoftwareDecode: avoidSoftwareDecode, preferNativeContainer: preferNativeContainer, engine: engine)
    }

    var theme: Theme {
        var t = themeId == "custom" ? (customTheme.map(Theme.init(palette:)) ?? .forest) : Theme.named(themeId)
        if let c = Color(hex: accentHex), themeId != "custom" { t = t.withAccent(c) }
        return t
    }

    var conditions: DownloadConditions { DownloadConditions(wifiOnly: !allowCellular, chargingOnly: chargingOnly) }

    var storage: StorageSettings {
        StorageSettings(limitBytes: storageLimitGB > 0 ? Int64(storageLimitGB) * 1_000_000_000 : nil,
                        keepFreeBytes: Int64(keepFreeGB) * 1_000_000_000, makeRoom: makeRoom)
    }

    /// The smallest poster width in library grids.
    var posterWidth: CGFloat {
        let phone = Device.isPhone
        switch posterSize {
        case "small": return phone ? 86 : 112
        case "large": return phone ? 132 : 180
        default: return phone ? 104 : 140
        }
    }

    private func save<T: Encodable>(_ value: T?, _ key: String) {
        if let value, let data = try? JSONEncoder().encode(value) { d.set(data, forKey: key) } else { d.removeObject(forKey: key) }
    }

    private static func load<T: Decodable>(_ type: T.Type, _ key: String, from d: UserDefaults) -> T? {
        d.data(forKey: key).flatMap { try? JSONDecoder().decode(T.self, from: $0) }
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

    /// What's been recorded: the file in debug mode, otherwise the newest lines.
    func text() -> String {
        queue.sync {
            if let saved = try? String(contentsOf: fileURL, encoding: .utf8), !saved.isEmpty { return saved }
            return recent.joined(separator: "\n")
        }
    }

    func clear() {
        queue.sync {
            recent = []
            try? FileManager.default.removeItem(at: fileURL)
        }
    }

    private static let private_: [(NSRegularExpression, String)] = [
        ("(X-Plex-Token=|token=|\"authToken\":\")[A-Za-z0-9_\\-]+", "$1•••"),
        ("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}", "•email•"),
        ("[A-Za-z0-9.\\-]+\\.plex\\.direct", "•server•"),
        ("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b", "•address•"),
    ].compactMap { p, t in (try? NSRegularExpression(pattern: p, options: [.caseInsensitive])).map { ($0, t) } }

    /// Sign-ins, email addresses and server addresses never reach the log.
    static func redact(_ s: String) -> String {
        private_.reduce(s) { text, rule in
            rule.0.stringByReplacingMatches(in: text, range: NSRange(text.startIndex..., in: text), withTemplate: rule.1)
        }
    }
}
