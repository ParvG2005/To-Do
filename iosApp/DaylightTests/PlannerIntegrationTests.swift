import Foundation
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
