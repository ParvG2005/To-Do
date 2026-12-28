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
    func testAssistantPreview() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-ui-testing", "-daylight-assistant-preview", "-AppleLanguages", "(en)",
                               "-AppleLocale", "en_US", "-AppleInterfaceStyle", "Light"]
        app.launch()
        func screen(_ name: String) {
            let image = XCTAttachment(screenshot: app.screenshot())
            image.name = name
            image.lifetime = .keepAlways
            add(image)
        }
        let orb = app.descendants(matching: .any)["AssistantOrb"].firstMatch
        let confirm = app.buttons["ConfirmAssistant"]
        func ask(_ request: String) {
            tap(orb)
            let input = app.descendants(matching: .any)["AssistantInput"].firstMatch
            tap(input)
            input.typeText(request)
            tap(app.buttons["Send request"])
        }
        XCTAssertTrue(orb.waitForExistence(timeout: 15))
        XCTAssertFalse(orb.frame.intersects(app.buttons["FirstCapture"].frame))
        // A fresh library has no templates, so the template shortcut is hidden on first launch.
        XCTAssertFalse(app.buttons["Start from a template"].exists)
        XCTAssertFalse(orb.frame.intersects(app.buttons["Capture"].frame))
        screen("Assistant orb")
        ask("Add Buy printer ink, add Return library books and add Pick up dry cleaning")
        XCTAssertTrue(confirm.waitForExistence(timeout: 6))
        screen("Review changes")
        tap(confirm)
        ask("Delete Buy printer ink")
        XCTAssertTrue(confirm.waitForExistence(timeout: 6))
        XCTAssertEqual(confirm.label, "Delete 1 task")
        screen("Delete confirmation")
        tap(app.buttons["Cancel"])
        ask("Delete \"Buy printer ink\", not \"Return library books\".")
        XCTAssertTrue(confirm.waitForExistence(timeout: 6))
        XCTAssertEqual(confirm.label, "Delete 1 task")
        tap(confirm)
        tap(app.buttons["Inbox"])
        XCTAssertTrue(app.buttons["Complete Return library books"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["Complete Buy printer ink"].exists)
        tap(app.buttons["Today"])
        ask("What should I take for this headache?")
        XCTAssertTrue(app.buttons["Log 2 glasses of water"].waitForExistence(timeout: 6))
        XCTAssertFalse(confirm.exists)
        screen("Refusal")
        tap(app.buttons["Close Assistant"])
        app.terminate()
        app.launchArguments[1] = "-daylight-paywall-preview"
        app.launch()
        tap(app.buttons["Settings"])
        screen("Assistant settings")
        tap(app.buttons["OpenDaylightPro"])
        let monthly = app.buttons["Pro.monthly"]
        XCTAssertTrue(monthly.waitForExistence(timeout: 6))
        screen("Daylight Pro")
        tap(monthly)
        XCTAssertTrue(app.buttons["StartPro"].label.contains("$1.99"))
    }

    /// Typing in a test hides the on-screen keyboard for a few seconds, and a sheet moves and scales with it.
    /// Waits until the keyboard is back and the element stays put.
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

    @MainActor
    func testDoubleTapAddsOneTaskAndUndoRemovesIt() {
        let app = start()
        tap(app.buttons["FirstCapture"])
        let title = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(title)
        title.typeText("Review draft today")
        settle(app.buttons["Add"], in: app)
        app.buttons["Add"].doubleTap()
        let item = app.buttons.matching(identifier: "Complete Review draft")
        XCTAssertTrue(item.firstMatch.waitForExistence(timeout: 6))
        // Today can display the same task in more than one section.
        tap(app.buttons["Inbox"])
        XCTAssertTrue(item.firstMatch.waitForExistence(timeout: 6))
        XCTAssertEqual(item.count, 1)
        tap(app.buttons["More"])
        // The menu's own Undo: the message above the capture bar has one too.
        tap(app.collectionViews.buttons["Undo"])
        XCTAssertTrue(app.staticTexts["Inbox zero"].waitForExistence(timeout: 6))
        XCTAssertEqual(item.count, 0)
    }

    @MainActor
    func testCaptureSurvivesRotationAndResume() {
        let app = start()
        let device = XCUIDevice.shared
        defer { device.orientation = .portrait }
        tap(app.buttons["FirstCapture"])
        let title = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(title)
        title.typeText("Check draft")
        device.orientation = .landscapeLeft
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        XCTAssertEqual(title.value as? String, "Check draft")
        device.orientation = .portrait
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        XCTAssertEqual(title.value as? String, "Check draft")
        // Opening another app sends Daylight to the background on every device; iPhone Duo's simulator ignores Home.
        XCUIApplication(bundleIdentifier: "com.apple.Preferences").activate()
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 15) || app.state == .runningBackgroundSuspended)
        app.activate()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 6))
        XCTAssertEqual(title.value as? String, "Check draft")
        title.typeText(" today")
        XCTAssertEqual(title.value as? String, "Check draft today")
        app.buttons["Add"].doubleTap()
        tap(app.buttons["Inbox"])
        let items = app.buttons.matching(identifier: "Complete Check draft")
        XCTAssertTrue(items.firstMatch.waitForExistence(timeout: 6))
        XCTAssertEqual(items.count, 1)
    }

    @MainActor
    func testCaptureDeadlineCompleteAndUndoAcrossTabs() {
        let app = start()
        tap(app.buttons["FirstCapture"])
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(field)
        field.typeText("Buy milk today")
        XCTAssertTrue(app.switches["Deadline"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.switches["Deadline"].value as? String, "1")
        XCTAssertFalse(app.buttons["Remove parsed date"].exists, "The deadline shows only in its row")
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
        // The menu's own Undo: the message above the capture bar has one too.
        tap(app.collectionViews.buttons["Undo"])
        XCTAssertTrue(pending.waitForExistence(timeout: 5))
        tap(app.buttons["More"])
        tap(app.buttons["Redo"])
        XCTAssertTrue(complete.waitForExistence(timeout: 5))
    }

    @MainActor
    func testClearingTheDeadlineRowDropsTheTypedDate() {
        let app = start()
        tap(app.buttons["FirstCapture"])
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(field)
        field.typeText("Buy milk today")
        let deadline = app.switches["Deadline"]
        XCTAssertTrue(deadline.waitForExistence(timeout: 5))
        let knob = deadline.switches.firstMatch
        tap(knob.exists ? knob : deadline, until: !deadline.exists)
        tap(app.buttons["Add"], until: !field.exists)
        tap(app.buttons["Inbox"])
        XCTAssertTrue(app.buttons["Complete Buy milk today"].waitForExistence(timeout: 6), app.debugDescription)
        tap(app.buttons["Today"])
        XCTAssertFalse(app.staticTexts["All day · 1"].exists, "Nothing is due today")
    }

    @MainActor
    func testTypedDayFitsItsDateBeforeDetailsOpens() {
        let app = start()
        tap(app.buttons["FirstCapture"])
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(field)
        field.typeText("Pay fees by 1 May 2027")
        let day = app.datePickers["Deadline date"]
        XCTAssertTrue(day.waitForExistence(timeout: 5), app.debugDescription)
        // Against its row, because the sheet shrinks a little while the keyboard is away. Read at once:
        // the keyboard coming back redraws the picker, which would hide a wrong width.
        func share() -> CGFloat {
            for _ in 0..<10 {
                let before = app.switches["Deadline"].firstMatch.frame.width, width = day.frame.width
                if app.switches["Deadline"].firstMatch.frame.width == before { return width / before }
            }
            return 0
        }
        let short = share()
        tap(app.buttons["Details"], until: app.textFields["Tags, separated by commas"].exists)
        XCTAssertEqual(short, share(), accuracy: 0.005, "A wider picker would leave the day indented")
    }

    @MainActor
    func testListsHasOneSearchAndSettingsHasThreeGroups() {
        let app = start()
        tap(app.buttons["Lists"])
        XCTAssertTrue(app.buttons["Search tasks and notes"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["Search"].exists)
        tap(app.buttons["Search tasks and notes"])
        XCTAssertTrue(app.textFields["TaskSearch"].waitForExistence(timeout: 5))
        tap(app.buttons["Cancel"])
        tap(app.buttons["Today"])
        tap(app.buttons["Settings"])
        XCTAssertTrue(app.staticTexts["General"].waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertTrue(app.staticTexts["Planning and privacy"].exists)
        XCTAssertTrue(app.staticTexts["Data and about"].exists)
        for old in ["Assistant", "Calendar", "Planning", "Privacy", "Health", "Data", "About"] {
            XCTAssertFalse(app.staticTexts[old].exists, "\(old) is no longer a group of its own")
        }
        XCTAssertTrue(app.buttons["Export and restore"].exists)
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
        XCTAssertTrue(app.staticTexts["Check-ins · 1"].firstMatch.waitForExistence(timeout:5))
        XCTAssertTrue(app.buttons.matching(NSPredicate(format:"label CONTAINS %@","1 of 8 glasses")).firstMatch.exists, app.debugDescription)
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
        // The system file picker can take well over ten seconds to open for the first time on a new simulator.
        XCTAssertTrue(cancel.waitForExistence(timeout:40),app.debugDescription)
        cancel.tap()
        tap(app.buttons["Restore from file…"])
        XCTAssertTrue(cancel.waitForExistence(timeout:40),app.debugDescription)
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

    // MARK: Tags screen and Blocked search chip

    @MainActor
    private func capture(_ app: XCUIApplication, _ title: String, tags: String? = nil, prerequisite: String? = nil) {
        let first = app.buttons["FirstCapture"]
        if first.exists && first.isHittable { first.tap() } else { tap(app.buttons["Capture"].firstMatch) }
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(field)
        field.typeText(title)
        if tags != nil || prerequisite != nil {
            tap(app.buttons["Details"], until: app.textFields["Tags, separated by commas"].exists)
            if let prerequisite {
                let box = app.textViews["Prerequisites, one title per line"].exists
                    ? app.textViews["Prerequisites, one title per line"] : app.textFields["Prerequisites, one title per line"]
                tap(box)
                box.typeText(prerequisite)
            }
            if let tags {
                let box = app.textFields["Tags, separated by commas"]
                tap(box)
                box.typeText(tags)
            }
        }
        tap(app.buttons["Add"], until: !field.exists)
        XCTAssertTrue(field.waitForNonExistence(timeout: 6), "Capture sheet should close after Add")
    }

    /// `typeText` reaches the simulator as hardware-keyboard input, so the software keyboard hides and
    /// whatever it pushed up moves back (the capture sheet drops to its short detent, an alert re-centres).
    /// The accessibility frames keep the keyboard-up layout until the next touch, so that touch misses and
    /// only brings the keyboard back. Tap again (by then the frames are current) until it takes effect.
    @MainActor
    private func tap(_ element: XCUIElement, until done: @autoclosure () -> Bool,
                     file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<3 {
            if done() { return }
            if element.exists { element.tap() } else { tap(element, file: file, line: line) }
            let deadline = Date().addingTimeInterval(3)
            while !done() && Date() < deadline { RunLoop.current.run(until: Date().addingTimeInterval(0.2)) }
        }
        XCTAssertTrue(done(), "Tapping \(element) had no effect", file: file, line: line)
    }

    @MainActor
    func testTagsScreenRenameAndDeleteWithUndo() {
        let app = start()
        capture(app, "Buy stamps", tags: "errands")
        tap(app.buttons["Lists"])
        tap(app.buttons["More"])
        tap(app.buttons["Tags"])
        XCTAssertTrue(app.staticTexts["errands"].waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertTrue(app.staticTexts["1 task"].exists)

        tap(app.buttons["Tag menu, errands"])
        tap(app.buttons["Rename"])
        let name = app.alerts.textFields.firstMatch
        tap(name)
        name.clearAndType("chores")
        tap(app.alerts.buttons["Rename"], until: !app.alerts.firstMatch.exists)
        XCTAssertTrue(app.staticTexts["chores"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.staticTexts["errands"].exists)

        tap(app.buttons["Tag menu, chores"])
        tap(app.buttons["Delete tag"])
        XCTAssertTrue(app.staticTexts["No tags yet"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["Tag deleted"].exists)
        tap(app.buttons["Undo"])
        XCTAssertTrue(app.staticTexts["chores"].waitForExistence(timeout: 6), "Undo should restore the deleted tag")
    }

    @MainActor
    func testSearchBlockedStatusChip() {
        let app = start()
        capture(app, "Buy paint")
        capture(app, "Paint wall", prerequisite: "Buy paint")
        tap(app.buttons["Inbox"])
        tap(app.buttons["Search"])
        XCTAssertTrue(app.textFields["TaskSearch"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["Complete Paint wall"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["Complete Buy paint"].exists)
        tap(app.buttons["Status"])
        tap(app.buttons["Blocked"])
        XCTAssertTrue(app.buttons["Clear Status filter, Blocked"].waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertTrue(app.buttons["Complete Paint wall"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["Complete Buy paint"].exists, "Blocked shows only tasks with open prerequisites")
    }

    // MARK: First set of core improvements

    @MainActor
    func testTabsKeepTheirPlaceAndTheOpenTabGoesToItsTop() {
        let app = start()
        // A late item makes the day's timeline longer than the screen.
        capture(app, "Lock the lab today 11pm")
        tap(app.buttons["Plan"])
        let period = app.segmentedControls.firstMatch
        XCTAssertTrue(period.waitForExistence(timeout: 6))
        let top = period.frame.minY
        app.swipeUp(velocity: .slow)
        RunLoop.current.run(until: Date().addingTimeInterval(1.5))
        let scrolled = period.frame.minY
        XCTAssertLessThan(scrolled, top - 40)
        tap(app.buttons["Inbox"])
        XCTAssertTrue(app.buttons["Complete Lock the lab"].waitForExistence(timeout: 6))
        XCTAssertFalse(period.exists, "A tab behind the open one must not be reachable")
        tap(app.buttons["Plan"])
        XCTAssertTrue(period.waitForExistence(timeout: 6))
        XCTAssertEqual(period.frame.minY, scrolled, accuracy: 2)
        tap(app.buttons["Plan"])
        RunLoop.current.run(until: Date().addingTimeInterval(1))
        XCTAssertEqual(period.frame.minY, top, accuracy: 2)
    }

    @MainActor
    func testBulkDeleteAsksWithTheCountAndUndoBringsBothBack() {
        let app = start()
        capture(app, "Print handouts")
        capture(app, "Buy notebooks")
        tap(app.buttons["Inbox"])
        tap(app.buttons["Select"])
        tap(app.buttons["Select all"])
        tap(app.buttons["Delete"])
        XCTAssertTrue(app.staticTexts["Delete 2 tasks?"].waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertTrue(app.buttons["Select Buy notebooks"].exists, "Nothing goes before the answer")
        tap(app.sheets.buttons["Delete"].exists ? app.sheets.buttons["Delete"] : app.buttons.matching(identifier: "Delete").element(boundBy: app.buttons.matching(identifier: "Delete").count - 1))
        XCTAssertTrue(app.staticTexts["2 tasks deleted"].waitForExistence(timeout: 6), app.debugDescription)
        tap(app.buttons["Undo"])
        XCTAssertTrue(app.buttons["Complete Print handouts"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["Complete Buy notebooks"].exists)
        XCTAssertTrue(app.staticTexts["Undone"].exists)
    }

    @MainActor
    func testTrackerTemplatesOpenOneGroupAtATime() {
        let app = start()
        tap(app.buttons["Track"])
        tap(app.buttons["New tracker"])
        let water = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Water,")).firstMatch
        XCTAssertTrue(water.waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertTrue(water.isSelected)
        let money = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Money")).firstMatch
        XCTAssertEqual(money.value as? String, "Collapsed")
        tap(money)
        XCTAssertEqual(money.value as? String, "Expanded")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Spending,")).firstMatch.waitForExistence(timeout: 6))
        XCTAssertFalse(water.exists)
        tap(app.buttons["Build your own"])
        tap(app.buttons["Continue"])
        XCTAssertTrue(app.textFields["Tracker name"].waitForExistence(timeout: 6))
    }
}

private extension XCUIElement {
    func clearAndType(_ text: String) {
        if let current = value as? String, !current.isEmpty {
            typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: current.count))
        }
        typeText(text)
    }
}
