import Foundation
import Testing
@testable import Daylight

@MainActor
struct PlannerIntegrationTests {
    @Test func dropIndexUsesOnlyActiveListsOfTheSamePrivacy() {
        func folder(_ id: String, locked: Bool = false, archived: Bool = false, deleted: Bool = false) -> TaskFolder {
            TaskFolder(id: id, name: id, color: "moss", icon: "list.bullet", isPrivate: locked,
                       archived: archived, deletedAt: deleted ? 1 : nil)
        }
        var state = LibraryState()
        state.lists = [folder("p", locked: true), folder("a"), folder("old", archived: true),
                       folder("trash", deleted: true), folder("b"), folder("q", locked: true)]
        #expect(state.dropIndex(for: "a", onto: "b") == 1)
        #expect(state.dropIndex(for: "b", onto: "a") == 0)
        #expect(state.dropIndex(for: "p", onto: "q") == nil)
        #expect(state.dropIndex(for: "old", onto: "a") == nil)
        #expect(state.dropIndex(for: "a", onto: "trash") == nil)
        state.unlocked = true
        #expect(state.dropIndex(for: "q", onto: "p") == 0)
        #expect(state.dropIndex(for: "b", onto: "q") == nil)
    }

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

    @Test func schedulingAndDependencies() throws {
        let app = Planner(path:try database())
        let now = app.now
        let day = Dates.day(now)
        let block = WorkBlock(date:day,time:"23:00",zone:TimeZone.current.identifier,durationMin:120)
        #expect(app.send("createTask",["title":"Reserve venue","block":block.payload]))
        let first = try #require(app.state.visible.first)
        #expect(app.send("createTask",["title":"Send invitations","deadline":["date":day]]))
        let second = try #require(app.state.visible.first { $0.id != first.id })
        #expect(app.send("addDependency",["from":first.id,"to":second.id]))
        #expect(app.state.item(second.id)?.ready == false)
        let report = app.report(now,now.daysLater(1))
        #expect(report.days.map(\.minutes) == [60,60])
        #expect(report.deadlines == 1)
        #expect(report.unscheduled == [second.id])
        app.toggle([second.id],complete:true)
        #expect(app.blockedAction?.ids == [second.id])
        app.toggle([second.id],complete:true,confirmed:true,overrideBlocked:true)
        #expect(app.state.item(second.id)?.history.last?.overrideBlocked == true)
        #expect(app.send("undo"))
        app.toggle([first.id],complete:true)
        #expect(app.state.item(second.id)?.ready == true)
        #expect(app.send("saveRange",["name":"Sprint","rollingDays":14]))
        #expect(app.state.ranges.first?.rollingDays == 14)
    }

    @Test func seriesAndMemory() throws {
        let app = Planner(path:try database())
        let parsed = app.parse("Walk every weekday")
        let rule = try #require(parsed.repeatRule)
        #expect(rule.weekdays == [2,3,4,5,6])
        #expect(app.send("createTask",["title":parsed.title,"repeatRule":rule.payload]))
        let next = try #require(app.report(app.now,app.now.daysLater(7)).days.flatMap(\.events).first)
        app.changeOccurrence(next,status:"skipped")
        let remaining = app.report(app.now,app.now.daysLater(7)).days.flatMap(\.events)
        #expect(!remaining.map(\.id).contains(next.id))
        let setup = try #require(app.parse("gy").suggestions.first)
        #expect(setup.block?.durationMin == 60)
        for _ in 0..<3 { #expect(app.send("dismissSuggestion",["id":setup.id])) }
        #expect(app.parse("gy").suggestions.isEmpty)
        #expect(app.send("editMemory",["id":setup.id,"pinned":true]))
        #expect(app.parse("gy").suggestions.first?.id == setup.id)
    }
}
