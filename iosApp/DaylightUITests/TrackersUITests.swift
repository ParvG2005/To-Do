import XCTest

/// Logging with one tap and looking back at a tracker, through the real app.
final class TrackersUITests: XCTestCase {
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
    private func tap(_ element: XCUIElement, wait: TimeInterval = 8, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: wait), "Couldn't find \(element)", file: file, line: line)
        element.tap()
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
    private func button(_ part: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label CONTAINS %@", part)).firstMatch
    }
    /// Typing lets the keyboard slide away and back for a moment, and the sheet moves with it.
    @MainActor
    private func settle(_ element: XCUIElement) {
        var last = CGRect.null, still = 0
        for _ in 0..<24 where still < 3 {
            RunLoop.current.run(until: Date().addingTimeInterval(0.4))
            still = element.frame == last ? still + 1 : 0
            last = element.frame
        }
    }
    /// An entry in the sheet of a date. The page behind it lists the same ones.
    @MainActor
    private func entry(_ words: String, in app: XCUIApplication) -> XCUIElement {
        XCTAssertTrue(app.buttons["Log for this day"].waitForExistence(timeout: 8))
        // One of the page can go away while they are read.
        let found = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", words)).allElementsBoundByIndex.first { $0.exists && $0.isHittable }
        XCTAssertNotNil(found, "Couldn't find an entry of \(words)")
        return found ?? app.buttons[words]
    }
    /// Scrolls until it is clear of the bar at the bottom.
    @MainActor
    private func reach(_ element: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<14 {
            if element.waitForExistence(timeout: 1.5), element.isHittable, element.frame.maxY < app.frame.maxY - 140 { return }
            app.scrollViews.firstMatch.swipeUp(velocity: 500)
        }
        XCTFail("Couldn't reach \(element)", file: file, line: line)
    }
    /// The date of a cell in the month, as a screen reader says it.
    private func day(_ n: Int) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX"); f.dateFormat = "EEEE d MMMM"
        return f.string(from: Calendar.current.date(byAdding: .day, value: n, to: .now)!)
    }

    @MainActor
    func testAGlassChangesTheRingAndTheEntryAndUndoReversesBoth() {
        let app = start()
        tap(app.buttons["Track"])
        tap(app.buttons["New tracker"])
        tap(app.buttons["Continue"])
        tap(app.buttons["Done"])
        tap(app.buttons["Log 250 ml to Water"])
        seen("Water · 250 ml added", in: app)
        seen("1 of 8 glasses", in: app)
        // Logging does not open the page; that is a control of its own.
        let details = button("View Water details", in: app)
        for control in [details, app.buttons["Log 250 ml to Water"], app.buttons["Log 1 L to Water"], app.buttons["Log another amount to Water"]] {
            XCTAssertGreaterThanOrEqual(control.frame.width, 44, "\(control)")
            XCTAssertGreaterThanOrEqual(control.frame.height, 43.9, "\(control)")
        }
        details.tap()
        let today = button(day(0) + ", Today", in: app)
        reach(today, in: app)
        XCTAssertEqual(today.label, day(0) + ", Today, Logged, 250 ml")
        today.tap()
        entry("1 glass", in: app).tap()
        XCTAssertTrue(app.navigationBars["Edit entry"].waitForExistence(timeout: 8))
        tap(app.buttons["Cancel"])
        app.scrollViews.firstMatch.swipeDown(velocity: .fast)
        app.scrollViews.firstMatch.swipeDown(velocity: .fast)
        tap(app.buttons["Log 500 ml to Water"])
        seen("3 of 8 glasses", in: app)
        tap(app.buttons["Undo"])
        seen("1 of 8 glasses", in: app)
    }

    /// The clock chosen in Settings is the one to set a time with, on a phone that uses the other.
    @MainActor
    func testTimesAreSetWithTheChosenClock() {
        let app = start(["-ui-trackers"])
        tap(app.buttons["Settings"])
        tap(button("Time format", in: app))
        tap(app.buttons["24-hour"])
        XCTAssertTrue(button("Time format, 24-hour", in: app).waitForExistence(timeout: 8))
        tap(app.buttons["Today"].firstMatch)
        tap(app.buttons["Track"])
        tap(button("View Water details", in: app))
        tap(app.buttons["Log Water"])
        XCTAssertTrue(app.navigationBars["Log Water"].waitForExistence(timeout: 8))
        let halves = app.descendants(matching: .any).matching(NSPredicate(format: "label ENDSWITH 'AM' OR label ENDSWITH 'PM' OR value ENDSWITH 'AM' OR value ENDSWITH 'PM'"))
        XCTAssertTrue(app.staticTexts["Time"].waitForExistence(timeout: 8))
        XCTAssertEqual(halves.count, 0, halves.firstMatch.debugDescription)
    }

    /// On iPad the number pad once swallowed the first taps on a menu below it.
    @MainActor
    func testAMenuOpensOnTheFirstTapAfterANumber() {
        let app = start()
        tap(app.buttons["Track"])
        tap(app.buttons["New tracker"])
        tap(app.buttons["Continue"])
        let value = app.textFields["Target"], menu = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Target'")).firstMatch
        for _ in 0..<6 where !(value.exists && menu.exists && menu.isHittable) { app.collectionViews.firstMatch.swipeUp(velocity: .slow) }
        tap(value)
        value.typeText("9")
        settle(menu)
        tap(menu)
        XCTAssertTrue(app.buttons["Entry count"].waitForExistence(timeout: 4), "The menu didn't open")
    }

    @MainActor
    func testAnAmountOfOnesOwn() {
        let app = start(["-ui-trackers"])
        tap(app.buttons["Track"])
        tap(app.buttons["Log another amount to Water"])
        let field = app.alerts.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 8))
        XCTAssertFalse(app.alerts.buttons["Log"].isEnabled)
        field.typeText("330")
        tap(app.alerts.buttons["Log"])
        seen("Water · 330 ml added", in: app)
        seen("4.3 of 8 glasses", in: app)
        tap(app.buttons["Undo"])
        seen("3 of 8 glasses", in: app)
    }

    @MainActor
    func testFavouritesAndAmountsAreChosenOnThePage() {
        let app = start(["-ui-trackers"])
        tap(app.buttons["Track"])
        let calm = app.buttons["View Meditation details"], water = app.buttons["View Water details"]
        XCTAssertTrue(calm.waitForExistence(timeout: 10))
        XCTAssertLessThan(calm.frame.minX + calm.frame.minY * 10, water.frame.minX + water.frame.minY * 10, "The favourite stands first")
        XCTAssertTrue((calm.value as? String)?.contains("Favourite") == true)
        calm.tap()
        let star = app.switches.matching(NSPredicate(format: "label BEGINSWITH 'Favourite'")).firstMatch
        reach(star, in: app)
        XCTAssertEqual(star.value as? String, "1")
        star.switches.firstMatch.tap()
        seen("Removed from favourites", in: app)
        tap(button("Quick amounts", in: app))
        XCTAssertTrue(app.buttons["Remove 5 minutes"].waitForExistence(timeout: 8))
        XCTAssertFalse(app.buttons["Save"].isEnabled, "Nothing is changed yet")
        for old in ["5 minutes", "10 minutes", "20 minutes"] { tap(app.buttons["Remove " + old]) }
        XCTAssertFalse(app.buttons["Save"].isEnabled)
        let field = app.textFields.firstMatch
        for amount in ["40", "12"] { tap(field); field.typeText(amount); tap(app.buttons["Add"]) }
        tap(app.buttons["Save"])
        seen("Quick amounts saved", in: app)
        app.scrollViews.firstMatch.swipeDown(velocity: .fast)
        app.scrollViews.firstMatch.swipeDown(velocity: .fast)
        XCTAssertTrue(app.buttons["Log 12 minutes to Meditation"].waitForExistence(timeout: 8))
        tap(app.buttons["Track"].firstMatch)
        XCTAssertTrue(calm.waitForExistence(timeout: 8))
        XCTAssertGreaterThan(calm.frame.minX + calm.frame.minY * 10, water.frame.minX + water.frame.minY * 10)
    }

    @MainActor
    func testADoseIsConfirmedAndASecondOneAsksAboutTheFirst() {
        let app = start(["-ui-trackers"])
        tap(app.buttons["Track"])
        reach(app.buttons["View Vitamin D details"], in: app)
        app.buttons["View Vitamin D details"].tap()
        let taken = app.buttons.matching(NSPredicate(format: "label == 'Taken'"))
        tap(taken.firstMatch)
        XCTAssertTrue(app.alerts.staticTexts["Log the 12:05 AM dose as taken?"].waitForExistence(timeout: 8), app.debugDescription)
        tap(app.alerts.buttons["Cancel"])
        XCTAssertEqual(taken.count, 2)
        tap(taken.firstMatch)
        tap(app.alerts.buttons["Log dose"])
        seen("Dose logged", in: app)
        wait(for: [expectation(for: NSPredicate(format: "count == 1"), evaluatedWith: taken)], timeout: 8)
        tap(taken.firstMatch)
        XCTAssertTrue(app.alerts.staticTexts["You logged a dose a few minutes ago. Log the 12:10 AM dose as taken too?"].waitForExistence(timeout: 8))
        tap(app.alerts.buttons["Cancel"])
        // The log sheet asks the same before a second dose. Its button is under the message for a moment.
        XCTAssertTrue(text("Dose logged", in: app).waitForNonExistence(timeout: 20))
        tap(app.buttons["Log Vitamin D"])
        tap(taken.firstMatch.exists && taken.count > 1 ? taken.element(boundBy: taken.count - 1) : taken.firstMatch)
        tap(app.buttons["Save entry"])
        XCTAssertTrue(app.alerts.staticTexts["You logged a dose a few minutes ago. Log another?"].waitForExistence(timeout: 8))
        tap(app.alerts.buttons["Log again"])
        XCTAssertTrue(app.buttons["Save entry"].waitForNonExistence(timeout: 8))
    }

    @MainActor
    func testTheChartAndTheMonthOpenADateToChangeOrDelete() {
        let app = start(["-ui-trackers"])
        tap(app.buttons["Track"])
        tap(app.buttons["View Water details"])
        // A bar opens its date. The week can start today, so look at the one before.
        tap(app.buttons["Previous Week"])
        let bar = app.otherElements.matching(NSPredicate(format: "value ENDSWITH 'glasses'")).firstMatch
        XCTAssertTrue(bar.waitForExistence(timeout: 8), app.debugDescription)
        reach(bar, in: app)
        bar.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.7)).tap()
        XCTAssertTrue(app.buttons["Log for this day"].waitForExistence(timeout: 8), app.debugDescription)
        tap(app.buttons["Done"])
        // Two entries of yesterday: one is changed, the other deleted.
        let calendar = Calendar.current
        let day = button(day(-1), in: app)
        reach(app.buttons["Previous month"], in: app)
        if calendar.component(.day, from: .now) == 1 { app.buttons["Previous month"].tap() }
        reach(day, in: app)
        XCTAssertTrue(day.label.hasSuffix("Goal missed, 1.75 L"), day.label)
        day.tap()
        entry("6 glasses", in: app).tap()
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 8))
        field.tap(); field.typeText(XCUIKeyboardKey.delete.rawValue + "7")
        tap(app.buttons["Save"])
        seen("Entry saved", in: app)
        XCTAssertTrue(button(self.day(-1) + ", Goal met, 2 L", in: app).waitForExistence(timeout: 8), day.label)
        day.tap()
        entry("1 glass", in: app).tap()
        let delete = app.buttons["Delete entry"].firstMatch
        for _ in 0..<4 where !delete.isHittable { app.swipeUp() }
        tap(delete)
        tap(app.buttons.matching(NSPredicate(format: "label == 'Delete entry'")).element(boundBy: 1))
        seen("Entry deleted", in: app)
        XCTAssertTrue(button(self.day(-1) + ", Goal missed, 1.75 L", in: app).waitForExistence(timeout: 8), day.label)
        seen("reached on", in: app)
    }
}
