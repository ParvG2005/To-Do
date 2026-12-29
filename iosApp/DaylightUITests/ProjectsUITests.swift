import XCTest

/// Search, Smart Lists, deep projects and Focus through the real app.
final class ProjectsUITests: XCTestCase {
    @MainActor
    private func start(_ more: [String] = [], store: String? = nil, sample: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchArguments = ["-ui-testing", "-AppleLanguages", "(en)", "-AppleLocale", "en_US", "-AppleInterfaceStyle", "Light"] + more
        if let store { app.launchArguments += ["-ui-store", store] }
        if sample { app.launchArguments += ["-ui-sample"] }
        app.launch()
        XCTAssertTrue(app.buttons["Today"].waitForExistence(timeout: 40))
        return app
    }
    @MainActor
    private func tap(_ element: XCUIElement, wait: TimeInterval = 8, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: wait), "Couldn't find \(element)", file: file, line: line)
        // A menu that is still opening takes no tap.
        for _ in 0..<20 { if element.isHittable { break }; RunLoop.current.run(until: Date().addingTimeInterval(0.1)) }
        element.tapWhenStill()
    }
    /// A tap that comes while a menu still grows only marks the line, and the menu stays open.
    @MainActor
    private func pick(_ name: String, _ app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let choice = app.collectionViews.buttons[name].firstMatch
        tap(choice, file: file, line: line)
        if !choice.waitForNonExistence(timeout: 3) { tap(choice, file: file, line: line) }
    }
    @MainActor
    private func seen(_ part: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let found = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", part)).firstMatch
        XCTAssertTrue(found.waitForExistence(timeout: 10), "Couldn't read “\(part)”", file: file, line: line)
    }
    @MainActor
    private func row(_ start: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", start)).firstMatch
    }
    @MainActor
    private func reach(_ element: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<14 {
            if element.waitForExistence(timeout: 1), element.isHittable { return }
            app.scrollViews.firstMatch.swipeUp(velocity: 600)
        }
        XCTFail("Couldn't reach \(element)", file: file, line: line)
    }
    @MainActor
    private func picture(_ name: String, _ app: XCUIApplication) {
        RunLoop.current.run(until: Date().addingTimeInterval(0.6))
        let image = XCTAttachment(screenshot: app.screenshot())
        image.name = name
        image.lifetime = .keepAlways
        add(image)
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
    /// Types a step in the box that is open for it.
    @MainActor
    private func step(_ title: String, in parent: String, _ app: XCUIApplication) {
        let box = app.descendants(matching: .any)["NewStep"].firstMatch
        XCTAssertTrue(box.waitForExistence(timeout: 8), "No box in \(parent)")
        XCTAssertEqual(box.label, "New step in \(parent)")
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 6))
        box.typeText(title + "\n")
        XCTAssertTrue(app.buttons["Complete \(title)"].waitForExistence(timeout: 8))
    }

    /// Puts the keyboard away. The simulator can take a minute to settle one that comes back after a sheet or a question.
    @MainActor
    private func rest(_ app: XCUIApplication) {
        let key = app.keyboards.buttons["Search"], end = Date().addingTimeInterval(8)
        // On iPad the keys stay in the tree, below the screen, while the keyboard is away.
        while key.exists && !key.isHittable && Date() < end { RunLoop.current.run(until: Date().addingTimeInterval(0.5)) }
        if key.exists { if key.isHittable { key.tap() } else { app.textFields["TaskSearch"].typeText("\n") } }
        XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 8))
    }

    /// Opens a task from Inbox, gives it its first step and opens it as a project.
    @MainActor
    private func openProject(_ title: String, step first: String, _ app: XCUIApplication) {
        tap(app.buttons["Inbox"])
        tap(row(title, in: app))
        let more = app.buttons["Add step"]
        // The last message lies over the lower end of the page until it goes.
        XCTAssertTrue(app.buttons["Undo"].waitForNonExistence(timeout: 12))
        app.scrollViews.firstMatch.swipeUp(velocity: 600)
        reach(more, in: app)
        more.tap()
        let field = app.descendants(matching: .any)["TaskTitle"].firstMatch
        tap(field)
        field.typeText(first)
        settle(app.buttons["Add"], in: app)
        tap(app.buttons["Add"])
        XCTAssertTrue(field.waitForNonExistence(timeout: 8))
        tap(app.buttons["Open project"])
        XCTAssertTrue(app.buttons["Project menu"].waitForExistence(timeout: 8))
    }

    @MainActor
    func testAFilterBecomesASmartListOnLists() {
        let app = start(sample: true)
        tap(app.buttons["Lists"])
        tap(app.buttons["Search tasks and notes"])
        let field = app.textFields["TaskSearch"]
        XCTAssertTrue(field.waitForExistence(timeout: 6))
        field.typeText("placement")
        seen("Lists · 1", in: app)
        tap(app.buttons["Clear search"])
        field.typeText("aptitude")
        seen("5 results", in: app) // Four tasks, and the template they come from.
        XCTAssertTrue(app.staticTexts["Placement"].firstMatch.exists, "The way to a task stands above it")
        tap(app.buttons["Status"])
        tap(app.buttons["Open"])
        XCTAssertTrue(app.buttons["Clear Status filter, Open"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["Complete Aptitude set 1"].waitForNonExistence(timeout: 6))
        picture("search", app)
        rest(app)
        tap(app.buttons["Save as Smart List"])
        let name = app.alerts.textFields.firstMatch
        tap(name)
        name.typeText("Aptitude to do")
        settle(app.alerts.buttons["Save"], in: app)
        tap(app.alerts.buttons["Save"])
        seen("Smart List saved", in: app)
        // Several results change together, with one Undo.
        tap(app.buttons["Select"])
        tap(app.buttons["Select all"])
        tap(app.buttons["Priority"].firstMatch)
        tap(app.buttons["High"].firstMatch)
        seen("tasks changed", in: app)
        // At once: on a slow computer the message is gone after any other check.
        tap(app.buttons["Undo"])
        seen("Undone", in: app)
        XCTAssertFalse(app.keyboards.firstMatch.waitForExistence(timeout: 2), "The keyboard comes back over the results")
        tap(row("Aptitude set 4", in: app))
        tap(app.buttons["Back"])
        // What was opened stands in the empty box.
        tap(app.buttons["Clear search"])
        tap(app.buttons["Clear Status filter, Open"])
        XCTAssertTrue(app.staticTexts["Recent"].waitForExistence(timeout: 6))
        tap(app.buttons["Cancel"])
        XCTAssertTrue(app.staticTexts["Smart Lists · 1"].waitForExistence(timeout: 8))
        let smart = row("Aptitude to do", in: app)
        XCTAssertTrue(smart.label.contains("“aptitude” · Open"), smart.label)
        tap(app.buttons["Options for Aptitude to do"])
        tap(app.buttons["Pin"])
        seen("Smart List pinned", in: app)
        picture("smart-lists", app)
        tap(smart)
        XCTAssertTrue(app.buttons["Complete Aptitude set 4"].waitForExistence(timeout: 8))
        picture("smart-list", app)
        tap(app.buttons["Smart List menu"])
        tap(app.buttons["Change filter"])
        // On a narrow screen the row of filters goes on beside the edge.
        XCTAssertTrue(app.buttons["Tag"].waitForExistence(timeout: 8))
        app.buttons["Tag"].swipeLeft()
        tap(app.buttons["Priority"])
        tap(app.buttons["Low"])
        tap(app.buttons["Save"])
        seen("Low priority", in: app)
        XCTAssertTrue(app.buttons["Complete Aptitude set 3"].waitForNonExistence(timeout: 6))
        XCTAssertTrue(app.buttons["Complete Aptitude set 4"].exists)
    }

    @MainActor
    func testFreeTimeShowsWhatFitsAndALengthCanBeSetThere() {
        let app = start()
        add("Read two pages", app)
        add("Write the report", app)
        tap(app.buttons["Inbox"])
        tap(app.buttons["Search"])
        app.buttons["Priority"].swipeLeft()
        tap(app.buttons["Length"])
        tap(app.buttons["30 minutes available"])
        seen("No length yet · 2", in: app)
        rest(app)
        tap(app.buttons["Set the length of Read two pages"])
        tap(app.buttons["15 minutes"])
        seen("Length set to 15m", in: app)
        seen("Fits in 30 minutes · 1", in: app)
        seen("No length yet · 1", in: app)
        picture("search-time", app)
    }

    @MainActor
    func testAFiveLevelProjectWorksByTouch() {
        let app = start()
        add("Placement", app)
        openProject("Placement", step: "Round one", app)
        var parent = "Round one"
        for title in ["Aptitude", "Number work", "Ratios", "Ten questions"] {
            row(parent, in: app).hold(until: app.buttons["Add step"], in: app)
            pick("Add step", app)
            step(title, in: parent, app)
            settle(app.buttons["Stop adding steps"], in: app)
            app.buttons["Stop adding steps"].tap()
            parent = title
            // All of it fits without the keyboard, so nothing stays pushed up.
            XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 6))
            RunLoop.current.run(until: Date().addingTimeInterval(1))
            XCTAssertTrue(app.staticTexts["Placement"].firstMatch.isHittable, "The page stays pushed up after \(title)")
        }
        let deepest = row("Ten questions", in: app)
        XCTAssertEqual(deepest.value as? String, "Level 5, 0 of 1 complete")
        XCTAssertTrue(app.frame.contains(deepest.frame), "\(deepest.frame)")
        picture("project", app)
        tap(app.buttons["Steps of Aptitude"])
        XCTAssertEqual(app.buttons["Steps of Aptitude"].value as? String, "Collapsed")
        XCTAssertFalse(app.buttons["Complete Number work"].exists)
        tap(app.buttons["Expand all"])
        // One branch alone, with the way back.
        row("Number work", in: app).hold(until: app.buttons["Show only this branch"], in: app)
        tap(app.buttons["Show only this branch"])
        XCTAssertTrue(app.buttons["Aptitude"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["Round one"].exists)
        XCTAssertFalse(app.buttons["Complete Aptitude"].exists)
        picture("branch", app)
        tap(app.buttons["Complete Ten questions"])
        tap(app.buttons["Hide 2 completed"])
        seen("Every step is completed.", in: app)
        XCTAssertTrue(app.buttons["Show 2 completed"].waitForExistence(timeout: 6))
        tap(app.buttons["Back"])
        XCTAssertTrue(app.buttons["Reopen Ten questions"].waitForExistence(timeout: 8))
    }

    @MainActor
    func testStepsMoveByMenuAndByDragButNeverOnASwipe() {
        let app = start()
        add("Trip", app)
        openProject("Trip", step: "Pack", app)
        tap(app.buttons["Add step"])
        for title in ["Book train", "Buy snacks"] { step(title, in: "Trip", app) }
        tap(app.buttons["Stop adding steps"])
        func y(_ title: String) -> CGFloat { app.buttons["Complete \(title)"].frame.minY }
        let before = y("Buy snacks")
        for left in [true, false] {
            if left { row("Buy snacks", in: app).swipeLeft() } else { row("Buy snacks", in: app).swipeRight() }
            XCTAssertFalse(app.staticTexts["Step moved"].exists)
            // Lifted inside the row, the finger opened it as a tap does.
            if app.buttons["Task menu"].waitForExistence(timeout: 2), !app.buttons["Complete Pack"].exists { app.buttons["Back"].tap() }
            XCTAssertTrue(app.buttons["Complete Buy snacks"].waitForExistence(timeout: 6))
            XCTAssertEqual(y("Buy snacks"), before, accuracy: 1)
        }
        row("Buy snacks", in: app).hold(until: app.buttons["Move up"], in: app)
        tap(app.buttons["Move up"])
        seen("Step moved", in: app)
        XCTAssertLessThan(y("Buy snacks"), y("Book train"))
        row("Buy snacks", in: app).hold(until: app.buttons["Move into “Pack”"], in: app)
        tap(app.buttons["Move into “Pack”"])
        XCTAssertTrue(app.buttons["Steps of Pack"].waitForExistence(timeout: 8))
        // Dragged by its grip to the top edge of another step.
        let grip = app.images["Move Book train"]
        XCTAssertTrue(grip.waitForExistence(timeout: 6))
        let target = app.buttons["Complete Pack"].coordinate(withNormalizedOffset: CGVector(dx: 1.5, dy: 0.06))
        grip.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).press(forDuration: 0.9, thenDragTo: target, withVelocity: 160, thenHoldForDuration: 0.8)
        let moved = expectation(for: NSPredicate { _, _ in MainActor.assumeIsolated { app.buttons["Complete Book train"].frame.minY < app.buttons["Complete Pack"].frame.minY } }, evaluatedWith: nil)
        wait(for: [moved], timeout: 8)
        // Beside or inside any other step, chosen from a list.
        row("Buy snacks", in: app).hold(until: app.buttons["Move to…"], in: app)
        tap(app.buttons["Move to…"])
        // The list in the sheet: on iPad the project's own row still shows behind it, and a tap there closes the sheet.
        tap(app.collectionViews.buttons["Book train"])
        tap(app.buttons["Inside “Book train”"])
        XCTAssertTrue(app.buttons["Steps of Book train"].waitForExistence(timeout: 8))
    }

    @MainActor
    func testAPrerequisiteIsOneTapAwayAndCompletingAnywayStaysAChoice() {
        let app = start()
        add("Buy paint", app)
        add("Paint wall", app)
        tap(app.buttons["Inbox"])
        tap(row("Paint wall", in: app))
        let link = app.buttons["Add prerequisite"]
        reach(link, in: app)
        link.tap()
        tap(app.cells.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Buy paint'")).firstMatch)
        XCTAssertTrue(app.buttons["Remove link to Buy paint"].waitForExistence(timeout: 6))
        tap(app.buttons["Back"])
        tap(app.buttons["Complete Paint wall"])
        XCTAssertTrue(app.buttons["Complete anyway"].waitForExistence(timeout: 6))
        XCTAssertLessThan(app.buttons["View prerequisite"].frame.minY, app.buttons["Complete anyway"].frame.minY)
        picture("prerequisite", app)
        tap(app.buttons["Work on prerequisite"])
        XCTAssertTrue(app.navigationBars["Work on it"].waitForExistence(timeout: 6))
        tap(app.buttons["Cancel"])
        tap(app.buttons["Complete Paint wall"])
        tap(app.buttons["View prerequisite"])
        tap(app.buttons["Complete"])
        seen("“Paint wall” is ready", in: app)
        tap(app.buttons["Open"])
        XCTAssertTrue(app.staticTexts["Paint wall"].waitForExistence(timeout: 6))
        tap(app.buttons["Complete"])
        XCTAssertTrue(app.buttons["Reopen"].waitForExistence(timeout: 6))
    }
}
