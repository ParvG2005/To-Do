import SnapshotTesting
import SwiftUI
import XCTest
@testable import Daylight

final class FoundationTests: XCTestCase {
    @MainActor func testLightAndDark() throws {
        var renders = Set<Data>()
        for dark in [false, true] {
            let view = FoundationView().environment(\.colorScheme, dark ? .dark : .light)
            let strategy = Snapshotting<AnyView, UIImage>.image(layout: .fixed(width: 390, height: 844),
                traits: UITraitCollection(userInterfaceStyle: dark ? .dark : .light))
            var image: UIImage?
            strategy.snapshot(AnyView(view)).run { image = $0 }
            renders.insert(try XCTUnwrap(image?.pngData()))
        }
        XCTAssertEqual(renders.count, 2)
    }
}
