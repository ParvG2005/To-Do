import XCTest

/// Planning on the timeline and in the week, by touch.
final class CalendarUITests: XCTestCase {
    @MainActor
    private func start(_ more: [String] = []) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-ui-testing", "-AppleLanguages", "(en)", "-AppleLocale", "en_US", "-AppleInterfaceStyle", "Light"] + more
        app.launch()
        XCTAssertTrue(app.buttons["FirstCapture"].waitForExistence(timeout: 15), "Expected an isolated first launch")
        return app
    }
    @MainActor
    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 6), "Couldn't find \(element)\n\(XCUIApplication().debugDescription)", file: file, line: line)
        element.tapWhenStill()
    }
    @MainActor
    private func starting(_ query: XCUIElementQuery, _ text: String) -> XCUIElement {
        query.matching(NSPredicate(format: "label BEGINSWITH %@", text)).firstMatch
    }
    @MainActor
    private func shows(_ app: XCUIApplication, _ text: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(app.staticTexts[text].firstMatch.waitForExistence(timeout: 6), "\(text) is not on screen\n" + app.debugDescription, file: file, line: line)
    }
    /// Scrolls until the element lies between the top and `room` above Capture. It holds at the end, as a page that glides
    /// on can leave the element at the very top, where a tap scrolls the page back up.
    @MainActor
    private func bring(_ element: XCUIElement, in app: XCUIApplication, above room: CGFloat) {
        for _ in 0..<8 {
            let top: CGFloat = 80, low = app.buttons["Capture"].firstMatch.frame.minY - room, y = element.frame.midY
            if y > top && y < low { return }
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)), by = max(-200, min(200, (top + low) / 2 - y))
            from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: by)), withVelocity: .slow, thenHoldForDuration: 0.3)
        }
    }
    /// Typing in a test hides the keyboard for a moment, and the sheet's buttons move with it. Waits until both are back.
    @MainActor
    private func settle(_ element: XCUIElement, in app: XCUIApplication) {
        var last = CGRect.null
        for _ in 0..<20 {
            let frame = element.frame
            if frame == last && app.keyboards.firstMatch.exists { return }
            last = frame
            RunLoop.current.run(until: Date().addingTimeInterval(0.5))
        }
    }
    /// Waits until it no longer moves. A finger put down on a gliding page lands beside it.
    @MainActor
    private func still(_ element: XCUIElement) {
        var last = CGRect.null, same = 0
        for _ in 0..<24 where same < 2 {
            same = element.frame == last ? same + 1 : 0
            last = element.frame
            RunLoop.current.run(until: Date().addingTimeInterval(0.3))
        }
    }
    /// Tomorrow in Plan, with a task made by tapping its empty 1 PM.
    @MainActor
    private func planned(_ title: String) -> XCUIApplication {
        let app = start()
        tap(app.buttons["Plan"])
        tap(app.buttons["Next"])
        add(app, title, "1 PM")
        // On a short screen the "added" message lies over the new block.
        if starting(app.buttons, title).frame.maxY > app.buttons["Capture"].firstMatch.frame.minY - 120 { app.swipeUp(velocity: .slow) }
        return app
    }
    @MainActor
    private func add(_ app: XCUIApplication, _ title: String, _ hour: String) {
        let slot = app.buttons["Add at " + hour]
        XCTAssertTrue(slot.waitForExistence(timeout: 6))
        if !slot.isHittable { app.swipeUp() }
        slot.tap()
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 6))
        XCTAssertTrue((app.buttons["Work on it"].value as? String)?.contains(hour) == true, "The hour is filled in: \(String(describing: app.buttons["Work on it"].value))")
        field.tap()
        field.typeText(title)
        settle(app.buttons["Add"], in: app)
        tap(app.buttons["Add"])
        XCTAssertTrue(starting(app.buttons, title + ", " + hour).waitForExistence(timeout: 6), app.debugDescription)
    }

    @MainActor
    func testDraggingMovesABlockAndUndoPutsItBack() {
        let app = planned("Essay"), essay = starting(app.buttons, "Essay, 1 PM")
        let middle = essay.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3))
        middle.press(forDuration: 0.8, thenDragTo: middle.withOffset(CGVector(dx: 0, dy: 126)), withVelocity: .slow, thenHoldForDuration: 0.4)
        XCTAssertTrue(starting(app.staticTexts, "Moved to tomorrow").waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertFalse(essay.exists)
        XCTAssertTrue(app.segmentedControls.firstMatch.exists, "Letting go must not open the task")
        tap(app.buttons["Undo"])
        XCTAssertTrue(essay.waitForExistence(timeout: 6))
    }
    /// On an iPad the page is in sight behind its sheet, and a keyboard that goes at a bad moment left the tabs up.
    @MainActor
    func testTheKeyboardOfASheetLeavesTheTabsAtTheBottom() {
        let app = start()
        tap(app.buttons["Plan"])
        let tab = app.buttons["Track"].firstMatch, low = tab.frame.maxY
        tap(app.buttons["Capture"].firstMatch)
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(field)
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 6))
        RunLoop.current.run(until: Date().addingTimeInterval(1))
        XCTAssertEqual(tab.frame.maxY, low, accuracy: 2)
    }
    /// The tabs stay on one line, and the sheet that moves work has a title that fits.
    @MainActor
    func testTheMoveSheetFitsWithLargeText() {
        let app = start(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"])
        tap(app.buttons["Plan"])
        XCTAssertLessThan(app.staticTexts["Today"].firstMatch.frame.height, 44)
        tap(app.buttons["Next"])
        let slot = app.buttons["Add at 1 PM"]
        XCTAssertTrue(slot.waitForExistence(timeout: 6))
        bring(slot, in: app, above: 60)
        add(app, "Essay", "1 PM")
        let options = app.buttons["Options for Essay"]
        XCTAssertTrue(options.waitForExistence(timeout: 6))
        bring(options, in: app, above: 160)
        tap(options)
        app.buttons["Move or change length"].choose()
        XCTAssertTrue(app.navigationBars["Move work"].waitForExistence(timeout: 6), app.debugDescription)
        let shot = XCTAttachment(screenshot: app.screenshot()); shot.lifetime = .keepAlways; self.add(shot)
    }
    @MainActor
    func testDraggingTheLowerEdgeChangesTheLength() {
        let app = planned("Essay"), essay = starting(app.buttons, "Essay, 1 PM"), before = essay.label
        let edge = essay.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95))
        edge.press(forDuration: 0.8, thenDragTo: edge.withOffset(CGVector(dx: 0, dy: 70)), withVelocity: .slow, thenHoldForDuration: 0.4)
        XCTAssertTrue(starting(app.staticTexts, "Now ").waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertTrue(essay.exists, "The start stays")
        XCTAssertNotEqual(essay.label, before)
    }
    @MainActor
    func testHoldingABlockOpensItsMenuAndTheSheetMovesIt() {
        let app = planned("Essay"), essay = starting(app.buttons, "Essay, 1 PM")
        essay.hold(until: app.buttons["Move or change length"], in: app)
        app.buttons["Move or change length"].choose()
        XCTAssertTrue(app.steppers["Starts"].waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertFalse(app.buttons["Save"].isEnabled, "Nothing has changed yet")
        tap(app.steppers["Starts"].buttons.element(boundBy: 1))
        tap(app.steppers["Day"].buttons.element(boundBy: 1))
        tap(app.buttons["Save"])
        XCTAssertTrue(starting(app.staticTexts, "Moved to ").waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertFalse(essay.exists, "It is on the next day now")
        tap(app.buttons["Next"])
        XCTAssertTrue(starting(app.buttons, "Essay, 1:15 PM").waitForExistence(timeout: 6), app.debugDescription)
    }
    @MainActor
    func testTwoBlocksAtOnceSayWhatOverlapsAndMoveApart() {
        let app = planned("Essay")
        add(app, "Lab", "12 PM")
        starting(app.buttons, "Lab, 12 PM").hold(until: app.buttons["Move or change length"], in: app)
        app.buttons["Move or change length"].choose()
        for _ in 0..<4 { tap(app.steppers["Starts"].buttons.element(boundBy: 1)) }
        shows(app, "Overlaps Essay")
        tap(app.buttons["Save"])
        let warning = starting(app.buttons, "Overlaps ")
        // A tap on the very top of the screen scrolls the page up instead of reaching a row that is half off it.
        for _ in 0..<3 where !warning.isHittable || warning.frame.minY < 60 { app.swipeDown() }
        tap(warning)
        shows(app, "Both are planned at the same time.")
        let way = starting(app.buttons, "Move to ")
        XCTAssertTrue(way.waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["Choose another time"].exists && starting(app.buttons, "Leave it").exists)
        way.tap()
        XCTAssertTrue(starting(app.staticTexts, "Moved to ").waitForExistence(timeout: 6))
        XCTAssertFalse(warning.exists)
    }
    @MainActor
    func testTheWeekMovesABlockFromItsMenu() {
        let app = planned("Essay")
        tap(app.segmentedControls.buttons["Week"].firstMatch)
        let pill = starting(app.buttons, "1 PM, Essay")
        XCTAssertTrue(pill.waitForExistence(timeout: 6), app.debugDescription)
        for _ in 0..<3 where !pill.isHittable { app.swipeUp() }
        pill.hold(until: app.buttons["Move block to"], in: app)
        for name in ["Open task", "Move or change length", "Move block to"] { XCTAssertTrue(app.buttons[name].waitForExistence(timeout: 6), name) }
        tap(app.buttons["Move block to"])
        let days = app.buttons.matching(NSPredicate(format: "label MATCHES %@", "[A-Z][a-z]{2} \\d+ [A-Z][a-z]{2}.*"))
        tap(days.firstMatch)
        XCTAssertTrue(starting(app.staticTexts, "Moved to ").waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertTrue(pill.waitForExistence(timeout: 6))
    }
    @MainActor
    func testDraggingToAnotherDayOfTheWeekMovesABlock() {
        let app = planned("Essay")
        tap(app.segmentedControls.buttons["Week"].firstMatch)
        let pill = starting(app.buttons, "1 PM, Essay")
        XCTAssertTrue(pill.waitForExistence(timeout: 6), app.debugDescription)
        // The last day of the week can sit under the capture bar.
        if !pill.isHittable || pill.frame.maxY > app.buttons["Capture"].firstMatch.frame.minY - 120 { app.swipeUp(velocity: .slow) }
        still(pill)
        // Tomorrow's row in this week, from 0: the first has no day above it, the last ones have none far enough below.
        let row = (Calendar.current.component(.weekday, from: Date().addingTimeInterval(86400)) - Calendar.current.firstWeekday + 7) % 7
        let from = pill.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.5))
        var before = pill.frame.midY
        let moved = starting(app.staticTexts, "Moved to ")
        // The system lifts a pill after half a second and opens its menu soon after. A busy Mac often misses that gap,
        // so try again. The finger can also slide onto that menu, above or below, so go both ways.
        for n in 0..<12 {
            let hold = [0.55, 0.6, 0.65][n % 3]
            let up = row >= 5 || (row > 0 && n % 2 == 1)
            // A try that didn't lift the pill scrolled the page.
            before = pill.frame.midY
            from.press(forDuration: hold, thenDragTo: from.withOffset(CGVector(dx: 0, dy: up ? -110 : 80)), withVelocity: .slow, thenHoldForDuration: 0.6)
            if moved.waitForExistence(timeout: 5) { break }
            XCTAssertFalse(app.descendants(matching: .any)["MovePreview"].firstMatch.exists, "The preview goes when the finger does")
            // Too late: the menu is open, or the finger slid onto one of its choices, which opened a page or a sheet.
            for _ in 0..<3 where app.buttons["Open task"].exists || !pill.exists || !pill.isHittable {
                if let way = ["Cancel", "Back"].map({ app.buttons[$0].firstMatch }).first(where: { $0.exists && $0.isHittable }) { way.tap() }
                else { app.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.12)).tap() }
                RunLoop.current.run(until: Date().addingTimeInterval(1.5))
            }
            XCTAssertTrue(pill.waitForExistence(timeout: 6), app.debugDescription)
            still(pill)
        }
        XCTAssertTrue(moved.exists, app.debugDescription)
        XCTAssertFalse(app.descendants(matching: .any)["MovePreview"].firstMatch.exists)
        XCTAssertNotEqual(pill.frame.midY, before, accuracy: 20)
        tap(app.buttons["Undo"])
        XCTAssertTrue(app.staticTexts["Undone"].waitForExistence(timeout: 6))
    }
    @MainActor
    func testCapacityCanBeLeftEmptyAndHoursTurnedOn() {
        let app = start()
        tap(app.buttons["Settings"])
        let row = starting(app.buttons, "Daily capacity")
        XCTAssertTrue(row.waitForExistence(timeout: 6))
        for _ in 0..<4 where !row.isHittable { app.swipeUp() }
        row.tap()
        let hours = app.switches["Suggest times only in working hours"].firstMatch
        XCTAssertTrue(hours.waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertEqual(hours.value as? String, "0")
        hours.switches.firstMatch.flip()
        XCTAssertTrue(app.datePickers.firstMatch.waitForExistence(timeout: 6), app.debugDescription)
        let monday = starting(app.buttons, "Monday")
        for _ in 0..<4 where !monday.isHittable { app.swipeUp() }
        tap(monday)
        tap(app.buttons["Not set"])
        XCTAssertTrue(app.buttons["Monday, Not set"].waitForExistence(timeout: 6), app.debugDescription)
        tap(app.buttons["Day off"])
        XCTAssertTrue(app.buttons["Monday, Day off"].waitForExistence(timeout: 6), app.debugDescription)
        tap(app.buttons["Settings"].firstMatch)
        XCTAssertTrue(starting(app.buttons, "Daily capacity, Working hours 9 AM–6 PM").waitForExistence(timeout: 6), app.debugDescription)
    }
    /// Which of the two lines shows depends on the time of day; both stay away until they are turned on.
    @MainActor
    func testRoutinesAreOffUntilTurnedOn() {
        let app = start()
        let morning = app.buttons["Choose today’s priorities"], evening = app.buttons["See what is left today"]
        XCTAssertFalse(morning.exists || evening.exists)
        tap(app.buttons["Settings"])
        for name in ["Morning priorities", "Evening wrap-up"] {
            let toggle = starting(app.switches, name)
            XCTAssertTrue(toggle.waitForExistence(timeout: 6), app.debugDescription)
            for _ in 0..<4 where !toggle.isHittable { app.swipeUp() }
            XCTAssertEqual(toggle.value as? String, "0")
            toggle.switches.firstMatch.flip()
            wait(for: [expectation(for: NSPredicate(format: "value == '1'"), evaluatedWith: toggle)], timeout: 6)
        }
        tap(app.buttons["Today"])
        let late = Calendar.current.component(.hour, from: Date()) >= 18
        XCTAssertTrue((late ? evening : morning).waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertFalse((late ? morning : evening).exists)
        (late ? evening : morning).tap()
        shows(app, late ? "Everything planned for today is done." : "Nothing is open today.")
        tap(app.buttons["Done"])
        XCTAssertTrue((late ? evening : morning).waitForExistence(timeout: 6))
    }
}
