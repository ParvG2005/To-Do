import XCTest

/// The template library, the preview and the step editor, through the real app.
final class TemplatesUITests: XCTestCase {
    @MainActor
    private func start() -> XCUIApplication {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchArguments = ["-ui-testing", "-AppleLanguages", "(en)", "-AppleLocale", "en_US", "-AppleInterfaceStyle", "Light"]
        app.launch()
        // The library is offered before any template was made.
        tap(app.buttons["Start from a template"], wait: 15)
        XCTAssertTrue(app.textFields["Search templates"].waitForExistence(timeout: 6))
        return app
    }
    @MainActor
    private func tap(_ element: XCUIElement, wait: TimeInterval = 6, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: wait), "Couldn't find \(element)\n\(XCUIApplication().debugDescription)", file: file, line: line)
        element.tapWhenStill()
    }
    @MainActor
    private func button(_ app: XCUIApplication, _ start: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", start)).firstMatch
    }
    @MainActor
    private func open(_ name: String, in app: XCUIApplication) {
        let field = app.textFields["Search templates"]
        tap(field)
        field.typeText(name)
        tap(button(app, name))
    }

    @MainActor
    func testATemplateIsPreviewedAddedOnceAndUndone() {
        let app = start()
        open("Laundry", in: app)
        let add = app.buttons["AddTemplate"]
        XCTAssertTrue(add.waitForExistence(timeout: 6))
        let all = add.label
        let step = app.switches.matching(NSPredicate(format: "value == %@", "Included, Level 1")).firstMatch
        XCTAssertTrue(step.exists, app.debugDescription)
        let name = step.label
        step.tap()
        XCTAssertNotEqual(add.label, all)
        let left = app.switches.matching(NSPredicate(format: "value == %@", "Left out, Level 1")).firstMatch
        XCTAssertTrue(left.waitForExistence(timeout: 6))
        left.tap()
        XCTAssertEqual(add.label, all, "“\(name)” comes back with its steps")
        add.doubleTap()
        XCTAssertTrue(app.buttons["Task menu"].waitForExistence(timeout: 6), "The new task opens")
        XCTAssertFalse(app.alerts.firstMatch.exists)
        tap(app.buttons["Back"])
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Already added on")).firstMatch.waitForExistence(timeout: 6))
        // The message goes by itself, and the button moves down with it.
        XCTAssertTrue(app.buttons["Undo"].waitForNonExistence(timeout: 12))
        add.tap()
        tap(app.alerts.buttons["Add another copy"])
        XCTAssertTrue(app.buttons["Task menu"].waitForExistence(timeout: 6))
        tap(app.buttons["Undo"])
        XCTAssertTrue(app.buttons["Template options"].waitForExistence(timeout: 6), "The undone copy closes")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Already added on")).firstMatch.exists, "The first copy stays")
    }

    @MainActor
    func testCategoriesNarrowTheLibraryAndATaskBecomesATemplate() {
        let app = start()
        tap(app.buttons["Students"])
        XCTAssertTrue(button(app, "Semester planner").waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["Students"].isSelected)
        XCTAssertTrue(button(app, "Room maintenance").waitForNonExistence(timeout: 6))
        tap(app.buttons["New template"])
        tap(app.buttons["From a task"])
        XCTAssertTrue(app.staticTexts["No tasks yet"].waitForExistence(timeout: 6))
        tap(app.buttons["Cancel"])
    }

    @MainActor
    func testStepsAreEditedAcrossATurnAndLeavingAsks() {
        let app = start()
        open("Laundry", in: app)
        tap(app.buttons["Template options"])
        tap(app.buttons["Edit"])
        let first = button(app, "Set it up once")
        XCTAssertTrue(first.waitForExistence(timeout: 6))
        XCTAssertTrue(first.label.contains("Due day"), "Dates count from the first day: \(first.label)")
        tap(first)
        let name = app.descendants(matching: .any)["StepName"].firstMatch
        tap(name)
        name.typeText("!")
        XCTAssertFalse(app.buttons["Subtasks"].exists || app.buttons["Tracker"].exists)
        // It repeats with the editor of any task, but there is nothing to pause yet.
        tap(app.buttons["Repeat"])
        tap(app.segmentedControls.buttons["Weekly"])
        tap(app.buttons["Times, end and more"])
        XCTAssertTrue(app.navigationBars.buttons["Done"].waitForExistence(timeout: 6))
        app.swipeUp()
        app.swipeUp()
        XCTAssertTrue(app.buttons["Remove repeat"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.switches["Pause series"].exists)
        // On iPhone Duo's outer screen iOS puts the bar away while a page scrolls down. A small pull brings it back.
        let middle = app.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.5))
        middle.press(forDuration: 0.05, thenDragTo: middle.withOffset(CGVector(dx: 0, dy: 70)))
        tap(app.navigationBars.buttons["Cancel"])
        XCUIDevice.shared.orientation = .landscapeLeft
        XCTAssertTrue((name.value as? String ?? "").contains("!"), "Turning the phone keeps the open step")
        XCUIDevice.shared.orientation = .portrait
        XCTAssertTrue((name.value as? String ?? "").contains("!"))
        tap(app.buttons["Cancel"])
        tap(app.alerts.buttons["Keep editing"])
        // Its own steps have dates, which a repeating task can't have. The refusal is said and nothing is lost.
        tap(app.buttons["Save"])
        tap(app.alerts.buttons["OK"])
        tap(app.buttons["Remove repeat"])
        tap(app.buttons["Save"])
        XCTAssertTrue(app.staticTexts["Changed by you"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["Template saved"].exists)
        // Without a change, leaving doesn't ask.
        tap(app.buttons["Template options"])
        tap(app.buttons["Edit"])
        XCTAssertTrue(app.buttons["Save"].waitForExistence(timeout: 6))
        tap(app.buttons["Cancel"])
        XCTAssertTrue(app.buttons["AddTemplate"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.alerts.firstMatch.exists)
    }

    @MainActor
    func testANewTemplateIsTypedMovedAndDragged() {
        let app = start()
        tap(app.buttons["New template"])
        tap(app.buttons["Start empty"])
        let title = app.descendants(matching: .any)["Template Name"].firstMatch
        tap(title)
        title.typeText("Move house")
        tap(app.buttons["Add step"])
        // Return starts the next step.
        for (step, end) in [("Boxes", "\n"), ("Van", "\n"), ("Keys", "")] {
            let field = app.descendants(matching: .any)["StepName"].firstMatch
            XCTAssertTrue(field.waitForExistence(timeout: 6))
            RunLoop.current.run(until: Date().addingTimeInterval(0.6))
            field.typeText(step + end)
        }
        tap(app.buttons["Move inside Van"])
        tap(app.buttons["Close step"])
        XCTAssertEqual(button(app, "Keys").value as? String, "Collapsed, Level 2")
        // The grip is for fingers only, so VoiceOver doesn't see it.
        let keys = button(app, "Keys").frame, van = button(app, "Van").frame, origin = app.coordinate(withNormalizedOffset: .zero)
        let grip = origin.withOffset(CGVector(dx: keys.maxX - 22, dy: keys.midY))
        grip.press(forDuration: 1, thenDragTo: origin.withOffset(CGVector(dx: keys.maxX - 60, dy: button(app, "Boxes").frame.midY)), withVelocity: .slow, thenHoldForDuration: 0.6)
        let moved = NSPredicate { _, _ in self.button(app, "Keys").frame.minY < self.button(app, "Van").frame.minY }
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: moved, object: nil)], timeout: 5), .completed, "Keys goes inside Boxes, was at \(keys), Van at \(van)")
        tap(app.buttons["Save"])
        XCTAssertTrue(button(app, "Move house").waitForExistence(timeout: 6))
    }
}
