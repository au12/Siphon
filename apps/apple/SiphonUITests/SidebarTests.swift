import XCTest

/// iPad sidebar: every item opens its screen. Runs against the mock Plex server (SIPHON_DEMO), in landscape so the
/// sidebar stays on screen.
final class SidebarTests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = true
        XCUIDevice.shared.orientation = .landscapeLeft
        app = XCUIApplication()
        app.launchEnvironment["SIPHON_DEMO"] = ProcessInfo.processInfo.environment["SIPHON_DEMO"] ?? "http://127.0.0.1:32400"
        app.launch()
    }

    private func sidebarRow(_ title: String) -> XCUIElement {
        app.cells.containing(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
    }

    private func open(_ title: String, file: StaticString = #filePath, line: UInt = #line) {
        let row = sidebarRow(title)
        XCTAssertTrue(row.waitForExistence(timeout: 30), "No sidebar row \(title)", file: file, line: line)
        row.tap()
        let opened = app.navigationBars[title].waitForExistence(timeout: 8)
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "after tapping \(title)"
        shot.lifetime = .keepAlways
        add(shot)
        if !opened { print("SIDEBAR-TEST: tapping \(title) didn't open it. Hierarchy:\n\(app.debugDescription)") }
        XCTAssertTrue(opened, "Tapping \(title) in the sidebar didn't open it", file: file, line: line)
    }

    func testEverySidebarItemOpens() {
        open("Settings")
        open("Downloads")
        open("Search")
        open("Downloads")
        open("Settings")
    }

    /// The same with downloads in progress, when the Downloads row has a badge that keeps changing.
    func testDownloadsOpensWhileDownloading() {
        app.terminate()
        app.launchArguments = ["-demoQueue", "YES"]
        app.launch()
        sleep(12)
        open("Downloads")
        open("Settings")
        open("Downloads")
    }
}
