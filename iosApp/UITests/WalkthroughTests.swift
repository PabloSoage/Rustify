// iosApp/UITests/WalkthroughTests.swift
//
// Walks the app in the simulator as a person would, no account signed in: what launching it and looking
// (tools/ios/simulator-check.sh) cannot tell. Every step leaves a screenshot and what the system's
// accessibility tree held, in the folder CHECK_DIR names, since a failure here is read from CI.

import XCTest

final class WalkthroughTests: XCTestCase {
    private let app = XCUIApplication()

    override func setUp() {
        continueAfterFailure = true
        addUIInterruptionMonitor(withDescription: "System Dialogs") { alert in
            if alert.buttons["Allow While Using App"].exists {
                alert.buttons["Allow While Using App"].tap()
                return true
            }
            if alert.buttons["OK"].exists {
                alert.buttons["OK"].tap()
                return true
            }
            if alert.buttons["Allow"].exists {
                alert.buttons["Allow"].tap()
                return true
            }
            return false
        }
    }

    func testWalkthrough() {
        app.launch()
        home()
        travel()
        dj()
        search()
        link()
        localMusic()
        settings()
        ownServer()
        karaoke()
        sounds()
    }

    private func home() {
        step("first-run", shows: "Connect your music", timeout: 60)
        _ = tap("Skip for now")
        step("home", shows: "Connect Spotify", timeout: 20)
    }

    /// 1. Travel: map, Core Location, destination search and OSRM route ETA card.
    private func travel() {
        guard tap("Open menu") else { return }
        guard tap("Travel playlist") else { return }
        acceptPermissionIfPresent()
        step("travel-map", shows: "Search destination or place", timeout: 20)

        guard tap("Search destination or place") else { return }
        app.typeText("Santiago de Compostela\n")

        let suggestion = element("Santiago de Compostela")
        XCTContext.runActivity(named: "Travel Destination and Route") { activity in
            if suggestion.waitForExistence(timeout: 15) {
                suggestion.tap()
                let eta = element("ETA")
                if eta.waitForExistence(timeout: 20) {
                    record("travel-route")
                } else {
                    activity.add(XCTAttachment(string: "OSRM routing did not return an ETA card within 20s (possible runner network limit)"))
                    record("travel-route-timeout")
                }
            } else {
                activity.add(XCTAttachment(string: "Nominatim/Photon autocomplete returned no suggestions for Santiago de Compostela (possible runner network limit)"))
                record("travel-search-timeout")
            }
        }
        guard back() else { return }
    }

    /// 3. DJ: verify the DJ screen opens and the microphone button is present.
    private func dj() {
        guard tap("Open menu") else { return }
        guard tap("DJ") else { return }
        acceptPermissionIfPresent()
        step("dj", shows: "Talk to the DJ", timeout: 20)
        guard back() else { return }
    }

    private func search() {
        guard tap("Search") else { return }
        step("search", shows: "What do you want to listen to?")
        guard tap("What do you want to listen to?") else { return }
        app.typeText("Around the World Daft Punk\n")
        step("search-results", shows: "Around the World", timeout: 30)
        guard tap("Around the World") else { return }
        // What it plays is read in app.log and on these: a runner's address may be refused the audio.
        sleep(20)
        record("search-playing")
    }

    /// iOS asks before a link opens an app, even the one in front. Nothing else here can answer it.
    private func link() {
        guard #available(iOS 16.4, *) else { return }
        XCUIDevice.shared.system.open(URL(string: "rustify://track/4uLU6hMCjMI75M1A2tKUQC")!)
        let open = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"]
        if open.waitForExistence(timeout: 10) { open.tap() }
        sleep(15)
        record("link")
        // iOS has no back button of its own: a screen with no arrow of its own, an error's too, is a trap.
        _ = back()
        // In the simulator a tap sometimes goes unanswered (seen here and on Search's result).
        if !element("Library").waitForExistence(timeout: 5) { _ = back() }
        record("link-back")
    }

    /// The file simulator-check.sh left in the app's Documents, which local music holds by default.
    private func localMusic() {
        guard openLibrary() else { return }
        record("library")
        guard tap("Local Music") else { return }
        step("local-music", shows: "Walkthrough Ñandú", timeout: 30)
        guard tap("Walkthrough Ñandú") else { return }
        // The mini player's button says what pressing it would do: Pause is the engine playing.
        step("local-playing", shows: "Pause", timeout: 20)
        sleep(8)
        record("local-after-8s")
        guard tap("Pause") else { return }
        gone("local-paused", "Pause")
        // Resume playing so the engine's tap continues to stream audio buffers for Audio Lab
        let play = app.buttons.matching(NSPredicate(format: "label == %@", "Play")).firstMatch
        if play.waitForExistence(timeout: 5) {
            play.tap()
            step("local-resumed", shows: "Pause", timeout: 10)
        }
    }

    private func settings() {
        guard tap("Home"), tap("Open menu"), tap("Settings") else { return }
        step("settings", shows: "Search settings")
        guard tap("Downloads and storage") else { return }
        // The engine has no audio cache here, so nothing offers to clear one; the images are real.
        guard scrollTo(element("Clear images")) else { return }
        record("settings-storage")
        XCTAssertFalse(element("Clear audio").exists, "no audio cache to clear on iOS")
        // The menu is longer than the screen, and what is off it is not in the tree.
        guard back(), scrollTo(element("Advanced")), tap("Advanced") else { return }
        // A touch while the list is still settling after the scroll does nothing.
        if !element("Audio lab").waitForExistence(timeout: 10) {
            guard tap("Advanced") else { return }
        }
        step("settings-advanced", shows: "Audio lab")
        audioLab()
        guard scrollTo(element("View logs")), tap("View logs") else { return }
        // The button is gone with the screen it was on; what the viewer holds is read on the screenshot.
        gone("logs", "View logs")
    }

    /// 2. Audio Lab: with local track playing, verify it does not show "play something".
    private func audioLab() {
        guard tap("Audio lab") else { return }
        sleep(4)
        XCTAssertFalse(element("Play something to see it here.").exists, "Audio lab should receive audio from the running engine")
        record("audio-lab")
        guard back() else { return }
    }

    /// Sets up the server own-server.py is, as a person would, then plays from it and downloads from it.
    /// That the bytes came from there is for simulator-check.sh to read, in the server's log.
    private func ownServer() {
        // The menu is where it was left, down at Advanced.
        guard back(), back(), scrollTo(element("Music sources"), up: true), tap("Music sources") else { return }
        guard scrollTo(element("Own music server")), tap("Own music server") else { return }
        guard fill("Server address", "http://127.0.0.1:8765"), fill("User", "walkthrough") else { return }
        guard scrollTo(element("Save and test")) else { return }
        element("Save and test").tap()
        step("own-server", shows: "Connected: walkthrough 1", timeout: 20)

        guard back(), back(), tap("Home"), tap("Search") else { return }
        if !element("Around the World").waitForExistence(timeout: 5) {
            guard tap("What do you want to listen to?") else { return }
            app.typeText("Around the World Daft Punk\n")
        }
        // Coming back to Search, the row is there before the screen takes touches: a tap then does nothing.
        sleep(3)
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS[c] %@", "Around the World")).firstMatch
        for i in 0..<4 where !element("Pause").waitForExistence(timeout: 5) {
            if i > 0 { record("own-server-tap-again") }
            row.tap()
        }
        step("own-server-playing", shows: "Pause", timeout: 30)
        // Long enough for the engine to want its second range.
        sleep(25)
        record("own-server-after-25s")
        guard tap("Pause") else { return }
        // The simulator loses a tap now and then (6.3.0: the window had it, the player never did). A second one
        // tells that from a pause that does not work.
        let left = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: element("Pause"))
        if XCTWaiter.wait(for: [left], timeout: 6) != .completed {
            record("own-server-pause-again")
            guard tap("Pause") else { return }
        }
        gone("own-server-paused", "Pause")
        sleep(2)

        // What played was a recent, which has no menu: the search it came from has the results.
        let words = app.buttons.matching(NSPredicate(format: "label == %@", "Around the World Daft Punk")).firstMatch
        if words.exists { words.tap() }

        // The menu first, tapped again when the simulator drops the tap (seen in CI: the results
        // scrolled under scrollTo with no menu open). Then further down it than the screen reaches.
        guard tap("More options") else { return }
        if !element("Add to queue").waitForExistence(timeout: 5) {
            record("menu-tap-again")
            guard tap("More options") else { return }
        }
        guard scrollTo(element("Download track")) else { return }
        // A tap that landed closes the sheet. (Dragged up half-open, a Compose Multiplatform 1.13 sheet
        // ignored every tap; it opens expanded now, so this should not be needed.)
        element("Download track").tap()
        for _ in 0..<3 where !element("Track downloaded").waitForExistence(timeout: 4) && element("Download track").exists {
            record("download-tap-again")
            if element("Download track").isHittable { element("Download track").tap() }
        }
        // The toast lasts 2 s, and since Compose Multiplatform 1.13 the accessibility tree can miss it
        // altogether (CI for 5.8.1: the file downloaded and local music rescanned, no "Track downloaded"
        // in a minute of asking). What decides is the file, which simulator-check.sh looks for in
        // Documents; the toast is recorded either way.
        let toast = element("Track downloaded").waitForExistence(timeout: 30)
        record(toast ? "own-server-downloaded" : "own-server-downloaded-no-toast")
        XCTAssertFalse(element("Download track").exists, "the menu stayed open: the download was never asked for")
    }

    /// The voice taken out of the local song: the model is downloaded, run here, and the player moves to the copy.
    private func karaoke() {
        guard openLibrary(), tap("Local Music"), scrollTo(element("Harbour Lights")), tap("Harbour Lights") else { return }
        step("karaoke-playing", shows: "Pause", timeout: 20)
        // The song's name is in the list and, below it, in the mini player, which opens the player.
        let named = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] %@", "Harbour Lights"))
        guard let mini = named.allElementsBoundByIndex.filter({ $0.isHittable }).max(by: { $0.frame.minY < $1.frame.minY }) else {
            XCTFail("no mini player")
            return
        }
        mini.tap()
        // Paused: this Mac takes longer than the song lasts, and one that ends gives way to the next.
        guard tapExactly("Pause"), tapExactly("Lyrics"), scrollTo(exactly("Karaoke")) else { return }
        exactly("Karaoke").tap()
        sleep(3)
        record("karaoke-asked")
        // The slider's name, there only when the copy is ready. "Taking the voice out" has the word too.
        // Asked now and then: this Mac has three cores, the network runs on one of them, and each question reads
        // the whole tree.
        var ready = false
        for _ in 0..<30 where !ready {
            sleep(20)
            ready = exactly("Voice").exists
        }
        record("karaoke-ready")
        XCTAssertTrue(ready, "the voice was not taken out")
        guard tapExactly("Close the lyrics") else { return }
        // A tap the simulator drops leaves the lyrics open, and their button plays too (CI for 6.2.0).
        for _ in 0..<3 where exactly("Close the lyrics").exists {
            sleep(3)
            if exactly("Close the lyrics").exists { exactly("Close the lyrics").tap() }
        }
        // From here on it is the copy that plays.
        guard tapExactly("Play") else { return }
        step("karaoke-goes-on", shows: "Pause", timeout: 20)
        sleep(8)
        record("karaoke-after-8s")
        XCTAssertFalse(element("decode error").exists, "the copy does not play")
        _ = back()
    }

    /// The music asked for by how it sounds, and its map, of what demo-songs.py made.
    private func sounds() {
        guard tap("Home"), tap("Play something like") else { return }
        step("sounds", shows: "Something calm")
        let now = element("Listen now")
        if now.waitForExistence(timeout: 5) {
            now.tap()
            // Listened to one after another, on what this Mac has free.
            for _ in 0..<30 where exactly("Listen now").exists || element("Stop").exists { sleep(10) }
        }
        guard tap("Happy, for a party") else { return }
        step("sounds-asked", shows: "Understood", timeout: 20)
        guard tapExactly("Session") else { return }
        sleep(2)
        record("sounds-session")
        guard tapExactly("Map") else { return }
        sleep(5)
        record("sounds-map")
        XCTAssertFalse(element("The map needs at least").exists, "the songs were not listened to")
        // An area by its name, "electro, techno": the highest thing on the screen with a comma.
        let areas = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", ", "))
        if let area = areas.allElementsBoundByIndex.filter({ $0.isHittable && $0.frame.height < 80 }).min(by: { $0.frame.minY < $1.frame.minY }) {
            area.tap()
            sleep(3)
            record("sounds-map-area")
        }
        _ = back()
    }

    private func exactly(_ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", text)).firstMatch
    }

    private func tapExactly(_ text: String) -> Bool {
        let target = exactly(text)
        guard target.waitForExistence(timeout: 20) else {
            XCTFail("nothing reads exactly \"\(text)\"")
            record("missing-\(text)")
            return false
        }
        target.tap()
        return true
    }

    /// Dismisses any system permission alerts (Location, Microphone, Speech) via SpringBoard.
    private func acceptPermissionIfPresent() {
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allowWhileUsing = springboard.buttons["Allow While Using App"]
        if allowWhileUsing.waitForExistence(timeout: 5) {
            allowWhileUsing.tap()
            return
        }
        let allow = springboard.buttons["Allow"]
        if allow.waitForExistence(timeout: 2) {
            allow.tap()
            return
        }
        let ok = springboard.buttons["OK"]
        if ok.waitForExistence(timeout: 2) {
            ok.tap()
        }
    }

    /// The screen's arrow. By its whole label: the log viewer's lines say "playback" and "AudioBackend".
    private func back() -> Bool {
        let arrow = app.buttons.matching(NSPredicate(format: "label == %@", "Back")).firstMatch
        guard arrow.waitForExistence(timeout: 20) else {
            XCTFail("no arrow back")
            record("missing-back")
            return false
        }
        arrow.tap()
        return true
    }

    /// The text field labelled exactly [label], further down a screen of many.
    private func fill(_ label: String, _ text: String) -> Bool {
        let field = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@ OR label BEGINSWITH %@", label, label + " ")).firstMatch
        guard scrollTo(field) else { return false }
        // A tap the simulator drops leaves no keyboard, and typing then fails the whole run (seen in
        // CI on "Server address"): tap again until the keyboard is up.
        field.tap()
        for _ in 0..<2 where !app.keyboards.firstMatch.waitForExistence(timeout: 3) {
            field.tap()
        }
        guard app.keyboards.count > 0 else {
            XCTFail("no keyboard for \(label)")
            record("no-keyboard-\(label)")
            return false
        }
        app.typeText(text + "\n")
        sleep(1)
        record("filled-\(label)")
        return true
    }

    private func scrollTo(_ target: XCUIElement, up: Bool = false) -> Bool {
        _ = target.waitForExistence(timeout: 5)
        // A drag held at its end, not swipeUp(): that one moved the audio settings some 180 points, and the
        // own server's field was some 42 of them down (CI, 2026-12-22: 40 were not enough). From above where
        // the keyboard starts, and down the middle: 12 points from the edge, 40 drags moved nothing.
        let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.3 : 0.58))
        let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.7 : 0.15))
        for _ in 0..<60 where !(target.exists && target.isHittable) {
            from.press(forDuration: 0.05, thenDragTo: to, withVelocity: .fast, thenHoldForDuration: 0.1)
        }
        guard target.exists && target.isHittable else {
            XCTFail("could not reach \(target)")
            record("unreachable")
            return false
        }
        return true
    }

    private func element(_ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] %@", text)).firstMatch
    }

    private func tap(_ text: String) -> Bool {
        let target = element(text)
        guard target.waitForExistence(timeout: 20) else {
            XCTFail("nothing reads \"\(text)\"")
            record("missing-\(text)")
            return false
        }
        target.tap()
        return true
    }

    /// The simulator loses a tap now and then: seen in CI, the search still there and the tab never changed.
    private func openLibrary() -> Bool {
        guard tap("Library") else { return false }
        if element("Local Music").waitForExistence(timeout: 8) { return true }
        record("library-tap-again")
        return tap("Library")
    }

    private func step(_ name: String, shows text: String, timeout: TimeInterval = 20) {
        let found = element(text).waitForExistence(timeout: timeout)
        record(name)
        XCTAssertTrue(found, "\(name): nothing reads \"\(text)\"")
    }

    /// For what the matching cannot tell by presence: "Play" is in "Playlists", "Logs" in "View logs".
    private func gone(_ name: String, _ text: String, timeout: TimeInterval = 10) {
        let left = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: element(text))
        let result = XCTWaiter.wait(for: [left], timeout: timeout)
        record(name)
        XCTAssertEqual(result, .completed, "\(name): \"\(text)\" is still there")
    }

    private var count = 0

    private func record(_ name: String) {
        count += 1
        let screenshot = XCUIScreen.main.screenshot()
        let attachment = XCTAttachment(screenshot: screenshot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        guard let dir = ProcessInfo.processInfo.environment["CHECK_DIR"] else { return }
        let base = URL(fileURLWithPath: dir).appendingPathComponent(String(format: "walk-%02d-%@", count, name))
        try? screenshot.pngRepresentation.write(to: base.appendingPathExtension("png"))
        try? app.debugDescription.write(to: base.appendingPathExtension("txt"), atomically: true, encoding: .utf8)
    }
}
