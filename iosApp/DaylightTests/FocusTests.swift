import ActivityKit
import Foundation
import Testing
import UserNotifications
@testable import Daylight

/// The Focus session: its time, a second one, Private, what stands outside the app, and My progress.
@MainActor struct FocusTests {
    private func start(_ id: String, _ minutes: Int?, _ app: Planner) throws -> FocusSession {
        #expect(app.startFocus(FocusStart(taskId: id), minutes), "\(app.error ?? "")")
        return try #require(app.session)
    }
    /// The session began, or went on, this many minutes earlier. The app reads it again as after it was closed.
    private func later(_ minutes: Int, _ library: TestLibrary) -> Planner {
        LibraryAge.focus(library.path, minutes: minutes)
        library.reopen()
        return library.app
    }
    private func week(_ app: Planner) async throws -> ProgressReport {
        let reader = ProgressReader(store: app.store)
        return try #require(reader.progress(ProgressRequest(period: "week"))?.progress)
    }

    /// The Focus example of the plan.
    @Test func aPrerequisiteIsWorkedOnAndItsTaskOpensNext() async throws {
        let library = try TestLibrary()
        var app = library.app
        let plan = try library.task("Placement plan")
        let formulas = try library.task("Revise the formulas", ["parentId": plan]), practice = try library.task("Practice set A", ["parentId": plan])
        try #require(app.send("addDependency", ["from": formulas, "to": practice]))
        #expect(app.setLength(formulas, 15))
        app.focusOn(try #require(app.state.item(formulas)))
        guard case .focusStart(let asked) = app.modal else { Issue.record("Nothing asks how long"); return }
        #expect(asked == FocusStart(taskId: formulas, minutes: 15), "The length comes from the estimate")
        #expect(app.startFocus(asked, asked.minutes) && app.path.last == .focus && app.modal == nil)
        app = later(5, library)
        #expect(app.session?.state == "running" && (299_000...305_000).contains(app.session!.elapsed))
        app.changeFocus { $0.pauseFocus() }
        let paused = try #require(app.session)
        library.reopen(); app = library.app
        #expect(app.session?.state == "paused" && app.session?.elapsed == paused.elapsed, "Closed and opened again, nothing went by")
        app.changeFocus { $0.resumeFocus() }
        app = later(4, library)
        app.finishFocus()
        #expect(app.message?.text == "Focused for 9m" && app.message?.change != nil && app.session == nil)
        #expect(app.state.item(formulas)?.done == false, "Finishing never completes the task")
        app.toggle([formulas], complete: true)
        #expect(app.message?.text == "“Practice set A” is ready" && app.message?.open?.page == .item(practice))
        let report = try await week(app)
        #expect(report.current.focusMinutes == 9 && report.current.focused == [formulas], "Counted once")
        #expect(report.current.minutes == 0, "It is never planned time")
        #expect(ProgressBehind("focus", report).groups.map(\.ids) == [[formulas]] && ProgressBehind.title("focus") == "Focus time")
    }

    @Test func aStopwatchHasNoEndAndItsTimeCanBeTakenBack() async throws {
        let library = try TestLibrary()
        let read = try library.task("Read the case study")
        let session = try start(read, nil, library.app)
        #expect(session.length == nil && session.endsAt == nil && session.countFrom != nil)
        let app = later(62, library)
        app.finishFocus()
        #expect(app.message?.text == "Focused for 1h 2m")
        #expect(try await week(app).current.focusMinutes == 62)
        await app.undoMessage()
        #expect(app.message?.text == "Undone" && app.session == nil)
        #expect(try await week(app).current.focusMinutes == 0)
        #expect(measuredText(0) == "Nothing was measured" && measuredText(400) == "Focused for 1 second" && measuredText(42_000) == "Focused for 42 seconds")
    }

    @Test func aTimerThatIsOverTakesMoreTime() throws {
        let library = try TestLibrary()
        _ = try start(try library.task("Read the case study"), 20, library.app)
        library.app.extendFocus(5)
        #expect(library.app.session?.length == Int64(1_500_000))
        let app = later(40, library)
        #expect(app.session?.isOver == true && app.session?.elapsed == 25 * 60_000, "It never measures more than its length")
        app.extendFocus(10)
        #expect(app.session?.isRunning == true && (598_000...600_000).contains(app.session!.left!))
    }

    @Test func aSecondSessionAsksFirst() async throws {
        let library = try TestLibrary()
        let first = try library.task("Read the case study"), second = try library.task("Fix the resume")
        _ = try start(first, 25, library.app)
        let app = later(10, library)
        #expect(!app.startFocus(FocusStart(taskId: second), 15))
        let ask = try #require(app.switching)
        #expect(ask.running == "“Read the case study”" && app.session?.taskId == first && app.error == nil)
        #expect(app.startFocus(ask.start, ask.minutes, replace: true))
        #expect(app.session?.taskId == second && app.session?.length == 15 * 60_000 && app.switching == nil && app.path == [.focus])
        #expect(try await week(app).current.focusMinutes == 10, "The time of the first one is kept")
        let running = app.session?.id
        app.path = [.item(second)]
        app.focusOn(FocusStart(taskId: second))
        #expect(app.path.last == .focus && app.modal == nil && app.session?.id == running)
    }

    @Test func aRelockLeavesNothingPrivate() throws {
        let library = try TestLibrary(), app = library.app
        library.unlock()
        let list = try library.list("Health", isPrivate: true)
        let visit = try library.task("See the doctor", ["listId": list])
        try library.task("Take the reports", ["listId": list, "parentId": visit])
        let open = try start(visit, 25, app)
        #expect(app.focusSteps(open).map(\.title) == ["Take the reports"])
        app.path = [.folder(list), .focus]
        library.lock()
        let locked = try #require(app.session)
        #expect(app.path == [.focus], "The time can still be paused and finished")
        #expect(locked.locked && locked.title == nil && locked.taskId == nil && app.focusSteps(locked).isEmpty)
        // Outside the app too, and in every state.
        func outside() throws -> String {
            let session = try #require(app.session)
            let state = FocusAttributes.ContentState(session)
            #expect(state.title == nil)
            return String(decoding: try JSONEncoder().encode(state), as: UTF8.self) + (FocusAlert.request(session, now: .now, sensitive: true)?.content.description ?? "")
        }
        #expect(try !outside().contains("doctor"))
        app.changeFocus { $0.pauseFocus() }
        #expect(app.session?.state == "paused")
        #expect(try !outside().contains("doctor"))
        app.finishFocus()
        #expect(app.session == nil && app.message?.text.contains("doctor") != true)
    }

    @Test func theAlertComesAtTheEndOfARunningTimerOnly() throws {
        let library = try TestLibrary(), app = library.app
        let timer = try start(try library.task("Aptitude set"), 25, app)
        let request = try #require(FocusAlert.request(timer, now: .now, sensitive: false))
        let trigger = try #require(request.trigger as? UNTimeIntervalNotificationTrigger)
        #expect((1495...1500).contains(trigger.timeInterval) && !trigger.repeats)
        #expect(request.content.title == "Time is up" && request.content.body == "Aptitude set · 25m measured")
        #expect(!request.identifier.hasPrefix("dl:"), "The task reminders are put in order without it")
        app.changeFocus { $0.pauseFocus() }
        #expect(FocusAlert.request(try #require(app.session), now: .now, sensitive: false) == nil)
        #expect(FocusAttributes.ContentState(try #require(app.session)).face == "25:00")
        app.finishFocus()
        #expect(FocusAlert.request(try start(try library.task("Read"), nil, app), now: .now, sensitive: false) == nil, "A stopwatch has no end")
        #expect(FocusAlert.fits(beside: 63) && !FocusAlert.fits(beside: 64), "Task reminders keep all their places")
    }

    @Test func aButtonOutsideTheAppChangesTheSameSession() async throws {
        let library = try TestLibrary(), app = library.app
        let task = try library.task("Aptitude set"), session = try start(task, 25, app)
        let path = SurfaceBridge.databasePath, mutate = SurfaceBridge.didMutate, changed = FocusSurface.changed
        defer { SurfaceBridge.databasePath = path; SurfaceBridge.didMutate = mutate; FocusSurface.changed = changed }
        SurfaceBridge.databasePath = library.path
        SurfaceBridge.didMutate = { app.reload() }
        FocusSurface.changed = { app.focusChanged($0) }
        await FocusSurface.act("pause", on: session.id)
        #expect(app.session?.state == "paused")
        await FocusSurface.act("finish", on: "an older one")
        #expect(app.session?.id == session.id, "A button that was still on screen can't touch another session")
        await FocusSurface.act("resume", on: session.id)
        await FocusSurface.act("more", on: session.id)
        #expect(app.session?.isRunning == true && app.session?.length == 30 * 60_000)
        await FocusSurface.act("finish", on: session.id)
        #expect(app.session == nil && app.message != nil && app.state.item(task)?.done == false)
    }

    @Test func aLinkOpensTheSessionWhileThereIsOne() throws {
        let library = try TestLibrary(), app = library.app
        let link = try #require(URL(string: "daylight://focus"))
        _ = try start(try library.task("Aptitude set"), 25, app)
        app.path = []
        app.openSurface(link)
        #expect(app.path == [.focus])
        app.finishFocus()
        app.path = []
        app.openSurface(link)
        #expect(app.path.isEmpty)
    }

    @Test func stepsCountWhatHasNothingBelow() throws {
        let library = try TestLibrary(), app = library.app
        let plan = try library.task("Plan"), one = try library.task("One", ["parentId": plan])
        let inner = try library.task("Inner", ["parentId": one])
        try library.task("Other", ["parentId": one]); try library.task("Two", ["parentId": plan])
        try library.done(inner)
        let steps = app.focusSteps(try start(plan, 25, app))
        #expect(steps.map(\.title) == ["One", "Inner", "Other", "Two"] && steps.map(\.depth) == [0, 1, 1, 0])
        #expect(steps.map(\.ready) == [1, 1, 0, 0] && steps.map(\.parts) == [2, 1, 1, 1])
    }

    @Test func aDateOfARepeatIsWorkedOnByItself() throws {
        let library = try TestLibrary(), app = library.app
        let run = try library.task("Morning run", ["repeatRule": RepeatRule(startDate: library.day(0)).payload])
        let date = try #require(app.state.item(run)?.nextOccurrenceId)
        #expect(app.startFocus(FocusStart(taskId: run, occurrenceId: date), nil), "\(app.error ?? "")")
        #expect(app.session?.occurrenceId == date && app.session?.done == false)
        app.toggle([run], complete: true, occurrence: date)
        #expect(app.session?.done == true, "The session goes on until it is finished")
        try #require(app.send("deleteTasks", ["ids": [run]]))
        #expect(app.session == nil)
    }

    @Test func theTimeIsDrawnFromMomentsAndReadInWords() {
        let from: Int64 = 1_797_416_940_000
        let timer = FocusSession(id: "a", state: "running", locked: false, done: false, length: 25 * 60_000, elapsed: 0, left: 25 * 60_000, startedAt: from, countFrom: from, endsAt: from + 25 * 60_000)
        let at = timer.measured(at: FocusSession.date(from + 378_000))
        #expect(timer.face(at) == "18:42" && timer.inWords(at) == "6 minutes done, 18 left")
        #expect(timer.face(timer.measured(at: FocusSession.date(from))) == "25:00")
        #expect(timer.measured(at: FocusSession.date(from + 9_000_000)) == 25 * 60_000)
        let watch = FocusSession(id: "b", state: "running", locked: false, done: false, elapsed: 0, startedAt: from, countFrom: from)
        #expect(watch.face(watch.measured(at: FocusSession.date(from + 3_725_000))) == "1:02:05")
    }

    @Test func thePageSaysWhatStillWorks() {
        #expect(FocusNote(timer: true, told: true, shown: true).text == nil)
        #expect(FocusNote(timer: true, told: true, shown: false).text == "Live Activities are off, so the time shows only in Daylight. You still get an alert when it is up.")
        #expect(FocusNote(timer: true, told: false, shown: true).text == "Notifications are off, so nothing tells you when the time is up while Daylight is closed.")
        #expect(FocusNote(timer: true, told: true, shown: true, full: true).text == "Your task reminders use every alert iOS allows, so nothing tells you when the time is up while Daylight is closed.")
        #expect(FocusNote(timer: false, told: false, shown: true).text == nil, "A stopwatch has no alert to miss")
        #expect(FocusNote(timer: false, told: true, shown: false).text == "Live Activities are off, so the time shows only in Daylight.")
    }
}
