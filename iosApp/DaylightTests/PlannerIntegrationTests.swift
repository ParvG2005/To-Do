import Foundation
import Testing
@testable import Daylight

@MainActor
struct PlannerIntegrationTests {
    private func database() throws -> String {
        let dir = FileManager.default.temporaryDirectory.appending(path:UUID().uuidString)
        try FileManager.default.createDirectory(at:dir,withIntermediateDirectories:true)
        return dir.appending(path:"Daylight.sqlite").path
    }

    @Test func captureAndReopen() throws {
        let path = try database()
        let app = Planner(path:path)
        let result = app.parse("Book train tickets tomorrow 3pm")
        #expect(result.title == "Book train tickets")
        let due = try #require(result.deadline)
        #expect(due.time == "15:00")
        #expect(app.send("createTask",["title": result.title, "deadline":due.fields, "steps":["Choose train","Pay"]]))
        let root = try #require(app.state.roots(nil).first)
        #expect(root.total == 2)
        #expect(app.send("saveTemplate",["id":root.id]))
        let template = try #require(app.state.templates.first)
        #expect(app.send("createList",["name":"Travel"]))
        let folder = try #require(app.state.folders.first)
        #expect(app.send("applyTemplate",["id":template.id,"listId":folder.id,"anchor":"2027-06-04"]))
        let copy = try #require(app.state.roots(folder.id).first)
        #expect(copy.deadline?.date == "2027-06-04")
        #expect(app.state.templates.first?.lastUsedAt != nil)
        app.toggle([copy.id],complete:true)
        #expect(app.toConfirm == [copy.id])
        #expect(app.state.item(copy.id)?.done == false)
        app.toggle([copy.id],complete:true,confirmed:true)
        #expect(app.state.children(copy.id).filter { !$0.done }.isEmpty)
        #expect(app.send("deleteList",["id":folder.id]))
        let restarted = Planner(path:path)
        #expect(restarted.state.folders.isEmpty)
        #expect(restarted.send("restore",["id":folder.id]))
        #expect(restarted.state.children(copy.id).map(\.title) == ["Choose train","Pay"])
        #expect(restarted.send("undo"))
        #expect(restarted.state.folders.isEmpty)
        #expect(restarted.send("redo"))
        #expect(restarted.state.item(copy.id)?.completed == 2)
    }

    @Test func privacyAndPresets() async throws {
        let app = Planner(path:try database())
        app.lock = PrivateLock(canAuthenticate:{true},authenticate:{ _ in true })
        let unlocked = await app.unlock()
        #expect(unlocked)
        #expect(app.send("createList",["name":"Personal","isPrivate":true]))
        let id = try #require(app.state.folders.first?.id)
        #expect(app.send("createTask",["title":"Private note","listId":id,"deadline":Dates.due(app.now,timed:false).fields]))
        app.lock.lock()
        app.syncPrivacy()
        #expect(app.state.privateCount == 1)
        #expect(app.state.visible.isEmpty)
        #expect(app.parse("private").suggestions.isEmpty)
        #expect(app.send("createTask",["title":"Pack cables","steps":["Charger","USB"],"priority":"high"]))
        let task = try #require(app.state.roots(nil).first)
        #expect(app.send("savePreset",["id":task.id]))
        let preset = try #require(app.parse("pack cab").suggestions.first)
        #expect(app.send("createTask",["title":preset.name,"steps":preset.steps,"priority":preset.priority]))
        #expect(app.state.roots(nil).count == 2)
        #expect(app.send("undo"))
        #expect(app.state.roots(nil).map(\.id) == [task.id])
    }
}
