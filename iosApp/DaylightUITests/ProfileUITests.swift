import XCTest

/// The name question, the avatar, Profile and goals, through the real app.
final class ProfileUITests: XCTestCase {
    @MainActor
    private func start(asking: Bool = false, store: String? = nil, age: Int = 0, size: String? = nil, wait: Bool = true) -> XCUIApplication {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchArguments = ["-ui-testing", "-AppleLanguages", "(en)", "-AppleLocale", "en_US", "-AppleInterfaceStyle", "Light"]
        if asking { app.launchArguments += ["-ui-welcome"] }
        if let store { app.launchArguments += ["-ui-store", store] }
        if age > 0 { app.launchArguments += ["-ui-age", "\(age)"] }
        if let size { app.launchArguments += ["-UIPreferredContentSizeCategoryName", size] }
        app.launch()
        if wait { XCTAssertTrue(app.buttons["Today"].waitForExistence(timeout: 15)) }
        return app
    }
    @MainActor
    private func tap(_ element: XCUIElement, wait: TimeInterval = 6, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: wait), "Couldn't find \(element)", file: file, line: line)
        element.tapWhenStill()
    }
    @MainActor
    private func seen(_ text: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let found = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
        XCTAssertTrue(found.waitForExistence(timeout: 8), "Couldn't read “\(text)”", file: file, line: line)
    }
    @MainActor
    private func starting(_ text: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", text)).firstMatch
    }
    private let question = "What should we call you?"

    @MainActor
    func testTheQuestionIsAskedOnceAndTheNameIsGreeted() {
        let store = "ui-\(UUID())"
        var app = start(asking: true, store: store, wait: false)
        XCTAssertTrue(app.staticTexts[question].waitForExistence(timeout: 15))
        XCTAssertFalse(app.buttons["Lists"].isHittable || app.buttons["Profile"].isHittable, "Nothing behind the question can be reached")
        tap(app.buttons["Continue"])
        seen("Enter a name, or choose Not now.", in: app)
        let name = app.textFields["Name"]
        tap(name)
        name.typeText("Asha")
        XCTAssertTrue(app.buttons["Continue"].isHittable, "The button stays above the keyboard")
        tap(app.buttons["Continue"])
        let greeting = NSPredicate(format: "label BEGINSWITH 'Good ' AND label ENDSWITH ', Asha'")
        XCTAssertTrue(app.staticTexts.matching(greeting).firstMatch.waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["Lists"].isHittable)
        app.terminate()
        app = start(asking: true, store: store)
        XCTAssertTrue(app.staticTexts.matching(greeting).firstMatch.waitForExistence(timeout: 6))
        XCTAssertFalse(app.staticTexts[question].exists)
    }

    @MainActor
    func testALinkOpensFirstAndTheQuestionWaits() {
        let store = "ui-\(UUID())"
        let app = start(asking: true, store: store, wait: false)
        XCTAssertTrue(app.staticTexts[question].waitForExistence(timeout: 15))
        app.open(URL(string: "daylight://search")!)
        XCTAssertTrue(app.staticTexts[question].waitForNonExistence(timeout: 8))
        XCTAssertTrue(app.textFields["TaskSearch"].waitForExistence(timeout: 6))
        app.terminate()
        let again = start(asking: true, store: store, wait: false)
        XCTAssertTrue(again.staticTexts[question].waitForExistence(timeout: 15), "It still waits for an answer")
        tap(again.buttons["Not now"])
        XCTAssertTrue(again.staticTexts[question].waitForNonExistence(timeout: 6))
        XCTAssertTrue(again.buttons["FirstCapture"].waitForExistence(timeout: 6))
    }

    @MainActor
    func testEveryMainScreenOpensProfileAtBothTextSizes() {
        for size in [nil, "UICTContentSizeCategoryAccessibilityL"] {
            let app = start(size: size)
            let screen = app.windows.firstMatch.frame
            for (tab, others) in [("Today", ["Settings", "More"]), ("Inbox", ["Search", "More"]), ("Lists", ["New list", "More"]),
                                  ("Plan", ["Previous", "Next", "More"]), ("Track", ["Tracker settings"])] {
                tap(app.buttons[tab])
                for name in others + ["Profile"] {
                    let button = app.buttons[name].firstMatch
                    XCTAssertTrue(button.waitForExistence(timeout: 6), "\(tab) \(name)")
                    XCTAssertTrue(button.isHittable && screen.contains(button.frame), "\(tab) \(name) \(button.frame)")
                }
                let avatar = app.buttons["Profile"].firstMatch
                // At the right, beside whatever the phone keeps free there: iPhone Duo has its camera and clock at that side.
                let last = others.map { app.buttons[$0].firstMatch.frame.maxX }.max() ?? 0
                XCTAssertTrue(avatar.frame.maxX >= last && avatar.frame.midX > screen.midX && avatar.frame.width >= 43.5 && avatar.frame.height >= 43.5, "\(tab) \(avatar.frame)")
                avatar.tap()
                XCTAssertTrue(app.staticTexts["Profile"].firstMatch.waitForExistence(timeout: 6))
                tap(app.buttons[tab].firstMatch)
                XCTAssertTrue(app.buttons["Profile"].waitForExistence(timeout: 6), "Back returns to \(tab)")
            }
            app.terminate()
        }
    }

    @MainActor
    func testTheNameIsEditedHiddenAndRemoved() {
        let app = start()
        tap(app.buttons["Profile"])
        tap(app.buttons["Add your name"])
        let name = app.textFields["Name"]
        tap(name)
        name.typeText("Asha")
        tap(app.buttons["Save"])
        XCTAssertTrue(app.staticTexts["Asha"].waitForExistence(timeout: 6))
        tap(app.buttons["Edit"])
        app.switches["Show my name"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        tap(app.buttons["Save"])
        seen("Your name is hidden", in: app)
        XCTAssertFalse(app.staticTexts["Asha"].exists)
        tap(app.buttons["Edit"])
        tap(app.buttons["Remove profile"])
        seen("Your tasks, trackers, goals and history stay.", in: app)
        tap(app.buttons["Remove"])
        XCTAssertTrue(app.buttons["Add your name"].waitForExistence(timeout: 6))
    }

    @MainActor
    private func add(_ titles: [String], in app: XCUIApplication) {
        tap(app.buttons["Capture"])
        for title in titles {
            let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
            tap(field)
            field.typeText(title)
            // The sheet grows with the first letters and the last message leaves it, and the button moves with both.
            let another = app.buttons["Add another"]
            for _ in 0..<4 where field.value as? String == title {
                var last = CGRect.null
                while another.frame != last { last = another.frame; usleep(300_000) }
                another.tap()
            }
            XCTAssertNotEqual(field.value as? String, title)
        }
        tap(app.buttons["Cancel"])
        XCTAssertTrue(app.buttons["Capture"].waitForExistence(timeout: 6))
    }

    /// "Done when" of Release 2, through the screens: 6 of 8 against 4 at this point last week.
    @MainActor
    func testThePlacementWeek() {
        let store = "ui-\(UUID())"
        var app = start(store: store)
        tap(app.buttons["Lists"])
        tap(app.buttons["New list"].firstMatch)
        let name = app.textFields["List name"]
        tap(name)
        name.typeText("Placement")
        tap(app.buttons["Save"])
        tap(starting("Placement", in: app))
        add((1...4).map { "Earlier \($0)" }, in: app)
        for n in 1...4 { tap(app.buttons["Complete Earlier \(n)"]) }
        app.terminate()
        // A week goes by.
        app = start(store: store, age: 7)
        tap(app.buttons["Lists"])
        tap(starting("Placement", in: app))
        add((1...8).map { "Placement \($0)" }, in: app)
        for n in 1...6 { tap(app.buttons["Complete Placement \(n)"]) }
        tap(app.buttons["Today"])
        tap(app.buttons["Profile"])
        tap(starting("Goals", in: app))
        tap(app.buttons["New goal"].firstMatch)
        let target = app.textFields["Tasks"], bar = app.buttons["Save goal"]
        XCTAssertTrue(target.waitForExistence(timeout: 6) && bar.waitForExistence(timeout: 6))
        // On a short screen the field starts under the bar with "Save goal".
        for _ in 0..<4 where target.frame.maxY > bar.frame.minY - 60 { app.collectionViews.firstMatch.swipeUp(velocity: .slow) }
        tap(target)
        target.typeText("8")
        // Typing in a test hides the keyboard for a moment, and Save goal comes back with it to where the list was.
        var last = CGRect.null
        for _ in 0..<20 {
            let save = app.buttons["Save goal"].frame
            if save == last && app.keyboards.firstMatch.exists { break }
            last = save
            RunLoop.current.run(until: Date().addingTimeInterval(0.5))
        }
        // The list goes on behind the keyboard, so the finger starts in the part that shows.
        for _ in 0..<6 {
            let save = app.buttons["Save goal"].frame.minY
            if starting("List", in: app).frame.maxY <= save - 40 { break }
            let finger = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 60, dy: save - 60))
            finger.press(forDuration: 0.05, thenDragTo: finger.withOffset(CGVector(dx: 0, dy: -120)), withVelocity: .slow, thenHoldForDuration: 0.3)
        }
        tap(starting("List", in: app))
        tap(app.buttons["Placement"])
        seen("Finish 8 Placement tasks each week", in: app)
        tap(app.buttons["Save goal"])
        seen("6 of 8 · 75%", in: app)
        seen("2 more than this time last week", in: app)
        tap(starting("Finish 8 Placement tasks each week", in: app))
        seen("Left to choose from", in: app)
        tap(app.buttons["Plan time for Placement 7"])
        tap(app.buttons["Save"])
        seen("6 of 8 · 75%", in: app)
        tap(app.buttons["Undo"])
        seen("6 of 8 · 75%", in: app)
        seen("2 more than this time last week", in: app)
        app.terminate()
        // After a restart a link opens its screen, with no question in the way.
        app = start(asking: false, store: store)
        tap(app.buttons["Profile"])
        tap(starting("Goals", in: app))
        seen("6 of 8 · 75%", in: app)
    }

    @MainActor
    func testGoalsArePinnedMovedAndShownOnProfile() {
        let app = start()
        tap(app.buttons["Profile"])
        tap(starting("Goals", in: app))
        seen("No goals yet", in: app)
        for metric in ["Meet deadlines", "Avoid full days"] {
            tap(app.buttons["New goal"].firstMatch)
            tap(starting(metric, in: app))
            tap(app.buttons["Save goal"])
            XCTAssertTrue(app.buttons["Save goal"].waitForNonExistence(timeout: 6))
        }
        let first = "Meet 90% of deadlines each week", second = "At most 1 overloaded day each week"
        XCTAssertTrue(starting(first, in: app).waitForExistence(timeout: 6))
        XCTAssertLessThan(starting(first, in: app).frame.minY, starting(second, in: app).frame.minY)
        tap(app.buttons["Options for \(second)"])
        // A tap that comes while a menu still grows only marks the line.
        tap(app.buttons["Move up"])
        if !app.buttons["Move up"].waitForNonExistence(timeout: 3) { tap(app.buttons["Move up"]) }
        let moved = expectation(for: NSPredicate { _, _ in MainActor.assumeIsolated {
            self.starting(second, in: app).frame.minY < self.starting(first, in: app).frame.minY } }, evaluatedWith: nil)
        wait(for: [moved], timeout: 6)
        tap(app.buttons["Options for \(second)"])
        tap(app.buttons["Pin to Profile"])
        tap(app.buttons["Profile"].firstMatch)
        seen("1 pinned of 2", in: app)
        seen("Pinned goals", in: app)
        XCTAssertTrue(starting(second, in: app).waitForExistence(timeout: 6))
    }
}
