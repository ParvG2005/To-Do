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

    @MainActor
    func testBackupNavigation() {
        let app = start()
        tap(app.buttons["Settings"])
        let data = app.buttons["Export and restore"]
        XCTAssertTrue(data.waitForExistence(timeout:6))
        if !data.isHittable { app.swipeUp() }
        tap(data)
        XCTAssertTrue(app.buttons["Export all data"].waitForExistence(timeout:6))
        XCTAssertTrue(app.buttons["Restore from file…"].exists)
        XCTAssertTrue(app.switches.firstMatch.exists)
        XCTAssertEqual(app.switches.firstMatch.value as? String,"0")
        tap(app.buttons["Export all data"])
        let cancel = app.descendants(matching:.any)["Cancel"].firstMatch
        XCTAssertTrue(cancel.waitForExistence(timeout:10),app.debugDescription)
        cancel.tap()
        tap(app.buttons["Restore from file…"])
        XCTAssertTrue(cancel.waitForExistence(timeout:10),app.debugDescription)
        cancel.tap()
        XCTAssertTrue(app.buttons["Export all data"].waitForExistence(timeout:6))
    }

    @MainActor
    func testHardwareKeyboard() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad,"iPad hardware keyboard test")
        let app = start()
        app.typeKey("2",modifierFlags:.command)
        XCTAssertTrue(app.staticTexts["Inbox zero"].waitForExistence(timeout:6))
        app.typeKey("3",modifierFlags:.command)
        XCTAssertTrue(app.staticTexts["Your lists"].waitForExistence(timeout:6))
        app.typeKey("4",modifierFlags:.command)
        XCTAssertTrue(app.segmentedControls.buttons["Week"].firstMatch.waitForExistence(timeout:6))
        app.typeKey("5",modifierFlags:.command)
        XCTAssertTrue(app.buttons["New tracker"].waitForExistence(timeout:6))
        app.typeKey("1",modifierFlags:.command)
        XCTAssertTrue(app.buttons["FirstCapture"].waitForExistence(timeout:6))
        app.typeKey("f",modifierFlags:.command)
        XCTAssertTrue(app.textFields["TaskSearch"].waitForExistence(timeout:6))
        tap(app.buttons["Cancel"])
        app.typeKey("n",modifierFlags:.command)
        let title = app.descendants(matching:.any)["TaskTitle"].firstMatch
        tap(title)
        title.typeText("Pack bag today")
        tap(app.buttons["Add"])
        tap(app.buttons.matching(NSPredicate(format:"label BEGINSWITH %@", "Pack bag")).firstMatch)
        XCTAssertTrue(app.buttons["Complete"].waitForExistence(timeout:6))
        // Send a line feed. The simulator maps XCUIKeyboardKey.return to a control sequence.
        app.typeKey("\n",modifierFlags:.command)
        XCTAssertTrue(app.buttons["Reopen"].waitForExistence(timeout:6),app.debugDescription)
        app.typeKey("1",modifierFlags:.command)
        XCTAssertTrue(app.buttons["Reopen Pack bag"].waitForExistence(timeout:6))
        app.typeKey("z",modifierFlags:.command)
        XCTAssertTrue(app.buttons["Complete Pack bag"].waitForExistence(timeout:6))
        app.typeKey("z",modifierFlags:[.command,.shift])
        XCTAssertTrue(app.buttons["Reopen Pack bag"].waitForExistence(timeout:6))
    }
}
