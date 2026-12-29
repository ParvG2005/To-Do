import XCTest

/// My progress through the real app, over the shared sample library: the third day of a week, with a week behind it.
final class ProgressUITests: XCTestCase {
    @MainActor
    private func start(_ more: [String] = [], sample: Bool = true) -> XCUIApplication {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchArguments = ["-ui-testing", "-AppleLanguages", "(en)", "-AppleLocale", "en_US", "-AppleInterfaceStyle", "Light"] + more
        if sample { app.launchArguments += ["-ui-sample"] }
        app.launch()
        XCTAssertTrue(app.buttons["Today"].waitForExistence(timeout: 40))
        return app
    }
    @MainActor
    private func tap(_ element: XCUIElement, wait: TimeInterval = 8, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: wait), "Couldn't find \(element)\n\(XCUIApplication().debugDescription)", file: file, line: line)
        element.tapWhenStill()
    }
    @MainActor
    private func text(_ part: String, in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", part)).firstMatch
    }
    @MainActor
    private func seen(_ part: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(text(part, in: app).waitForExistence(timeout: 10), "Couldn't read “\(part)”", file: file, line: line)
    }
    @MainActor
    private func row(_ start: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", start)).firstMatch
    }
    /// Scrolls until it can be tapped. The last answer can't be, so this also waits for the new one.
    @MainActor
    private func reach(_ element: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<14 {
            if element.waitForExistence(timeout: 1.5), element.isHittable, element.isEnabled {
                // A tap on a page that still glides only stops it.
                var last = CGRect.null
                for _ in 0..<20 where element.frame != last {
                    last = element.frame
                    RunLoop.current.run(until: Date().addingTimeInterval(0.3))
                }
                if element.isHittable { return }
            }
            app.scrollViews.firstMatch.swipeUp(velocity: 700)
        }
        XCTFail("Couldn't reach \(element)", file: file, line: line)
    }
    @MainActor
    private func openProgress(_ app: XCUIApplication, _ period: String = "Week") {
        tap(app.buttons["Profile"])
        tap(row("My progress", in: app))
        tap(app.buttons[period])
    }
    /// "14 – 20 Dec" of the week `n` weeks away. The sample makes today the third day of it.
    private func week(_ n: Int) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX"); f.dateFormat = "d MMM"
        let first = Calendar.current.date(byAdding: .day, value: 7 * n - 2, to: .now)!
        return f.string(from: first) + " – " + f.string(from: Calendar.current.date(byAdding: .day, value: 6, to: first)!)
    }

    @MainActor
    func testEveryNumberOpensItsTasksAndTheWayBackKeepsThePlace() {
        let app = start()
        tap(app.buttons["Profile"])
        seen("3 of 6 done today", in: app)
        tap(row("My progress", in: app))
        tap(app.buttons["Week"])
        seen("8 of 13 done", in: app)
        seen("Compared with last week", in: app)
        tap(app.buttons["Previous week"])
        seen(week(-1), in: app)
        tap(app.buttons["Filter"])
        tap(app.collectionViews.buttons.matching(NSPredicate(format: "label BEGINSWITH 'List'")).firstMatch)
        tap(app.buttons["Placement"].firstMatch)
        tap(app.buttons["Done"])
        XCTAssertTrue(app.buttons["Remove filter: Placement"].waitForExistence(timeout: 6))
        let postponed = row("Postponed", in: app)
        reach(postponed, in: app)
        let place = postponed.frame.minY
        postponed.tap()
        seen("Aptitude set 2", in: app)
        seen(week(-1) + " · Placement", in: app)
        XCTAssertFalse(text("Groceries", in: app).exists, "Only what is behind the number")
        tap(row("Aptitude set 2", in: app))
        tap(app.buttons["Back"])
        tap(app.buttons["My progress"])
        XCTAssertTrue(postponed.waitForExistence(timeout: 6))
        XCTAssertEqual(postponed.frame.minY, place, accuracy: 2)
        app.scrollViews.firstMatch.swipeDown(velocity: .fast)
        app.scrollViews.firstMatch.swipeDown(velocity: .fast)
        seen(week(-1), in: app)
        tap(app.buttons["Remove filter: Placement"])
        XCTAssertTrue(app.buttons["Remove filter: Placement"].waitForNonExistence(timeout: 6))
    }

    @MainActor
    func testWorkMovesFromAFullDayAndNothingMovesByItself() {
        let app = start()
        openProgress(app)
        let move = app.buttons["Move work"].firstMatch
        reach(move, in: app)
        seen("is over by 2 hours", in: app)
        move.tap()
        tap(row("Company research", in: app))
        // The day that has room is offered, and nothing is saved yet.
        tap(row("Move to", in: app))
        XCTAssertTrue(text("is over by 2 hours", in: app).waitForNonExistence(timeout: 10))
    }

    @MainActor
    func testEachChartIsOneSentence() {
        let app = start()
        openProgress(app)
        let bars = app.images.matching(NSPredicate(format: "label BEGINSWITH 'Planned time each day'")).firstMatch
        reach(bars, in: app)
        XCTAssertTrue(bars.label.contains("8 hours of 6 hours, over by 2 hours"), bars.label)
        reach(app.images.matching(NSPredicate(format: "label BEGINSWITH 'Planned and done each day'")).firstMatch, in: app)
        app.scrollViews.firstMatch.swipeDown(velocity: .fast)
        app.scrollViews.firstMatch.swipeDown(velocity: .fast)
        tap(app.buttons["Day"])
        let line = app.images.matching(NSPredicate(format: "label BEGINSWITH 'The day in order'")).firstMatch
        reach(line, in: app)
        XCTAssertTrue(line.label.contains("Seminar slides, 1 hour 30 minutes, overlaps"), line.label)
    }

    @MainActor
    func testANewLibraryAndAWeekToCome() {
        let app = start(sample: false)
        openProgress(app)
        seen("Nothing was planned", in: app)
        seen("Nothing finished or moved yet.", in: app)
        XCTAssertFalse(text("Carried over", in: app).exists)
        XCTAssertEqual(app.images.matching(NSPredicate(format: "label BEGINSWITH 'Planned'")).count, 0)
        tap(app.buttons["Next week"])
        XCTAssertTrue(text("Nothing finished or moved", in: app).waitForNonExistence(timeout: 10))
        XCTAssertFalse(text("Compared with", in: app).exists || text("How it went", in: app).exists)
    }

    @MainActor
    func testPlanOpensItWithItsDatesAndKeepsThem() {
        let app = start()
        tap(app.buttons["Plan"])
        tap(app.buttons["Week"])
        tap(app.buttons["Next"])
        tap(app.buttons["More"].firstMatch)
        tap(app.buttons["My progress"])
        // Next week may be next year, which My progress adds.
        seen(week(1).components(separatedBy: " – ")[0], in: app)
        tap(app.buttons["Plan"].firstMatch)
        XCTAssertTrue(app.buttons["Week"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["Week"].isSelected)
        seen(week(1), in: app)
    }

    @MainActor
    func testLargeTextAndLandscapeReachEverything() {
        let app = start(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"])
        openProgress(app)
        seen("8 of 13 done", in: app)
        let screen = app.windows.firstMatch.frame
        for name in ["Previous week", "Next week", "Filter"] {
            let button = app.buttons[name]
            XCTAssertTrue(button.isHittable && screen.contains(button.frame), "\(name) \(button.frame)")
            XCTAssertTrue(button.frame.width >= 43.5 && button.frame.height >= 43.5, "\(name) \(button.frame)")
        }
        reach(app.buttons["Move work"].firstMatch, in: app)
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        reach(row("Each day", in: app), in: app)
        row("Each day", in: app).tap()
        seen("Capacity 6 hours", in: app)
    }
}
