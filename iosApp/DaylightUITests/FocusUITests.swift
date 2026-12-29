import XCTest

/// The Focus session through the real app.
final class FocusUITests: XCTestCase {
    private var store = ""
    override func setUp() { continueAfterFailure = false; store = "focus-\(UUID())" }

    /// `minutes` is how long ago the session is made to have gone on.
    @MainActor
    private func start(_ minutes: Int = 0, _ more: [String] = []) -> XCUIApplication {
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchArguments = ["-ui-testing", "-ui-store", store, "-ui-focus-age", String(minutes), "-AppleLanguages", "(en)", "-AppleLocale", "en_US", "-AppleInterfaceStyle", "Light"] + more
        app.launch()
        XCTAssertTrue(app.buttons["Today"].waitForExistence(timeout: 40))
        return app
    }
    @MainActor
    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 8), "Couldn't find \(element)\n\(XCUIApplication().debugDescription)", file: file, line: line)
        element.tapWhenStill()
    }
    @MainActor
    private func seen(_ part: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let found = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", part)).firstMatch
        XCTAssertTrue(found.waitForExistence(timeout: 10), "Couldn't read “\(part)”", file: file, line: line)
    }
    @MainActor
    private func row(_ start: String, in app: XCUIApplication) -> XCUIElement { app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", start)).firstMatch }
    @MainActor
    private func reach(_ element: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<14 {
            if element.waitForExistence(timeout: 1), element.isHittable { return }
            app.scrollViews.firstMatch.swipeUp(velocity: 600)
        }
        XCTFail("Couldn't reach \(element)", file: file, line: line)
    }
    /// Typing in a test hides the on-screen keyboard for a few seconds, and what stands above it moves. Waits until both are back.
    @MainActor
    private func settle(_ element: XCUIElement, in app: XCUIApplication) {
        var last = CGRect.null
        for _ in 0..<20 {
            let frame = element.frame, keys = app.keyboards.firstMatch
            if frame == last, keys.exists, keys.frame.minY >= frame.maxY, keys.frame.maxY <= app.frame.maxY + 1 { return }
            last = frame
            RunLoop.current.run(until: Date().addingTimeInterval(0.5))
        }
    }
    @MainActor
    private func add(_ title: String, _ app: XCUIApplication) {
        let first = app.buttons["FirstCapture"]
        if first.exists && first.isHittable { first.tap() } else { tap(app.buttons["Capture"].firstMatch) }
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(field)
        field.typeText(title)
        settle(app.buttons["Add"], in: app)
        tap(app.buttons["Add"])
        XCTAssertTrue(field.waitForNonExistence(timeout: 8))
    }
    /// The time is one label, read in words.
    @MainActor
    private func time(_ words: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let clock = app.staticTexts["FocusTime"]
        XCTAssertTrue(clock.waitForExistence(timeout: 8), file: file, line: line)
        XCTAssertEqual(clock.label, words, file: file, line: line)
    }
    @MainActor
    private func picture(_ name: String, _ app: XCUIApplication) {
        RunLoop.current.run(until: Date().addingTimeInterval(0.6))
        let image = XCTAttachment(screenshot: app.screenshot())
        image.name = name
        image.lifetime = .keepAlways
        add(image)
    }

    /// The Focus example under "Done when" of the plan.
    @MainActor
    func testAPrerequisiteIsStartedPausedRestoredAndFinishedWhileItStaysOpen() {
        var app = start()
        add("Revise the formulas", app)
        add("Practice set A", app)
        tap(app.buttons["Inbox"])
        tap(row("Practice set A", in: app))
        XCTAssertTrue(app.buttons["Undo"].waitForNonExistence(timeout: 12))
        reach(app.buttons["Add prerequisite"], in: app)
        app.buttons["Add prerequisite"].tap()
        tap(row("Revise the formulas", in: app))
        seen("Link added", in: app)
        app.buttons["Back"].tap()
        tap(row("Revise the formulas", in: app))
        tap(app.buttons["Start focus"])
        tap(app.buttons["15 minutes"])
        picture("focus-start", app)
        tap(app.buttons["Start timer"])
        time("0 minutes done, 14 left", in: app)
        picture("focus-running", app)

        app = start(5)
        // The way back stands on the main screens.
        let bar = app.buttons["FocusBar"]
        XCTAssertTrue(bar.waitForExistence(timeout: 8))
        XCTAssertLessThanOrEqual(bar.frame.maxY, app.buttons["Capture"].firstMatch.frame.minY)
        picture("focus-bar", app)
        bar.tap()
        time("5 minutes done, 9 left", in: app)
        tap(app.buttons["Pause"])
        XCTAssertTrue(app.buttons["Resume"].waitForExistence(timeout: 6))
        app.terminate()

        app = start()
        tap(app.buttons["FocusBar"])
        XCTAssertTrue(app.staticTexts["Paused"].exists)
        time("5 minutes done, 9 left", in: app)
        picture("focus-paused", app)
        tap(app.buttons["Resume"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 6))

        app = start(4)
        tap(app.buttons["FocusBar"])
        tap(app.buttons["Finish"])
        // A slow computer takes minutes of its own between the steps, which are measured too.
        let ended = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Focused for '")).firstMatch
        XCTAssertTrue(ended.waitForExistence(timeout: 10))
        let minutes = Int(ended.label.filter(\.isNumber)) ?? 0
        XCTAssertTrue((9...12).contains(minutes) && ended.label.hasSuffix("m"), ended.label)
        XCTAssertFalse(app.buttons["FocusBar"].exists)
        tap(app.buttons["Inbox"])
        tap(app.buttons["Complete Revise the formulas"])
        seen("“Practice set A” is ready", in: app)
        tap(app.buttons["Open"])
        XCTAssertTrue(app.buttons["Start focus"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.staticTexts["Practice set A"].exists)
        app.buttons["Back"].tap()
        tap(app.buttons["Today"])
        tap(app.buttons["Profile"])
        tap(row("My progress", in: app))
        let focus = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Focus time'")).firstMatch
        reach(focus, in: app)
        XCTAssertTrue(focus.label.contains("Focus time, \(minutes) minutes"), focus.label)
        picture("focus-progress", app)
        focus.tap()
        seen("Measured on", in: app)
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "label CONTAINS 'Revise the formulas'")).count, 1)
    }

    @MainActor
    func testTheTimeStaysInPlaceWhileStepsScrollAndTheEndAsksForMoreTime() {
        var app = start()
        add("Placement plan", app)
        tap(app.buttons["Inbox"])
        tap(row("Placement plan", in: app))
        XCTAssertTrue(app.buttons["Undo"].waitForNonExistence(timeout: 12))
        app.scrollViews.firstMatch.swipeUp(velocity: 600)
        reach(app.buttons["Add step"], in: app)
        app.buttons["Add step"].tap()
        let title = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(title)
        title.typeText("Step 1")
        settle(app.buttons["Add"], in: app)
        tap(app.buttons["Add"])
        XCTAssertTrue(title.waitForNonExistence(timeout: 8))
        tap(app.buttons["Open project"])
        tap(app.buttons["Add step"])
        let box = app.descendants(matching: .any)["NewStep"].firstMatch
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 6))
        for n in 2...11 {
            box.typeText("Step \(n)\n")
            XCTAssertTrue(app.buttons["Complete Step \(n)"].waitForExistence(timeout: 8))
        }
        tap(app.buttons["Stop adding steps"])
        app.buttons["Back"].tap()
        app.scrollViews.firstMatch.swipeDown()
        tap(app.buttons["Start focus"])
        let length = app.textFields["Minutes"]
        tap(length); length.typeText("25")
        XCTAssertEqual(length.value as? String, "25", "What is typed takes the place of the length that was there")
        settle(app.buttons["Start timer"], in: app)
        tap(app.buttons["Start timer"])
        let clock = app.staticTexts["FocusTime"], pause = app.buttons["Pause"]
        XCTAssertTrue(clock.waitForExistence(timeout: 8))
        let before = (clock.frame.midY, pause.frame)
        XCTAssertEqual(app.buttons["Finish"].frame.midY, pause.frame.midY, accuracy: 1, "The buttons stand beside each other, so more steps show")
        app.scrollViews["FocusSteps"].swipeUp()
        XCTAssertEqual(clock.frame.midY, before.0, accuracy: 1)
        XCTAssertEqual(pause.frame, before.1)
        tap(app.buttons["Complete Step 11"])
        XCTAssertTrue(app.buttons["Reopen Step 11"].waitForExistence(timeout: 6))
        // On a short screen the count goes with the list.
        app.scrollViews["FocusSteps"].swipeDown()
        app.scrollViews["FocusSteps"].swipeDown()
        seen("1 of 11", in: app)
        XCTAssertTrue(app.buttons["Pause"].exists, "Ticking a step leaves the session alone")
        XCTAssertTrue(app.buttons["Undo"].waitForExistence(timeout: 4))
        XCTAssertFalse(app.buttons["Undo"].frame.intersects(app.buttons["Finish"].frame), "The message covers the session's buttons")
        picture("focus-steps", app)
        app = start(60)
        tap(app.buttons["FocusBar"])
        seen("Time is up", in: app)
        picture("focus-over", app)
        tap(app.buttons["Add time"])
        tap(app.buttons["10 minutes"])
        tap(app.buttons["Add"])
        XCTAssertTrue(app.staticTexts["FocusTime"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["Pause"].exists)
        // Another session asks first.
        tap(app.buttons["Minimise"])
        tap(app.buttons["Lists"])
        add("Fix the resume", app)
        tap(app.buttons["Inbox"])
        row("Fix the resume", in: app).hold(until: app.buttons["Start focus"], in: app)
        app.buttons["Start focus"].choose()
        tap(app.buttons["Stopwatch"])
        XCTAssertTrue(app.alerts["End the other session?"].waitForExistence(timeout: 6))
        tap(app.alerts.buttons["Cancel"])
        XCTAssertTrue(app.buttons["FocusBar"].label.contains("Placement"), app.buttons["FocusBar"].label)
        row("Fix the resume", in: app).hold(until: app.buttons["Start focus"], in: app)
        app.buttons["Start focus"].choose()
        tap(app.buttons["Stopwatch"])
        tap(app.alerts.buttons["End it and start"])
        time("0 minutes done", in: app)
        picture("focus-stopwatch", app)
        XCUIDevice.shared.orientation = .landscapeLeft
        picture("focus-landscape", app)
        XCUIDevice.shared.orientation = .portrait
        tap(app.buttons["Finish"])
        seen("Focused for", in: app)
    }
}
