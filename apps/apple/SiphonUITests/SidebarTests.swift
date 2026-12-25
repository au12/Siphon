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
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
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

final class PlayerTests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = true
        XCUIDevice.shared.orientation = .landscapeLeft
        app = XCUIApplication()
        app.launchEnvironment["SIPHON_DEMO"] = ProcessInfo.processInfo.environment["SIPHON_DEMO"] ?? "http://127.0.0.1:32400"
    }

    private func attach(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    /// Fraction of sample points across the middle band of the screen that aren't black: the mock video is colour bars.
    private func coverage() -> Double {
        guard let image = XCUIScreen.main.screenshot().image.cgImage else { return 0 }
        let w = image.width, h = image.height
        guard let data = image.dataProvider?.data, let bytes = CFDataGetBytePtr(data) else { return 0 }
        let bpp = image.bitsPerPixel / 8, row = image.bytesPerRow
        var lit = 0, total = 0
        for yf in stride(from: 0.4, through: 0.6, by: 0.05) {
            for xf in stride(from: 0.05, through: 0.95, by: 0.05) {
                let x = Int(Double(w) * xf), y = Int(Double(h) * yf)
                let p = bytes + y * row + x * bpp
                if Int(p[0]) + Int(p[1]) + Int(p[2]) > 120 { lit += 1 }
                total += 1
            }
        }
        return Double(lit) / Double(total)
    }

    private func clock(_ text: String) -> Double {
        let parts = text.split(separator: ":").compactMap { Double($0) }
        return parts.reduce(0) { $0 * 60 + $1 }
    }

    private func prepareDownloads() {
        app.launchArguments = ["-demoQueue", "YES", "-screen", "downloads"]
        app.launch()
        sleep(100)
        app.terminate()
    }

    private func check(engine: String) {
        // Start playing in portrait, then turn to landscape mid-play: the case that used to leave the picture at
        // its portrait size. The app log shows the picture's frame after each change ("Player: view …").
        XCUIDevice.shared.orientation = .portrait
        app.launchArguments = ["-demoPlay", engine]
        app.launch()
        sleep(14)
        XCUIDevice.shared.orientation = .landscapeLeft
        sleep(4)
        attach("\(engine) in landscape")
        let lit = coverage()
        print("PLAYER-TEST: \(engine) landscape coverage \(lit)")
        XCTAssertGreaterThan(lit, 0.8, "\(engine): the picture doesn't fill the screen in landscape (\(Int(lit * 100)) % of the middle band lit)")

        // Scrub: show the controls, drag the timeline to 30 %, read where it ended up.
        // A paused player (one whose clip already ended) is already showing its controls, and a tap would hide them.
        let timeline = app.sliders["player-timeline"]
        if !timeline.exists { app.tap() }
        XCTAssertTrue(timeline.waitForExistence(timeout: 5), "\(engine): no timeline")
        sleep(1)
        // Aim at the thumb's centre, which sits its radius (about 14 pt) in from the track's ends. At the end of a clip
        // the track's last point is past the thumb and a press there misses it.
        let w = Double(timeline.frame.width), r = 14.0
        let dx = w > 2 * r ? (r + Double(timeline.normalizedSliderPosition) * (w - 2 * r)) / w : 0.5
        let from = timeline.coordinate(withNormalizedOffset: CGVector(dx: dx, dy: 0.5))
        let to = timeline.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.5))
        from.press(forDuration: 0.4, thenDragTo: to)
        sleep(1)
        attach("\(engine) after scrubbing to 30 %")
        let elapsed = app.staticTexts["player-elapsed"]
        if !elapsed.exists { app.tap() }
        let value = clock(elapsed.label)
        let total = Double(timeline.value as? String ?? "") ?? 0
        print("PLAYER-TEST: \(engine) after scrubbing to 30 %: elapsed \(elapsed.label), slider \(timeline.normalizedSliderPosition)")
        XCTAssertTrue(timeline.normalizedSliderPosition > 0.15 && timeline.normalizedSliderPosition < 0.5,
                      "\(engine): dragged the timeline to 30 % but it ended at \(Int(timeline.normalizedSliderPosition * 100)) % (\(elapsed.label))")
        _ = (value, total)
        app.terminate()
    }

    func testLandscapeAndScrubbing() {
        prepareDownloads()
        check(engine: "native")
        check(engine: "mpv")
    }
}

/// Native sign-in against the mock server: a wrong password says so, two-step verification asks for the code, and
/// the right details go straight to the library. (The mock's demo password, not a real account.)
final class SignInTests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .landscapeLeft
        app = XCUIApplication()
        app.launchEnvironment["SIPHON_DEMO"] = ProcessInfo.processInfo.environment["SIPHON_DEMO"] ?? "http://127.0.0.1:32400"
        app.launchArguments = ["-demoSignInForm", "YES"]
        app.launch()
    }

    private func type(_ id: String, _ text: String) {
        let field = app.descendants(matching: .any).matching(identifier: id).firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 15), "no field \(id)")
        field.tap()
        // A slow simulator can miss the first tap while the last sign-in is still answering, and typing with nothing
        // focused ends the test.
        for _ in 0..<4 where !(field.value(forKey: "hasKeyboardFocus") as? Bool ?? true) { sleep(1); field.tap() }
        if !(field.value(forKey: "hasKeyboardFocus") as? Bool ?? true) {
            let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            shot.name = "no keyboard in \(id)"
            shot.lifetime = .keepAlways
            add(shot)
            print("TOUR-TEST: no keyboard in \(id). Hierarchy:\n\(app.debugDescription)")
        }
        if let current = field.value as? String, !current.isEmpty, !current.hasPrefix("Email"), current != "Password" {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: current.count))
        }
        field.typeText(text)
    }

    private var shownPassword: String? {
        app.descendants(matching: .any).matching(identifier: "signin-password").firstMatch.value as? String
    }

    func testWrongPasswordThenTwoStepThenSignedIn() {
        type("signin-login", "twostep")
        type("signin-password", "wrong")
        app.buttons["signin-submit"].tap()
        let refused = app.staticTexts["That email, username or password isn't right."].waitForExistence(timeout: 30)
        if !refused { print("TOUR-TEST: no answer to a wrong password. Hierarchy:\n\(app.debugDescription)") }
        XCTAssertTrue(refused)
        // With the password showing, so the test can tell a wrong answer from a key the simulator dropped.
        app.buttons["Show password"].tap()
        for _ in 0..<3 where shownPassword != "siphon-demo" { type("signin-password", "siphon-demo") }
        if shownPassword != "siphon-demo" { print("TOUR-TEST: the password wasn't typed. Hierarchy:\n\(app.debugDescription)") }
        XCTAssertEqual(shownPassword, "siphon-demo", "the password should show as typed")
        app.buttons["signin-submit"].tap()
        let code = app.descendants(matching: .any).matching(identifier: "signin-code").firstMatch
        let asked = code.waitForExistence(timeout: 15)
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = asked ? "52-sign-in-code" : "missing the code field"
        shot.lifetime = .keepAlways
        add(shot)
        XCTAssertTrue(asked, "two-step verification should ask for the code")
        code.tap()
        code.typeText("123456")
        XCTAssertTrue(libraryIsThere(), "after signing in, the library should open")
    }

    /// The same as real life: every answer takes a while, and the library still opens by itself after signing in.
    func testSignInOverASlowConnection() {
        mock("latency?seconds=0.8")
        defer { mock("latency?seconds=0") }
        type("signin-login", "demo")
        type("signin-password", "siphon-demo")
        app.buttons["signin-submit"].tap()
        XCTAssertTrue(libraryIsThere(), "the library should open by itself after a slow sign-in")
    }

    /// A title from the library: the account, the server and its lists have all arrived. A slow Intel runner has taken
    /// 42 s where an Apple silicon one takes 8.
    private func libraryIsThere() -> Bool {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Northbound'")).firstMatch.waitForExistence(timeout: 90)
    }
}
