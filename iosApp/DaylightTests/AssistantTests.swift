import Foundation
import Testing
@testable import Daylight

@MainActor struct AssistantTests {
    @Test func orbStaysAboveTheBarAndInsideTheViewport() {
        let size = CGSize(width: 390, height: 670)
        let actions = CGRect(x: 36, y: 450, width: 318, height: 112)
        let adjusted = AssistantSurface.center(x: 0.95, y: 0.76, in: size, avoiding: actions)
        #expect(!actions.insetBy(dx: -28, dy: -28).contains(adjusted))
        #expect(adjusted.y <= size.height - 40)
        #expect(AssistantSurface.center(x: 0.5, y: 0.5, in: size) == CGPoint(x: 195, y: 335))
        #expect(AssistantSurface.center(x: 0.9, y: 0.9, in: size, delta: CGSize(width: 500, height: 900))
                == CGPoint(x: 350, y: 630))
        #expect(AssistantSurface.center(x: 0, y: 0, in: size, delta: CGSize(width: -20, height: -30))
                == CGPoint(x: 40, y: 40))
    }

    @Test func localPreviewRestoresAndLapsesWithoutChangingLibrary() throws {
        let suite = "DaylightTests.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let pro = DaylightPro(defaults: defaults, arguments: [])
        #expect(!pro.available)
        pro.activate(.monthly)
        #if DEBUG
        #expect(pro.available)
        #expect(pro.plan == .monthly)
        pro.pause()
        #expect(!pro.available)
        let reopened = DaylightPro(defaults: defaults, arguments: [])
        #expect(!reopened.available)
        reopened.restore()
        #expect(reopened.available)
        reopened.lapse()
        reopened.restore()
        #expect(!reopened.available)
        #expect(reopened.plan == nil)
        reopened.activate(.yearly)
        defaults.set(Date.distantPast, forKey: "DaylightPro.demo.until")
        reopened.refresh()
        #expect(!reopened.available)
        #else
        #expect(!pro.available)
        #endif
    }

    #if DEBUG
    private func library(pro: DaylightPro) -> Planner {
        // The native driver owns its connection until deallocation. Let the test
        // sandbox reclaim the temporary database rather than unlinking a live file.
        let path = FileManager.default.temporaryDirectory.appending(path: "\(UUID()).sqlite")
        return Planner(path: path.path, pro: pro)
    }

    @Test func batchHasOneUndoAndTrashRequiresConfirmation() throws {
        let pro = DaylightPro(arguments: ["-daylight-assistant-preview"])
        let planner = library(pro: pro)
        let session = AssistantSession()
        session.ask("Add Buy printer ink and add Return library books", model: planner)
        #expect(session.proposal?.cards.count == 2)
        #expect(planner.state.visible.isEmpty)
        #expect(session.confirm(model: planner))
        #expect(planner.state.visible.count == 2)
        #expect(planner.send("undo"))
        #expect(planner.state.visible.isEmpty)
        #expect(planner.send("redo"))
        session.ask("Delete Buy printer ink", model: planner)
        #expect(session.proposal?.needsReview == true)
        #expect(session.proposal?.actionLabel == "Delete 1 task")
        #expect(planner.state.visible.count == 2)
        session.reset()
        #expect(!session.confirm(model: planner))
        session.ask("Delete Buy printer ink", model: planner)
        #expect(session.confirm(model: planner))
        #expect(planner.state.visible.map(\.title) == ["Return library books"])
        #expect(planner.send("undo"))
        #expect(planner.state.visible.count == 2)
    }

    @Test func previewCancelConfirmUndoRefusalAndLapse() throws {
        let suite = "DaylightTests.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let pro = DaylightPro(defaults: defaults, arguments: [])
        let model = library(pro: pro)
        let session = AssistantSession()
        let request = "Add Buy printer ink"
        session.ask(request, model: model)
        #expect(session.proposal == nil)
        pro.activate(.yearly)
        session.ask(request, model: model)
        #expect(session.proposal?.canApply == true)
        #expect(model.state.visible.isEmpty)
        session.drop(0, model: model)
        #expect(!session.confirm(model: model))
        #expect(model.state.visible.isEmpty)
        session.ask(request, model: model)
        #expect(session.confirm(model: model))
        #expect(!session.confirm(model: model))
        #expect(model.state.visible.count == 1)
        #expect(model.send("undo"))
        #expect(model.state.visible.isEmpty)
        session.ask("What should I take for this headache?", model: model)
        #expect(session.proposal?.outcome == "refuse")
        #expect(!session.confirm(model: model))
        session.ask(request, model: model)
        pro.lapse()
        #expect(!session.confirm(model: model))
        #expect(model.state.visible.isEmpty)
        #expect(model.send("createTask", ["title": "Free capture"]))
        #expect(model.state.visible.first?.title == "Free capture")
    }
    #endif
}
