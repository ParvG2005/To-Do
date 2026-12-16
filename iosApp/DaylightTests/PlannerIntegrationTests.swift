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

    @Test func postponeDefaultsToTomorrowForMissedOccurrences() throws {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = try #require(TimeZone(identifier: "Asia/Kolkata"))
        func date(_ y: Int, _ m: Int, _ d: Int, _ h: Int = 0, _ min: Int = 0) throws -> Date {
            try #require(cal.date(from: DateComponents(year: y, month: m, day: d, hour: h, minute: min)))
        }
        let now = try date(2026, 12, 16, 9, 51)
        // Missed 6 Nov 11:00 occurrence: tomorrow at 11:00, not 7 Nov.
        #expect(PostponeEditor.defaultDate(for: try date(2026, 11, 6, 11), now: now, calendar: cal) == (try date(2026, 12, 17, 11)))
        // Missed all-day occurrence (midnight): tomorrow, all day.
        #expect(PostponeEditor.defaultDate(for: try date(2026, 12, 15), now: now, calendar: cal) == (try date(2026, 12, 17)))
        // Earlier today is not missed: the next day at the same time.
        #expect(PostponeEditor.defaultDate(for: try date(2026, 12, 16, 7), now: now, calendar: cal) == (try date(2026, 12, 17, 7)))
        // Future occurrences move by one day.
        #expect(PostponeEditor.defaultDate(for: try date(2026, 12, 20, 18, 30), now: now, calendar: cal) == (try date(2026, 12, 21, 18, 30)))
    }

    @Test func listsShowOpenTasksBeforeCompletedOnes() throws {
        let app = Planner(path:try database())
        for title in ["A", "B", "C", "D"] { #expect(app.send("createTask",["title":title])) }
        let ids = Dictionary(uniqueKeysWithValues: app.state.roots(nil).map { ($0.title, $0.id) })
        #expect(app.send("completeTasks",["ids":[try #require(ids["A"]), try #require(ids["C"])],"done":true]))
        let roots = app.state.roots(nil)
        let manual = roots.map(\.title)
        let grouped = roots.openFirst.map(\.title)
        #expect(grouped == manual.filter { ["B","D"].contains($0) } + manual.filter { ["A","C"].contains($0) })
        #expect(grouped.prefix(2).allSatisfy { ["B","D"].contains($0) })
    }

    @Test func completingThePrerequisiteAnnouncesTheReadyTask() throws {
        let app = Planner(path:try database())
        #expect(app.send("createTask",["title":"Receive the flour delivery"]))
        #expect(app.send("createTask",["title":"Stollen production"]))
        let ids = Dictionary(uniqueKeysWithValues: app.state.roots(nil).map { ($0.title, $0.id) })
        let flour = try #require(ids["Receive the flour delivery"]), stollen = try #require(ids["Stollen production"])
        #expect(app.send("addDependency",["from":flour,"to":stollen],toast:"Link added"))
        #expect(app.toast == "Link added")
        #expect(app.send("completeTasks",["ids":[flour],"done":true]))
        #expect(app.toast == "“Stollen production” is ready")
        #expect(Planner.readyToast([]) == nil)
        let two = [Planner.ReadyTask(id:"a",title:"A"), Planner.ReadyTask(id:"b",title:"B")]
        #expect(Planner.readyToast(two) == "2 tasks are ready")
    }

    @Test func blockCrossingMidnightKeepsItsWholeRangeOnBothDays() throws {
        let cal = Calendar.current
        let start = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 15, hour: 22, minute: 30)))
        let midnight = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 16)))
        let end = start.addingTimeInterval(180 * 60)
        func ms(_ date: Date) -> Int64 { Int64(date.timeIntervalSince1970 * 1000) }
        let block = WorkBlock(id: "b", date: "2026-12-15", time: "22:30", zone: TimeZone.current.identifier, durationMin: 180)
        func event(_ from: Date, _ to: Date) -> PlanEvent {
            PlanEvent(taskId: "t", kind: "block", block: block, start: block.start, minutes: Int(to.timeIntervalSince(from) / 60),
                      missed: 0, overlap: false, done: false, blockedBy: [], status: "open",
                      segmentStart: ms(from), segmentEnd: ms(to))
        }
        let tuesday = event(start, midnight), wednesday = event(midnight, end)
        #expect(tuesday.minutes == 90 && wednesday.minutes == 90)
        #expect(tuesday.timeRange("24") == "22:30–01:30")
        #expect(!tuesday.continues())
        #expect(wednesday.continues())
        #expect(wednesday.timeRange("24") == "↳ Tue 22:30–01:30")
        #expect(wednesday.timeRange("12") == "↳ Tue 10:30 PM–1:30 AM")
    }
}
