import XCTest

/// Talks to the mock server's switches, such as /mock/offline.
func mock(_ path: String) {
    let base = ProcessInfo.processInfo.environment["SIPHON_DEMO"] ?? "http://127.0.0.1:32400"
    let done = DispatchSemaphore(value: 0)
    URLSession.shared.dataTask(with: URL(string: "\(base)/mock/\(path)")!) { _, _, _ in done.signal() }.resume()
    _ = done.wait(timeout: .now() + 10)
}

/// A walk through the whole app on iPhone and iPad the way a person would, by tapping: every tab or sidebar item, a
/// show, a movie, a download, the queue, search and every settings page, then the same library with no connection.
/// Every stop leaves a screenshot, which screens.yml publishes.
final class TourTests: XCTestCase {
    private var app: XCUIApplication!
    private var phone: Bool { UIDevice.current.userInterfaceIdiom == .phone }

    override func setUp() {
        continueAfterFailure = true
        mock("online")
        XCUIDevice.shared.orientation = phone ? .portrait : .landscapeLeft
        app = XCUIApplication()
        app.launchEnvironment["SIPHON_DEMO"] = ProcessInfo.processInfo.environment["SIPHON_DEMO"] ?? "http://127.0.0.1:32400"
    }

    override func tearDown() { mock("online") }

    // MARK: Helpers

    private func shot(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func element(_ label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
    }

    private func button(_ label: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
    }

    @discardableResult
    private func see(_ e: XCUIElement, _ what: String, timeout: TimeInterval = 15, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let there = e.waitForExistence(timeout: timeout)
        if !there {
            shot("missing \(what)")
            print("TOUR-TEST: no \(what). Hierarchy:\n\(app.debugDescription)")
        }
        XCTAssertTrue(there, "No \(what)", file: file, line: line)
        return there
    }

    private func tap(_ e: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        guard see(e, what, file: file, line: line) else { return }
        // Something off the end of a scrolling page is brought up first.
        let page = app.windows.firstMatch.frame
        for _ in 0..<4 where !e.isHittable && !page.insetBy(dx: 0, dy: 90).contains(e.frame) { app.swipeUp() }
        if e.isHittable { e.tap(); return }
        // XCTest sometimes calls a plainly visible button unhittable. A finger doesn't ask: touch the spot, and let the
        // next check say whether the app answered.
        print("TOUR-TEST: \(what) is on screen at \(e.frame) but not hittable; touching it there")
        shot("not hittable \(what)")
        e.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
    }

    /// Opens one of the app's places: a tab on iPhone, a sidebar row on iPad.
    private func go(_ place: String, file: StaticString = #filePath, line: UInt = #line) {
        if phone {
            switch place {
            case "Movies", "TV Shows", "Music", "Collections", "Playlists":
                go("Library")
                if !button(place).exists { go("Library") }
                tap(button(place), "\(place) in the Library tab", file: file, line: line)
            case "Settings":
                go("Home")
                tap(app.buttons["Settings and profile"].firstMatch, "the profile button", file: file, line: line)
            default:
                tap(app.tabBars.buttons[place], "the \(place) tab", file: file, line: line)
            }
        } else {
            tap(app.cells.containing(NSPredicate(format: "label BEGINSWITH %@", place)).firstMatch, "\(place) in the sidebar", file: file, line: line)
        }
    }

    /// The way back, by the name of the place it goes to (the first button on iPad is the sidebar's).
    private func back(to place: String) {
        let named = app.navigationBars.buttons[place].firstMatch
        if named.exists { named.tap() } else { app.navigationBars.buttons.element(boundBy: phone ? 0 : 1).tap() }
    }

    /// The Queue button on a page, not the tab or the sidebar row of the same name.
    private func queueButton() -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label == 'Queue'")).allElementsBoundByIndex.first {
            $0.isHittable && $0.frame.minY > 100 && (phone ? $0.frame.maxY < app.frame.height - 90 : $0.frame.minX > 300)
        } ?? button("Queue")
    }

    // MARK: The walk

    func test1OnlineTour() {
        app.launch()
        see(element("Northbound"), "a title on Home", timeout: 40)
        sleep(3)
        shot("01-home")

        go("Movies")
        see(element("Paper Comets"), "a movie in Movies")
        sleep(2)
        shot("02-movies")
        tap(element("Northbound"), "Northbound")
        see(button("Play"), "Play on the movie's page")
        sleep(3)
        shot("03-movie")
        app.swipeUp()
        shot("04-movie-below")

        go("TV Shows")
        see(element("Kitchen Physics"), "a show in TV Shows")
        sleep(1)
        shot("05-tv-shows")
        element("Kitchen Physics").press(forDuration: 1.2)
        see(button("Shuffle"), "Shuffle in a show's long-press menu", timeout: 5)
        shot("06-show-menu")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.6)).tap()
        sleep(1)
        tap(element("Harbor Lights"), "Harbor Lights")
        see(element("1. "), "the first episode")
        sleep(2)
        shot("07-show")
        tap(button("Season 2"), "Season 2")
        sleep(1)
        shot("08-show-season-2")
        tap(button("Download Chapter 1"), "the download button on an episode")
        see(element("Recommended"), "the quality list")
        sleep(2)
        shot("09-quality")
        tap(button("Download · "), "Download on the quality sheet")
        sleep(2)
        shot("10-show-downloading")
        tap(element("2. "), "the second episode")
        see(button("Harbor Lights"), "the link from an episode to its show")
        sleep(2)
        shot("11-episode")

        go("Collections")
        sleep(3)
        shot("12-collections")
        go("Playlists")
        see(element("Road Trip"), "a playlist")
        sleep(1)
        shot("13-playlists")

        go("Search")
        let field = app.searchFields.firstMatch
        tap(field, "the search field")
        field.typeText("light")
        see(element("Harbor Lights"), "a search result")
        sleep(2)
        shot("14-search")
        // The keyboard's search key puts it away; on iPad it covers the lower half of the sidebar.
        field.typeText("\n")
        sleep(1)

        go("Downloads")
        see(element("Harbor Lights"), "the new download in Downloads")
        shot("15-downloads")
    }

    /// The queue fills from a page, shows on its own tab, and is still there after the app has been closed.
    func test2Queue() {
        app.launch()
        go("Movies")
        tap(element("Paper Comets"), "Paper Comets")
        see(button("Play"), "Play on the movie's page")
        tap(queueButton(), "the Queue button on a movie")
        sleep(1)
        shot("20-queue-menu")
        let add = button("Add to queue")
        if add.waitForExistence(timeout: 3) { add.tap() }
        sleep(1)
        go("TV Shows")
        tap(element("Harbor Lights"), "Harbor Lights")
        see(element("1. "), "the show's episodes")
        tap(queueButton(), "the Queue button on a show")
        tap(button("Add season to queue"), "Add season to queue")
        sleep(2)
        go("Queue")
        see(element("Paper Comets"), "the movie in the queue")
        sleep(1)
        shot("21-queue")
        app.terminate()
        app.launch()
        go("Queue")
        see(element("Paper Comets"), "the movie in the queue after a restart")
    }

    func test3Settings() {
        app.launch()
        see(element("Northbound"), "a title on Home", timeout: 40)
        go("Settings")
        see(button("Plex account"), "the settings list")
        sleep(1)
        shot("30-settings")
        for (i, page) in ["Plex account", "Server", "Trackers", "Streaming quality", "Player", "Subtitles", "Downloads", "Storage", "Look", "Help and support", "About"].enumerated() {
            let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@ AND label != %@", page, page)).allElementsBoundByIndex.last
            guard let row else { XCTFail("No \(page) row"); continue }
            for _ in 0..<4 where !row.isHittable { app.swipeUp() }
            row.tap()
            sleep(2)
            shot("3\(i < 9 ? "\(i + 1)" : "9\(i)")-settings-\(page.lowercased().replacingOccurrences(of: " ", with: "-"))")
            back(to: "Settings")
            sleep(1)
        }
    }

    /// No connection at all: the same library, at once, with what isn't on the device greyed out.
    func test4Offline() {
        app.launch()
        see(element("Northbound"), "a title on Home", timeout: 40)
        sleep(20) // The library and its shows are saved in the background; a download from the tour finishes.
        app.terminate()
        mock("offline")
        app.launch()
        see(element("Northbound"), "the saved Home without a connection", timeout: 5)
        shot("40-offline-home-at-once")
        see(element("Offline"), "a line that says it's offline", timeout: 40)
        sleep(1)
        shot("41-offline-home")
        go("Movies")
        see(element("Paper Comets"), "the whole movie library without a connection", timeout: 5)
        sleep(1)
        shot("42-offline-movies")
        go("TV Shows")
        // A show never opened while online, so it can only come from the copy made in the background.
        tap(element("Kitchen Physics"), "Kitchen Physics")
        see(element("1. "), "the show's episodes without a connection", timeout: 5)
        sleep(1)
        shot("43-offline-show-not-downloaded")
        if phone { back(to: "TV Shows") } else { go("TV Shows") } // The sidebar row you are on goes back to its start.
        tap(element("Harbor Lights"), "Harbor Lights")
        see(element("1. "), "the show's episodes without a connection", timeout: 5)
        tap(button("Season 2"), "Season 2")
        sleep(1)
        shot("44-offline-show")
        go("Queue")
        sleep(1)
        shot("45-offline-queue")
        go("Downloads")
        sleep(1)
        shot("46-offline-downloads")
        // The connection comes back by itself.
        mock("online")
        go("Home")
        let gone = NSPredicate(format: "exists == false")
        expectation(for: gone, evaluatedWith: app.staticTexts["Offline"].firstMatch)
        waitForExpectations(timeout: 60)
        shot("47-back-online")
    }

    /// The player's own buttons. The page under it stays in the hierarchy, with a Play button of its own.
    private var playerPlay: XCUIElement { app.buttons.matching(identifier: "play.fill").firstMatch }
    private var playerPause: XCUIElement { app.buttons.matching(identifier: "pause.fill").firstMatch }
    private var playerClose: XCUIElement { app.buttons.matching(NSPredicate(format: "identifier == 'xmark' AND label == 'Close'")).firstMatch }

    /// Shows the player's controls if they have faded, and pauses so that they stay. Faded controls aren't in the
    /// hierarchy at all, and asking whether one is hittable just as it goes fails the test, so this only asks for its place.
    private func pausePlayer(file: StaticString = #filePath, line: UInt = #line) {
        see(app.sliders["player-timeline"], "the player", timeout: 30, file: file, line: line)
        for _ in 0..<6 where !playerPlay.exists {
            touch(playerPause)
            usleep(600_000)
        }
        XCTAssertTrue(playerPlay.exists, "The player doesn't pause", file: file, line: line)
    }

    /// Closes the player, showing its controls first if they have faded.
    private func closePlayer(file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<8 {
            let there = playerClose.exists
            touch(playerClose)
            sleep(1)
            if there, !playerClose.exists { return }
        }
        shot("the player that didn't close")
        print("TOUR-TEST: the player doesn't close. Hierarchy:\n\(app.debugDescription)")
        XCTFail("The player doesn't close", file: file, line: line)
    }

    /// Touches the middle of a control in the player, or the picture when the control has faded.
    private func touch(_ e: XCUIElement) {
        let place = e.exists ? e.frame : .zero
        if place.isEmpty || !place.midX.isFinite {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3)).tap()
        } else {
            app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: place.midX, dy: place.midY)).tap()
        }
    }

    /// Play on a title's page, which says Resume once it has been started.
    private var startButton: XCUIElement { app.buttons.matching(NSPredicate(format: "label == 'Play' OR label == 'Resume'")).firstMatch }

    /// The player: every menu, the chapter list, the lock, and opening and closing it again and again.
    func test5Player() {
        app.launchArguments += ["-demoHoldControls", "YES"] // A slow simulator needs longer for a tap than they stay up.
        app.launch()
        go("Movies")
        tap(element("Field Notes"), "Field Notes") // An mp4 the built-in player streams as it is.
        for _ in 0..<5 {
            tap(startButton, "Play on the movie's page")
            pausePlayer()
            closePlayer()
        }
        tap(startButton, "Play on the movie's page after closing the player five times")
        pausePlayer()
        shot("60-player")
        touch(app.buttons["Chapters"].firstMatch)
        sleep(1)
        shot("60-player-chapters")
        tap(button("The Letter"), "the second chapter")
        sleep(2)
        shot("61-player-chapter")
        XCTAssertEqual(app.staticTexts["player-elapsed"].label, "0:07", "The chapter list doesn't move the picture")
        XCTAssertFalse(app.keyboards.firstMatch.exists, "The on-screen keyboard is over the player")
        touch(app.buttons["Audio and subtitles"].firstMatch)
        sleep(1)
        shot("62-player-tracks")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0.7)).tap()
        sleep(1)
        touch(app.buttons["More"].firstMatch)
        sleep(1)
        shot("63-player-more")
        tap(button("Playback info"), "Playback info")
        sleep(2)
        shot("64-player-info")
        tap(app.buttons["Close playback info"].firstMatch, "the info panel's close button")
        touch(app.buttons["More"].firstMatch)
        tap(button("Lock the controls"), "Lock the controls")
        see(button("Unlock the controls"), "the unlock button")
        shot("65-player-locked")
        tap(button("Unlock the controls"), "the unlock button")
        XCTAssertFalse(app.keyboards.firstMatch.exists, "The on-screen keyboard is over the player after its menus")
        pausePlayer()
        answersTouches("after its menus and the lock")
        answersKeys()
        answersTouches("after a key on a connected keyboard")
        touch(app.buttons["Chapters"].firstMatch)
        sleep(2)
        shot("66-player-menu-after-keys")
        XCTAssertFalse(app.keyboards.firstMatch.exists, "The on-screen keyboard is over the player after a key and a menu")
        tap(button("Crossing"), "the third chapter")
        closePlayer()
        see(startButton, "the movie's page after the player")
    }

    private func openPlayer() {
        app.launchArguments += ["-demoHoldControls", "YES"]
        app.launch()
        go("Movies")
        tap(element("Field Notes"), "Field Notes")
        tap(startButton, "Play on the movie's page")
        pausePlayer()
    }
    func test7CloseAfterChapters() {
        openPlayer()
        print("TOUR-TEST: tree with keys\n\(app.debugDescription)")
        touch(app.buttons["Chapters"].firstMatch); sleep(1)
        tap(button("The Letter"), "the second chapter"); sleep(1)
        closePlayer()
    }
    func test7CloseAfterTracks() {
        openPlayer()
        touch(app.buttons["Audio and subtitles"].firstMatch); sleep(1)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0.7)).tap(); sleep(1)
        closePlayer()
    }
    func test7CloseAfterInfo() {
        openPlayer()
        touch(app.buttons["More"].firstMatch); sleep(1)
        touch(app.buttons.matching(NSPredicate(format: "label == 'Playback info'")).allElementsBoundByIndex.last!); sleep(2)
        touch(app.buttons["Close playback info"].firstMatch); sleep(1)
        closePlayer()
    }
    func test7CloseAfterLock() {
        openPlayer()
        touch(app.buttons["More"].firstMatch); sleep(1)
        tap(button("Lock the controls"), "Lock the controls")
        tap(button("Unlock the controls"), "the unlock button"); sleep(1)
        closePlayer()
    }

    /// The play button, touched twice, plays and pauses.
    private func answersTouches(_ when: String, file: StaticString = #filePath, line: UInt = #line) {
        touch(playerPlay)
        let played = playerPause.waitForExistence(timeout: 15)
        if !played { shot("no answer to a touch"); print("TOUR-TEST: no answer to a touch \(when). Hierarchy:\n\(app.debugDescription)") }
        XCTAssertTrue(played, "The player doesn't answer a touch \(when)", file: file, line: line)
        touch(playerPause)
        XCTAssertTrue(playerPlay.waitForExistence(timeout: 15), "The player doesn't pause at a touch \(when)", file: file, line: line)
    }

    /// K on a connected keyboard plays and pauses.
    private func answersKeys(file: StaticString = #filePath, line: UInt = #line) {
        app.typeKey("k", modifierFlags: [])
        XCTAssertTrue(playerPause.waitForExistence(timeout: 15), "K doesn't play", file: file, line: line)
        app.typeKey("k", modifierFlags: [])
        XCTAssertTrue(playerPlay.waitForExistence(timeout: 15), "K doesn't pause", file: file, line: line)
    }
}
