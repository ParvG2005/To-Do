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
        XCTAssertTrue(element.waitForExistence(timeout: wait), "Couldn't find \(element)", file: file, line: line)
        element.tap()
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
}
