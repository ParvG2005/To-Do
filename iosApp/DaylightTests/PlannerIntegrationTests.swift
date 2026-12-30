import Foundation
import SwiftUI
import Testing
import UIKit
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

    private func planEvent(_ kind: String, date: String, time: String? = nil, occurrence: String? = nil,
                           task: String = "t") -> PlanEvent {
        PlanEvent(taskId: task, kind: kind, occurrenceId: occurrence,
                  block: kind == "block" ? WorkBlock(id: task, date: date, time: time, durationMin: 60) : nil,
                  start: Due(date: date, time: time), minutes: kind == "block" ? 60 : 0,
                  missed: 0, overlap: false, done: false, blockedBy: [], status: "open")
    }
    private func planDay(_ date: String, _ events: [PlanEvent]) -> PlanDay {
        PlanDay(date: date, minutes: 0, capacity: 240, recurringMinutes: 0, commitments: 0, deadlines: 0,
                completed: 0, privateCount: 0, events: events)
    }

    @Test func monthAllFilterCountsAllDayDeadlinesAndMarksRoutineOnlyDays() {
        // Mon 21 Dec: only an all-day deadline. It is a one-off commitment, so the cell is not empty.
        let monday = planDay("2026-12-21", [planEvent("deadline", date: "2026-12-21")])
        #expect(MonthGrid.oneOffCommitments(monday) == 1)
        #expect(MonthGrid.allDensity(monday) == (1, false))
        // Sat 26 Dec: an all-day deadline plus 3h15m of repeating work.
        let saturday = planDay("2026-12-26", [
            planEvent("deadline", date: "2026-12-26", task: "dp"),
            planEvent("block", date: "2026-12-26", time: "11:00", occurrence: "o1", task: "clean"),
            planEvent("block", date: "2026-12-26", time: "18:00", occurrence: "o2", task: "notes"),
            planEvent("block", date: "2026-12-26", time: "21:00", occurrence: "o3", task: "dsa")])
        #expect(MonthGrid.allDensity(saturday) == (1, false))
        // Repeating items alone: one hollow ring, never three filled dots.
        let routine = planDay("2026-12-27", (1...5).map {
            planEvent("block", date: "2026-12-27", time: "0\($0):00", occurrence: "r\($0)", task: "r\($0)") })
        #expect(MonthGrid.oneOffCommitments(routine) == 0)
        #expect(MonthGrid.allDensity(routine) == (0, true))
        // One-off load still caps at three dots; timed deadlines and blocks count as before.
        let busy = planDay("2026-12-22", [
            planEvent("deadline", date: "2026-12-22", time: "17:00", task: "a"),
            planEvent("block", date: "2026-12-22", time: "09:00", task: "b"),
            planEvent("block", date: "2026-12-22", time: "13:00", task: "c"),
            planEvent("deadline", date: "2026-12-22", task: "d"),
            planEvent("block", date: "2026-12-22", time: "20:00", occurrence: "o", task: "e")])
        #expect(MonthGrid.oneOffCommitments(busy) == 4)
        #expect(MonthGrid.allDensity(busy) == (3, false))
        #expect(MonthGrid.allDensity(planDay("2026-12-29", [])) == (0, false))
    }

    @Test func weekRowTintMarksOnlyTheActualCurrentDate() throws {
        let now = try #require(Calendar.current.date(from: DateComponents(year: 2026, month: 12, day: 17, hour: 12)))
        #expect(LoadChart.isToday("2026-12-17", now: now))
        // Paging to the next week moves the selected date to Thu 24; it must not look like today.
        #expect(!LoadChart.isToday("2026-12-24", now: now))
        #expect(!LoadChart.isToday("2026-12-10", now: now))
        let week52 = (21...27).map { "2026-12-\($0)" }
        #expect(week52.filter { LoadChart.isToday($0, now: now) }.isEmpty)
    }

    @Test func narrowTimelineCardsShowTheStartTime() {
        let block = planEvent("block", date: "2026-12-17", time: "11:00")
        #expect(block.startTime("12") == "11 AM")
        #expect(block.timeRange("12") == "11 AM–12 PM")
        #expect(planEvent("deadline", date: "2026-12-17", time: "11:00").startTime("24") == "11:00")
    }

    @Test func blockedCompletionNamesTheOpenTasks() throws {
        #expect(Planner.waitingOn(#"{"ok":false,"error":"Complete anyway?","waitingOn":["Final cut","Private task"]}"#) == ["Final cut","Private task"])
        #expect(Planner.waitingOn(#"{"ok":false,"error":"Complete anyway?"}"#).isEmpty)
        #expect(Planner.waitingOn(#"{"ok":false,"waitingOn":"Final cut"}"#).isEmpty)
        let app = Planner(path:try database())
        #expect(app.send("createTask",["title":"Edit video","steps":["Export"]]))
        let video = try #require(app.state.roots(nil).first)
        func reason(_ names:[String], ids:[String]? = nil) -> String {
            BlockedAction(ids:ids ?? [video.id],occurrence:nil,waitingOn:names).reason(app.state)
        }
        #expect(reason(["Final cut"]) == "“Final cut” is still open. Edit video depends on it.")
        #expect(reason(["Final cut","Private task"]) == "“Final cut” and “Private task” are still open. Edit video depends on them.")
        #expect(reason(["A","B","C","D","E"],ids:["x","y"]) == "“A”, “B”, “C” and 2 more are still open. These tasks depend on them.")
        #expect(reason([]) == "“A prerequisite” is still open. This task depends on it.")
        app.toggle([try #require(app.state.children(video.id).first).id],complete:true)
        #expect(app.toast == "Task completed")
    }

    @Test func linksOfferOnlyTasksThatCanBeLinked() throws {
        let app = Planner(path:try database())
        #expect(app.send("createTask",["title":"Trip","steps":["Pack"]]))
        #expect(app.send("createTask",["title":"Book hotel"]))
        #expect(app.send("createTask",["title":"Renew passport"]))
        let ids = Dictionary(uniqueKeysWithValues:app.state.visible.map { ($0.title,$0.id) })
        let trip = try #require(ids["Trip"]), pack = try #require(ids["Pack"]), hotel = try #require(ids["Book hotel"])
        #expect(Set(app.state.linkable(to:trip,matching:"").map(\.title)) == ["Book hotel","Renew passport"])
        #expect(Set(app.state.linkable(to:pack,matching:"").map(\.title)) == ["Book hotel","Renew passport"])
        #expect(app.send("addDependency",["from":hotel,"to":trip]))
        #expect(app.state.linkable(to:trip,matching:"").map(\.title) == ["Renew passport"])
        #expect(!app.state.linkable(to:hotel,matching:"").contains { $0.id == trip })
        #expect(app.state.linkable(to:trip,matching:"hotel").isEmpty)
    }

    @Test func prerequisitesWithoutATaskAreReported() throws {
        let app = Planner(path:try database())
        for title in ["Buy flour","Old errand"] { #expect(app.send("createTask",["title":title])) }
        let ids = Dictionary(uniqueKeysWithValues:app.state.visible.map { ($0.title,$0.id) })
        #expect(app.send("completeTasks",["ids":[try #require(ids["Old errand"])],"done":true]))
        #expect(app.state.unmatchedPrerequisites(["buy FLOUR","Old errand","Bake"],parent:nil) == ["Old errand","Bake"])
        // A step can't wait for its own parent.
        #expect(app.state.unmatchedPrerequisites(["Buy flour"],parent:ids["Buy flour"]) == ["Buy flour"])
    }

    @Test func deletingFutureOccurrencesEndsTheSeries() throws {
        let app = Planner(path:try database())
        let start = Dates.day(app.now)
        for title in ["Stretch","Read"] {
            #expect(app.send("createTask",["title":title,"repeatRule":RepeatRule(startDate:start).payload]))
        }
        let ids = Dictionary(uniqueKeysWithValues:app.state.visible.map { ($0.title,$0.id) })
        let stretch = try #require(ids["Stretch"]), read = try #require(ids["Read"])
        app.endSeries(stretch,from:stretch + "@" + Dates.day(app.now.daysLater(3)))
        #expect(app.state.item(stretch)?.repeatRule?.until == Dates.day(app.now.daysLater(2)))
        let events = app.report(app.now,app.now.daysLater(7)).days.flatMap(\.events).filter { $0.taskId == stretch }
        #expect(events.count == 3)
        app.endSeries(read,from:read + "@" + start)
        #expect(app.state.item(read) == nil)
        #expect(app.error == nil)
    }

    @Test func defaultRepeatEndIsNeverInThePast() {
        let now = Date()
        #expect(RepeatEditor.defaultEnd(start:now.daysLater(-400),now:now) == Dates.day(now.daysLater(30)))
        #expect(RepeatEditor.defaultEnd(start:now.daysLater(10),now:now) == Dates.day(now.daysLater(40)))
    }

    @Test func stepsOfARepeatingTaskKnowTheirSeries() throws {
        let app = Planner(path:try database())
        #expect(app.send("createTask",["title":"Clean","steps":["Dust"],"repeatRule":RepeatRule(startDate:Dates.day(app.now)).payload]))
        let clean = try #require(app.state.roots(nil).first), dust = try #require(app.state.children(clean.id).first)
        #expect(app.state.repeatingParent(dust.id)?.id == clean.id)
        #expect(app.state.repeatingParent(clean.id) == nil)
    }

    @Test func relockingKeepsOnlyPublicDrafts() async throws {
        let app = Planner(path:try database())
        app.lock = PrivateLock(canAuthenticate:{true},authenticate:{ _ in true })
        func relock(_ drafts:[UUID:Bool]) async {
            _ = await app.unlock()
            app.path = [.settings]
            app.modal = .capture(nil,nil,false)
            app.drafts = drafts
            app.lock.lock()
            app.syncPrivacy()
        }
        await relock([UUID():false])
        #expect(app.modal != nil && app.path.isEmpty && !app.state.unlocked)
        await relock([UUID():false,UUID():true])
        #expect(app.modal == nil)
        await relock([:])
        #expect(app.modal == nil)
        // Leaving a sheet forgets its draft.
        app.modal = .capture(nil,nil,false)
        #expect(app.drafts.isEmpty)
    }

    @Test func publicChecksTreatUnknownTasksAsPrivate() async throws {
        let app = Planner(path:try database())
        app.lock = PrivateLock(canAuthenticate:{true},authenticate:{ _ in true })
        _ = await app.unlock()
        #expect(app.send("createList",["name":"Journal","isPrivate":true]))
        let journal = try #require(app.state.folders.first?.id)
        #expect(app.send("createTask",["title":"Note","listId":journal]))
        #expect(app.send("createTask",["title":"Milk"]))
        let note = try #require(app.state.roots(journal).first?.id), milk = try #require(app.state.roots(nil).first?.id)
        #expect(app.state.isPublic([milk]))
        #expect(!app.state.isPublic([milk,note]))
        app.lock.lock()
        app.syncPrivacy()
        #expect(!app.state.isPublic([note]))
        #expect(!app.state.isPublicList(journal) && !app.state.isPublicList("gone"))
    }

    @Test func linksAskBeforeReplacingADraft() async throws {
        let app = Planner(path:try database())
        app.modal = .capture(nil,nil,false)
        app.drafts = [UUID():false]
        // The same sheet is already open, so the draft simply stays.
        app.openSurface(try #require(URL(string:"daylight://capture")))
        #expect(app.modal != nil && !app.drafts.isEmpty)
        app.openSurface(try #require(URL(string:"daylight://search")))
        #expect(app.modal != nil && app.path.isEmpty)
        app.drafts = [:]
        app.openSurface(try #require(URL(string:"daylight://search")))
        #expect(app.modal == nil && app.path == [.search])
        // Put away the question the second link asked in the test host.
        UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first?.rootViewController?.dismiss(animated:false)
    }

    @Test func undoUnlocksPrivateAndRetries() async throws {
        let app = Planner(path:try database())
        var allowed = true
        app.lock = PrivateLock(canAuthenticate:{true},authenticate:{ _ in allowed })
        _ = await app.unlock()
        #expect(app.send("createList",["name":"Journal","isPrivate":true]))
        app.lock.lock()
        app.syncPrivacy()
        allowed = false
        let refused = await app.sendUnlocking("undo")
        #expect(!refused && app.error == nil && app.state.lists.count == 1)
        allowed = true
        let undone = await app.sendUnlocking("undo")
        #expect(undone && app.error == nil && app.state.lists.isEmpty)
    }
}

/// Release 1 of the core improvements: Undo on messages, Now & Next, Catch up, Deadline and Work on it, small fixes.
@MainActor
struct FirstSetTests {
    private func planner() throws -> Planner {
        let folder = FileManager.default.temporaryDirectory.appending(path:UUID().uuidString)
        try FileManager.default.createDirectory(at:folder,withIntermediateDirectories:true)
        return Planner(path:folder.appending(path:"Daylight.sqlite").path)
    }
    private func add(_ app:Planner, _ title:String, _ fields:[String:Any] = [:]) throws -> String {
        try #require(app.send("createTask",fields.merging(["title":title]) { a,_ in a }))
        return try #require(app.state.tasks.last { $0.title == title }?.id)
    }
    private func deadline(_ day:Date) -> [String:Any] { ["date":Dates.day(day)] }
    /// With room to spare, Today heads each group by what it holds. All-day work is not due, so the header's count still fits.
    @Test func theWideTodayNamesOverdueAndAllDayApart() {
        let late = event("deadline",Due(date:"2026-07-13")), work = event("block",Due(date:"2026-07-14")), due = event("deadline",Due(date:"2026-07-14"))
        let both = DayContent.groups(overdue:[late],allDay:[work,due])
        #expect(both.map(\.title) == ["Overdue","All day"] && both.map(\.events.count) == [1,2])
        #expect(DayContent.groups(overdue:[],allDay:[work]).map(\.title) == ["All day"])
        #expect(DayContent.groups(overdue:[],allDay:[]).isEmpty)
    }
    private func event(_ kind:String, _ start:Due, minutes:Int = 0, missed:Int = 0) -> PlanEvent {
        PlanEvent(taskId:"t",kind:kind,block:kind == "block" ? WorkBlock(id:"b",date:start.date,time:start.time,durationMin:minutes) : nil,
                  start:start,minutes:minutes,missed:missed,overlap:false,done:false,blockedBy:[],status:"open")
    }

    // MARK: Today

    @Test func missedWorkIsListedOnceOnTodayAndStaysUnscheduledInPlan() throws {
        let app = try planner()
        // At noon: late in the evening an hour of work would run on into today.
        let missed = try add(app,"Fix login page bug",["block":WorkBlock.new(app.now.daysLater(-1).at(minute:720)).payload])
        let loose = try add(app,"Buy notebooks")
        #expect(app.focus.missed.map(\.taskId) == [missed])
        let today = app.report(app.now,app.now)
        #expect(Set(today.unscheduled) == [missed,loose])
        #expect(app.focus.tray(today.unscheduled) == [loose])
        let week = app.report(app.now,app.now.daysLater(6))
        #expect(Set(week.unscheduled) == [missed,loose])
    }

    // MARK: Undo

    @Test func undoOnAMessageReversesOnlyItsOwnSave() async throws {
        let app = try planner()
        try #require(app.send("createTask",["title":"Submit lab report"],toast:"Task added"))
        let added = try #require(app.message)
        #expect(added.change != nil)
        try #require(app.send("createTask",["title":"Pay hostel mess bill"],toast:"Task added"))
        await app.undoMessage()
        #expect(app.message == Planner.Message(text:"Undone"))
        #expect(app.state.visible.map(\.title) == ["Submit lab report"])
    }
    @Test func undoRefusedAfterALaterChangeSaysWhyAndChangesNothing() async throws {
        let app = try planner()
        let id = try add(app,"Draft slides")
        try #require(app.send("editTask",["id":id,"title":"Draft review slides"],toast:"Task updated"))
        let first = app.message
        try #require(app.send("editTask",["id":id,"title":"Draft final slides"]))
        app.message = first
        await app.undoMessage()
        #expect(app.message == Planner.Message(text:"Something changed after that. Use Undo in the menu."))
        #expect(app.error == nil)
        #expect(app.state.item(id)?.title == "Draft final slides")
    }
    @Test func aMessageWithoutAChangeStillShowsAndHasNoUndo() throws {
        let app = try planner()
        let id = try add(app,"Call the bank",["tags":["money"]])
        try #require(app.send("tagTasks",["ids":[id],"tags":["money"]],toast:"Tags added"))
        #expect(app.message?.text == "Tags added")
        #expect(app.message?.change == nil)
    }
    @Test func messagesStayLongerWithVoiceOver() {
        #expect(Planner.messageTime(voiceOver:false) == .seconds(8))
        #expect(Planner.messageTime(voiceOver:true) == .seconds(30))
    }
    @Test func shakingOnlyAsks() throws {
        let app = try planner()
        app.shake()
        #expect(!app.askingUndo)
        let id = try add(app,"Return library books")
        app.shake()
        #expect(app.askingUndo)
        #expect(app.state.item(id) != nil)
    }
    @Test func assistantMessageUndoesTheAppliedChange() async throws {
        let app = try planner()
        _ = try add(app,"Book cab")
        app.didApplyAssistantChanges()
        #expect(app.message?.text == "Changes applied")
        #expect(app.message?.change != nil)
        await app.undoMessage()
        #expect(app.state.visible.isEmpty)
    }

    // MARK: Selecting and deleting

    @Test func rowsLeaveOutStepsOfClosedTasks() throws {
        let app = try planner()
        let project = try add(app,"Semester project",["steps":["Survey","Report"]])
        let single = try add(app,"Print handouts")
        let roots = app.state.roots(nil)
        #expect(app.state.rows(roots,closed:[]).count == 4)
        #expect(app.state.rows(roots,closed:[project]).map(\.id) == roots.map(\.id))
        #expect(Set(roots.map(\.id)) == [project,single])
    }
    @Test func bulkDeleteWords() {
        #expect(BatchBar.question(1) == "Delete 1 task?")
        #expect(BatchBar.question(12) == "Delete 12 tasks?")
        #expect(BatchBar.deleted(1) == "Task deleted")
        #expect(BatchBar.deleted(12) == "12 tasks deleted")
    }

    // MARK: Now & Next

    @Test func nowAndNextLines() throws {
        let format = Dates.format("yyyy-MM-dd HH:mm")
        let now = try #require(format.date(from:"2026-12-15 10:05")).addingTimeInterval(40)
        #expect(event("block",Due(date:"2026-12-15",time:"09:30"),minutes:60).remaining(now,"12") == "until 10:30 AM · 25m left")
        #expect(event("block",Due(date:"2026-12-15",time:"15:05"),minutes:60).upcoming(now,"12") == "3:05 PM · in 5h")
        #expect(event("block",Due(date:"2026-12-15",time:"11:35"),minutes:60).upcoming(now,"24") == "11:35 · in 1h 30m")
        #expect(event("deadline",Due(date:"2026-12-15",time:"18:00")).upcoming(now,"12") == "Due 6 PM")
        #expect(event("block",Due(date:"2026-12-16",time:"07:00"),minutes:30).upcoming(now,"12") == "Tomorrow 7 AM")
    }
    @Test func focusFollowsEachSave() throws {
        let app = try planner()
        #expect(app.focus.current == nil && app.focus.missed.isEmpty)
        let id = try add(app,"Revise chapter 4",["block":WorkBlock.new(app.now.addingTimeInterval(-600)).payload])
        #expect(app.focus.current?.taskId == id)
        app.toggle([id],complete:true)
        #expect(app.focus.current == nil)
        let old = try add(app,"Standup notes",["block":WorkBlock.new(app.now.daysLater(-1)).payload])
        #expect(app.focus.missed.map(\.taskId) == [old])
    }
    @Test func timelineHasANowLineOnlyInsideItsHours() throws {
        let format = Dates.format("yyyy-MM-dd HH:mm")
        func line(_ time:String) throws -> Int? { Timeline.nowLine([],on:"2026-12-15",now:try #require(format.date(from:"2026-12-15 " + time))) }
        #expect(try line("09:30") == 570)
        #expect(try line("07:59") == nil)
        #expect(try line("18:00") == nil)
        #expect(Timeline.nowLine([],on:"2026-12-16",now:try #require(format.date(from:"2026-12-15 10:00"))) == nil)
    }
    /// At 11:56 the label of 12 PM would be cut in half by the current time.
    @Test func theCurrentTimeStandsAloneAmongTheHours() {
        func hidden(_ now:Int?) -> [Int] { (8...18).filter { Timeline.covers(now,hour:$0,scale:62) } }
        #expect(hidden(716) == [12] && hidden(720) == [12] && hidden(727) == [12])
        #expect(hidden(750).isEmpty && hidden(nil).isEmpty)
    }
    @Test func tappingTheOpenTabGoesToItsTop() throws {
        let app = try planner()
        app.select(.plan)
        #expect(app.restarts.isEmpty)
        app.path = [.settings]
        app.select(.plan)
        #expect(app.restarts.isEmpty && app.path.isEmpty)
        app.select(.plan)
        #expect(app.restarts[.plan] == 1)
    }

    // MARK: Catch up

    @Test func catchUpMovesEverythingInOneChange() async throws {
        let app = try planner()
        let past = app.now.daysLater(-2)
        let form = try add(app,"Send exam form",["deadline":deadline(past)])
        let shift = try add(app,"Prepare client demo",["block":WorkBlock.new(past).payload])
        let late = app.report(app.now,app.now).overdue
        #expect(late.map(\.taskId) == [form] && app.focus.missed.map(\.taskId) == [shift])
        #expect(app.catchUp(late + app.focus.missed,to:app.now.daysLater(1)))
        #expect(app.message?.text == "2 moved")
        let tomorrow = Dates.day(app.now.daysLater(1))
        #expect(app.state.item(form)?.deadline?.date == tomorrow)
        #expect(app.state.item(shift)?.blocks.first?.date == tomorrow)
        await app.undoMessage()
        #expect(app.message?.text == "Undone")
        #expect(app.state.item(form)?.deadline?.date == Dates.day(past))
        #expect(app.state.item(shift)?.blocks.first?.date == Dates.day(past))
    }
    @Test func catchUpWords() {
        #expect(Planner.caughtUp(moved:12,late:0,left:0) == "12 moved")
        #expect(Planner.caughtUp(moved:12,late:1,left:2) == "12 moved · 1 now ends after its deadline · older misses remain")
        #expect(Planner.caughtUp(moved:3,late:2,left:0) == "3 moved · 2 now end after their deadlines")
        #expect(Planner.caughtUp(moved:2,late:0,left:1,over:30) == "2 moved · That day is over by 30m · older misses remain")
        #expect(Planner.caughtUp(moved:0,late:0,left:1) == "Nothing to move")
        let now = Date()
        #expect(CatchUpSheet.detail(event("occurrence",Due(date:Dates.day(now)),missed:5),now,"12") == "Today · Latest of 5 missed")
        #expect(CatchUpSheet.detail(event("occurrence",Due(date:Dates.day(now)),missed:1),now,"12") == "Today")
    }

    @Test func catchUpSaysWhenTheDayIsTooFull() throws {
        let app = try planner()
        try #require(app.send("settings",["capacity":Array(repeating:60,count:7)]))
        let past = app.now.daysLater(-2), next = app.now.daysLater(1)
        let id = try add(app,"Prepare client demo",["block":WorkBlock(date:Dates.day(past),time:"09:00",zone:TimeZone.current.identifier,durationMin:90).payload])
        #expect(app.catchUp(app.focus.missed,to:next))
        #expect(app.state.item(id)?.blocks.first?.date == Dates.day(next))
        #expect(app.message?.text == "1 moved · That day is over by 30m")
        // A deadline adds no work to a day that is full already.
        _ = try add(app,"Send exam form",["deadline":deadline(past)])
        #expect(app.catchUp(app.report(app.now,app.now).overdue,to:next))
        #expect(app.message?.text == "1 moved")
        _ = try add(app,"Client report",["block":WorkBlock(date:Dates.day(past),time:"09:00",zone:TimeZone.current.identifier,durationMin:75).payload])
        // With a set time: late in the evening "later today" has no room left, and work without a time adds nothing.
        #expect(app.catchUp(app.focus.missed,to:app.now,time:"09:00"))
        #expect(app.message?.text == "1 moved · Today is over by 15m")
    }
    /// Only the last date of a repeating task moves, so the ones before it are still open.
    @Test func catchUpSaysWhenOlderDatesOfARepeatRemain() throws {
        let app = try planner()
        func standup(_ title:String, _ first:Int) throws {
            let past = Dates.day(app.now.daysLater(first))
            _ = try add(app,title,["block":WorkBlock(date:past,time:"00:00",zone:TimeZone.current.identifier,durationMin:15).payload,"repeatRule":RepeatRule(startDate:past,until:Dates.day(app.now.daysLater(-1))).payload])
        }
        // It ended yesterday: a date of today would hide the older ones as soon as it starts.
        try standup("Standup",-3)
        #expect(app.focus.missed.count == 1)
        #expect(app.catchUp(app.focus.missed,to:app.now.daysLater(1)))
        #expect(app.message?.text == "1 moved · older misses remain")
    }

    // MARK: Rows

    @Test func aRowSaysWhenItsWorkIsPlanned() throws {
        let app = try planner(), zone = TimeZone.current.identifier
        try #require(app.send("settings",["timeFormat":"12"]))
        func day(_ n:Int) -> String { Dates.day(app.now.daysLater(n)) }
        func says(_ id:String) -> String? { app.state.item(id).flatMap(app.plannedText) }
        let essay = try add(app,"Essay",["block":WorkBlock(date:day(3),time:"17:00",zone:zone).payload])
        #expect(says(essay) == app.now.daysLater(3).label("EEE") + " 5 PM")
        let clean = try add(app,"Clean",["block":WorkBlock(date:day(1)).payload])
        #expect(says(clean) == "Tomorrow")
        let gym = try add(app,"Gym",["repeatRule":RepeatRule(startDate:day(1),times:["18:30"]).payload])
        #expect(says(gym) == "Tomorrow 6:30 PM")
        #expect(says(try add(app,"Someday")) == nil)
        try #require(app.send("completeTasks",["ids":[essay],"done":true]))
        #expect(says(essay) == nil)
    }
    @Test func theLengthFallsBackOnWhatIsPlanned() throws {
        let app = try planner(), day = Dates.day(app.now.daysLater(1)), zone = TimeZone.current.identifier
        let id = try add(app,"Essay",["block":WorkBlock(date:day,time:"09:00",zone:zone,durationMin:90).payload])
        #expect(app.state.item(id)?.plannedMin == 90)
        let whole = try add(app,"Clean",["block":WorkBlock(date:day).payload])
        #expect(app.state.item(whole)?.plannedMin == nil)
    }
    @Test func aSecondTapOpensNoSecondPage() throws {
        let app = try planner()
        let id = try add(app,"Essay"), other = try add(app,"Lab")
        app.path.append(.item(id))
        app.path.append(.item(id))
        #expect(app.path == [.item(id)])
        app.path.append(.item(other))
        app.path.append(.item(id))
        #expect(app.path == [.item(id),.item(other),.item(id)])
    }
    @Test func foldedStepsStayFoldedAfterARestart() throws {
        let library = try TestLibrary()
        let essay = try library.task("Essay"), lab = try library.task("Lab")
        library.app.closed.insert(essay)
        library.app.closed.insert(lab)
        library.app.place(essay).folded = [lab]
        library.app.closed.remove(lab)
        library.reopen()
        #expect(library.app.closed.contains(essay) && !library.app.closed.contains(lab))
        #expect(library.app.place(essay).folded == [lab] && library.app.place(lab).folded.isEmpty)
    }
    @Test func planComesBackToToday() {
        let old = Date(), new = old.daysLater(1)
        #expect(PlanScreen.kept(nil,was:old,now:new) == nil)
        #expect(PlanScreen.kept(old,was:old,now:new) == nil, "It was today")
        #expect(PlanScreen.kept(old.daysLater(-3),was:old,now:new) == nil, "It is past")
        #expect(PlanScreen.kept(new,was:old,now:new) == new)
        #expect(PlanScreen.kept(new.daysLater(4),was:old,now:new) == new.daysLater(4))
    }

    // MARK: Deadline and Work on it

    @Test func suggestedWorkEndsBeforeTheDeadline() throws {
        let app = try planner()
        let due = Due(date:Dates.day(app.now.daysLater(3)),time:"17:00",zone:TimeZone.current.identifier)
        let work = app.suggestWork(before:due,minutes:90)
        #expect(work.durationMin == 90)
        #expect(work.end <= due.closes)
        let id = try add(app,"Finish essay",["deadline":due.fields,"block":work.payload])
        #expect(app.state.item(id)?.deadline?.time == "17:00")
        #expect(app.state.item(id)?.blocks.count == 1)
    }
    @Test func aDeadlineWithoutATimeClosesWithItsDay() {
        let due = Due(date:"2026-12-18")
        #expect(WorkBlock(date:"2026-12-18",time:"23:00",durationMin:60).end == due.closes)
        #expect(WorkBlock(date:"2026-12-18",time:"23:30",durationMin:60).end > due.closes)
        #expect(WorkBlock(date:"2026-12-18").end == due.closes)
    }
    @Test func anAddedTimeIsNeverTheCurrentTime() throws {
        let format = Dates.format("yyyy-MM-dd HH:mm")
        func first(_ day:String, _ now:String) throws -> String {
            format.string(from:Due.firstTime(on:try #require(format.date(from:day + " 00:00")),now:try #require(format.date(from:now))))
        }
        #expect(try first("2026-12-15","2026-12-15 10:07") == "2026-12-15 17:00")
        #expect(try first("2026-12-15","2026-12-15 19:20") == "2026-12-15 20:00")
        #expect(try first("2026-12-15","2026-12-15 23:20") == "2026-12-15 23:59")
        #expect(try first("2026-12-18","2026-12-15 23:20") == "2026-12-18 17:00")
    }
    @Test func aReminderOnARepeatWithoutDatesFollowsEachTime() throws {
        let chosen = [TaskReminder(id:"",anchor:"deadline",offsetMin:-10)]
        #expect(chosen.anchored(work:true,deadline:true,repeats:true).map(\.anchor) == ["block"])
        #expect(chosen.anchored(work:false,deadline:true,repeats:true).map(\.anchor) == ["deadline"])
        let kept = chosen.anchored(work:false,deadline:false,repeats:true)
        #expect(kept.map(\.anchor) == ["occurrence"])
        #expect(chosen.anchored(work:false,deadline:false,repeats:false).isEmpty)
        let app = try planner()
        let rule = RepeatRule(startDate:Dates.day(app.now),times:["21:00"])
        let id = try add(app,"Take vitamins",["repeatRule":rule.payload,"alerts":kept.map(\.payload)])
        #expect(app.state.item(id)?.alerts.map(\.anchor) == ["occurrence"])
        #expect(app.state.item(id)?.alerts.first?.offsetMin == -10)
    }

    // MARK: Fixes

    @Test func finishingAProjectAsksAboutItsRepeatingStep() async throws {
        let app = try planner()
        let project = try add(app,"Guitar recital")
        let rule = RepeatRule(startDate:Dates.day(app.now)).payload
        let step = try add(app,"Practice",["parentId":project,"repeatRule":rule])
        app.toggle([project],complete:true)
        #expect(app.finishing?.message == "“Practice” repeats. Finishing ends it. You can undo this.")
        #expect(app.toConfirm.isEmpty)
        app.finish([project])
        #expect(app.state.item(project)?.done == true)
        #expect(app.focus.missed.isEmpty)
        await app.undoMessage()
        #expect(app.state.item(project)?.done == false)
        app.finishing = nil
        let next = app.state.item(step)?.nextOccurrenceId
        app.toggle([step],complete:true,occurrence:next)
        #expect(app.finishing == nil)
    }
    @Test func finishingAProjectThatWaitsStillAsks() throws {
        let app = try planner()
        let first = try add(app,"Get lab approval")
        let project = try add(app,"Thesis")
        _ = try add(app,"Weekly review",["parentId":project,"repeatRule":RepeatRule(startDate:Dates.day(app.now)).payload])
        try #require(app.send("addDependency",["from":first,"to":project]))
        app.finish([project])
        let action = try #require(app.blockedAction)
        #expect(action.finishing && action.waitingOn == ["Get lab approval"])
        #expect(action.blocker(app.state)?.id == first)
        app.view(first)
        #expect(app.blockedAction == nil && app.path == [.item(first)])
        app.finish([project],overrideBlocked:true)
        #expect(app.state.item(project)?.done == true)
    }
    @Test func aNewTaskOffersViewOnlyWhenItIsOutOfSight() throws {
        let app = try planner()
        try #require(app.send("createTask",["title":"Renew bus pass","deadline":deadline(app.now)],toast:"Task added"))
        #expect(app.message?.task == nil)
        try #require(app.send("createTask",["title":"Register for elective","deadline":deadline(app.now.daysLater(9))],toast:"Task added"))
        let far = try #require(app.message?.task)
        #expect(app.state.item(far)?.title == "Register for elective")
        app.select(.inbox)
        try #require(app.send("createTask",["title":"Buy notebooks","deadline":deadline(app.now.daysLater(9))],toast:"Task added"))
        #expect(app.message?.task == nil)
        app.select(.track)
        try #require(app.send("createTask",["title":"Fix the fan"],toast:"Task added"))
        let hidden = try #require(app.message?.task)
        app.view(hidden)
        #expect(app.path == [.item(hidden)] && app.message == nil)
    }

    // MARK: Trackers

    @Test func quickLogSaysWhatItAdded() throws {
        let app = try planner()
        var water = try #require(app.state.tracking.starters.first { $0.starterKind == "water" })
        #expect(water.quickMessage == "Water · 1 glass added")
        water.isPrivate = true
        #expect(water.quickMessage == "Entry logged")
        let push = TrackField(name:"Push-ups",type:"count",unit:"sets",displayUnit:"sets")
        water.isPrivate = false; water.name = "Push-ups"; water.fields = [push]
        #expect(water.quickMessage == "Push-ups · 1 set added")
        water.name = "Floss"; water.fields = [TrackField(name:"Done",type:"yesNo")]
        #expect(water.quickMessage == "Floss logged")
    }
    @Test func starterGroupsHoldEveryTemplateOnce() throws {
        let data = try planner().state.tracking
        #expect(data.starterGroups.count == 4)
        #expect(data.starterGroups.first?.kinds.first == "water")
        let grouped = data.starterGroups.flatMap { data.templates($0) }.compactMap(\.starterKind)
        #expect(Set(grouped).count == grouped.count)
        #expect(Set(grouped) == Set(data.starters.compactMap(\.starterKind)))
        #expect(data.starters.filter { $0.starterKind == nil }.count == 1)
        let water = try #require(data.starters.first { $0.starterKind == "water" })
        #expect(water.goalSummary == "At least 8 glasses a day")
    }
}

/// One way to write lengths, dates and amounts, the same as on Android.
@MainActor
struct WordingTests {
    private func moment(_ text:String) throws -> Date { try #require(Dates.format("yyyy-MM-dd HH:mm").date(from:text)) }
    private func event(_ start:Due, minutes:Int = 0) -> PlanEvent {
        PlanEvent(taskId:"t",kind:"block",start:start,minutes:minutes,missed:0,overlap:false,done:false,blockedBy:[],status:"open")
    }

    @Test func lengthsAreReadInFullWords() {
        #expect("until 10:30 AM · 1h 10m left".inWords == "until 10:30 AM · 1 hour 10 minutes left")
        #expect("8:30 PM · in 2h".inWords == "8:30 PM · in 2 hours")
        #expect("1m".inWords == "1 minute")
        #expect("0m of 7h".inWords == "0 minutes of 7 hours")
        #expect("5 of 8 glasses".inWords == "5 of 8 glasses")
        #expect("Run 5km at 10 AM".inWords == "Run 5km at 10 AM")
    }
    @Test func datesPutTheDayFirst() throws {
        let now = try moment("2026-12-15 10:05")
        #expect(Due(date:"2026-12-25").label(now,"12") == "Fri 25 Dec")
        #expect(Due(date:"2026-12-25",time:"17:00").label(now,"12") == "Fri 25 Dec 5 PM")
        #expect(Due(date:"2026-12-16").label(now,"12") == "Tomorrow")
        #expect("2026-12-25".dayLabel == "25 Dec 2026")
        #expect(Dates.span(try moment("2026-12-07 00:00"),try moment("2026-12-13 00:00")) == "7 – 13 Dec")
        #expect(Dates.span(try moment("2026-12-28 00:00"),try moment("2027-01-03 00:00")) == "28 Dec – 3 Jan")
    }
    @Test func progressNamesItsUnitOnce() {
        func tracker(_ field:TrackField?, _ target:Double) -> Tracker {
            Tracker(id:"t",name:"T",fields:field.map { [$0] } ?? [],icon:"drop",color:"blue",isPrivate:false,checkIn:"daily",
                    goal:TrackGoal(target:target,fieldId:field?.id),alerts:[],healthRead:false,healthWrite:false,archived:false,order:0)
        }
        let water = TrackField(name:"Amount",type:"count",unit:"glasses",displayUnit:"glasses")
        #expect(tracker(water,8).progressText(5) == "5 of 8 glasses")
        #expect(tracker(water,1).progressText(0) == "0 of 1 glass")
        let sleep = TrackField(name:"Duration",type:"duration",unit:"min",displayUnit:"min")
        #expect(tracker(sleep,420).progressText(70) == "1h 10m of 7h")
        #expect(tracker(nil,1).progressText(0) == "0 of 1")
    }
    @Test func weekChipsStartWithTheirTime() {
        #expect(event(Due(date:"2026-12-15",time:"09:00"),minutes:60).chipStart("12") == "9 AM")
        #expect(event(Due(date:"2026-12-15",time:"13:30"),minutes:60).chipStart("24") == "13:30")
        #expect(event(Due(date:"2026-12-15")).chipStart("12") == "All day")
    }
    /// As on Android and in the calendars people here use: the week with most of its days in January is week 1.
    @Test func weeksAreCountedLikeOnAndroid() throws {
        let model = Planner(path:FileManager.default.temporaryDirectory.appending(path:"weeks-\(UUID()).sqlite").path)
        model.send("settings",["firstWeekday":2])
        func week(_ day:String) throws -> Int { model.calendar.component(.weekOfYear,from:try #require(day.planDate)) }
        #expect(try week("2026-12-28") == 53)
        #expect(try week("2027-01-04") == 1)
    }
    @Test func todaysStripSaysWhatItHolds() {
        #expect(TodayStrip.title(allDay:2,checkIns:0) == "All day · 2")
        #expect(TodayStrip.title(allDay:0,checkIns:3) == "Check-ins · 3")
        #expect(TodayStrip.title(allDay:2,checkIns:3) == "All day and check-ins · 5")
    }
    @Test func iconsGrowWithTextUpToHalfAgain() {
        func width(_ size:DynamicTypeSize) -> CGFloat {
            UIHostingController(rootView:Image(systemName:"circle").iconFont(40).environment(\.dynamicTypeSize,size)).sizeThatFits(in:CGSize(width:500,height:500)).width
        }
        let normal = width(.large)
        #expect(width(.small) == normal)
        #expect(width(.xxLarge) > normal)
        #expect(abs(width(.accessibility3)/normal - 1.5) < 0.05)
        #expect(width(.accessibility5) == width(.accessibility3))
    }
}
