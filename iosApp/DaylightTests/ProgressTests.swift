import Foundation
import Testing
@testable import Daylight

/// What My progress says, over real libraries. The numbers come from the shared core, so these read them there.
@MainActor struct ProgressTests {
    private func sample() throws -> Planner {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let path = folder.appending(path: "Daylight.sqlite").path
        SampleLibrary.build(path)
        return Planner(path: path)
    }
    private func report(_ app: Planner, _ ask: ProgressRequest) async throws -> ProgressReport {
        await app.readProgress(ask)
        return try #require(app.progress(ask)?.progress)
    }
    private func day(_ n: Int) -> String { Dates.day(Date.now.daysLater(n)) }
    private func name(_ n: Int, _ style: String = "EEE d MMM") -> String { Date.now.daysLater(n).label(style) }

    @Test func theWeekSaysWhatTheSharedCalculationSays() async throws {
        let app = try sample()
        let ask = ProgressRequest(period: "week")
        #expect(app.days(ask) == (day(-2), day(4)))
        #expect(app.title(ask) == span(day(-2), day(4)))
        #expect(app.against(ask) == "last week")
        let r = try await report(app, ask), p = r.current
        #expect(r.enoughData && p.planned.count == 13 && p.done.count == 8, "\(p.done.count) of \(p.planned.count)")
        #expect(app.doneText(p) == "62% of what was planned so far")
        let open = app.openRows(r), went = app.wentRows(r)
        #expect(open.first { $0.what == "overdue" }?.count == r.now?.overdue.count && r.now?.overdue.isEmpty == false)
        #expect(open.first { $0.what == "conflicts" }?.count == 1)
        #expect(open.first { $0.what == "coming" }?.note == "Next 7 days")
        #expect(went.first { $0.what == "finished" }?.count == p.finished.count)
        let settled = p.onTime.count + p.late.count
        #expect(went.first { $0.what == "onTime" }?.note?.hasPrefix("\(p.onTimePercent ?? -1)% of \(settled) deadlines") == true)
        #expect(app.wentTitle(r) == "So far")
        // Each number is the size of the list it opens.
        for row in open + went { #expect(ProgressBehind(row.what, r).count == row.count, "\(row.what)") }
        #expect(app.changeText(r, "finished")?.contains("this time last week") == true)
    }

    @Test func periodsAndComparisons() throws {
        let app = try TestLibrary().app
        #expect(app.title(ProgressRequest(period: "day")) == "Today, " + name(0, "d MMM"))
        #expect(app.title(ProgressRequest(period: "day", date: day(-1))) == name(-1) + (name(-1, "yyyy") == name(0, "yyyy") ? "" : name(-1, " yyyy")))
        #expect(app.title(ProgressRequest(period: "month")) == name(0, "MMMM yyyy"))
        #expect(app.against(ProgressRequest(period: "day")) == "yesterday")
        #expect(app.against(ProgressRequest(period: "day", against: "lastWeek")) == "the same weekday a week earlier")
        #expect(app.against(ProgressRequest(period: "month")) == "last month")
        #expect(app.against(ProgressRequest(period: "custom", start: day(-9), end: day(0))) == "the 10 days before")
        #expect(app.against(ProgressRequest(period: "custom", start: day(0), end: day(0))) == "the day before")
        #expect(app.against(ProgressRequest(period: "custom", start: day(-1), end: day(0), against: "custom", againstStart: day(-20), againstEnd: day(-19))) == span(day(-20), day(-19)))
        // Days to come have nothing to hold against others.
        let next = app.stepped(ProgressRequest(period: "week"), 1)
        #expect(app.against(next) == nil && next.date != nil)
        #expect(app.stepped(next, -1) == ProgressRequest(period: "week"), "This week is still this week tomorrow")
        #expect(app.switched(ProgressRequest(period: "week"), to: "custom") == ProgressRequest(period: "custom", start: app.days(ProgressRequest(period: "week")).0, end: app.days(ProgressRequest(period: "week")).1))
        #expect(app.switched(next, to: "day").date == app.days(next).0)
        #expect(app.switched(ProgressRequest(period: "week"), to: "month") == ProgressRequest(period: "month"))
    }

    @Test func aWeekToComeHasNotGoneAnywhere() async throws {
        let app = try sample()
        let next = app.stepped(ProgressRequest(period: "week"), 1)
        var r = try await report(app, next)
        #expect(app.wentTitle(r) == nil && app.wentRows(r).isEmpty)
        #expect(app.changeText(r, "done") == nil && app.changeText(r, "minutes") == nil)
        #expect(app.openRows(r).allSatisfy { $0.what != "overdue" })
        // A deadline there that is already met still counts.
        try #require(app.send("createTask", ["title": "Exam fee", "deadline": ["date": app.days(next).0]]))
        let id = try #require(app.state.tasks.first { $0.title == "Exam fee" }).id
        try #require(app.send("completeTasks", ["ids": [id], "done": true]))
        r = try await report(app, next)
        #expect(app.wentTitle(r) == "So far" && app.wentRows(r).first { $0.what == "onTime" }?.count == 1)
    }

    /// Someone who has just begun gets one sentence, not a column of zeros.
    @Test func aNewLibraryIsNotAColumnOfZeros() async throws {
        let library = try TestLibrary()
        let app = library.app
        let essay = try library.task("Essay")
        let ask = ProgressRequest(period: "week")
        var r = try await report(app, ask)
        #expect(!r.enoughData && app.wentRows(r).isEmpty && app.wentNone(r) == "Nothing finished or moved yet.")
        #expect(app.doneText(r.current) == "Nothing was planned" && app.timeText(r, narrowed: false) == "No time was planned")
        #expect(app.trendNone(r) == "Nothing was planned on these days.")
        try library.done(essay)
        r = try await report(app, ask)
        #expect(app.wentNone(r) == nil && app.wentRows(r).first { $0.what == "finished" }?.count == 1)
        #expect(app.changeText(r, "finished") == nil, "Too little to compare")
    }

    @Test func workAddedOnTheDayIsNotCalledNothing() async throws {
        let library = try TestLibrary()
        try library.task("Call mum", ["block": library.block(0, "23:00", 20)])
        let r = try await report(library.app, ProgressRequest())
        #expect(library.app.doneText(r.current) == "Nothing was planned beforehand")
        #expect(library.app.progressNote(r.current) == "1 added today")
        #expect(library.app.wentRows(r).first { $0.what == "added" }?.note == "Not in the percentage")
    }

    @Test func eachChartIsOneSentenceWithItsNumbers() async throws {
        let app = try sample()
        let week = try await report(app, ProgressRequest(period: "week")).current
        let bars = ChartWords.load(week.days, narrowed: false)
        #expect(bars.contains("\(name(1, "EEEE d")), 8h of 6h, over by 2h"), "\(bars)")
        #expect(bars.inWords.contains("8 hours of 6 hours, over by 2 hours"))
        let done = ChartWords.done(DonePart.parts(week.days, today: day(0)), "day")
        #expect(done.contains("\(name(-2, "EEEE d")) \(week.days[0].done.count) of \(week.days[0].planned.count)"), "\(done)")
        let long = try await report(app, ProgressRequest(period: "custom", start: day(-20), end: day(10))).current
        #expect(ChartWords.map(long.days, narrowed: false).contains("Most on \(name(1, "EEEE d MMMM")), 8h. Over capacity on \(name(1, "d MMMM"))."))
        let weeks = try await report(app, ProgressRequest(period: "custom", start: day(-80), end: day(10))).current
        #expect(ChartWords.weeks(weeks.days.weeks, narrowed: false).hasPrefix("Planned time each week, 13 weeks. Between 0m and "))
        // An item planned on two days of a week is one item of that week.
        #expect(DonePart.parts(weeks.days, today: day(0)).count == 13)
        let now = try await report(app, ProgressRequest())
        await app.readDay(day(0))
        let line = ChartWords.timeline(app.timed(day(0), now.current, narrowed: false), app)
        #expect(line.contains("9 AM Graph problems, 1h, done") && line.contains("11:30 AM Seminar slides, 1h 30m, overlaps"), "\(line)")
    }

    /// The red part of a bar starts exactly at the capacity line.
    @Test func whatGoesPastCapacityStartsAtTheLine() async throws {
        let app = try sample()
        let week = try await report(app, ProgressRequest(period: "week")).current
        let full = try #require(week.days.first { $0.date == day(1) })
        #expect(LoadPart.of(full, narrowed: false) == [LoadPart(from: 0, to: 360, kind: .planned), LoadPart(from: 360, to: 480, kind: .over)])
        let some = try #require(week.days.first { $0.date == day(0) })
        #expect(LoadPart.of(some, narrowed: false).map(\.kind) == [.planned])
        // With a filter the rest of the day stays in sight, and the line is still that of the whole day.
        let list = try #require(app.state.lists.first { $0.name == "Semester" }).id
        let mine = try await report(app, ProgressRequest(period: "week", listId: list)).current
        let narrowed = try #require(mine.days.first { $0.date == day(1) })
        #expect(LoadPart.of(narrowed, narrowed: true) == [LoadPart(from: 0, to: 180, kind: .planned), LoadPart(from: 180, to: 360, kind: .other), LoadPart(from: 360, to: 480, kind: .over)])
    }

    /// Nothing moves until a way out is chosen, and the day with room is only suggested.
    @Test func movingWorkSuggestsTheDayWithRoom() async throws {
        let app = try sample()
        let r = try await report(app, ProgressRequest(period: "week"))
        let full = try #require(r.current.days.first { $0.over > 0 && $0.date >= day(0) })
        #expect(full.date == day(1) && full.room?.date == day(2))
        let count = app.store.lastChange()
        app.moveWork(on: full.date)
        #expect(app.modal?.id == Modal.moveWork(day(1)).id && app.store.lastChange() == count)
        let work = app.movable(day(1))
        try #require(work.map { app.state.item($0.taskId)?.title } == ["Morning run", "Compiler design assignment", "Company research", "Tree problems"])
        app.move(work[2], to: day(2))
        guard case let .block(id, block, _) = app.modal else { Issue.record("The block editor opens"); return }
        #expect(id == work[2].taskId && block.date == day(2) && block.time == "13:00" && app.store.lastChange() == count)
    }

    @Test func nothingPrivateIsLeftAfterALock() async throws {
        let library = try TestLibrary()
        library.unlock()
        let app = library.app
        let clinic = try library.list("Clinic", isPrivate: true)
        try library.task("Visit", ["listId": clinic, "tags": ["health"], "block": library.block(1)])
        let ask = ProgressRequest(period: "week", listId: clinic, tag: "health")
        #expect(try await report(app, ask).current.ahead.count == 1)
        app.path = [.profile, .progress(ask)]
        library.lock()
        #expect(app.progress(ask) == nil, "The answer goes at once")
        #expect(app.path == [.profile, .progress(ask)])
        #expect(app.publicOnly(ask) == ProgressRequest(period: "week"))
        // A page that only lists the filtered work closes.
        library.unlock()
        app.path = [.profile, .progress(ask), .progressTasks("ahead", ask)]
        library.lock()
        #expect(app.path.isEmpty)
        let open = try await report(app, ProgressRequest(period: "custom", start: day(1), end: day(1)))
        #expect(open.current.privateCount == 1 && open.current.ahead.isEmpty)
    }

    @Test func planPassesItsDatesAndFilters() throws {
        let app = try TestLibrary().app
        #expect(app.progressRequest(.week, app.now, nil) == ProgressRequest(period: "week"))
        #expect(app.progressRequest(.week, app.now.daysLater(7), nil).date == day(7))
        #expect(app.progressRequest(.month, app.now, nil) == ProgressRequest(period: "month"))
        let range = SavedPeriod(id: "a", name: "Exams", start: day(2), end: day(9), listId: "b", tag: "uni")
        #expect(app.progressRequest(.custom, app.now, range) == ProgressRequest(period: "custom", start: day(2), end: day(9), listId: "b", tag: "uni"))
    }

    // MARK: Numbers that used to be counted another way

    private func shown(_ app: Planner, _ from: Int, _ to: Int) async -> PlanReport {
        await app.readHistory(Date.now.daysLater(from), Date.now.daysLater(to))
        return app.planned(Date.now.daysLater(from), Date.now.daysLater(to))
    }

    /// Finishing a project with four steps finished one task, not five.
    @Test func aProjectWithItsStepsIsDoneOnce() async throws {
        let library = try TestLibrary()
        let essay = try library.task("Essay", ["block": library.block(0)])
        for n in 1...4 { try library.task("Step \(n)", ["parentId": essay]) }
        try library.done(essay)
        #expect(library.app.report(library.app.now, library.app.now).completed == 5, "The old count")
        let now = await shown(library.app, 0, 0)
        #expect(now.completed == 1 && now.days[0].completed == 1)
    }

    /// Monday was planned for 5 hours against 4. Archiving a list or changing the capacity later doesn't rewrite it.
    @Test func aPastDayKeepsItsWorkAndItsCapacity() async throws {
        let library = try TestLibrary()
        func capacity(_ minutes: Int) throws { try #require(library.app.send("settings", ["capacity": Array(repeating: minutes, count: 7)])) }
        try capacity(240)
        let college = try library.list("College")
        try library.task("Lab record", ["listId": college, "block": library.block(1, "09:00", 180)])
        try library.task("Essay", ["block": library.block(1, "13:00", 120)])
        try library.task("Reading", ["block": library.block(5)])
        library.age(3)
        try #require(library.app.send("editList", ["id": college, "archived": true]))
        try capacity(480)
        let old = library.app.report(library.app.now.daysLater(-2), library.app.now.daysLater(2))
        #expect(old.days[0].minutes == 120 && old.days[0].capacity == 480, "The old count")
        let now = await shown(library.app, -2, 2)
        #expect(now.days[0].minutes == 300 && now.days[0].capacity == 240 && now.days[0].over)
        // From today on it is the capacity of now.
        #expect(now.days[4].minutes == 60 && now.days[4].capacity == 480 && now.minutes == 360)
    }

    /// Work that was finished at 11:30 PM stays on that evening after a flight east.
    @Test func aTaskFinishedInAnotherZoneKeepsItsDay() async throws {
        let home = NSTimeZone.default
        defer { NSTimeZone.default = home }
        // West of here by enough that it is still the day before there, whatever time it is.
        let seconds = Int(Date.now.timeIntervalSince1970) % 86_400
        let west = try #require(TimeZone(secondsFromGMT: (23 * 3600 + 1800 - seconds - 86_400) % 86_400 / 900 * 900 % 43_200))
        NSTimeZone.default = west
        let there = Dates.day(.now)
        let library = try TestLibrary()
        let id = try library.task("Essay")
        try library.done(id)
        NSTimeZone.default = try #require(TimeZone(secondsFromGMT: 14 * 3600))
        library.reopen()
        let r = try await report(library.app, ProgressRequest(period: "custom", start: Dates.day(Date.now.daysLater(-3)), end: Dates.day(.now)))
        #expect(r.current.days.filter { !$0.finished.isEmpty }.map(\.date) == [there])
    }

    /// The widget used to add what is overdue to today's total.
    @Test func theWidgetCountsTheSameDay() async throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let path = folder.appending(path: "Daylight.sqlite").path
        SampleLibrary.build(path)
        let was = SurfaceBridge.databasePath
        defer { SurfaceBridge.databasePath = was }
        SurfaceBridge.databasePath = path
        let widget = try SurfaceBridge.today(at: .now)
        let app = Planner(path: path), p = try await report(app, ProgressRequest()).current
        let plan = app.report(app.now, app.now)
        #expect(widget.completed == p.done.count && widget.total == p.planned.count)
        #expect(widget.completed == 3 && widget.total == 6)
        // The old count: everything in the list once, with what is overdue.
        var seen = Set<String>(), done = 0
        for event in plan.overdue + plan.days[0].events where seen.insert(event.occurrenceId ?? event.taskId).inserted { done += event.done ? 1 : 0 }
        #expect(done == 3 && seen.count == 8, "\(done) of \(seen.count)")
        #expect(!widget.items.isEmpty, "What is overdue is still in the list")
    }
}
