import XCTest

final class DaylightUITests: XCTestCase {
    @MainActor
    private func start(dark: Bool = false, store: String? = nil) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = [
            "-ui-testing", "-AppleLanguages", "(en)", "-AppleLocale", "en_US",
            "-AppleInterfaceStyle", dark ? "Dark" : "Light"
        ]
        // A named library outlives the app, for tests that close it and open it again.
        if let store { app.launchArguments += ["-ui-store", store] }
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
            let frame = element.frame, keys = app.keyboards.firstMatch
            // Typing in a test sends the keyboard away for a second. A tap meant for the row above it then hits the space bar.
            let back = keys.exists && keys.frame.minY >= frame.maxY && keys.frame.maxY <= app.frame.maxY + 1
            if frame == last && back { return }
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
        value(app.buttons["Deadline"], contains: "Today")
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
        let clear = app.buttons["Remove deadline"]
        XCTAssertTrue(clear.waitForExistence(timeout: 5))
        tap(clear, until: !clear.exists)
        tap(app.buttons["Add"], until: !field.exists)
        tap(app.buttons["Inbox"])
        XCTAssertTrue(app.buttons["Complete Buy milk today"].waitForExistence(timeout: 6), app.debugDescription)
        tap(app.buttons["Today"])
        XCTAssertFalse(app.descendants(matching:.any)["All day · 1"].exists, "Nothing is due today")
    }

    @MainActor
    func testTypedDayFitsItsDateWhenItsRowOpens() {
        let app = start()
        tap(app.buttons["FirstCapture"])
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(field)
        field.typeText("Pay fees by 1 May 2027")
        value(app.buttons["Deadline"], contains: "1 May")
        let day = app.datePickers["Deadline date"]
        tap(app.buttons["Deadline"], until: day.exists)
        // Against its row. Read at once: opening another row redraws the picker, which would hide a wrong width.
        func share() -> CGFloat {
            for _ in 0..<10 {
                let before = app.buttons["Deadline"].frame.width, width = day.frame.width
                if app.buttons["Deadline"].frame.width == before { return width / before }
            }
            return 0
        }
        let short = share()
        tap(app.buttons["Priority"], until: app.segmentedControls.buttons["High"].exists)
        tap(app.buttons["Deadline"], until: day.exists)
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
        let log = app.buttons["Log 250 ml to Water"]
        tap(log)
        tap(app.buttons["Today"])
        XCTAssertTrue(app.buttons["Check-ins · 1"].firstMatch.waitForExistence(timeout:5))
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
            // The groups are below the first fields.
            app.swipeUp()
            if let prerequisite {
                let add = app.buttons["Add a task to wait on"]
                tap(app.buttons["Waits on / Blocks"], until: add.exists)
                app.swipeUp()
                tap(add)
                tap(app.navigationBars["Waits on"].exists ? app.cells.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", prerequisite)).firstMatch
                    : app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", prerequisite)).firstMatch)
            }
            if let tags {
                let box = app.descendants(matching: .any)["Tags, separated by commas"].firstMatch
                tap(app.buttons["Tags"], until: box.exists)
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
        // While a message makes the bar taller, a page can scroll a little further than afterwards.
        XCTAssertTrue(app.buttons["Undo"].firstMatch.waitForNonExistence(timeout: 20))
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

    /// A place that is gone, because the page became shorter, must not pull the page back from its top.
    @MainActor
    func testATabSentToItsTopIsStillThereLater() {
        let app = start()
        for title in ["Lock the lab today 11pm", "Buy pens", "Buy glue"] { capture(app, title) }
        tap(app.buttons["Plan"])
        let period = app.segmentedControls.firstMatch
        XCTAssertTrue(period.waitForExistence(timeout: 6))
        let top = period.frame.minY
        for _ in 0..<3 { app.swipeUp(velocity: .fast) }
        XCTAssertLessThan(period.frame.minY, top - 40)
        tap(app.buttons["Inbox"])
        tap(app.buttons["Select"])
        tap(app.buttons["Select all"])
        tap(app.buttons["Delete"])
        XCTAssertTrue(app.staticTexts["Delete 3 tasks?"].waitForExistence(timeout: 6))
        tap(app.sheets.buttons["Delete"].exists ? app.sheets.buttons["Delete"] : app.buttons.matching(identifier: "Delete").element(boundBy: app.buttons.matching(identifier: "Delete").count - 1))
        XCTAssertTrue(app.staticTexts["3 tasks deleted"].waitForExistence(timeout: 6))
        tap(app.buttons["Plan"])
        XCTAssertTrue(period.waitForExistence(timeout: 6))
        tap(app.buttons["Plan"])
        atTop()
        tap(app.buttons["Inbox"])
        XCTAssertTrue(period.waitForNonExistence(timeout: 6))
        tap(app.buttons["Plan"])
        atTop()

        func atTop(line: UInt = #line) {
            let there = NSPredicate { _, _ in MainActor.assumeIsolated { period.exists && abs(period.frame.minY - top) <= 2 } }
            XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: there, object: nil)], timeout: 6), .completed,
                           "\(period.frame.minY) is not the top, \(top)", line: line)
        }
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

    // MARK: Detailed task creation

    /// Opens New task and answers its title field.
    @MainActor
    private func newTask(_ app: XCUIApplication) -> XCUIElement {
        let first = app.buttons["FirstCapture"], pill = app.buttons["Capture"].firstMatch
        // On a small screen with large text the first card is partly under the capture pill.
        tap(first.exists && first.frame.maxY < pill.frame.minY ? first : pill)
        let title = app.descendants(matching: .any)["TaskTitle"].firstMatch
        XCTAssertTrue(title.waitForExistence(timeout: 6))
        return title
    }
    @MainActor
    private func value(_ element: XCUIElement, contains text: String, file: StaticString = #filePath, line: UInt = #line) {
        let found = NSPredicate { _, _ in (element.value as? String)?.contains(text) == true }
        let wait = XCTNSPredicateExpectation(predicate: found, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [wait], timeout: 6), .completed,
                       "\(element) says \(element.exists ? String(describing: element.value) : "nothing"), not \(text)", file: file, line: line)
    }

    @MainActor
    func testNewTaskOpensWithItsFieldsShowing() throws {
        let app = start()
        // A wide screen has a button beside the tabs in place of the pill.
        XCTAssertTrue(["Capture…", "Capture"].contains(app.buttons["Capture"].firstMatch.label), "The pill has no second add button")
        _ = newTask(app)
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 6), "The title is focused at once")
        for (row, unset) in [("List", "Inbox"), ("Deadline", "None"), ("Work on it", "None"), ("Priority", "None"), ("Remind me", "None"), ("Repeat", "None")] {
            XCTAssertTrue(app.buttons[row].waitForExistence(timeout: 3), "\(row) shows before anything is tapped")
            value(app.buttons[row], contains: unset)
        }
        settle(app.buttons["Add"], in: app)
        let edge = min(app.keyboards.firstMatch.frame.minY, app.buttons["Add"].frame.minY)
        if UIScreen.main.bounds.height > 800 {
            for row in ["List", "Deadline", "Work on it", "Priority"] {
                XCTAssertLessThanOrEqual(app.buttons[row].frame.maxY, edge, "\(row) stays above the keyboard")
            }
        }
        XCTAssertTrue(app.buttons["Add another"].isHittable && app.buttons["Fewer fields"].isHittable)
        for group in ["Description", "Duration and more blocks", "Subtasks", "Tags", "Links", "Waits on / Blocks", "Tracker"] {
            XCTAssertTrue(app.buttons[group].exists, group)
        }
    }

    @MainActor
    func testTypedTextFillsTheRowsAndTheSheetStaysPut() {
        let app = start()
        let title = newTask(app)
        settle(app.buttons["Add"], in: app)
        let top = app.buttons["Cancel"].frame.minY
        title.typeText("Lab report tomorrow 5pm")
        value(app.buttons["Deadline"], contains: "Tomorrow 5 PM")
        value(app.buttons["Remind me"], contains: "Usual")
        settle(app.buttons["Cancel"], in: app)
        XCTAssertEqual(app.buttons["Cancel"].frame.minY, top, accuracy: 1)
        tap(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Work on ")).matching(NSPredicate(format: "label ENDSWITH %@", " instead")).firstMatch)
        value(app.buttons["Deadline"], contains: "None")
        value(app.buttons["Work on it"], contains: "Tomorrow 5 PM")
    }

    @MainActor
    func testFewerFieldsAndTheDraftOutliveTheApp() {
        let store = "ui-kept-\(UUID().uuidString)"
        var app = start(store: store)
        var title = newTask(app)
        title.typeText("Essay tomorrow")
        settle(app.buttons["Add"], in: app)
        tap(app.buttons["Priority"])
        tap(app.segmentedControls.buttons["High"])
        value(app.buttons["Priority"], contains: "High")
        tap(app.buttons["Fewer fields"])
        XCTAssertTrue(app.buttons["All fields"].waitForExistence(timeout: 3))
        XCTAssertFalse(app.buttons["Description"].exists)
        XCTAssertEqual(title.value as? String, "Essay tomorrow")
        value(app.buttons["Priority"], contains: "High")
        RunLoop.current.run(until: Date().addingTimeInterval(1))
        app.terminate()
        app = start(store: store)
        title = newTask(app)
        XCTAssertEqual(title.value as? String, "Essay tomorrow", "The unfinished task came back")
        tap(app.buttons["All fields"])
        value(app.buttons["Priority"], contains: "High")
        value(app.buttons["Deadline"], contains: "Tomorrow")
        tap(app.buttons["Cancel"])
        tap(app.alerts.buttons["Keep editing"])
        XCTAssertTrue(title.exists)
        tap(app.buttons["Cancel"])
        tap(app.alerts.buttons["Discard"])
        XCTAssertTrue(title.waitForNonExistence(timeout: 6))
        title = newTask(app)
        XCTAssertNotEqual(title.value as? String, "Essay tomorrow")
        tap(app.buttons["Cancel"])
        XCTAssertTrue(title.waitForNonExistence(timeout: 6), "An empty sheet closes without a question")
    }

    @MainActor
    func testAddAnotherKeepsTheSheetOpenAndUndoes() {
        let app = start()
        let title = newTask(app)
        title.typeText("Wash clothes")
        settle(app.buttons["Add"], in: app)
        app.buttons["Add another"].doubleTap()
        XCTAssertTrue(app.staticTexts["“Wash clothes” added"].waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertNotEqual(title.value as? String, "Wash clothes")
        title.typeText("Buy soap")
        XCTAssertEqual(title.value as? String, "Buy soap", "Typing goes on without another tap")
        // At once: on a slow computer the message is gone by the time its row stands still.
        tap(app.buttons["Undo"], until: app.staticTexts["Undone"].exists)
        XCTAssertEqual(title.value as? String, "Buy soap")
        // Return adds the task, also right after the last letter.
        title.typeText(" bars\n")
        XCTAssertTrue(title.waitForNonExistence(timeout: 6))
        tap(app.buttons["Inbox"])
        XCTAssertTrue(app.buttons["Complete Buy soap bars"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["Complete Wash clothes"].exists)
    }

    /// Opens or closes iPhone Duo. False where nothing folds, and with an Xcode before 27.3, which cannot do it.
    @MainActor @discardableResult
    private func fold(to angle: Double) -> Bool {
        #if compiler(>=6.4.4)
        guard let hinge = XCUIDevice.shared.hinge else { return false }
        hinge.angle = angle
        return true
        #else
        return false
        #endif
    }

    /// Turning the phone, and opening or closing iPhone Duo, keeps the text and leaves the title and Add above the keyboard.
    @MainActor
    func testNewTaskFitsAfterTurningAndUnfolding() {
        let device = XCUIDevice.shared, app = start(), title = newTask(app)
        defer { device.orientation = .portrait; fold(to: 0) }
        title.typeText("Lab report tomorrow 5pm")
        func check(_ place: String) {
            RunLoop.current.run(until: Date().addingTimeInterval(1.5))
            settle(app.buttons["Add"], in: app)
            XCTAssertEqual(title.value as? String, "Lab report tomorrow 5pm", place)
            let keys = app.keyboards.firstMatch
            XCTAssertTrue(keys.exists, "\(place): the keyboard stays up")
            for item in [title, app.buttons["Add"], app.buttons["Cancel"]] {
                XCTAssertTrue(item.isHittable, "\(place): \(item) can be tapped")
                XCTAssertLessThanOrEqual(item.frame.maxY, keys.frame.minY + 1, "\(place): \(item) is above the keyboard")
            }
        }
        func turn(_ place: String) {
            check(place)
            device.orientation = .landscapeLeft
            check(place + ", landscape")
            device.orientation = .portrait
            check(place + ", turned back")
        }
        turn("closed")
        if fold(to: .pi) {
            turn("open")
            fold(to: 0)
            check("closed again")
        }
    }

    /// The sheet is short on iPhone Duo opened out, and the lengths and both buttons must show without a scroll.
    @MainActor
    func testStartFocusShowsBothWaysToStartAtOnce() {
        let app = start()
        defer { fold(to: 0) }
        capture(app, "Read chapter 4")
        tap(app.buttons["Inbox"])
        tap(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Read chapter 4'")).firstMatch)
        let opened = fold(to: .pi)
        tap(app.buttons["Start focus"])
        let timer = app.buttons["Start timer"], watch = app.buttons["Stopwatch"], length = app.textFields["Minutes"]
        XCTAssertTrue(timer.waitForExistence(timeout: 6))
        let shown = NSPredicate { _, _ in MainActor.assumeIsolated {
            length.exists && length.frame.maxY <= timer.frame.minY && timer.isHittable && watch.isHittable && watch.frame.maxY <= bottom(app.frame)
        } }
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: shown, object: nil)], timeout: 4), .completed,
                       "Something is cut off: \(length.frame), \(timer.frame), \(watch.frame) in \(app.frame)")
        // Opened out, the screen is wide, but the app's frame is still given as if it were upright.
        func bottom(_ screen: CGRect) -> CGFloat { opened ? min(screen.width, screen.height) : screen.maxY }
    }

    /// The calendars show whole, with the arrows that change the month, also where half the screen is short.
    @MainActor
    func testTheCalendarOfADayShowsWhole() {
        let app = start()
        defer { fold(to: 0) }
        let opened = fold(to: .pi)
        func bottom(_ screen: CGRect) -> CGFloat { opened ? min(screen.width, screen.height) : screen.maxY }
        func check(_ place: String, _ last: XCUIElement) {
            let next = app.buttons["Next Month"], grabber = app.buttons["Sheet Grabber"], picker = app.datePickers.firstMatch
            XCTAssertTrue(picker.waitForExistence(timeout: 6), app.debugDescription)
            let shown = NSPredicate { _, _ in MainActor.assumeIsolated { next.isHittable && next.frame.minY >= grabber.frame.maxY && last.isHittable && last.frame.maxY <= bottom(app.frame) } }
            XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: shown, object: nil)], timeout: 4), .completed,
                           "\(place): \(grabber.frame), \(next.frame), \(last.frame) in \(app.frame)")
        }
        tap(app.buttons["Plan"])
        let day = app.buttons.matching(NSPredicate(format: "label CONTAINS ' planned'")).firstMatch
        tap(day)
        let todays = app.buttons.matching(NSPredicate(format: "label == 'Today'"))
        check("Plan", todays.element(boundBy: todays.count - 1))
        todays.element(boundBy: todays.count - 1).tap()
        XCTAssertTrue(app.datePickers.firstMatch.waitForNonExistence(timeout: 6))
        tap(app.buttons["Profile"])
        tap(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'My progress'")).firstMatch)
        tap(app.buttons["ProgressDate"])
        check("My progress", app.buttons["Next Month"])
    }

    /// On a wide screen Capture is on the tabs' row, so the page gets the height a row of its own took.
    @MainActor
    func testCaptureSitsBesideTheTabsOnAWideScreen() throws {
        let device = XCUIDevice.shared, app = start(), opened = fold(to: .pi)
        guard opened || UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("Needs a wide screen") }
        defer { fold(to: 0) }
        let capture = app.buttons["Capture"], names = ["Today","Inbox","Lists","Plan","Track"]
        // By identifier alone: a page's back button can be called Today too.
        let tabs = names.map { app.buttons.matching(NSPredicate(format: "identifier == %@", $0)).firstMatch }
        settle(capture, in: app)
        func check(_ place: String) {
            for tab in tabs {
                XCTAssertTrue(tab.isHittable, "\(place): \(tab) can be tapped")
                XCTAssertFalse(tab.frame.intersects(capture.frame), "\(place): \(tab) is clear of Capture")
            }
            XCTAssertTrue(capture.isHittable, "\(place): Capture can be tapped")
        }
        check("usual text")
        XCTAssertEqual(capture.frame.midY, tabs[4].frame.midY, accuracy: 4, "One row")
        XCTAssertGreaterThan(capture.frame.minX, tabs[4].frame.maxX)
        // A page without Capture leaves the tabs where they were.
        let before = tabs.map(\.frame.midX)
        tap(app.buttons["Start from a template"])
        XCTAssertTrue(capture.waitForNonExistence(timeout: 5))
        for (tab, x) in zip(tabs, before) { XCTAssertEqual(tab.frame.midX, x, accuracy: 1, "\(tab) stays in place") }

        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        settle(capture, in: app)
        check("largest text")
    }

    @MainActor
    func testARepeatingDeadlineAsksWhichDatesToChange() {
        let app = start()
        let title = newTask(app)
        title.typeText("Lab record")
        settle(app.buttons["Add"], in: app)
        tap(app.buttons["Deadline"])
        tap(app.buttons["Repeat"])
        tap(app.segmentedControls.buttons["Daily"])
        tap(app.buttons["Add"], until: !title.exists)
        tap(app.buttons["Inbox"])
        tap(app.staticTexts["Lab record"].firstMatch)
        XCTAssertTrue(app.staticTexts["Due soon"].waitForExistence(timeout: 6), app.debugDescription)
        let deadline = app.buttons["Deadline"]
        XCTAssertEqual(deadline.staticTexts["Due soon"].frame.minX, deadline.staticTexts["Today"].frame.minX, accuracy: 1, "It lines up with the date, not the flag")
        tap(deadline)
        let one = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Only ")).firstMatch
        XCTAssertTrue(one.waitForExistence(timeout: 6), app.debugDescription)
        XCTAssertTrue(one.isSelected)
        tap(app.buttons["All dates"])
        XCTAssertTrue(app.buttons["All dates"].isSelected && !one.isSelected)
        tap(app.buttons["Remove deadline"])
        XCTAssertTrue(app.staticTexts["Deadline removed"].waitForExistence(timeout: 6))
        value(deadline, contains: "None")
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

extension XCUIElement {
    /// A tap on a page that still glides only stops it, and one on something that moves lands beside it. A slow computer shows both.
    @MainActor
    func tapWhenStill(press: TimeInterval? = nil) {
        var last = CGRect.null
        for _ in 0..<20 {
            let now = frame
            if now == last { break }
            last = now
            RunLoop.current.run(until: Date().addingTimeInterval(0.15))
        }
        if let press { self.press(forDuration: press) } else { tap() }
    }
    /// Chooses a line of an open menu. A tap that comes while the menu still grows only marks the line, and the menu stays open.
    @MainActor
    func choose(file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(waitForExistence(timeout: 8), "Couldn't find \(self)\n\(XCUIApplication().debugDescription)", file: file, line: line)
        tapWhenStill()
        if !waitForNonExistence(timeout: 3), exists { tapWhenStill() }
    }
    /// Holds a finger on it until its menu shows `item`. On a very busy computer the hold can arrive as a tap, which opens the row's page.
    @MainActor
    func hold(until item: XCUIElement, in app: XCUIApplication) {
        for _ in 0..<3 {
            tapWhenStill(press: 1.2)
            if item.waitForExistence(timeout: 5) { return }
            if !exists { app.buttons["Back"].firstMatch.tap() }
            _ = waitForExistence(timeout: 6)
        }
    }
    /// Turns a switch with a press as long as a finger's. On a very busy computer iOS misses short taps on any switch, also in its own Settings.
    @MainActor
    func flip() {
        let before = value as? String
        for _ in 0..<4 {
            tapWhenStill(press: 0.1)
            let end = Date().addingTimeInterval(4)
            while Date() < end {
                if !exists || value as? String != before { return }
                RunLoop.current.run(until: Date().addingTimeInterval(0.2))
            }
        }
    }
}
