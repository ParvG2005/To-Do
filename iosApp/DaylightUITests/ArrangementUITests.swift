import XCTest

/// Settings › Preferences and what each choice does, through the real app.
final class ArrangementUITests: XCTestCase {
    @MainActor
    private func start(_ more: [String] = []) -> XCUIApplication {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchArguments = ["-ui-testing", "-AppleLanguages", "(en)", "-AppleLocale", "en_US", "-AppleInterfaceStyle", "Light"] + more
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
    private func button(_ part: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label CONTAINS %@", part)).firstMatch
    }
    @MainActor
    private func seen(_ part: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let found = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", part)).firstMatch
        XCTAssertTrue(found.waitForExistence(timeout: 10), "Couldn't read “\(part)”", file: file, line: line)
    }
    /// Where the page is: Today also has a small strip that scrolls sideways. Read at once, as a scroll view of the
    /// screen before can go away while they are asked one by one.
    @MainActor
    private func page(_ app: XCUIApplication) -> CGRect? {
        func frames(_ part: XCUIElementSnapshot) -> [CGRect] {
            (part.elementType == .scrollView ? [part.frame] : []) + part.children.flatMap(frames)
        }
        return (try? app.snapshot()).flatMap { frames($0).max { $0.height < $1.height } }
    }
    @MainActor
    private func reach(_ element: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<12 {
            let ready = element.waitForExistence(timeout: 1)
            guard let page = self.page(app) else { continue }
            if ready, element.isHittable, element.frame.maxY < page.maxY - 120 { return }
            let before = element.exists ? element.frame : .null
            app.swipeUp(velocity: 400)
            // At the end of the page there is no more room to give.
            if element.exists, element.isHittable, abs(element.frame.minY - before.minY) < 1 { return }
        }
        XCTFail("Couldn't reach \(element)", file: file, line: line)
    }
    @MainActor
    private func preferences(_ app: XCUIApplication) {
        tap(app.buttons["Settings"])
        // Clear of the message at the bottom, which covers it on a short screen.
        reach(button("Opening tab, order of Today", in: app), in: app)
        button("Opening tab, order of Today", in: app).tap()
        XCTAssertTrue(app.staticTexts["Opening and rows"].waitForExistence(timeout: 8))
    }
    /// A menu row, and the choice in the menu that opens over it.
    @MainActor
    private func choose(_ title: String, _ value: String, in app: XCUIApplication) {
        let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
        reach(row, in: app)
        row.tap()
        // The row says the current choice too, so the last one with this name is the one in the menu.
        let choice = app.buttons.matching(NSPredicate(format: "label == %@", value))
        XCTAssertTrue(choice.firstMatch.waitForExistence(timeout: 6))
        choice.element(boundBy: choice.count - 1).tap()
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
    @MainActor
    private func capture(_ title: String, in app: XCUIApplication) {
        tap(app.buttons["Capture"].firstMatch)
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 8))
        field.tap(); field.typeText(title)
        // The row above the keyboard moves with it. A tap on its way misses.
        let add = app.buttons["Add"].firstMatch
        var last = CGRect.null
        for _ in 0..<20 where add.frame != last || !app.keyboards.firstMatch.exists {
            last = add.frame
            RunLoop.current.run(until: Date().addingTimeInterval(0.5))
        }
        tap(add)
        XCTAssertTrue(field.waitForNonExistence(timeout: 8))
    }

    @MainActor
    func testTheChosenTabOpensFirst() {
        let store = "arrange-" + UUID().uuidString
        let app = start(["-ui-store", store])
        preferences(app)
        choose("Open Daylight on", "Plan", in: app)
        seen("Opening tab saved", in: app)
        app.terminate()
        let again = start(["-ui-store", store])
        XCTAssertTrue(again.buttons["Plan"].isSelected, again.debugDescription)
    }

    @MainActor
    func testSectionsMoveWithButtonsAndAFingerAndFold() {
        let app = start(["-ui-sample"])
        preferences(app)
        XCTAssertFalse(app.buttons["Move Now and next up"].isEnabled)
        XCTAssertFalse(app.buttons["Usual order"].exists)
        reach(app.buttons["Move Unscheduled up"], in: app)
        for name in ["Move Unscheduled up", "Move Timeline down"] {
            XCTAssertGreaterThanOrEqual(app.buttons[name].frame.width, 44); XCTAssertGreaterThanOrEqual(app.buttons[name].frame.height, 44)
        }
        func y(_ name: String) -> CGFloat { app.buttons["Move \(name) up"].frame.minY }
        tap(app.buttons["Move Unscheduled up"])
        seen("Order of Today saved", in: app)
        XCTAssertLessThan(y("Unscheduled"), y("Timeline"))
        // By its grip, up over All day.
        let grip = app.descendants(matching: .any)["Drag Unscheduled"].firstMatch, over = app.descendants(matching: .any)["Drag All day"].firstMatch
        // A busy Mac can lose a drag, so try again.
        for _ in 0..<3 where y("Unscheduled") > y("All day") {
            still(grip)
            grip.press(forDuration: 1, thenDragTo: over, withVelocity: 200, thenHoldForDuration: 0.6)
            still(grip)
        }
        XCTAssertLessThan(y("Unscheduled"), y("All day"))
        tap(app.buttons["Usual order"])
        XCTAssertLessThan(y("Timeline"), y("Unscheduled"))
        // Folded here, folded on Today, where the heading opens it again.
        choose("Timeline", "Collapsed", in: app)
        tap(app.buttons["Settings"].firstMatch)
        tap(app.buttons["Today"].firstMatch)
        let heading = app.buttons["Timeline"]
        reach(heading, in: app)
        XCTAssertEqual(heading.value as? String, "Collapsed")
        XCTAssertFalse(app.buttons["Jump to now"].exists)
        heading.tap()
        wait(for: [expectation(for: NSPredicate(format: "value == 'Expanded'"), evaluatedWith: heading)], timeout: 6)
    }

    @MainActor
    func testSwipesFollowTheChoiceAndDeleteCanBeUndone() {
        let app = start()
        capture("Essay", in: app)
        preferences(app)
        choose("Swipe right", "Delete", in: app)
        seen("Moves the task to Recently Deleted. You can undo it.", in: app)
        choose("Swipe left", "Complete", in: app)
        seen("Swipe left saved", in: app)
        tap(app.buttons["Settings"].firstMatch)
        tap(app.buttons["Today"].firstMatch)
        tap(app.buttons["Inbox"])
        seen("Swipe right to delete · Left to complete", in: app)
        let row = app.buttons["Essay"]
        XCTAssertTrue(row.waitForExistence(timeout: 8))
        // To the edge of the screen: on iPhone Duo the list goes on beneath the camera, beside the row.
        // A busy computer can lose the end of a swipe, which leaves Delete showing beside the row. A tap closes it, then swipe again.
        for _ in 0..<3 {
            row.coordinate(withNormalizedOffset: CGVector(dx: 0.05, dy: 0.5)).press(forDuration: 0.05, thenDragTo: row.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.5)).withOffset(CGVector(dx: app.frame.maxX - 8 - row.frame.minX, dy: 0)), withVelocity: .default, thenHoldForDuration: 0.3)
            if row.waitForNonExistence(timeout: 5) { break }
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.5)).tap()
            RunLoop.current.run(until: Date().addingTimeInterval(1))
        }
        XCTAssertFalse(row.exists)
        tap(app.buttons["Undo"])
        XCTAssertTrue(row.waitForExistence(timeout: 8))
        // Everything a swipe does is in the menu too.
        row.hold(until: app.buttons["File or nest"], in: app)
        for name in ["Complete", "File or nest", "Work on it", "Delete"] { XCTAssertTrue(app.buttons[name].waitForExistence(timeout: 6), name) }
    }

    @MainActor
    func testCompactRowsAreTighterAndStillFullTargets() {
        let app = start()
        for n in 1...2 { capture("Task \(n)", in: app) }
        func pitch() -> CGFloat {
            tap(app.buttons["Inbox"])
            XCTAssertTrue(app.buttons["Complete Task 2"].waitForExistence(timeout: 8))
            return abs(app.buttons["Complete Task 1"].frame.midY - app.buttons["Complete Task 2"].frame.midY)
        }
        let roomy = pitch()
        tap(app.buttons["Today"])
        preferences(app)
        choose("Rows", "Compact", in: app)
        seen("Rows are compact", in: app)
        tap(app.buttons["Settings"].firstMatch)
        tap(app.buttons["Today"].firstMatch)
        let tight = pitch()
        XCTAssertLessThan(tight, roomy - 8)
        for name in ["Complete Task 1", "Task 1"] { XCTAssertGreaterThanOrEqual(app.buttons[name].frame.height, 43.9, name) }
    }

    @MainActor
    func testHoursOpenTheirTimesAndCanBeUndone() {
        let app = start()
        preferences(app)
        let sleep = app.switches.matching(NSPredicate(format: "label BEGINSWITH 'Sleeping hours'")).firstMatch
        reach(sleep, in: app)
        XCTAssertEqual(sleep.value as? String, "0")
        XCTAssertFalse(app.staticTexts["Go to sleep"].exists)
        sleep.switches.firstMatch.flip()
        seen("Sleeping hours saved", in: app)
        XCTAssertTrue(app.staticTexts["Go to sleep"].waitForExistence(timeout: 6) && app.staticTexts["Get up"].exists)
        tap(app.buttons["Undo"])
        wait(for: [expectation(for: NSPredicate(format: "value == '0'"), evaluatedWith: sleep)], timeout: 8)
    }

    /// "Jump to now" shows what comes next too, not only the hours that are over.
    @MainActor
    func testJumpToNowLeavesRoomForWhatIsNext() throws {
        // An hour close to now has no label of its own.
        let hour = Calendar.current.component(.hour, from: Date().addingTimeInterval(1200)) + 1
        try XCTSkipIf(hour > 23 || hour == 1, "The day ends before the next hour")
        let app = start(["-ui-sample"])
        preferences(app)
        // The day then has the hour it is now, however early or late the test runs.
        let sleep = app.switches.matching(NSPredicate(format: "label BEGINSWITH 'Sleeping hours'")).firstMatch
        reach(sleep, in: app)
        sleep.switches.firstMatch.flip()
        seen("Sleeping hours saved", in: app)
        tap(app.buttons["Settings"].firstMatch)
        tap(app.buttons["Today"].firstMatch)
        let next = app.staticTexts["\(hour % 12 == 0 ? 12 : hour % 12) \(hour < 12 ? "AM" : "PM")"].firstMatch
        tap(app.buttons["Jump to now"])
        let page = page(app)!
        wait(for: [expectation(for: NSPredicate { _, _ in MainActor.assumeIsolated {
            next.exists && next.frame.minY > page.minY && next.frame.maxY < page.minY + page.height * 0.55
        } }, evaluatedWith: nil)], timeout: 8)
    }

    /// The end of a long page stays clear of the bar, and of a message that makes the bar taller.
    @MainActor
    func testTheEndOfAPageIsReachable() {
        let app = start(["-ui-sample", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"])
        let archived = button("Archived ·", in: app)
        tap(app.buttons["Lists"])
        XCTAssertTrue(archived.waitForExistence(timeout: 8))
        // On iPad the whole page fits.
        if UIDevice.current.userInterfaceIdiom == .phone { XCTAssertGreaterThan(archived.frame.maxY, bar(app), "The page is longer than the screen") }
        endsAboveTheBar(archived, in: app)
        tap(app.buttons["Track"])
        endsAboveTheBar(app.buttons["New tracker"].firstMatch, in: app)
    }
    @MainActor
    private func bar(_ app: XCUIApplication) -> CGFloat { app.buttons["Capture"].firstMatch.frame.minY }
    @MainActor
    private func endsAboveTheBar(_ last: XCUIElement, in app: XCUIApplication, line: UInt = #line) {
        for _ in 0..<5 { app.swipeUp(velocity: .fast) }
        let clear = NSPredicate { _, _ in MainActor.assumeIsolated { last.frame.maxY <= self.bar(app) } }
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: clear, object: nil)], timeout: 4), .completed,
                       "\(last.frame) is under the bar at \(bar(app))", line: line)
    }

    /// With much to catch up on, one tap clears the ticks, so a few can be chosen.
    @MainActor
    func testCatchUpCanStartFromNothing() {
        let app = start(["-ui-sample"])
        tap(app.buttons["Catch up"])
        XCTAssertTrue(app.navigationBars["Catch up"].waitForExistence(timeout: 8))
        let rows = app.scrollViews.buttons.matching(NSPredicate(format: "isSelected == true"))
        XCTAssertGreaterThan(rows.count, 0)
        tap(app.buttons["Clear"])
        seen("0 selected", in: app)
        XCTAssertFalse(app.buttons["Tomorrow"].isEnabled)
        tap(app.buttons["Select all"])
        XCTAssertTrue(app.buttons["Clear"].waitForExistence(timeout: 4))
        XCTAssertTrue(app.buttons["Tomorrow"].isEnabled)
    }

    /// With large text the buttons come before the rows: after them, forty tasks would be scrolled past to move one.
    @MainActor
    func testCatchUpButtonsAreAtHandWithLargeText() {
        let app = start(["-ui-sample", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"])
        reach(app.buttons["Catch up"], in: app)
        tap(app.buttons["Catch up"])
        XCTAssertTrue(app.navigationBars["Catch up"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["Choose date"].waitForExistence(timeout: 4))
        XCTAssertTrue(app.buttons["Choose date"].isHittable)
    }

    /// The name of a new list can be typed at once, and it has a heading once the placeholder is gone.
    @MainActor
    func testANewListTakesItsNameWithoutATap() {
        let app = start()
        tap(app.buttons["Lists"])
        tap(app.buttons["New list"].firstMatch)
        XCTAssertTrue(app.textFields["List name"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 8), "The field has the keyboard")
        app.typeText("Home")
        XCTAssertEqual(app.textFields["List name"].value as? String, "Home")
        XCTAssertTrue(app.staticTexts["Name"].exists, app.debugDescription)
        tap(app.buttons["Save"])
        seen("Home", in: app)
    }
}
