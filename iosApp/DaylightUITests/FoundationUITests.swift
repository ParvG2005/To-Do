import XCTest
final class FoundationUITests: XCTestCase {
    @MainActor func testLaunch() {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.staticTexts["Daylight"].waitForExistence(timeout: 10))
    }
}
