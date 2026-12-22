import Foundation
import SiphonCore

/// "Check everything" and the one-file report, for when something doesn't work.
@MainActor
enum Checkup {
    struct Fix { var label: String; var run: @MainActor (AppModel) -> Void }
    struct Result: Identifiable {
        let id = UUID()
        var title: String
        var ok: Bool
        var detail: String
        var fix: Fix? = nil
    }

    /// In the order Siphon depends on them.
    static let steps: [@MainActor (AppModel) async -> Result] = [network, plex, server, library, downloads, room]

    private static func network(_ app: AppModel) async -> Result {
        let c = app.conditions.current
        return Result(title: c.online ? "This \(Device.model) is online" : "This \(Device.model) has no connection", ok: c.online,
                      detail: c.online ? (c.metered ? "On mobile data or a hotspot." : "On Wi-Fi or a cable.") : "Downloads play and the saved library opens. Everything else waits for a connection.")
    }

    private static func plex(_ app: AppModel) async -> Result {
        guard let token = app.session.token else {
            return Result(title: "Not signed in", ok: false, detail: "Sign in to Plex to see your library.", fix: Fix(label: "Sign in") { $0.showSignIn = true })
        }
        do {
            let a = try await app.session.tv.account(token: token)
            return Result(title: "Plex accepts your sign-in", ok: true, detail: a.hasPlexPass ? "Plex Pass is active." : "No Plex Pass, so downloads are original files.")
        } catch PlexError.unauthorized {
            return Result(title: "Plex wants you to sign in again", ok: false, detail: "The saved sign-in has run out or was removed.", fix: Fix(label: "Sign in again") { $0.showSignIn = true })
        } catch {
            return Result(title: "plex.tv didn't answer", ok: false, detail: "\(error.localizedDescription) At home, your server can still work without it.")
        }
    }

    private static func server(_ app: AppModel) async -> Result {
        guard let s = app.session.server else {
            return Result(title: "No Plex server found", ok: false, detail: "This account has no server of its own and none is shared with it.", fix: Fix(label: "Look again") { $0.session.retry() })
        }
        await app.session.connect()
        if let c = app.session.client {
            return Result(title: "Your server answers", ok: true, detail: "\(s.name), \(ConnectionPicker.isLocal(c.base) ? "over your home network" : "over the internet").")
        }
        return Result(title: "\(s.name) doesn't answer", ok: false,
                      detail: "Tried \(s.connections.count) address\(s.connections.count == 1 ? "" : "es"). Check that the server is on, and for use away from home, that Remote Access is on in its settings.",
                      fix: Fix(label: "Try again") { $0.session.retry() })
    }

    private static func library(_ app: AppModel) async -> Result {
        let n = app.library.lists.values.reduce(0) { $0 + $1.count }
        return Result(title: n > 0 ? "Your library is saved here" : "No library saved yet", ok: n > 0,
                      detail: n > 0 ? "\(n.formatted()) movies and shows open without a connection." : "Open Siphon with a connection to your server and give it a minute.",
                      fix: n > 0 ? nil : Fix(label: "Read it now") { a in Task { await a.library.open(maxAge: 0) } })
    }

    private static func downloads(_ app: AppModel) async -> Result {
        let bad = await app.downloads.preflight(), failed = app.downloads.failed.count, ready = app.downloads.ready.count
        if bad.isEmpty && failed == 0 { return Result(title: ready == 0 ? "No downloads yet" : "Downloads are complete", ok: true, detail: ready == 0 ? "Nothing to check." : "All \(ready) are whole and were checked to play.") }
        return Result(title: "\(bad.count + failed) download\(bad.count + failed == 1 ? "" : "s") need attention", ok: false,
                      detail: (bad.map { "\($0.0.displayTitle): \($0.1)" } + app.downloads.failed.map { "\($0.displayTitle): \($0.error ?? "failed")" }).prefix(5).joined(separator: "\n"),
                      fix: Fix(label: "Open Downloads") { $0.openTab = "downloads" })
    }

    private static func room(_ app: AppModel) async -> Result {
        let free = DiskSpace.available(at: app.downloads.root) ?? 0, keep = app.prefs.storage.keepFreeBytes
        return Result(title: free > keep ? "There's room for downloads" : "Storage is nearly full", ok: free > keep,
                      detail: "\(Format.bytes(free)) free. Siphon always leaves \(Format.bytes(keep)).")
    }

    /// Diagnosis first, then how downloads stand, then the log.
    static func report(_ app: AppModel) async -> URL? {
        var out = ["# Siphon report", "", "Siphon \(Device.appVersion) on \(Device.platform) \(Device.osVersion) (\(Device.model))", ""]
        for step in steps {
            let r = await step(app)
            out.append("- \(r.ok ? "OK" : "PROBLEM"): \(r.title). \(r.detail.replacingOccurrences(of: "\n", with: "; "))")
        }
        let p = app.prefs
        out += ["", "## Settings", "Quality \(p.defaultPreset), player \(p.engine), cellular \(p.allowCellular), charging only \(p.chargingOnly), at once \(p.simultaneousDownloads), limit \(p.storageLimitGB) GB",
                "", "## Downloads"]
        for r in app.downloads.records.prefix(200) {
            out.append("- \(r.displayTitle): \(r.state.rawValue), \(r.presetId), \(r.plan.kind.rawValue), \(r.engine), \(Format.bytes(app.downloads.bytesDone(r))) of \(Format.bytes(r.bytesTotal))\(r.error.map { ", " + $0 } ?? "")\(r.verify.map { ", check: " + $0.detail } ?? "")")
        }
        let log = Log.shared.text()
        let trouble = log.split(separator: "\n").filter { $0.contains(" ERROR ") }.suffix(30)
        out += ["", "## Newest trouble"] + (trouble.isEmpty ? ["None"] : trouble.map(String.init)) + ["", "## Log", log]
        // Server and account names can turn up in messages.
        var text = Log.redact(out.joined(separator: "\n"))
        let names = app.session.servers.map(\.name) + [app.session.account?.username, app.session.account?.title, app.session.account?.email].compactMap { $0 } + app.session.homeUsers.map(\.title)
        for name in names where name.count > 2 { text = text.replacingOccurrences(of: name, with: "•••") }
        let day = Date().formatted(.iso8601.year().month().day())
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("siphon-report-\(day).md")
        do { try text.write(to: url, atomically: true, encoding: .utf8); return url } catch { return nil }
    }
}
