import XCTest

final class DaylightUITests: XCTestCase {
    @MainActor
    private func start(dark: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = [
            "-ui-testing", "-AppleLanguages", "(en)", "-AppleLocale", "en_US",
            "-AppleInterfaceStyle", dark ? "Dark" : "Light"
        ]
        app.launch()
        XCTAssertTrue(app.buttons["FirstCapture"].waitForExistence(timeout: 15), "Expected an isolated first launch")
        return app
    }

    @MainActor
    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 6), "Couldn't find \(element)", file: file, line: line)
        element.tap()
    }

    @MainActor
    func testCaptureDeadlineCompleteAndUndoAcrossTabs() {
        let app = start()
        tap(app.buttons["FirstCapture"])
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(field)
        field.typeText("Buy milk today")
        XCTAssertTrue(app.buttons["Remove parsed date"].waitForExistence(timeout: 5))
        tap(app.buttons["Add"])
        let pending = app.buttons["Complete Buy milk"]
        let complete = app.buttons["Reopen Buy milk"]
        XCTAssertTrue(pending.waitForExistence(timeout: 6), "Capture should strip the date phrase and file the task under Today")
        tap(app.buttons["Inbox"])
        XCTAssertTrue(app.buttons["Search"].waitForExistence(timeout: 5))
        tap(pending)
        XCTAssertTrue(complete.waitForExistence(timeout: 5))
        tap(app.buttons["Today"])
        XCTAssertTrue(complete.waitForExistence(timeout: 5))
        tap(app.buttons["More"])
        tap(app.buttons["Undo"])
        XCTAssertTrue(pending.waitForExistence(timeout: 5))
        tap(app.buttons["More"])
        tap(app.buttons["Redo"])
        XCTAssertTrue(complete.waitForExistence(timeout: 5))
    }

    @MainActor
    func testPhaseOneNavigationInDarkMode() {
        let app = start(dark: true)
        XCTAssertTrue(app.buttons["Plan"].exists)
        XCTAssertTrue(app.buttons["Track"].exists)
        tap(app.buttons["Inbox"])
        XCTAssertTrue(app.staticTexts["Inbox zero"].waitForExistence(timeout: 5))
        tap(app.buttons["Search"])
        XCTAssertTrue(app.textFields["TaskSearch"].waitForExistence(timeout: 5))
        tap(app.buttons["Cancel"])
        tap(app.buttons["Lists"])
        XCTAssertTrue(app.staticTexts["Your lists"].waitForExistence(timeout: 5))
        tap(app.buttons["Today"])
        tap(app.buttons["Settings"])
        XCTAssertTrue(app.staticTexts["Settings"].waitForExistence(timeout: 5))
    }

    @MainActor
    func testPlanPeriods() {
        let app = start()
        tap(app.buttons["Plan"])
        for tab in ["Week","Month","Custom","Day"] {
            let button = app.segmentedControls.buttons[tab].firstMatch
            tap(button)
            XCTAssertTrue(button.isSelected)
        }
        tap(app.buttons["Next"])
        tap(app.buttons["Previous"])
        tap(app.buttons["Today"])
        XCTAssertTrue(app.buttons["FirstCapture"].waitForExistence(timeout:5))
    }

    @MainActor
    func testTrackWaterAndReopenFromToday() {
        let app = start()
        tap(app.buttons["Track"])
        tap(app.buttons["New tracker"])
        tap(app.buttons["Continue"])
        tap(app.buttons["Done"])
        let log = app.buttons["Log Water"]
        tap(log)
        tap(app.buttons["Today"])
        XCTAssertTrue(app.staticTexts["Check-ins"].firstMatch.waitForExistence(timeout:5) ||
                      app.staticTexts["CHECK-INS"].firstMatch.exists)
        tap(app.buttons["Track"])
        XCTAssertTrue(log.waitForExistence(timeout:5))
    }
}
